package dev.tachyoncore.engine.hybrid;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncQosSampleTest {
    @Test
    void tickCallerNeverRunsProbeAndPendingWorkCannotAccumulateAcrossIntervals() {
        AtomicLong clock = new AtomicLong(-900_000_000L);
        var pending = new ArrayDeque<Runnable>();
        var reads = new AtomicInteger();
        var qos = new MultitaskingQosGovernor(clock::get, pending::add, () -> {
            reads.incrementAndGet();
            return new MultitaskingQosGovernor.LoadReading(0.9, 0.1);
        });
        assertEquals(1.0, qos.sampleAndComputeConcurrencyScale());
        assertEquals(1, pending.size());
        assertEquals(0, reads.get());
        for (int i = 0; i < 20; i++) {
            clock.addAndGet(MultitaskingQosGovernor.SAMPLE_INTERVAL_NANOS);
            assertEquals(1.0, qos.sampleAndComputeConcurrencyScale());
        }
        assertEquals(1, pending.size());
        pending.remove().run();
        assertEquals(1, reads.get());
        assertEquals(0.28, qos.getExternalDesktopLoad(), 1e-12);
        assertEquals(MultitaskingQosGovernor.computeScaleForExternalLoad(0.28), qos.getConcurrencyScaleFactor(), 1e-12);
        qos.sampleAndComputeConcurrencyScale();
        assertEquals(1, pending.size());
        qos.sampleAndComputeConcurrencyScale();
        assertEquals(1, pending.size());
    }

    @Test
    void invalidSampleKeepsLastGoodValueAndExecutorFailureDoesNotDisableRefresh() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        AtomicInteger scheduled = new AtomicInteger();
        var next = new AtomicReference<>(new MultitaskingQosGovernor.LoadReading(0.9, 0.1));
        var qos = new MultitaskingQosGovernor(clock::get, task -> {
            int seq = scheduled.incrementAndGet();
            if (seq == 1) throw new RejectedExecutionException("test");
            if (seq == 2) throw new SecurityException("test");
            task.run();
        }, next::get);
        assertEquals(1.0, qos.sampleAndComputeConcurrencyScale());
        clock.addAndGet(MultitaskingQosGovernor.SAMPLE_INTERVAL_NANOS - 1);
        assertEquals(1.0, qos.sampleAndComputeConcurrencyScale());
        clock.incrementAndGet();
        assertEquals(1.0, qos.sampleAndComputeConcurrencyScale());  // thread admission denied
        clock.addAndGet(MultitaskingQosGovernor.SAMPLE_INTERVAL_NANOS);
        double good = qos.sampleAndComputeConcurrencyScale();
        assertTrue(good < 1.0);
        for (var invalid : List.of(new MultitaskingQosGovernor.LoadReading(Double.NaN, 0.0),
                new MultitaskingQosGovernor.LoadReading(0.7, Double.POSITIVE_INFINITY),
                new MultitaskingQosGovernor.LoadReading(1.1, 0.0),
                new MultitaskingQosGovernor.LoadReading(0.7, -0.1))) {
            clock.addAndGet(MultitaskingQosGovernor.SAMPLE_INTERVAL_NANOS);
            next.set(invalid);
            assertEquals(good, qos.sampleAndComputeConcurrencyScale());
        }
    }

    @Test
    void blockedNativeSamplerDoesNotBlockTickOrStackMoreWorkerTasks() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var scheduled = new AtomicInteger();
        var clock = new AtomicLong(0L);
        var worker = Executors.newSingleThreadExecutor();
        var callers = Executors.newFixedThreadPool(4);
        try {
            var qos = new MultitaskingQosGovernor(clock::get, callback -> {
                scheduled.incrementAndGet();
                worker.execute(() -> {
                    try { callback.run(); } finally { finished.countDown(); }
                });
            }, () -> {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("no release");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return new MultitaskingQosGovernor.LoadReading(0.8, 0.1);
            });
            assertEquals(1.0, qos.sampleAndComputeConcurrencyScale());
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            clock.addAndGet(8 * MultitaskingQosGovernor.SAMPLE_INTERVAL_NANOS);
            var checks = new java.util.ArrayList<java.util.concurrent.Future<Double>>();
            for (int i = 0; i < 64; i++) checks.add(callers.submit(qos::sampleAndComputeConcurrencyScale));
            for (var result : checks) assertEquals(1.0, result.get(2, TimeUnit.SECONDS));
            assertEquals(1, scheduled.get());
            assertTrue(qos.describeQosState().contains("RefreshPending=true"));
            release.countDown();
            assertTrue(finished.await(2, TimeUnit.SECONDS));
            assertTrue(qos.getConcurrencyScaleFactor() < 1.0);
        } finally {
            release.countDown();
            callers.shutdownNow();
            worker.shutdownNow();
        }
    }
}
