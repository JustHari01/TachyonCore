package dev.tachyoncore.engine.memory;

import dev.tachyoncore.engine.telemetry.TickTelemetry;

/**
 * Thread-Local Size-Classed Slab Buffer Pool (4KB / 16KB / 64KB / 256KB) inspired by jemalloc & Netty.
 * Slashes Young/Old Gen GC churn during chunk serialization, region I/O, and packet compression.
 */
public final class SlabBufferPool {
    public static final int CLASS_4K = 4 * 1024;
    public static final int CLASS_16K = 16 * 1024;
    public static final int CLASS_64K = 64 * 1024;
    public static final int CLASS_256K = 256 * 1024;

    private static final int MAX_PER_CLASS = 6;

    private static final class ThreadArena {
        final byte[][] b4k = new byte[MAX_PER_CLASS][];
        final byte[][] b16k = new byte[MAX_PER_CLASS][];
        final byte[][] b64k = new byte[MAX_PER_CLASS][];
        final byte[][] b256k = new byte[MAX_PER_CLASS][];
        int c4k, c16k, c64k, c256k;
        long lastTrimEpoch;

        void clearAll() {
            for (int i = 0; i < MAX_PER_CLASS; i++) {
                b4k[i] = null;
                b16k[i] = null;
                b64k[i] = null;
                b256k[i] = null;
            }
            c4k = c16k = c64k = c256k = 0;
        }
    }

    private static final SlabBufferPool INSTANCE = new SlabBufferPool();

    private final ThreadLocal<ThreadArena> localArena = ThreadLocal.withInitial(ThreadArena::new);
    private volatile long globalTrimEpoch = 0L;

    private SlabBufferPool() {}

    public static SlabBufferPool get() {
        return INSTANCE;
    }

    public byte[] acquire(int minSize) {
        ThreadArena arena = localArena.get();
        long trimEp = globalTrimEpoch;
        if (arena.lastTrimEpoch != trimEp) {
            arena.clearAll();
            arena.lastTrimEpoch = trimEp;
        }

        if (minSize <= CLASS_4K) {
            if (arena.c4k > 0) {
                byte[] buf = arena.b4k[--arena.c4k];
                arena.b4k[arena.c4k] = null;
                TickTelemetry.get().recordSlabHit();
                return buf;
            }
            TickTelemetry.get().recordSlabMiss();
            return new byte[CLASS_4K];
        } else if (minSize <= CLASS_16K) {
            if (arena.c16k > 0) {
                byte[] buf = arena.b16k[--arena.c16k];
                arena.b16k[arena.c16k] = null;
                TickTelemetry.get().recordSlabHit();
                return buf;
            }
            TickTelemetry.get().recordSlabMiss();
            return new byte[CLASS_16K];
        } else if (minSize <= CLASS_64K) {
            if (arena.c64k > 0) {
                byte[] buf = arena.b64k[--arena.c64k];
                arena.b64k[arena.c64k] = null;
                TickTelemetry.get().recordSlabHit();
                return buf;
            }
            TickTelemetry.get().recordSlabMiss();
            return new byte[CLASS_64K];
        } else if (minSize <= CLASS_256K) {
            if (arena.c256k > 0) {
                byte[] buf = arena.b256k[--arena.c256k];
                arena.b256k[arena.c256k] = null;
                TickTelemetry.get().recordSlabHit();
                return buf;
            }
            TickTelemetry.get().recordSlabMiss();
            return new byte[CLASS_256K];
        }
        TickTelemetry.get().recordSlabMiss();
        return new byte[minSize];
    }

    public void release(byte[] buf) {
        if (buf == null) {
            return;
        }
        ThreadArena arena = localArena.get();
        int len = buf.length;
        if (len == CLASS_4K && arena.c4k < MAX_PER_CLASS) {
            arena.b4k[arena.c4k++] = buf;
        } else if (len == CLASS_16K && arena.c16k < MAX_PER_CLASS) {
            arena.b16k[arena.c16k++] = buf;
        } else if (len == CLASS_64K && arena.c64k < MAX_PER_CLASS) {
            arena.b64k[arena.c64k++] = buf;
        } else if (len == CLASS_256K && arena.c256k < MAX_PER_CLASS) {
            arena.b256k[arena.c256k++] = buf;
        }
    }

    /** Signals all thread-local slab caches to release pooled buffers on next access. */
    public void requestGlobalTrim() {
        globalTrimEpoch++;
    }
}
