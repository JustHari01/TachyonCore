package dev.tachyoncore.mc.mixin;

import net.minecraft.world.level.levelgen.DensityFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Direct accessor for package-private {@code NoiseChunk$CacheAllInCell} fields, eliminating
 * iterator allocations inside {@code NoiseChunk.selectCellYZ(int, int)}.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.NoiseChunk$CacheAllInCell")
public interface NoiseCellCacheAccessor {
    @Accessor("noiseFiller")
    DensityFunction tachyon$getNoiseFiller();

    @Accessor("values")
    double[] tachyon$getValues();
}
