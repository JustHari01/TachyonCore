package dev.tachyoncore.mc;

import dev.tachyoncore.engine.scheduler.TopologyAwareScheduler;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import java.io.File;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.entity.player.Player;

/**
 * Off-Thread Asynchronous PlayerData (.dat GZip NBT) Prefetcher & Smooth Login Pacer (MC 1.20.1 Java 17).
 */
public final class TachyonAsyncPlayerDataCache {
    private static final int MAX_CACHED_ENTRIES = 512;
    private static final long ENTRY_TTL_NANOS = TimeUnit.SECONDS.toNanos(30);

    private static final class Entry {
        final CompletableFuture<Optional<CompoundTag>> future;
        final long createdNanos;

        Entry(CompletableFuture<Optional<CompoundTag>> future, long createdNanos) {
            this.future = future;
            this.createdNanos = createdNanos;
        }
    }

    public interface PostPlayerLoadHook {
        void onPlayerLoaded(Player player, File playerDir, String uuidString);
    }

    private static final ConcurrentHashMap<UUID, Entry> CACHE = new ConcurrentHashMap<>(128);
    private static volatile File activePlayerDir;
    private static volatile PostPlayerLoadHook postPlayerLoadHook;

    private static long lastLoginPacerEpoch = -1L;
    private static int loginsThisTick = 0;

    private TachyonAsyncPlayerDataCache() {}

    public static void registerPostPlayerLoadHook(PostPlayerLoadHook hook) {
        postPlayerLoadHook = hook;
    }

    public static void firePostPlayerLoadHook(Player player, File playerDir, String uuidString) {
        PostPlayerLoadHook hook = postPlayerLoadHook;
        if (hook != null && player != null && playerDir != null && uuidString != null) {
            hook.onPlayerLoaded(player, playerDir, uuidString);
        }
    }

    // The cache belongs to one active PlayerDataStorage. Detached reads finish
    // against their own futures only; they cannot republish into a new world.
    public static synchronized void registerPlayerDir(File playerDir) {
        if (playerDir != null && !playerDir.equals(activePlayerDir)) {
            clearForServerStop();
            activePlayerDir = playerDir;
        }
    }

    public static synchronized void clearForServerStop() {
        activePlayerDir = null;
        CACHE.clear();
        lastLoginPacerEpoch = -1L;
        loginsThisTick = 0;
    }

    public static File getActivePlayerDir() {
        return activePlayerDir;
    }

    public static void prefetch(UUID uuid) {
        File dir = activePlayerDir;
        if (dir != null) {
            prefetch(dir, uuid);
        }
    }

    public static synchronized void prefetch(File playerDir, UUID uuid) {
        if (playerDir == null || !playerDir.equals(activePlayerDir) || uuid == null) {
            return;
        }
        if (CACHE.size() >= MAX_CACHED_ENTRIES) {
            evictExpired();
        }
        try {
            CACHE.computeIfAbsent(uuid, id -> {
                CompletableFuture<Optional<CompoundTag>> future = new CompletableFuture<>();
                TopologyAwareScheduler.get().submitBackground(() -> {
                    try {
                        File file = new File(playerDir, id.toString() + ".dat");
                        if (file.exists() && file.isFile()) {
                            CompoundTag tag = NbtIo.readCompressed(file);
                            future.complete(Optional.of(tag));
                        } else {
                            future.complete(Optional.empty());
                        }
                    } catch (Exception t) {
                        future.completeExceptionally(t);
                    }
                });
                return new Entry(future, System.nanoTime());
            });
        } catch (RejectedExecutionException unavailable) {
            // A stopped executor is an ordinary cache miss. Vanilla stays authoritative.
        }
    }

    public static Optional<CompoundTag> consume(UUID uuid) {
        return consume(activePlayerDir, uuid);
    }

    public static synchronized Optional<CompoundTag> consume(File playerDir, UUID uuid) {
        if (playerDir == null || !playerDir.equals(activePlayerDir) || uuid == null) return null;
        Entry entry = CACHE.remove(uuid);
        if (entry == null || System.nanoTime() - entry.createdNanos > ENTRY_TTL_NANOS) return null;
        try {
            // Never block the server thread or treat a negative prefetch as authoritative.
            Optional<CompoundTag> result = entry.future.getNow(null);
            if (result == null || result.isEmpty()) return null;
            TickTelemetry.get().recordAsyncPlayerDataHit();
            return result;
        } catch (java.util.concurrent.CompletionException | java.util.concurrent.CancellationException ignored) {
            return null;
        }
    }

    public static boolean isPrefetchPending(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        Entry entry = CACHE.get(uuid);
        return entry != null && !entry.future.isDone();
    }

    public static synchronized void invalidate(UUID uuid) {
        if (uuid != null) {
            CACHE.remove(uuid);
        }
    }

    public static synchronized boolean tryAcquireLoginSlot(long tickEpoch, int maxPerTick) {
        if (tickEpoch != lastLoginPacerEpoch) {
            lastLoginPacerEpoch = tickEpoch;
            loginsThisTick = 0;
        }
        if (loginsThisTick >= Math.max(1, maxPerTick)) {
            return false;
        }
        loginsThisTick++;
        return true;
    }

    private static void evictExpired() {
        long now = System.nanoTime();
        CACHE.entrySet().removeIf(e -> (now - e.getValue().createdNanos) > ENTRY_TTL_NANOS);
        if (CACHE.size() >= MAX_CACHED_ENTRIES) {
            CACHE.clear();
        }
    }
}
