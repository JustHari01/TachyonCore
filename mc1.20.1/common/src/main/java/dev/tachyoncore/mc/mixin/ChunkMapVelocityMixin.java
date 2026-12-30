package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonChunkQueueLevelAccess;
import dev.tachyoncore.mc.TachyonFrustumPrefetcher;
import dev.tachyoncore.mc.TachyonRegionPresenceAccess;
import dev.tachyoncore.mc.TachyonSharedChunkPacketCache;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntSupplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkMap.class)
public abstract class ChunkMapVelocityMixin implements TachyonChunkQueueLevelAccess {
    @Unique
    private static final boolean TACHYON_FAST_IO_ALLOWED =
        EcosystemCompatController.get().shouldApplyIoWorkerMixin();

    @Unique
    private static final boolean TACHYON_SHARED_PACKET_ALLOWED =
        EcosystemCompatController.get().shouldApplySharedChunkPacketMixin();

    @Unique
    private static final CompletableFuture<Optional<CompoundTag>> TACHYON_EMPTY_READ =
        CompletableFuture.completedFuture(Optional.empty());

    @Unique
    private boolean tachyon$inFlushSaveAll = false;

    @Unique
    private long tachyon$autosaveTickEpoch = -1L;

    @Unique
    private int tachyon$autosavesThisTick = 0;

    @Shadow
    @Final
    ServerLevel level;

    @Shadow
    protected abstract IntSupplier getChunkQueueLevel(long chunkPos);

    @Override
    public IntSupplier tachyon$getChunkQueueLevel(long chunkPos) {
        return this.getChunkQueueLevel(chunkPos);
    }

    @Inject(method = "move", at = @At("RETURN"))
    private void tachyon$trackPlayerViewAndVelocity(ServerPlayer player, CallbackInfo ci) {
        if (player != null) {
            TachyonFrustumPrefetcher.onPlayerMove(this.level, player);
        }
    }

    @Inject(method = "playerLoadedChunk", at = @At("HEAD"))
    private void tachyon$reuseSharedChunkPacket(
        ServerPlayer player,
        MutableObject<ClientboundLevelChunkWithLightPacket> packetCache,
        LevelChunk chunk,
        CallbackInfo ci
    ) {
        if (!TACHYON_SHARED_PACKET_ALLOWED
            || !TachyonConfig.get().sharedChunkPacketCacheEnabled
            || packetCache == null
            || packetCache.getValue() != null
            || chunk == null) {
            return;
        }
        packetCache.setValue(TachyonSharedChunkPacketCache.getOrBuild(this.level, chunk));
    }

    @Inject(method = "readChunk", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastSkipAbsentRegionRead(
        ChunkPos pos,
        CallbackInfoReturnable<CompletableFuture<Optional<CompoundTag>>> cir
    ) {
        if (!TACHYON_FAST_IO_ALLOWED || pos == null) {
            return;
        }
        TachyonConfig cfg = TachyonConfig.get();
        if (!cfg.parallelWorldgenStagesEnabled && !cfg.chunkStageBoosterEnabled) {
            return;
        }
        if (((ChunkStorage) (Object) this).chunkScanner() instanceof TachyonRegionPresenceAccess access
            && !access.tachyon$mightRegionHaveSavedChunks(pos.getRegionX(), pos.getRegionZ())) {
            cir.setReturnValue(TACHYON_EMPTY_READ);
        }
    }

    @Inject(method = "saveAllChunks", at = @At("HEAD"))
    private void tachyon$enterSaveAllChunks(boolean flush, CallbackInfo ci) {
        this.tachyon$inFlushSaveAll = flush;
    }

    @Inject(method = "saveAllChunks", at = @At("RETURN"))
    private void tachyon$exitSaveAllChunks(boolean flush, CallbackInfo ci) {
        this.tachyon$inFlushSaveAll = false;
    }

    @Inject(method = "resendBiomesForChunks", at = @At("HEAD"))
    private void tachyon$invalidateChunkPacketOnResendBiomes(List<ChunkAccess> chunks, CallbackInfo ci) {
        if (chunks != null) {
            for (int i = 0; i < chunks.size(); i++) {
                ChunkAccess chunk = chunks.get(i);
                if (chunk != null) {
                    ChunkPos pos = chunk.getPos();
                    TachyonSharedChunkPacketCache.invalidateChunk(this.level, pos.x, pos.z);
                }
            }
        }
    }

    @Inject(method = "saveChunkIfNeeded", at = @At("HEAD"), cancellable = true)
    private void tachyon$pacePeriodicAutosaves(ChunkHolder holder, CallbackInfoReturnable<Boolean> cir) {
        if (!TACHYON_FAST_IO_ALLOWED || this.tachyon$inFlushSaveAll) {
            return;
        }
        int budget = TachyonConfig.get().incrementalAutosaveMaxChunksPerTick;
        if (budget <= 0) {
            return;
        }
        long epoch = TickTelemetry.get().getTickEpoch();
        if (epoch != this.tachyon$autosaveTickEpoch) {
            this.tachyon$autosaveTickEpoch = epoch;
            this.tachyon$autosavesThisTick = 0;
        }
        if (this.tachyon$autosavesThisTick >= budget) {
            cir.setReturnValue(false);
            return;
        }
        this.tachyon$autosavesThisTick++;
    }
}
