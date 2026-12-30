package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.worldgen.TachyonFeatureDagScheduler;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Per-{@link StructureStart} mutual exclusion during parallel {@code FEATURES} ({@code BL-62b}).
 *
 * <p>Prevents chunks at Chebyshev distance {@code >= 3} inside the same multi-chunk structure
 * (OceanMonument, WoodlandMansion, Mineshaft, Stronghold, AncientCity, TrialChambers, modded
 * structures) from racing mutable {@code StructureStart}/{@code StructurePiece} fields while
 * keeping non-overlapping terrain features and distinct structures 100% parallel.
 */
@Mixin(value = StructureStart.class, priority = 900)
public abstract class StructureStartMixin {
    @Unique
    private static final ThreadLocal<StructureStart> TACHYON_ACTIVE_START = new ThreadLocal<>();

    @Shadow
    public abstract void placeInChunk(
        WorldGenLevel level,
        StructureManager structureManager,
        ChunkGenerator generator,
        RandomSource random,
        BoundingBox box,
        ChunkPos chunkPos
    );

    @Inject(method = "placeInChunk", at = @At("HEAD"), cancellable = true)
    private void tachyon$syncParallelPlaceInChunk(
        WorldGenLevel level,
        StructureManager structureManager,
        ChunkGenerator generator,
        RandomSource random,
        BoundingBox box,
        ChunkPos chunkPos,
        CallbackInfo ci
    ) {
        if (!TachyonFeatureDagScheduler.isInParallelStage()) {
            return;
        }
        StructureStart self = (StructureStart) (Object) this;
        StructureStart prev = TACHYON_ACTIVE_START.get();
        if (prev == self) {
            return;
        }
        synchronized (this) {
            TACHYON_ACTIVE_START.set(self);
            try {
                this.placeInChunk(level, structureManager, generator, random, box, chunkPos);
            } finally {
                if (prev == null) {
                    TACHYON_ACTIVE_START.remove();
                } else {
                    TACHYON_ACTIVE_START.set(prev);
                }
            }
        }
        ci.cancel();
    }
}
