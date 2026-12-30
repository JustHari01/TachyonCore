package dev.tachyoncore.mc;

import dev.tachyoncore.engine.cache.TickEpochDirectCache;
import dev.tachyoncore.engine.cache.TickEpochWeakIdentityCache;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import java.util.function.BiFunction;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Reuses detached native chunk snapshots within one epoch and exact live chunk identity.
 * No strong reference to a chunk or its owner survives on the cache. Invalidated on {@code blockChanged}, async
 * {@code onLightUpdate}, {@code resendBiomesForChunks}, {@code blockEntityChanged}, and server stop.
 */
public final class TachyonSharedChunkPacketCache {
    private static final TickEpochWeakIdentityCache<LevelChunk,ClientboundLevelChunkWithLightPacket> CACHE =
        new TickEpochWeakIdentityCache<>(TickEpochDirectCache.DEFAULT_SLOTS);

    private static final BiFunction<ServerLevel, LevelChunk, ClientboundLevelChunkWithLightPacket> PACKET_FACTORY =
        (level, chunk) -> new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null);
    private static final Runnable RECORD_HIT = () -> TickTelemetry.get().recordSharedChunkPacketHit();

    private TachyonSharedChunkPacketCache() {}

    public static ClientboundLevelChunkWithLightPacket getOrBuild(ServerLevel level, LevelChunk chunk) {
        // A LevelChunk stores its owner in a final field, so exact chunk identity and this owner
        // check together protect against both hash collisions and replacement at the same coordinates.
        // Block entity update tags are mod-defined and may be mutable or computed per invocation.
        if (chunk.getLevel() != level || !level.getServer().isSameThread() || !chunk.getBlockEntities().isEmpty()) {
            return PACKET_FACTORY.apply(level,chunk);
        }
        long tickEpoch = TickTelemetry.get().getTickEpoch();
        ChunkPos pos = chunk.getPos();
        long key = TickEpochDirectCache.packKey(System.identityHashCode(level), pos.x, pos.z);
        return CACHE.getOrBuild(key,tickEpoch,chunk,level,PACKET_FACTORY,RECORD_HIT);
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
