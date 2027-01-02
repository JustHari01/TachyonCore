package dev.tachyoncore.mc;

import java.util.concurrent.ExecutorService;

public interface TachyonParallelLightAccess {
    ExecutorService tachyon$getBlockLightExecutor();

    boolean tachyon$isLightClosed();
}
