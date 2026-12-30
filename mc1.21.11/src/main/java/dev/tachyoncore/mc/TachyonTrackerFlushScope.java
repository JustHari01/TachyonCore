package dev.tachyoncore.mc;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.protocol.Packet;

/**
 * Re-entrant, thread-isolated, crash-resilient scope coordinating per-player coalesced Netty
 * event-loop delivery across tick phases (MC 1.21.11; {@code BL-75d}, {@code BL-77d}, {@code BL-81b};
 * lives outside {@code .mixin} per {@code BL-07}, zero lambdas per {@code BL-35}).
 */
public final class TachyonTrackerFlushScope {
    private static final AtomicInteger ACTIVE_SCOPES = new AtomicInteger();

    private static final ThreadLocal<ScopeState> STATE = new ThreadLocal<>() {
        @Override
        protected ScopeState initialValue() {
            return new ScopeState();
        }
    };

    private TachyonTrackerFlushScope() {}

    public static void begin() {
        ScopeState s = STATE.get();
        if (s.depth == 0) {
            ACTIVE_SCOPES.incrementAndGet();
        }
        s.depth++;
    }

    public static boolean isCurrentThreadActive() {
        return ACTIVE_SCOPES.get() > 0 && STATE.get().depth > 0;
    }

    public static void markDirty(TachyonConnectionBatchAccess conn) {
        ScopeState s = STATE.get();
        int idx = s.dirtyCount;
        TachyonConnectionBatchAccess[] arr = s.dirty;
        if (idx >= arr.length) {
            arr = Arrays.copyOf(arr, arr.length << 1);
            s.dirty = arr;
        }
        arr[idx] = conn;
        s.dirtyCount = idx + 1;
    }

    public static void flushCurrentPhase() {
        if (ACTIVE_SCOPES.get() <= 0) {
            return;
        }
        ScopeState s = STATE.get();
        if (s.depth > 0 && s.dirtyCount > 0) {
            flushDirtyConnections(s);
        }
    }

    public static void endAndFlush() {
        if (ACTIVE_SCOPES.get() <= 0) {
            return;
        }
        ScopeState s = STATE.get();
        if (s.depth > 0) {
            s.depth--;
            if (s.depth == 0) {
                ACTIVE_SCOPES.decrementAndGet();
            }
            if (s.dirtyCount > 0) {
                flushDirtyConnections(s);
            }
        }
    }

    public static void forceCleanupIfCurrentThread() {
        if (ACTIVE_SCOPES.get() <= 0) {
            return;
        }
        ScopeState s = STATE.get();
        if (s.depth > 0) {
            s.depth = 0;
            ACTIVE_SCOPES.decrementAndGet();
            if (s.dirtyCount > 0) {
                flushDirtyConnections(s);
            }
        }
    }

    private static void flushDirtyConnections(ScopeState s) {
        int n = s.dirtyCount;
        s.dirtyCount = 0;
        TachyonConnectionBatchAccess[] arr = s.dirty;
        for (int i = 0; i < n; i++) {
            TachyonConnectionBatchAccess c = arr[i];
            arr[i] = null;
            if (c != null) {
                try {
                    c.tachyon$flushAndResetScope();
                } catch (Throwable ignored) {
                    // Preserve cleanup for remaining connections
                }
            }
        }
        if (arr.length > 1024 && n < 128) {
            s.dirty = new TachyonConnectionBatchAccess[128];
        }
    }

    private static final class ScopeState {
        int depth;
        TachyonConnectionBatchAccess[] dirty = new TachyonConnectionBatchAccess[128];
        int dirtyCount;
    }

    public static final class BatchDeliveryTask implements Runnable {
        private final TachyonConnectionBatchAccess conn;
        private final Packet<?>[] packets;
        private final int count;

        public BatchDeliveryTask(TachyonConnectionBatchAccess conn, Packet<?>[] packets, int count) {
            this.conn = conn;
            this.packets = packets;
            this.count = count;
        }

        @Override
        public void run() {
            this.conn.tachyon$deliverBatchOnEventLoop(this.packets, this.count);
        }
    }
}
