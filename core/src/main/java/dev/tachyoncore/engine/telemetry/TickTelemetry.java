package dev.tachyoncore.engine.telemetry;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lock-free circular HDR-style tick & subsystem telemetry collector.
 * Zero heap allocations on hot tick recording paths.
 */
public final class TickTelemetry {
    private static final int RING_SIZE = 256;
    private static final int RING_MASK = RING_SIZE - 1;

    private static final TickTelemetry INSTANCE = new TickTelemetry();

    private final long[] tickDurationNanos = new long[RING_SIZE];
    private final AtomicLong tickIndex = new AtomicLong(0);
    private final AtomicLong globalTickEpoch = new AtomicLong(1);
    private volatile long currentTickStartNanos = System.nanoTime();

    private final LongAdder parallelWavesExecuted = new LongAdder();
    private final LongAdder parallelEntitiesTicked = new LongAdder();
    private final LongAdder sequentialEntitiesTicked = new LongAdder();
    private final LongAdder spatialIslandsProcessed = new LongAdder();
    private final LongAdder workerChunkCacheHits = new LongAdder();
    private final LongAdder workerChunkCacheMisses = new LongAdder();
    private final LongAdder pathNodeCacheHits = new LongAdder();
    private final LongAdder pathNodeCacheMisses = new LongAdder();
    private final LongAdder slabPoolHits = new LongAdder();
    private final LongAdder slabPoolMisses = new LongAdder();
    private final LongAdder aiLodSkips = new LongAdder();
    private final LongAdder circuitBreakerTrips = new LongAdder();
    private final LongAdder blockEntitiesTicked = new LongAdder();
    private final LongAdder avx2CollisionFastPaths = new LongAdder();
    private final LongAdder sharedChunkPacketHits = new LongAdder();
    private final LongAdder zeroCopyNettyPackets = new LongAdder();
    private final LongAdder asyncPlayerDataHits = new LongAdder();
    private final LongAdder fastRecipeCacheHits = new LongAdder();
    private final LongAdder hopperEmptySectionSkips = new LongAdder();
    private final LongAdder explosionCacheHits = new LongAdder();
    private final LongAdder villagerSensorSkips = new LongAdder();
    private final LongAdder playerSpatialQueries = new LongAdder();
    private final LongAdder itemXpMergeSkips = new LongAdder();

    private TickTelemetry() {}

    public static TickTelemetry get() {
        return INSTANCE;
    }

    public long advanceTickEpoch() {
        this.currentTickStartNanos = System.nanoTime();
        return globalTickEpoch.incrementAndGet();
    }

    public long getCurrentTickElapsedNanos() {
        return System.nanoTime() - this.currentTickStartNanos;
    }

    public long getTickEpoch() {
        return globalTickEpoch.get();
    }

    public void recordTickNanos(long nanos) {
        long idx = tickIndex.getAndIncrement();
        tickDurationNanos[(int) (idx & RING_MASK)] = nanos;
    }

    public void recordParallelWave(int entitiesInWave, int islands) {
        parallelWavesExecuted.increment();
        parallelEntitiesTicked.add(entitiesInWave);
        spatialIslandsProcessed.add(islands);
    }

    public void recordSequentialEntities(int count) {
        sequentialEntitiesTicked.add(count);
    }

    public void recordChunkCacheHit() {
        workerChunkCacheHits.increment();
    }

    public void recordChunkCacheMiss() {
        workerChunkCacheMisses.increment();
    }

    public void recordPathNodeHit() {
        pathNodeCacheHits.increment();
    }

    public void recordPathNodeMiss() {
        pathNodeCacheMisses.increment();
    }

    public void recordSlabHit() {
        slabPoolHits.increment();
    }

    public void recordSlabMiss() {
        slabPoolMisses.increment();
    }

    public void recordAiLodSkip() {
        aiLodSkips.increment();
    }

    public void recordCircuitBreakerTrip() {
        circuitBreakerTrips.increment();
    }

    public void recordBlockEntityBatch(int count) {
        blockEntitiesTicked.add(count);
    }

    public void recordAvx2CollisionFastPath() {
        avx2CollisionFastPaths.increment();
    }

    public long getAvx2CollisionFastPaths() {
        return avx2CollisionFastPaths.sum();
    }

    public void recordSharedChunkPacketHit() { sharedChunkPacketHits.increment(); }
    public long getSharedChunkPacketHits() { return sharedChunkPacketHits.sum(); }

    public void recordZeroCopyNettyPacket() { zeroCopyNettyPackets.increment(); }
    public long getZeroCopyNettyPackets() { return zeroCopyNettyPackets.sum(); }

    public void recordAsyncPlayerDataHit() { asyncPlayerDataHits.increment(); }
    public long getAsyncPlayerDataHits() { return asyncPlayerDataHits.sum(); }

    public void recordFastRecipeCacheHit() { fastRecipeCacheHits.increment(); }
    public long getFastRecipeCacheHits() { return fastRecipeCacheHits.sum(); }

    public void recordHopperEmptySectionSkip() { hopperEmptySectionSkips.increment(); }
    public void recordHopperEmptySectionSkips(long delta) { hopperEmptySectionSkips.add(delta); }
    public long getHopperEmptySectionSkips() { return hopperEmptySectionSkips.sum(); }

