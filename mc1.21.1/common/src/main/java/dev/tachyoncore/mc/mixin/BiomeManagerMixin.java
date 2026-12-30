package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.worldgen.VectorizedNoiseAccelerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * 0.0-ULP Bit-Exact Scalarized 8-Corner 3D Voronoi Biome Lookup.
 * Verified conflict-free against Lithium 0.15.4; yields to C2ME and vanilla-seed mode via TachyonMixinPlugin.
 */
@Mixin(value = BiomeManager.class, priority = 450)
public abstract class BiomeManagerMixin {
    @Shadow
    @Final
    private BiomeManager.NoiseBiomeSource noiseBiomeSource;

    @Shadow
    @Final
    private long biomeZoomSeed;

    /**
     * @author TachyonCore
     * @reason Scalarized 0.0-ULP 3D Voronoi lookup eliminating CallbackInfoReturnable allocations.
     */
    @Overwrite
    public Holder<Biome> getBiome(BlockPos pos) {
        int bx = pos.getX();
        int by = pos.getY();
        int bz = pos.getZ();
        int qx = (bx - 2) >> 2;
        int qy = (by - 2) >> 2;
        int qz = (bz - 2) >> 2;
        int win = VectorizedNoiseAccelerator.fastVoronoiBiomeCorner(this.biomeZoomSeed, bx, by, bz);
        int fx = (win & 4) == 0 ? qx : qx + 1;
        int fy = (win & 2) == 0 ? qy : qy + 1;
        int fz = (win & 1) == 0 ? qz : qz + 1;
        return this.noiseBiomeSource.getNoiseBiome(fx, fy, fz);
    }
}
