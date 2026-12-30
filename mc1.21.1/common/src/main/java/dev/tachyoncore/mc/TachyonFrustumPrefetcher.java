package dev.tachyoncore.mc;

import dev.tachyoncore.engine.chunk.PredictiveChunkPrioritizer;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;

/**
 * Non-blocking sustained cross-chunk predictive horizon prefetcher (MC 1.21.1; {@code BL-81a}, {@code BL-82a}).
 * Invoked strictly at {@code ChunkMap.move} {@code RETURN} on Server thread via
 * {@link TachyonChunkPumpAccessor#tachyon$prefetchChunkAsync} (zero {@code managedBlock} stalls).
 */
public final class TachyonFrustumPrefetcher {
    private static final ConcurrentHashMap<UUID, Long> LAST_PREFETCH_EPOCH = new ConcurrentHashMap<>();

    private TachyonFrustumPrefetcher() {}

    public static void clearForServerStop() {
        LAST_PREFETCH_EPOCH.clear();
        PredictiveChunkPrioritizer.get().clearAll();
    }

    public static void onPlayerMove(ServerLevel level, ServerPlayer player) {
        if (level == null || player == null || !TachyonConfig.get().predictiveChunkPrefetchEnabled) {
            return;
        }
        MinecraftServer server = level.getServer();
        if (server == null || !server.isSameThread()) {
            return;
        }
        UUID id = player.getUUID();
        PredictiveChunkPrioritizer prioritizer = PredictiveChunkPrioritizer.get();
        prioritizer.updatePlayerViewAndPosition(
            id, System.identityHashCode(level), player.getX(), player.getZ(), player.getYRot()
        );

        EcosystemCompatController compat = EcosystemCompatController.get();
        if (compat.isQueueOnlyPumpRequired() || compat.getMatrix().isChunkEngineReplaced()) {
            return;
        }
        if (level.players().size() >= 32 || TickTelemetry.get().snapshot().avgMspt() >= 28.0) {
            return;
        }
        PredictiveChunkPrioritizer.PlayerMotionState state = prioritizer.getState(id);
        if (state == null
            || !state.justCrossedChunk
            || state.consecutiveChunkCrossings < 2
            || (state.vx * state.vx + state.vz * state.vz) < 0.0784D) {
            return;
        }
        PlayerList playerList = server.getPlayerList();
        if (playerList == null) {
            return;
        }
        int maxHorizon = Math.min(2, playerList.getViewDistance() - 4);
        if (maxHorizon <= 0) {
            return;
        }
        int curCx = ((int) Math.floor(player.getX())) >> 4;
        int curCz = ((int) Math.floor(player.getZ())) >> 4;
        int predCx = state.predictedChunkX;
        int predCz = state.predictedChunkZ;
        if ((predCx == curCx && predCz == curCz)
            || EcosystemCompatController.isShipyardChunk(curCx, curCz)
            || EcosystemCompatController.isShipyardChunk(predCx, predCz)) {
            return;
        }
        int dx = Math.max(-maxHorizon, Math.min(maxHorizon, predCx - curCx));
        int dz = Math.max(-maxHorizon, Math.min(maxHorizon, predCz - curCz));
        if (dx == 0 && dz == 0) {
            return;
        }
        int targetCx = curCx + dx;
        int targetCz = curCz + dz;
        if (EcosystemCompatController.isShipyardChunk(targetCx, targetCz)) {
            return;
        }

        long epoch = TickTelemetry.get().getTickEpoch();
        Long last = LAST_PREFETCH_EPOCH.get(id);
        if (last != null && (epoch - last) < 8L) {
            return;
        }
        ServerChunkCache cache = level.getChunkSource();
        if (!(cache instanceof TachyonChunkPumpAccessor pump) || cache.getChunkNow(targetCx, targetCz) != null) {
            return;
        }
        if (LAST_PREFETCH_EPOCH.size() > 512) {
            LAST_PREFETCH_EPOCH.clear();
        }
        LAST_PREFETCH_EPOCH.put(id, epoch);
        CpsTelemetry.get().recordFrustumPrefetch();
        try {
            pump.tachyon$prefetchChunkAsync(targetCx, targetCz);
        } catch (Throwable ignored) {
            // Non-fatal advisory prefetch
        }
    }
}
