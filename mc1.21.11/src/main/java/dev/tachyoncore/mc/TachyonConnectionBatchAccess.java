package dev.tachyoncore.mc;

import net.minecraft.network.protocol.Packet;

public interface TachyonConnectionBatchAccess {
    void tachyon$flushTrackerBatch();

    default void tachyon$flushAndResetScope() {
        this.tachyon$flushTrackerBatch();
    }

    void tachyon$deliverBatchOnEventLoop(Packet<?>[] packets, int count);
}
