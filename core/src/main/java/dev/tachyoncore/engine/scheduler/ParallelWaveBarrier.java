package dev.tachyoncore.engine.scheduler;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * Sub-5-microsecond Spin-Then-Park Parallel Wave Barrier with Main-Thread Work Stealing
 * and Safe Queue-Only Task Pumping.
 *
 * CRITICAL DEADLOCK & R60 WATCHDOG SAFETY INVARIANT:
 * While workers process a spatial wave, the calling Main Server Thread:
 *   1. Actively steals wave work slices (zero wasted main-thread core!).
 *   2. Invokes the provided queueOnlyPump (which drains ONLY pending BlockableEventLoop
 *      chunk requests and NEVER re-enters runDistanceManagerUpdates / ImmPtlChunkTickets.flushThrottling!).
 *   3. Spins with Thread.onSpinWait() (x86 PAUSE instruction) across a bounded nanosecond
 *      deadline before yielding/parking, avoiding Windows 15.625ms timer-quantum tail spikes.
 */
public final class ParallelWaveBarrier {
    private static final int SPIN_BEFORE_PARK = 64;
    private static final int CALLER_SPIN_CHECK_BATCH = 64;
    private static final long CALLER_PARK_NANOS = 20_000L;
    public static final long CALLER_SPIN_WINDOW_NANOS =
        Math.max(0L, Long.getLong("tachyon.barrierSpinNanos", 60_000L));

    /**
     * Per-wave immutable descriptor eliminating generation-skew / ABA counter corruption
     * when a late-waking OS thread from wave G wakes after wave G+1 has already started.
     */
    private static final class WaveDescriptor {
        final int generation;
        final IntConsumer task;
        final int count;
        final int grain;
        final Thread waiter;
        final AtomicInteger nextIndex = new AtomicInteger(0);
        final AtomicInteger remaining;
        volatile Throwable failure;

        synchronized void fail(Throwable cause) {
            if (failure == null) failure = cause;
        }

        boolean pump(BooleanSupplier pump) {
            if (pump == null) return false;
            try {
                return pump.getAsBoolean();
            } catch (Throwable fault) {
                // Keep servicing the queue while already running tasks finish.
                fail(fault);
                return false;
            }
        }

        WaveDescriptor(int generation, IntConsumer task, int count, int grain, Thread waiter) {
            this.generation = generation;
            this.task = task;
            this.count = count;
            this.grain = grain;
            this.waiter = waiter;
            this.remaining = new AtomicInteger(count);
        }
    }

    private final TachyonWorkerThread[] workers;
    private final AtomicInteger waveGeneration = new AtomicInteger(0);
    private final AtomicBoolean active = new AtomicBoolean();
    private volatile WaveDescriptor currentWave;
    private volatile boolean shutdown = false;

    public ParallelWaveBarrier(int workerCount, String threadPrefix) {
        int count = Math.max(1, workerCount);
        this.workers = new TachyonWorkerThread[count];
        for (int i = 0; i < count; i++) {
            final int id = i;
            TachyonWorkerThread worker = new TachyonWorkerThread(
                () -> workerLoop(id),
                threadPrefix + i,
                i
            );
            worker.setPriority(Thread.NORM_PRIORITY);
            this.workers[i] = worker;
            worker.start();
        }
    }

    public int getWorkerCount() {
        return workers.length;
    }

    public TachyonWorkerThread[] getWorkers() {
        return workers;
    }

    /**
     * Clears all per-worker L1 LevelChunk caches so unloaded worlds/levels are never pinned (BL-17).
     */
    public void clearAllWorkerChunkCaches() {
        for (TachyonWorkerThread w : workers) {
            w.clearChunkCache();
        }
    }

    /**
     * Scales the number of workers woken for a wave by both task count and estimated work units
     * (e.g. entities in the wave) so tiny waves do not wake idle worker threads needlessly.
     *
     * @param availableWorkers number of worker threads in this barrier
     * @param taskCount        number of independent tasks in the wave
     * @param totalWorkUnits   estimated work units (<= 0 disables work-unit scaling)
     * @return number of workers to unpark in {@code [0, availableWorkers]}
     */
    public static int computeWakeCount(int availableWorkers, int taskCount, int totalWorkUnits) {
        if (availableWorkers <= 0 || taskCount <= 1) {
            return 0;
        }
        int maxTaskWorkers = taskCount - 1;
        int workLimit = totalWorkUnits <= 0 ? maxTaskWorkers : Math.max(1, totalWorkUnits / 48);
        return Math.min(availableWorkers, Math.min(maxTaskWorkers, workLimit));
    }

    /**
     * Executes task.accept(0..count-1) across all workers plus the caller thread.
     *
     * @param count         number of independent tasks in this conflict-free spatial wave
     * @param task          index consumer (must be internally fault-isolated)
     * @param queueOnlyPump optional non-reentrant main-thread chunk queue pump (returns true if work pumped)
     */
    public void executeWave(int count, IntConsumer task, BooleanSupplier queueOnlyPump) {
        executeWave(count, 0, task, queueOnlyPump);
    }

    /**
     * Executes task.accept(0..count-1) across work-scaled workers plus the caller thread.
     *
     * @param count          number of independent tasks in this conflict-free spatial wave
     * @param totalWorkUnits estimated work units (e.g. entities in the wave; <= 0 disables work-unit scaling)
     * @param task           index consumer (must be internally fault-isolated)
     * @param queueOnlyPump  optional non-reentrant main-thread chunk queue pump (returns true if work pumped)
     */
    public void executeWave(int count, int totalWorkUnits, IntConsumer task, BooleanSupplier queueOnlyPump) {
        if (count <= 0) {
            return;
        }
        if (!active.compareAndSet(false, true)) {
            throw new IllegalStateException("A wave is already active on this barrier");
        }
        try {
            runWave(count, totalWorkUnits, task, queueOnlyPump);
        } finally {
            currentWave = null;
            active.set(false);
        }
    }

