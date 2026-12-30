package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.worldgen.VectorizedNoiseAccelerator;
import dev.tachyoncore.mc.TachyonBakedNoise;
import dev.tachyoncore.mc.TachyonImprovedNoiseAccess;
import dev.tachyoncore.mc.TachyonPerlinNoiseAccess;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Zero-CallbackInfoReturnable / Zero-Double-Boxing 0.0-ULP Baked PerlinNoise Accelerator (MC 1.21.1).
 */
@Mixin(PerlinNoise.class)
public abstract class PerlinNoiseMixin implements TachyonPerlinNoiseAccess {
    @Shadow @Final private ImprovedNoise[] noiseLevels;
    @Shadow @Final private DoubleList amplitudes;
    @Shadow @Final private double lowestFreqInputFactor;
    @Shadow @Final private double lowestFreqValueFactor;

    @Shadow
    public abstract ImprovedNoise getOctaveNoise(int index);

    @Unique
    private volatile TachyonBakedNoise.BakedPerlin tachyon$baked;

    @Override
    public ImprovedNoise tachyon$getOctave(int index) {
        return this.getOctaveNoise(index);
    }

    @Unique
    private TachyonBakedNoise.BakedPerlin tachyon$getOrBake() {
        TachyonBakedNoise.BakedPerlin b = this.tachyon$baked;
        if (b != null) {
            return b;
        }
        ImprovedNoise[] levels = this.noiseLevels;
        if (levels == null || this.amplitudes == null) {
            return null;
        }
        int active = 0;
        for (ImprovedNoise n : levels) {
            if (n != null) {
                if (!(((Object) n) instanceof TachyonImprovedNoiseAccess)) {
                    return null;
                }
                active++;
            }
        }
        int[] flatPerm = new int[active * 512];
        double[] xos = new double[active];
        double[] yos = new double[active];
        double[] zos = new double[active];
        double[] inF = new double[active];
        double[] amps = new double[active];
        double[] valF = new double[active];

        double curIn = this.lowestFreqInputFactor;
        double curVal = this.lowestFreqValueFactor;
        int k = 0;
        for (int i = 0; i < levels.length; i++) {
            ImprovedNoise n = levels[i];
            if (n != null) {
                TachyonImprovedNoiseAccess acc = (TachyonImprovedNoiseAccess) (Object) n;
                int[] p512 = acc.tachyon$getPerm512();
                if (p512 == null) {
                    return null;
                }
                System.arraycopy(p512, 0, flatPerm, k << 9, 512);
                xos[k] = acc.tachyon$getXo();
                yos[k] = acc.tachyon$getYo();
                zos[k] = acc.tachyon$getZo();
                inF[k] = curIn;
                amps[k] = this.amplitudes.getDouble(i);
                valF[k] = curVal;
                k++;
            }
            curIn *= 2.0;
            curVal /= 2.0;
        }
        b = new TachyonBakedNoise.BakedPerlin(active, flatPerm, xos, yos, zos, inF, amps, valF);
        this.tachyon$baked = b;
        return b;
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 0.0-ULP Perlin evaluation eliminating CallbackInfoReturnable &amp; Double boxing.
     */
    @Overwrite
    public double getValue(double x, double y, double z, double yScale, double yMax, boolean useFixedY) {
        if (TachyonConfig.get().vectorizedNoiseEnabled) {
            TachyonBakedNoise.BakedPerlin b = tachyon$getOrBake();
            if (b != null) {
                return VectorizedNoiseAccelerator.evalBakedPerlin(
                    b.count, b.flatPerm512, b.xos, b.yos, b.zos,
                    b.inputFactors, b.amps, b.valueFactors,
                    x, y, z, yScale, yMax, useFixedY
                );
            }
        }
        double acc = 0.0D;
        double inF = this.lowestFreqInputFactor;
        double valF = this.lowestFreqValueFactor;
        for (int i = 0; i < this.noiseLevels.length; i++) {
            ImprovedNoise n = this.noiseLevels[i];
            if (n != null) {
                double sample = n.noise(
                    PerlinNoise.wrap(x * inF),
                    useFixedY ? -n.yo : PerlinNoise.wrap(y * inF),
                    PerlinNoise.wrap(z * inF),
                    yScale * inF,
                    yMax * inF
                );
                acc += this.amplitudes.getDouble(i) * sample * valF;
            }
            inF *= 2.0D;
            valF /= 2.0D;
        }
        return acc;
    }
}