    public void recordExplosionCacheHits(long hits) { explosionCacheHits.add(hits); }
    public long getExplosionCacheHits() { return explosionCacheHits.sum(); }

    public void recordVillagerSensorSkip() { villagerSensorSkips.increment(); }
    public long getVillagerSensorSkips() { return villagerSensorSkips.sum(); }

    public void recordPlayerSpatialQuery() { playerSpatialQueries.increment(); }
    public long getPlayerSpatialQueries() { return playerSpatialQueries.sum(); }

    public void recordItemXpMergeSkip() { itemXpMergeSkips.increment(); }
    public long getItemXpMergeSkips() { return itemXpMergeSkips.sum(); }

    /**
     * Copies the recent tick durations in recording order for an end-of-tick benchmark.
     * Call on the server thread; the lock-free writer must not race this copy.
     * No allocation or synchronization is added to the recordTickNanos hot path.
     */
    public long[] copyRecentTickNanosForTest() {
        long end = tickIndex.get();
        int count = (int) Math.min(end, RING_SIZE);
        long[] result = new long[count];
        for (int i = 0; i < count; i++) {
            result[i] = tickDurationNanos[(int) ((end - count + i) & RING_MASK)];
        }
        return result;
    }

    public Snapshot snapshot() {
        long totalTicks = tickIndex.get();
        int sampleCount = (int) Math.min(totalTicks, RING_SIZE);
        double avgMs = 0.0;
        double p50Ms = 0.0;
        double p95Ms = 0.0;
        double p99Ms = 0.0;
        double maxMs = 0.0;

        if (sampleCount > 0) {
            long[] copy = new long[sampleCount];
            long sum = 0L;
            for (int i = 0; i < sampleCount; i++) {
                long v = tickDurationNanos[i];
                copy[i] = v;
                sum += v;
            }
            Arrays.sort(copy);
            avgMs = (sum / (double) sampleCount) / 1_000_000.0;
            p50Ms = copy[sampleCount / 2] / 1_000_000.0;
            p95Ms = copy[Math.min(sampleCount - 1, (int) (sampleCount * 0.95))] / 1_000_000.0;
            p99Ms = copy[Math.min(sampleCount - 1, (int) (sampleCount * 0.99))] / 1_000_000.0;
            maxMs = copy[sampleCount - 1] / 1_000_000.0;
        }
        double estimatedTps = avgMs <= 50.0 ? 20.0 : Math.min(20.0, 1000.0 / avgMs);
        return new Snapshot(
            totalTicks,
            avgMs, p50Ms, p95Ms, p99Ms, maxMs, estimatedTps,
            parallelWavesExecuted.sum(),
            parallelEntitiesTicked.sum(),
            sequentialEntitiesTicked.sum(),
            spatialIslandsProcessed.sum(),
            workerChunkCacheHits.sum(),
            workerChunkCacheMisses.sum(),
            pathNodeCacheHits.sum(),
            pathNodeCacheMisses.sum(),
            slabPoolHits.sum(),
            slabPoolMisses.sum(),
            aiLodSkips.sum(),
            circuitBreakerTrips.sum(),
            blockEntitiesTicked.sum()
        );
    }

    public void resetForTest() {
        Arrays.fill(tickDurationNanos, 0L);
        tickIndex.set(0);
        parallelWavesExecuted.reset();
        parallelEntitiesTicked.reset();
        sequentialEntitiesTicked.reset();
        spatialIslandsProcessed.reset();
        workerChunkCacheHits.reset();
        workerChunkCacheMisses.reset();
        pathNodeCacheHits.reset();
        pathNodeCacheMisses.reset();
        slabPoolHits.reset();
        slabPoolMisses.reset();
        aiLodSkips.reset();
        circuitBreakerTrips.reset();
        blockEntitiesTicked.reset();
        avx2CollisionFastPaths.reset();
        sharedChunkPacketHits.reset();
        zeroCopyNettyPackets.reset();
        asyncPlayerDataHits.reset();
        fastRecipeCacheHits.reset();
        hopperEmptySectionSkips.reset();
        explosionCacheHits.reset();
        villagerSensorSkips.reset();
        playerSpatialQueries.reset();
        itemXpMergeSkips.reset();
    }

    public record Snapshot(
        long totalTicks,
        double avgMspt,
        double p50Mspt,
        double p95Mspt,
        double p99Mspt,
        double maxMspt,
        double estimatedTps,
        long parallelWavesExecuted,
        long parallelEntitiesTicked,
        long sequentialEntitiesTicked,
        long spatialIslandsProcessed,
        long chunkCacheHits,
        long chunkCacheMisses,
        long pathNodeHits,
        long pathNodeMisses,
        long slabHits,
        long slabMisses,
        long aiLodSkips,
        long circuitBreakerTrips,
        long blockEntitiesTicked
    ) {
        public double chunkCacheHitRate() {
            long total = chunkCacheHits + chunkCacheMisses;
            return total == 0 ? 100.0 : (chunkCacheHits * 100.0) / total;
        }

        public double pathNodeHitRate() {
            long total = pathNodeHits + pathNodeMisses;
            return total == 0 ? 100.0 : (pathNodeHits * 100.0) / total;
        }

        public double slabHitRate() {
            long total = slabHits + slabMisses;
            return total == 0 ? 100.0 : (slabHits * 100.0) / total;
        }
    }
}
