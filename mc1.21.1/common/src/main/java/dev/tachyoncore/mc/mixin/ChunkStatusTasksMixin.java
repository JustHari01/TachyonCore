package dev.tachyoncore.mc.mixin;

import com.mojang.math.OctahedralGroup;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.worldgen.TachyonFeatureDagScheduler;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.core.Direction;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Unlocks true multi-core chunk generation on Minecraft 1.21.1 ({@code BL-27}, {@code BL-50}, {@code BL-62b}, TRIZ #3):
 *  - Offloads heavy stages: {@code STRUCTURE_STARTS}, {@code SURFACE}, {@code CARVERS},
 *    {@code INITIALIZE_LIGHT} (zero-hop inline single-cell barrier when free), and default-on
 *    {@code FEATURES} (non-blocking dynamic 3x3 spatial lock paired with per-{@code StructureStart}
 *    synchronization in {@code StructureStartMixin}; opt-out via {@code -Dtachyon.strictSerialFeatures=true}
 *    or {@code -Dtachyon.parallelFeatures=false}).
 *  - Deliberately leaves micro-stages ({@code STRUCTURE_REFERENCES} ~2-5 us, {@code SPAWN} <1 us)
 *    synchronous to eliminate ForkJoinPool hop and 9-cell DAG lock contention ({@code BL-27}).
 */
@Mixin(value = ChunkStatusTasks.class, priority = 900)
public abstract class ChunkStatusTasksMixin {
    @Shadow
    static CompletableFuture<ChunkAccess> generateStructureStarts(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk
    ) { throw new AssertionError(); }

    @Shadow
    static CompletableFuture<ChunkAccess> generateSurface(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk
    ) { throw new AssertionError(); }

    @Shadow
    static CompletableFuture<ChunkAccess> generateCarvers(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk
    ) { throw new AssertionError(); }

    @Shadow
    static CompletableFuture<ChunkAccess> generateFeatures(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk
    ) { throw new AssertionError(); }

    @Shadow
    static CompletableFuture<ChunkAccess> initializeLight(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk
    ) { throw new AssertionError(); }

    @Unique
    private static final boolean PARALLEL_FEATURES_ENABLED =
        !Boolean.getBoolean("tachyon.forceVanillaWorldgen")
            && !Boolean.getBoolean("tachyon.strictSerialFeatures")
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.parallelFeatures"));

    @Unique
    private static volatile boolean tachyon$octahedralWarmed;

    @Unique
    private static synchronized void tachyon$warmOctahedralGroup() {
        if (tachyon$octahedralWarmed) {
            return;
        }
        for (OctahedralGroup group : OctahedralGroup.values()) {
            group.rotate(Direction.NORTH);
            group.inverts(Direction.Axis.X);
        }
        tachyon$octahedralWarmed = true;
    }

    @Unique
    private static boolean tachyon$shouldSkip() {
        if (!TachyonConfig.get().parallelWorldgenStagesEnabled || TachyonFeatureDagScheduler.isInParallelStage()) {
            return true;
        }
        if (!tachyon$octahedralWarmed) {
            tachyon$warmOctahedralGroup();
        }
        return false;
    }

    @Inject(method = "generateStructureStarts", at = @At("HEAD"), cancellable = true)
    private static void tachyon$parallelStructureStarts(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
        CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir
    ) {
        if (tachyon$shouldSkip()) {
            return;
        }
        ctx.level().getChunkSource().getGeneratorState().ensureStructuresGenerated();
        cir.setReturnValue(TachyonFeatureDagScheduler.scheduleIndependent(
            Util.backgroundExecutor(),
            () -> generateStructureStarts(ctx, step, cache, chunk)
        ));
    }

    @Inject(method = "generateSurface", at = @At("HEAD"), cancellable = true)
    private static void tachyon$parallelSurface(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
        CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir
    ) {
        if (tachyon$shouldSkip()) {
            return;
        }
        cir.setReturnValue(TachyonFeatureDagScheduler.scheduleIndependent(
            Util.backgroundExecutor(),
            () -> generateSurface(ctx, step, cache, chunk)
        ));
    }

    @Inject(method = "generateCarvers", at = @At("HEAD"), cancellable = true)
    private static void tachyon$parallelCarvers(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
        CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir
    ) {
        if (tachyon$shouldSkip()) {
            return;
        }
        cir.setReturnValue(TachyonFeatureDagScheduler.scheduleIndependent(
            Util.backgroundExecutor(),
            () -> generateCarvers(ctx, step, cache, chunk)
        ));
    }

    @Inject(method = "generateFeatures", at = @At("HEAD"), cancellable = true)
    private static void tachyon$parallelFeaturesDag(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
        CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir
    ) {
        if (!PARALLEL_FEATURES_ENABLED || tachyon$shouldSkip()) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        cir.setReturnValue(TachyonFeatureDagScheduler.scheduleOrdered3x3(
            System.identityHashCode(ctx.level()),
            pos.x,
            pos.z,
            Util.backgroundExecutor(),
            () -> generateFeatures(ctx, step, cache, chunk)
        ));
    }

    @Inject(method = "initializeLight", at = @At("HEAD"), cancellable = true)
    private static void tachyon$orderedInitializeLight(
        WorldGenContext ctx, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk,
        CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir
    ) {
        if (tachyon$shouldSkip()) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        cir.setReturnValue(TachyonFeatureDagScheduler.scheduleSingleCell(
            System.identityHashCode(ctx.level()),
            pos.x,
            pos.z,
            Util.backgroundExecutor(),
            () -> initializeLight(ctx, step, cache, chunk)
        ));
    }
}