    private void runWave(int count, int totalWorkUnits, IntConsumer task, BooleanSupplier queueOnlyPump) {
        if (count == 1 || shutdown) {
            for (int i = 0; i < count; i++) {
                task.accept(i);
            }
            return;
        }

        int wakeCount = computeWakeCount(workers.length, count, totalWorkUnits);
        // Dynamic grain sizing to minimize atomic CAS contention while maximizing load balance
        int grain = Math.max(1, Math.min(8, count / Math.max(1, (wakeCount + 1) * 2)));

        int gen = this.waveGeneration.incrementAndGet();
        WaveDescriptor wave = new WaveDescriptor(gen, task, count, grain, Thread.currentThread());

        // Single atomic volatile publication of the fully initialized per-wave descriptor
        this.currentWave = wave;
        for (int i = 0; i < wakeCount; i++) {
            LockSupport.unpark(workers[i]);
        }

        // Caller (Main Server Thread) participates via work-stealing + safe queue-only pumping
        drainWorkSlice(wave, queueOnlyPump);

        // Wait for remaining worker items in THIS wave's isolated descriptor while servicing safe main-thread chunk requests
        if (wave.remaining.get() > 0) {
            long spinDeadline = System.nanoTime() + CALLER_SPIN_WINDOW_NANOS;
            boolean inSpinWindow = CALLER_SPIN_WINDOW_NANOS > 0L;
            int spinBatch = 0;
            while (wave.remaining.get() > 0) {
                if (wave.pump(queueOnlyPump)) {
                    spinDeadline = System.nanoTime() + CALLER_SPIN_WINDOW_NANOS;
                    inSpinWindow = CALLER_SPIN_WINDOW_NANOS > 0L;
                    spinBatch = 0;
                    continue;
                }
                if (inSpinWindow) {
                    Thread.onSpinWait();
                    if (++spinBatch >= CALLER_SPIN_CHECK_BATCH) {
                        spinBatch = 0;
                        if (System.nanoTime() - spinDeadline >= 0L) {
                            inSpinWindow = false;
                        }
                    }
                } else {
                    Thread.yield();
                    if (wave.remaining.get() <= 0) {
                        break;
                    }
                    if (wave.pump(queueOnlyPump)) {
                        spinDeadline = System.nanoTime() + CALLER_SPIN_WINDOW_NANOS;
                        inSpinWindow = CALLER_SPIN_WINDOW_NANOS > 0L;
                        spinBatch = 0;
                        continue;
                    }
                    LockSupport.parkNanos(CALLER_PARK_NANOS);
                }
            }
        }
        Throwable failure = wave.failure;
        if (failure != null) {
            // No worker may publish an old deferred mutation into the next wave.
            // This does not roll back in-place writes and must never trigger retry.
            for (TachyonWorkerThread worker : workers) worker.getJournal().discard();
            if (failure instanceof RuntimeException ex) throw ex;
            if (failure instanceof Error err) throw err;
            throw new IllegalStateException("Wave callback failed", failure);
        }
    }

    private void drainWorkSlice(WaveDescriptor wave, BooleanSupplier queueOnlyPump) {
        final IntConsumer task = wave.task;
        final int count = wave.count;
        final int grain = wave.grain;
        TachyonWorkerThread worker = Thread.currentThread() instanceof TachyonWorkerThread w ? w : null;
        while (true) {
            wave.pump(queueOnlyPump);
            int start = wave.nextIndex.getAndAdd(grain);
            if (start >= count) {
                return;
            }
            int end = Math.min(count, start + grain);
            try {
                for (int i = start; i < end && wave.failure == null; i++) {
                    if (worker != null) worker.getJournal().beginTask(i);
                    task.accept(i);
                }
            } catch (Throwable fault) {
                // Skip undispatched work, but account for it and join in-flight callbacks.
                wave.fail(fault);
            } finally {
                // Disjoint slices partition [0, count) exactly -> sum(claimed) == count, not an execution count on failure.
                int claimed = end - start;
                int after = wave.remaining.addAndGet(-claimed);
                if (after <= 0) {
                    Thread waiter = wave.waiter;
                    if (waiter != null && waiter != Thread.currentThread()) {
                        LockSupport.unpark(waiter);
                    }
                }
            }
        }
    }

    private void workerLoop(int workerId) {
        int seenGen = 0;
        while (!shutdown) {
            WaveDescriptor wave = this.currentWave;
            if (wave == null || wave.generation == seenGen) {
                int spins = 0;
                while (((wave = this.currentWave) == null || wave.generation == seenGen) && !shutdown) {
                    if (spins < SPIN_BEFORE_PARK) {
                        Thread.onSpinWait();
                        spins++;
                    } else {
                        LockSupport.park();
                        spins = 0;
                    }
                }
                if (shutdown || wave == null) {
                    continue;
                }
            }
            seenGen = wave.generation;
            drainWorkSlice(wave, null);
        }
    }

    public void shutdown() {
        shutdown = true;
        currentWave = null;
        waveGeneration.incrementAndGet();
        for (TachyonWorkerThread w : workers) {
            LockSupport.unpark(w);
        }
    }
}
