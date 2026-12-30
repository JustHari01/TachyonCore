package dev.tachyoncore.mc;

import java.util.function.IntSupplier;

public interface TachyonChunkQueueLevelAccess {
    IntSupplier tachyon$getChunkQueueLevel(long chunkPos);
}
