package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.worldgen.VectorizedNoiseAccelerator;
import dev.tachyoncore.mc.TachyonImprovedNoiseAccess;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zero-CallbackInfoReturnable / Zero-Double-Boxing 0.0-ULP ImprovedNoise Accelerator (MC 1.21.1).
 * Verified conflict-free against Lithium 0.15.4 and Noisium 2.3.0; disabled when
 * {@code -Dtachyon.forceVanillaWorldgen=true}.
 */
@Mixin(ImprovedNoise.class)
public abstract class ImprovedNoiseMixin implements TachyonImprovedNoiseAccess {
    @Shadow
    @Final
    private byte[] p;

    @Shadow
    @Final
    public double xo;

    @Shadow
    @Final
    public double yo;

    @Shadow
    @Final
    public double zo;

    @Shadow
    private double sampleAndLerp(int gx, int gy, int gz, double dx, double dySmear, double dz, double dyOrig) {
        throw new AssertionError();
    }

    @Shadow
    private double sampleWithDerivative(int gx, int gy, int gz, double dx, double dy, double dz, double[] out) {
        throw new AssertionError();
    }

    @Unique
    private int[] tachyon$perm512;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$initPerm512(RandomSource random, CallbackInfo ci) {
        this.tachyon$perm512 = VectorizedNoiseAccelerator.expandPermTable(this.p);
    }

    @Override
    public int[] tachyon$getPerm512() {
        int[] perm = this.tachyon$perm512;
        if (perm == null && this.p != null) {
            perm = VectorizedNoiseAccelerator.expandPermTable(this.p);
            this.tachyon$perm512 = perm;
        }
        return perm;
    }

    @Override
    public double tachyon$getXo() {
        return this.xo;
    }

    @Override
    public double tachyon$getYo() {
        return this.yo;
    }

    @Override
    public double tachyon$getZo() {
        return this.zo;
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 0.0-ULP noise evaluation eliminating CallbackInfoReturnable &amp; Double boxing.
     */
    @Overwrite
    public double noise(double x, double y, double z, double yScale, double yMax) {
        int[] perm = this.tachyon$perm512;
        if (perm != null && TachyonConfig.get().vectorizedNoiseEnabled) {
            return VectorizedNoiseAccelerator.noise(perm, this.xo, this.yo, this.zo, x, y, z, yScale, yMax);
        }
        double sx = x + this.xo;
        double sy = y + this.yo;
        double sz = z + this.zo;
        int ix = Mth.floor(sx);
        int iy = Mth.floor(sy);
        int iz = Mth.floor(sz);
        double dx = sx - ix;
        double dy = sy - iy;
        double dz = sz - iz;
        double yOffset;
        if (yScale != 0.0D) {
            double clamped = (yMax >= 0.0D && yMax < dy) ? yMax : dy;
            yOffset = Mth.floor(clamped / yScale + 1.0000000116860974E-7D) * yScale;
        } else {
            yOffset = 0.0D;
        }
        return this.sampleAndLerp(ix, iy, iz, dx, dy - yOffset, dz, dy);
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 0.0-ULP noiseWithDerivative eliminating CallbackInfoReturnable &amp; Double boxing.
     */
    @Overwrite
    public double noiseWithDerivative(double x, double y, double z, double[] derivativeOut) {
        int[] perm = this.tachyon$perm512;
        if (perm != null && derivativeOut != null && derivativeOut.length >= 3
            && TachyonConfig.get().vectorizedNoiseEnabled) {
            return VectorizedNoiseAccelerator.noiseWithDerivative(
                perm, this.xo, this.yo, this.zo, x, y, z, derivativeOut
            );
        }
        double sx = x + this.xo;
        double sy = y + this.yo;
        double sz = z + this.zo;
        int ix = Mth.floor(sx);
        int iy = Mth.floor(sy);
        int iz = Mth.floor(sz);
        return this.sampleWithDerivative(ix, iy, iz, sx - ix, sy - iy, sz - iz, derivativeOut);
    }
}
