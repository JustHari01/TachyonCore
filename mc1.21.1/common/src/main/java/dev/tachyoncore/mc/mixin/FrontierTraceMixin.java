package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonFrontierProbe;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** No generation mutations: logs the official FEATURES generation task boundary only. */
@Mixin(ChunkStatusTasks.class)
public abstract class FrontierTraceMixin {
    @Inject(method = "generateFeatures", at = @At("HEAD"))
    private static void tachyon$observeFeatureEnter(WorldGenContext context,ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        TachyonFrontierProbe.featureStage(context.level(),chunk,true);
    }

    @Inject(method = "generateFeatures", at = @At("RETURN"))
    private static void tachyon$observeFeatureReturn(WorldGenContext context,ChunkStep step,
            StaticCache2D<GenerationChunkHolder> cache,ChunkAccess chunk,
            CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        TachyonFrontierProbe.featureStage(context.level(),chunk,false);
    }
}
