package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonSharedChunkPacketCache;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tick-Epoch Shared Immutable Chunk Packet Cache &amp; Adaptive Tail-Latency Pacer (MC 1.21.11).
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

    @Inject(method = "sendChunk", at = @At("HEAD"), cancellable = true)
    private static void tachyon$sendSharedCachedChunkPacket(
        ServerGamePacketListenerImpl connection,
        ServerLevel level,
        LevelChunk chunk,
        CallbackInfo ci
    ) {
        if (!TachyonConfig.get().sharedChunkPacketCacheEnabled || connection == null || level == null || chunk == null) {
            return;
        }
        ClientboundLevelChunkWithLightPacket packet = TachyonSharedChunkPacketCache.getOrBuild(level, chunk);
        connection.send(packet);
        level.debugSynchronizers().startTrackingChunk(connection.player, chunk.getPos());
        ci.cancel();
    }
}
