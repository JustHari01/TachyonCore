package dev.tachyoncore.mc;

import java.util.function.BooleanSupplier;

/**
 * Duck interface implemented on ServerChunkCache to:
 *  1. Pump ONLY pending BlockableEventLoop chunk requests during parallel wave barriers — strictly
 *     NEVER invoking runDistanceManagerUpdates() or ImmPtlChunkTickets.flushThrottling() re-entrantly.
 *  2. Execute the post-entity-wave main-thread chunk stage handoff from ServerLevel.tick@RETURN
 *     (strictly AFTER TachyonParallelEntityRunner has parked all P-Wave worker threads!).
 */
public interface TachyonChunkPumpAccessor {
    /** A non-null verified worker hit may skip vanilla dispatch. A miss must complete the native call. */
    net.minecraft.world.level.chunk.ChunkAccess tachyon$residentWorkerChunk(int x,int z,
        net.minecraft.world.level.chunk.status.ChunkStatus leastStatus);

    boolean tachyon$pollQueueOnlyTask();

    void tachyon$pumpPostEntityStageHandoff(BooleanSupplier hasTimeLeft);

    void tachyon$batchPreScheduleFullChunks(int minCx, int minCz, int maxCx, int maxCz);

    void tachyon$prefetchChunkAsync(int cx, int cz);
}
