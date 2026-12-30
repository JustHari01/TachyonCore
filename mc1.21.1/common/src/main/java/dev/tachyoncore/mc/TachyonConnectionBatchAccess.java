package dev.tachyoncore.mc;

import net.minecraft.network.protocol.Packet;

/**
 * Duck interface on {@code net.minecraft.network.Connection} enabling coalesced per-player
 * Netty event-loop batch delivery during {@code ChunkMap.tick()} ({@code BL-75d}).
 */
public interface TachyonConnectionBatchAccess {
    void tachyon$flushTrackerBatch();

    default void tachyon$flushAndResetScope() {
        this.tachyon$flushTrackerBatch();
    }

    void tachyon$deliverBatchOnEventLoop(Packet<?>[] packets, int count);
}
