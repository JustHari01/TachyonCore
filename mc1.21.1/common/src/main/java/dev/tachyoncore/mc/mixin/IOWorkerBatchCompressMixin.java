package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonAnvilBatchCompressor;
import java.util.Map;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Parallel Batch Anvil Compression Hook for {@link IOWorker#storePendingChunk()} (MC 1.21.1).
 * Kept strictly separate from {@link IOWorkerMixin} so {@code bench/correctness/check.py}
 * compiles {@code IOWorkerMixin} cleanly against minimal stubs.
 */
@Mixin(value = IOWorker.class, priority = 900)
public abstract class IOWorkerBatchCompressMixin {
    @Shadow
    @Final
    private Map<ChunkPos, ?> pendingWrites;

    @Shadow
    @Final
    private RegionFileStorage storage;

    @Shadow
    private void tellStorePending() {
        throw new AssertionError();
    }

    @Inject(method = "storePendingChunk", at = @At("HEAD"), cancellable = true)
    private void tachyon$parallelBatchStorePendingChunks(CallbackInfo ci) {
        if (this.pendingWrites.size() < 2) {
            return;
        }
        TachyonConfig cfg = TachyonConfig.get();
        if (!cfg.parallelWorldgenStagesEnabled && !cfg.chunkStageBoosterEnabled) {
            return;
        }
        TachyonAnvilBatchCompressor.compressAndWriteBatch(this.pendingWrites, this.storage);
        if (!this.pendingWrites.isEmpty()) {
            this.tellStorePending();
        }
        ci.cancel();
    }
}
