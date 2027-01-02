package dev.tachyoncore.mc;

import dev.tachyoncore.engine.cache.TickEpochDirectCache;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Tick-Epoch Shared Immutable Chunk Packet Cache backed by async-safe {@link TickEpochDirectCache}
 * ({@code BL-16}, {@code BL-17}, {@code BL-34}). Invalidated on {@code blockChanged}, async
 * {@code onLightUpdate}, {@code resendBiomesForChunks}, {@code blockEntityChanged}, and server stop.
 */
public final class TachyonSharedChunkPacketCache {
    private static final TickEpochDirectCache<ClientboundLevelChunkWithLightPacket> CACHE =
        new TickEpochDirectCache<>(TickEpochDirectCache.DEFAULT_SLOTS);

    private TachyonSharedChunkPacketCache() {}

    public static ClientboundLevelChunkWithLightPacket getOrBuild(ServerLevel level, LevelChunk chunk) {
        long tickEpoch = TickTelemetry.get().getTickEpoch();
        ChunkPos pos = chunk.getPos();
        long key = TickEpochDirectCache.packKey(System.identityHashCode(level), pos.x(), pos.z());
        boolean[] builtFresh = { false };
        ClientboundLevelChunkWithLightPacket packet = CACHE.getOrBuild(key, tickEpoch, () -> {
            builtFresh[0] = true;
            return new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null);
        });
        if (!builtFresh[0] && packet != null) {
            TickTelemetry.get().recordSharedChunkPacketHit();
        }
        return packet;
    }

    /**
     * Thread-safe invalidation callable from Main Thread OR async {@code ThreadedLevelLightEngine}.
     */
    public static void invalidateChunk(ServerLevel level, int chunkX, int chunkZ) {
        if (level != null) {
            CACHE.invalidateKey(TickEpochDirectCache.packKey(System.identityHashCode(level), chunkX, chunkZ));
        }
    }

    public static void invalidateAll() {
        CACHE.invalidateAll();
    }
}
