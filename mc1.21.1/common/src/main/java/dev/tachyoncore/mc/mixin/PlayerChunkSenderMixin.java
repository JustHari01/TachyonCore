package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonSharedChunkPacketCache;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import java.util.BitSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Memoize the unwrapped chunk snapshot only. The platform owns the actual send:
 * NeoForge wraps the snapshot in per-send auxiliary light data, dispatches POI
 * debug packets and fires ChunkWatchEvent.Sent. Cancelling sendChunk loses those.
 */
@Mixin(PlayerChunkSender.class)
public abstract class PlayerChunkSenderMixin {
    @Shadow
    private boolean memoryConnection;

    @Shadow
    private int unacknowledgedBatches;

    @Inject(method = "sendNextChunks", at = @At("HEAD"), cancellable = true, require = 0)
    private void tachyon$paceOverloadedTickChunkBursts(ServerPlayer player, CallbackInfo ci) {
        if (!this.memoryConnection
            && this.unacknowledgedBatches > 0
            && player.tickCount > 40
            && TickTelemetry.get().getCurrentTickElapsedNanos() > 32_000_000L) {
            ci.cancel();
        }
    }

    @Redirect(method = "sendChunk", at = @At(value = "NEW",
        target = "net/minecraft/network/protocol/game/ClientboundLevelChunkWithLightPacket"), require = 0)
    private static ClientboundLevelChunkWithLightPacket tachyon$sharedChunkSnapshot(
        LevelChunk chunk, LevelLightEngine light, BitSet sky, BitSet block
    ) {
        if (sky == null && block == null && TachyonConfig.get().sharedChunkPacketCacheEnabled
            && chunk.getLevel() instanceof ServerLevel level && light == level.getLightEngine()
            && level.getServer().isSameThread()) {
            return TachyonSharedChunkPacketCache.getOrBuild(level, chunk);
        }
        return new ClientboundLevelChunkWithLightPacket(chunk, light, sky, block);
    }
}
