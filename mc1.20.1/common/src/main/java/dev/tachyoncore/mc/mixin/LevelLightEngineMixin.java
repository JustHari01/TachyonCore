package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonParallelLightAccess;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(value = LevelLightEngine.class, priority = 900)
public abstract class LevelLightEngineMixin {
    @Shadow
    @Final
    private LightEngine<?, ?> blockEngine;

    @Shadow
    @Final
    private LightEngine<?, ?> skyEngine;

    /**
     * @author TachyonCore
     * @reason Concurrent blockEngine || skyEngine propagation when both layers have queued light work.
     */
    @Overwrite
    public int runLightUpdates() {
        LightEngine<?, ?> block = this.blockEngine;
        LightEngine<?, ?> sky = this.skyEngine;
        if (block != null && sky != null
            && this instanceof TachyonParallelLightAccess access
            && !access.tachyon$isLightClosed()) {
            ExecutorService blockExec = access.tachyon$getBlockLightExecutor();
            if (blockExec != null && block.hasLightWork() && sky.hasLightWork()) {
                CompletableFuture<Integer> blockFuture = null;
                try {
                    blockFuture = CompletableFuture.supplyAsync(block::runLightUpdates, blockExec);
                } catch (RejectedExecutionException ignored) {
                    blockFuture = null;
                }
                if (blockFuture != null) {
                    int skyWork = sky.runLightUpdates();
                    int blockWork = blockFuture.join();
                    return blockWork + skyWork;
                }
            }
        }
        int total = 0;
        if (block != null) {
            total += block.runLightUpdates();
        }
        if (sky != null) {
            total += sky.runLightUpdates();
        }
        return total;
    }
}
