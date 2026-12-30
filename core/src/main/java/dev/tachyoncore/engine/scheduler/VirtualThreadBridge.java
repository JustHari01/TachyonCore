package dev.tachyoncore.engine.scheduler;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Zero-overhead MethodHandle bridge unlocking Java 21 Project Loom Virtual Threads
 * for blocking Region I/O and NBT compression while keeping strict Java 17 bytecode
 * compatibility for Minecraft 1.20.1 + Harium runtimes.
 */
public final class VirtualThreadBridge {
    private static final MethodHandle NEW_VIRTUAL_PER_TASK_EXECUTOR;
    private static final boolean VIRTUAL_THREADS_SUPPORTED;

    static {
        MethodHandle mh = null;
        boolean supported = false;
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            mh = lookup.findStatic(
                Executors.class,
                "newVirtualThreadPerTaskExecutor",
                MethodType.methodType(ExecutorService.class)
            );
            supported = true;
        } catch (Throwable ignored) {
            // Running on Java 17 - cleanly use bounded daemon I/O carrier pool
        }
        NEW_VIRTUAL_PER_TASK_EXECUTOR = mh;
        VIRTUAL_THREADS_SUPPORTED = supported;
    }

    private VirtualThreadBridge() {}

    public static boolean isVirtualThreadsSupported() {
        return VIRTUAL_THREADS_SUPPORTED;
    }

    public static ExecutorService createIoExecutor(int fallbackThreads) {
        if (VIRTUAL_THREADS_SUPPORTED && NEW_VIRTUAL_PER_TASK_EXECUTOR != null) {
            try {
                return (ExecutorService) NEW_VIRTUAL_PER_TASK_EXECUTOR.invokeExact();
            } catch (Throwable ignored) {
                // Fall through to daemon pool
            }
        }
        AtomicInteger seq = new AtomicInteger(1);
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "Tachyon-IO-" + seq.getAndIncrement());
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        };
        return Executors.newFixedThreadPool(Math.max(2, fallbackThreads), tf);
    }
}
