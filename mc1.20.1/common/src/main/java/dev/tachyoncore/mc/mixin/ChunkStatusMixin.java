package dev.tachyoncore.mc.mixin;

import com.mojang.datafixers.util.Either;
import com.mojang.math.OctahedralGroup;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.worldgen.TachyonFeatureDagScheduler;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import net.minecraft.Util;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Unlocks true multi-core chunk generation on Minecraft 1.20.1 by offloading
 * {@code STRUCTURE_REFERENCES}, {@code BIOMES}, {@code NOISE}, {@code SURFACE}, {@code CARVERS}
 * (passing {@code Util.backgroundExecutor()} instead of Vanilla's single-threaded worldgen mailbox),
 * {@code FEATURES} (atomic 9-cell {@code 3x3} topological DAG), and {@code INITIALIZE_LIGHT}
 * (single-cell barrier against neighbor {@code FEATURES}).
 */
@Mixin(value = ChunkStatus.class, priority = 900)
public abstract class ChunkStatusMixin {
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

    @Shadow
    public abstract CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> generate(
        Executor executor,
        ServerLevel level,
        ChunkGenerator generator,
        StructureTemplateManager structureTemplateManager,
        ThreadedLevelLightEngine lightEngine,
        Function<ChunkAccess, CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> fullConverter,
        List<ChunkAccess> regionChunks
    );

    @Inject(method = "generate", at = @At("HEAD"), cancellable = true)
    private void tachyon$parallelWorldgenStages(
        Executor executor,
        ServerLevel level,
        ChunkGenerator generator,
        StructureTemplateManager structureTemplateManager,
        ThreadedLevelLightEngine lightEngine,
        Function<ChunkAccess, CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> fullConverter,
        List<ChunkAccess> regionChunks,
        CallbackInfoReturnable<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> cir
    ) {
        if (!TachyonConfig.get().parallelWorldgenStagesEnabled
            || TachyonFeatureDagScheduler.isInParallelStage()
            || regionChunks == null
            || regionChunks.isEmpty()) {
            return;
        }
        if (!tachyon$octahedralWarmed) {
            tachyon$warmOctahedralGroup();
        }
        ChunkStatus self = (ChunkStatus) (Object) this;
        if (self == ChunkStatus.STRUCTURE_STARTS) {
            level.getChunkSource().getGeneratorState().ensureStructuresGenerated();
        }
        if (self == ChunkStatus.STRUCTURE_STARTS
            || self == ChunkStatus.BIOMES
            || self == ChunkStatus.NOISE
            || self == ChunkStatus.SURFACE
            || self == ChunkStatus.CARVERS) {
            cir.setReturnValue(TachyonFeatureDagScheduler.scheduleIndependent(
                Util.backgroundExecutor(),
                () -> this.generate(
                    Util.backgroundExecutor(),
                    level,
                    generator,
                    structureTemplateManager,
                    lightEngine,
                    fullConverter,
                    regionChunks
                )
            ));
        } else if (self == ChunkStatus.FEATURES && PARALLEL_FEATURES_ENABLED) {
            ChunkPos pos = regionChunks.get(regionChunks.size() / 2).getPos();
            cir.setReturnValue(TachyonFeatureDagScheduler.scheduleOrdered3x3(
                System.identityHashCode(level),
                pos.x,
                pos.z,
                Util.backgroundExecutor(),
                () -> this.generate(
                    Util.backgroundExecutor(),
                    level,
                    generator,
                    structureTemplateManager,
                    lightEngine,
                    fullConverter,
                    regionChunks
                )
            ));
        } else if (self == ChunkStatus.INITIALIZE_LIGHT) {
            ChunkPos pos = regionChunks.get(regionChunks.size() / 2).getPos();
            cir.setReturnValue(TachyonFeatureDagScheduler.scheduleSingleCell(
                System.identityHashCode(level),
                pos.x,
                pos.z,
                Util.backgroundExecutor(),
                () -> this.generate(
                    executor,
                    level,
                    generator,
                    structureTemplateManager,
                    lightEngine,
                    fullConverter,
                    regionChunks
                )
            ));
        }
    }
}
