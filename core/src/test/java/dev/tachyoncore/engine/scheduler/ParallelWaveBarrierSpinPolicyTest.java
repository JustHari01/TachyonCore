package dev.tachyoncore.engine.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

final class ParallelWaveBarrierSpinPolicyTest {
    @Test
    void callerSpinWindowDefaultIs60Microseconds() {
        if (System.getProperty("tachyon.barrierSpinNanos") == null) {
            assertEquals(60_000L, ParallelWaveBarrier.CALLER_SPIN_WINDOW_NANOS);
        } else {
            assertEquals(
                Math.max(0L, Long.getLong("tachyon.barrierSpinNanos", 60_000L)),
                ParallelWaveBarrier.CALLER_SPIN_WINDOW_NANOS
            );
        }
    }

    @Test
    void computeWakeCountReturnsZeroWhenWorkersOrTasksInsufficient() {
        assertEquals(0, ParallelWaveBarrier.computeWakeCount(0, 8, 256));
        assertEquals(0, ParallelWaveBarrier.computeWakeCount(-1, 8, 256));
        assertEquals(0, ParallelWaveBarrier.computeWakeCount(Integer.MIN_VALUE, 8, 256));

        assertEquals(0, ParallelWaveBarrier.computeWakeCount(8, Integer.MIN_VALUE, 256));
        assertEquals(0, ParallelWaveBarrier.computeWakeCount(8, -1, 256));
        assertEquals(0, ParallelWaveBarrier.computeWakeCount(8, 0, 256));
        assertEquals(0, ParallelWaveBarrier.computeWakeCount(8, 1, 256));
        assertEquals(0, ParallelWaveBarrier.computeWakeCount(8, 1, 0));
    }

    @Test
    void computeWakeCountNonPositiveWorkUnitsDisablesWorkCap() {
        int[] disabledWorkValues = {0, -1, -24, Integer.MIN_VALUE};
        for (int workUnits : disabledWorkValues) {
            assertEquals(1, ParallelWaveBarrier.computeWakeCount(12, 2, workUnits));
            assertEquals(4, ParallelWaveBarrier.computeWakeCount(12, 5, workUnits));
            assertEquals(4, ParallelWaveBarrier.computeWakeCount(4, 10, workUnits));
            assertEquals(12, ParallelWaveBarrier.computeWakeCount(12, Integer.MAX_VALUE, workUnits));
        }
    }

