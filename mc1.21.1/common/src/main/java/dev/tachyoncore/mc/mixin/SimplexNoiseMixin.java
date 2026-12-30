package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.worldgen.VectorizedNoiseAccelerator;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Zero-Boxing 0.0-ULP Bit-Exact SimplexNoise 2D/3D Accelerator (The End, Outer Islands &amp; Nether Selectors).
 * Eliminates 2D int[][] GRADIENT pointer chasing, hardware irem-12 divisions, and CallbackInfoReturnable boxing.
 */
@Mixin(value = SimplexNoise.class, priority = 900)
public abstract class SimplexNoiseMixin {
    @Shadow
    @Final
    private int[] p;

    /**
     * @author TachyonCore
     * @reason Zero-allocation 0.0-ULP 2D SimplexNoise evaluation eliminating CallbackInfoReturnable &amp; Double boxing.
     */
    @Overwrite
    public double getValue(double x, double y) {
        return VectorizedNoiseAccelerator.simplex2D(this.p, x, y);
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 0.0-ULP 3D SimplexNoise evaluation eliminating CallbackInfoReturnable &amp; Double boxing.
     */
    @Overwrite
    public double getValue(double x, double y, double z) {
        return VectorizedNoiseAccelerator.simplex3D(this.p, x, y, z);
    }
}
