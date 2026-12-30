package dev.tachyoncore.mc;

import java.util.concurrent.ExecutorService;

/**
 * Duck interface implemented by {@code ThreadedLevelLightEngineMixin} exposing the dedicated
 * secondary daemon executor for concurrent {@code blockEngine} || {@code skyEngine} propagation.
 */
public interface TachyonParallelLightAccess {
    ExecutorService tachyon$getBlockLightExecutor();

    boolean tachyon$isLightClosed();
}