    @Test
    void computeWakeCountScalesByWorkUnitsPer48AndRespectsBounds() {
        // Small positive work units wake at least 1 worker
        assertEquals(1, ParallelWaveBarrier.computeWakeCount(12, 20, 1));
        assertEquals(1, ParallelWaveBarrier.computeWakeCount(12, 20, 24));
        assertEquals(1, ParallelWaveBarrier.computeWakeCount(12, 20, 47));
        assertEquals(1, ParallelWaveBarrier.computeWakeCount(12, 20, 48));
        assertEquals(1, ParallelWaveBarrier.computeWakeCount(12, 20, 95));

        // Exact work-unit scaling steps (totalWorkUnits / 48)
        assertEquals(2, ParallelWaveBarrier.computeWakeCount(12, 20, 96));
        assertEquals(2, ParallelWaveBarrier.computeWakeCount(12, 20, 143));
        assertEquals(3, ParallelWaveBarrier.computeWakeCount(12, 20, 144));
        assertEquals(4, ParallelWaveBarrier.computeWakeCount(12, 20, 192));
        assertEquals(6, ParallelWaveBarrier.computeWakeCount(12, 20, 320));

        // Capped by taskCount - 1
        assertEquals(2, ParallelWaveBarrier.computeWakeCount(12, 3, 480));
        assertEquals(3, ParallelWaveBarrier.computeWakeCount(12, 4, 640));

        // Capped by availableWorkers without overflow
        assertEquals(6, ParallelWaveBarrier.computeWakeCount(6, 20, 640));
        assertEquals(12, ParallelWaveBarrier.computeWakeCount(12, 20, 640));
        assertEquals(8, ParallelWaveBarrier.computeWakeCount(8, Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Test
    @Timeout(10)
    void executeWaveWithWorkUnitsExecutesEverySliceOnceAndHandlesDegenerateCounts() {
        ParallelWaveBarrier barrier = new ParallelWaveBarrier(6, "Tachyon-SpinPolicy-");
        try {
            Thread caller = Thread.currentThread();
            AtomicInteger invoked = new AtomicInteger(0);
            barrier.executeWave(-1, 64, idx -> invoked.incrementAndGet(), null);
            barrier.executeWave(0, 64, idx -> invoked.incrementAndGet(), null);
            assertEquals(0, invoked.get(), "Non-positive task count must be a no-op");

            AtomicReference<Thread> singleThread = new AtomicReference<>();
            barrier.executeWave(1, 64, idx -> {
                invoked.incrementAndGet();
                singleThread.set(Thread.currentThread());
            }, null);
            assertEquals(1, invoked.get());
            assertSame(caller, singleThread.get(), "Single-task wave must run inline on caller thread");

            int[][] cases = {
                {2, 1}, {2, 24}, {4, 24}, {6, 48}, {8, 64},
                {16, 128}, {32, 320}, {17, 0}, {9, -5}
            };
            for (int[] c : cases) {
                int count = c[0];
                int workUnits = c[1];
                AtomicIntegerArray hits = new AtomicIntegerArray(count);
                barrier.executeWave(count, workUnits, hits::incrementAndGet, null);
                for (int i = 0; i < count; i++) {
                    assertEquals(1, hits.get(i),
                        "Task " + i + " must execute once for count=" + count + ", workUnits=" + workUnits);
                }
            }

            // Legacy 3-arg overload delegates cleanly
            AtomicIntegerArray legacyHits = new AtomicIntegerArray(25);
            barrier.executeWave(25, legacyHits::incrementAndGet, null);
            for (int i = 0; i < 25; i++) {
                assertEquals(1, legacyHits.get(i), "Legacy 3-arg executeWave must execute task " + i + " once");
            }
        } finally {
            barrier.shutdown();
        }
    }

    @Test
    @Timeout(10)
    void executeWaveCompletesWithinSpinWindowAndRecoversPastSpinDeadline() {
        ParallelWaveBarrier barrier = new ParallelWaveBarrier(4, "Tachyon-SpinWindow-");
        try {
            Thread caller = Thread.currentThread();
            // Warm up workers so they are ready
            barrier.executeWave(8, 192, idx -> {}, null);

            // (a) Short worker slice well inside the 180us spin window
            boolean shortWorkerObserved = false;
            for (int attempt = 0; attempt < 16 && !shortWorkerObserved; attempt++) {
                final int att = attempt;
                AtomicBoolean workerRan = new AtomicBoolean(false);
                AtomicIntegerArray hits = new AtomicIntegerArray(4);
                barrier.executeWave(4, 96, idx -> {
                    hits.incrementAndGet(idx);
                    if (Thread.currentThread() == caller) {
                        if (idx == 0) {
                            if (att < 2) {
                                busyWaitNanos(30_000L);
                            } else {
                                waitForWorkerOrDeadline(workerRan, 25_000_000L);
                            }
                        }
                    } else {
                        workerRan.set(true);
                        busyWaitNanos(50_000L);
                    }
                }, null);
                for (int i = 0; i < 4; i++) {
                    assertEquals(1, hits.get(i));
                }
                shortWorkerObserved = workerRan.get();
            }
            assertTrue(shortWorkerObserved, "Expected worker participation during short spin-window wave");

            // (b) Slow worker slice (>2ms) forcing caller past the 180us spin window into yield + parkNanos
            boolean longWorkerObserved = false;
            for (int attempt = 0; attempt < 16 && !longWorkerObserved; attempt++) {
                final int att = attempt;
                AtomicBoolean workerRan = new AtomicBoolean(false);
                AtomicIntegerArray hits = new AtomicIntegerArray(4);
                barrier.executeWave(4, 96, idx -> {
                    hits.incrementAndGet(idx);
                    if (Thread.currentThread() == caller) {
                        if (idx == 0) {
                            if (att < 2) {
                                busyWaitNanos(100_000L);
                            } else {
                                waitForWorkerOrDeadline(workerRan, 25_000_000L);
                            }
                        }
                    } else {
                        workerRan.set(true);
                        LockSupport.parkNanos(2_000_000L);
                    }
                }, null);
                for (int i = 0; i < 4; i++) {
                    assertEquals(1, hits.get(i));
                }
                longWorkerObserved = workerRan.get();
            }
            assertTrue(longWorkerObserved, "Expected worker participation past spin deadline");
        } finally {
            barrier.shutdown();
        }
    }

    @Test
    @Timeout(10)
    void executeWavePumpsQueueOnlyTasksAfterSpinWindowAndSurvivesRapidMicroWaves() {
        ParallelWaveBarrier barrier = new ParallelWaveBarrier(4, "Tachyon-SpinPump-");
        try {
            Thread caller = Thread.currentThread();
            ConcurrentLinkedQueue<Runnable> mainQueue = new ConcurrentLinkedQueue<>();
            AtomicInteger pumped = new AtomicInteger(0);
            AtomicReference<Throwable> workerFailure = new AtomicReference<>();

            // Force caller past the 180us spin window before worker enqueues a main-thread task
            boolean postSpinPumpObserved = false;
            for (int attempt = 0; attempt < 16 && !postSpinPumpObserved; attempt++) {
                final int att = attempt;
                AtomicBoolean workerQueued = new AtomicBoolean(false);
                AtomicInteger expectedVal = new AtomicInteger(-1);
                AtomicInteger actualVal = new AtomicInteger(-2);
                AtomicIntegerArray hits = new AtomicIntegerArray(4);

                barrier.executeWave(4, 96, idx -> {
                    try {
                        hits.incrementAndGet(idx);
                        if (Thread.currentThread() == caller) {
                            if (idx == 0) {
                                if (att < 2) {
                                    busyWaitNanos(100_000L);
                                } else {
                                    waitForWorkerOrDeadline(workerQueued, 25_000_000L);
                                }
                            }
                        } else if (workerQueued.compareAndSet(false, true)) {
                            LockSupport.parkNanos(1_000_000L);
                            int token = idx * 31 + 7;
                            expectedVal.set(token);
                            CompletableFuture<Integer> fut = new CompletableFuture<>();
                            mainQueue.add(() -> {
                                pumped.incrementAndGet();
                                fut.complete(token);
                            });
                            actualVal.set(fut.join());
                        }
                    } catch (Throwable t) {
                        workerFailure.compareAndSet(null, t);
                    }
                }, () -> {
                    Runnable r = mainQueue.poll();
                    if (r != null) {
                        r.run();
                        return true;
                    }
                    return false;
                });

                assertNull(workerFailure.get(), "Unexpected worker failure");
                for (int i = 0; i < 4; i++) {
                    assertEquals(1, hits.get(i));
                }
                if (workerQueued.get()) {
                    assertEquals(expectedVal.get(), actualVal.get());
                    postSpinPumpObserved = true;
                }
            }
            assertTrue(postSpinPumpObserved, "Expected post-spin queue-only pump resolution");
            assertTrue(pumped.get() > 0, "Expected main-thread queue-only pump to run worker request");

            // Rapid micro-waves with varying work-scaled wake counts must never hang or skip slices
            int[] workSamples = {0, 12, 24, 48, 64, 128};
            for (int w = 0; w < 2_000; w++) {
                int count = 2 + (w % 7);
                int workUnits = workSamples[w % workSamples.length];
                AtomicIntegerArray hits = new AtomicIntegerArray(count);
                barrier.executeWave(count, workUnits, hits::incrementAndGet, () -> {
                    Runnable r = mainQueue.poll();
                    if (r != null) {
                        r.run();
                        return true;
                    }
                    return false;
                });
                for (int i = 0; i < count; i++) {
                    assertEquals(1, hits.get(i), "Wave " + w + " slice " + i + " must run exact once");
                }
            }
        } finally {
            barrier.shutdown();
        }
    }

    @Test
    @Timeout(10)
    void executeWaveAfterShutdownRunsInlineOnCallerThread() {
        ParallelWaveBarrier barrier = new ParallelWaveBarrier(4, "Tachyon-SpinShutdown-");
        barrier.shutdown();

        Thread caller = Thread.currentThread();
        AtomicIntegerArray hits = new AtomicIntegerArray(8);
        barrier.executeWave(8, 192, idx -> {
            assertSame(caller, Thread.currentThread());
            hits.incrementAndGet(idx);
        }, null);
        for (int i = 0; i < 8; i++) {
            assertEquals(1, hits.get(i));
        }
    }

    private static void busyWaitNanos(long nanos) {
        long deadline = System.nanoTime() + nanos;
        while (System.nanoTime() - deadline < 0L) {
            Thread.onSpinWait();
        }
    }

    private static void waitForWorkerOrDeadline(AtomicBoolean signal, long maxWaitNanos) {
        long deadline = System.nanoTime() + maxWaitNanos;
        while (!signal.get() && System.nanoTime() - deadline < 0L) {
            LockSupport.parkNanos(200_000L);
        }
    }
}
