package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.nativeaccel.JavaSuperwordKernel;
import dev.tachyoncore.mc.TachyonBakedNoise;
import dev.tachyoncore.mc.TachyonImprovedNoiseAccess;
import dev.tachyoncore.mc.TachyonPerlinNoiseAccess;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * TRIZ #5: Zero-Boxing 0.0-ULP Compact {@code byte[512]} (20 KB L1D) + Loop-Inverted Octave-Outer
 * {@link #fillArray(double[], DensityFunction.ContextProvider)} BlendedNoise Accelerator.
 */
@Mixin(BlendedNoise.class)
public abstract class BlendedNoiseMixin implements DensityFunction.SimpleFunction {
    @Shadow @Final private PerlinNoise minLimitNoise;
    @Shadow @Final private PerlinNoise maxLimitNoise;
    @Shadow @Final private PerlinNoise mainNoise;
    @Shadow @Final private double xzMultiplier;
    @Shadow @Final private double yMultiplier;
    @Shadow @Final private double xzFactor;
    @Shadow @Final private double yFactor;
    @Shadow @Final private double smearScaleMultiplier;

    @Unique
    private static final ThreadLocal<int[]> TACHYON_COL_YS = ThreadLocal.withInitial(() -> new int[64]);

    @Unique
    private volatile TachyonBakedNoise.BakedBlended tachyon$baked;

    @Unique
    private static void tachyon$copyPermToBytes(int[] src, byte[] dst, int offset) {
        for (int i = 0; i < 512; i++) {
            dst[offset + i] = (byte) (src[i] & 255);
        }
    }

    @Unique
    private TachyonBakedNoise.BakedBlended tachyon$getOrBake() {
        TachyonBakedNoise.BakedBlended b = this.tachyon$baked;
        if (b != null) {
            return b;
        }
        if (!(this.mainNoise instanceof TachyonPerlinNoiseAccess mainAcc)
            || !(this.minLimitNoise instanceof TachyonPerlinNoiseAccess minAcc)
            || !(this.maxLimitNoise instanceof TachyonPerlinNoiseAccess maxAcc)) {
            return null;
        }
        int mainMask = 0, minMask = 0, maxMask = 0;
        byte[] mainPerm = new byte[8 * 512];
        double[] mainXo = new double[8], mainYo = new double[8], mainZo = new double[8];
        byte[] minPerm = new byte[16 * 512];
        double[] minXo = new double[16], minYo = new double[16], minZo = new double[16];
        byte[] maxPerm = new byte[16 * 512];
        double[] maxXo = new double[16], maxYo = new double[16], maxZo = new double[16];

        for (int o = 0; o < 8; o++) {
            ImprovedNoise n = mainAcc.tachyon$getOctave(o);
            if (n != null) {
                if (!(((Object) n) instanceof TachyonImprovedNoiseAccess acc)) return null;
                int[] p = acc.tachyon$getPerm512();
                if (p == null) return null;
                tachyon$copyPermToBytes(p, mainPerm, o << 9);
                mainXo[o] = acc.tachyon$getXo();
                mainYo[o] = acc.tachyon$getYo();
                mainZo[o] = acc.tachyon$getZo();
                mainMask |= (1 << o);
            }
        }
        for (int o = 0; o < 16; o++) {
            ImprovedNoise nMin = minAcc.tachyon$getOctave(o);
            if (nMin != null) {
                if (!(((Object) nMin) instanceof TachyonImprovedNoiseAccess acc)) return null;
                int[] p = acc.tachyon$getPerm512();
                if (p == null) return null;
                tachyon$copyPermToBytes(p, minPerm, o << 9);
                minXo[o] = acc.tachyon$getXo();
                minYo[o] = acc.tachyon$getYo();
                minZo[o] = acc.tachyon$getZo();
                minMask |= (1 << o);
            }
            ImprovedNoise nMax = maxAcc.tachyon$getOctave(o);
            if (nMax != null) {
                if (!(((Object) nMax) instanceof TachyonImprovedNoiseAccess acc)) return null;
                int[] p = acc.tachyon$getPerm512();
                if (p == null) return null;
                tachyon$copyPermToBytes(p, maxPerm, o << 9);
                maxXo[o] = acc.tachyon$getXo();
                maxYo[o] = acc.tachyon$getYo();
                maxZo[o] = acc.tachyon$getZo();
                maxMask |= (1 << o);
            }
        }
        b = new TachyonBakedNoise.BakedBlended(
            mainMask, mainPerm, mainXo, mainYo, mainZo,
            minMask, minPerm, minXo, minYo, minZo,
            maxMask, maxPerm, maxXo, maxYo, maxZo
        );
        this.tachyon$baked = b;
        return b;
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 0.0-ULP BlendedNoise.compute eliminating CallbackInfoReturnable &amp; Double boxing.
     */
    @Overwrite
    public double compute(DensityFunction.FunctionContext ctx) {
        if (TachyonConfig.get().vectorizedNoiseEnabled) {
            TachyonBakedNoise.BakedBlended b = tachyon$getOrBake();
            if (b != null) {
                return JavaSuperwordKernel.evalBakedBlendedBytes(
                    b.mainMask, b.mainPerm, b.mainXo, b.mainYo, b.mainZo,
                    b.minMask, b.minPerm, b.minXo, b.minYo, b.minZo,
                    b.maxMask, b.maxPerm, b.maxXo, b.maxYo, b.maxZo,
                    this.xzMultiplier, this.yMultiplier, this.xzFactor, this.yFactor, this.smearScaleMultiplier,
                    ctx.blockX(), ctx.blockY(), ctx.blockZ()
                );
            }
        }
        double dx = ctx.blockX() * this.xzMultiplier;
        double dy = ctx.blockY() * this.yMultiplier;
        double dz = ctx.blockZ() * this.xzMultiplier;
        double fx = dx / this.xzFactor;
        double fy = dy / this.yFactor;
        double fz = dz / this.xzFactor;
        double smear = this.yMultiplier * this.smearScaleMultiplier;
        double fSmear = smear / this.yFactor;
        double minAcc = 0.0D;
        double maxAcc = 0.0D;
        double mainAcc = 0.0D;
        double scale = 1.0D;
        for (int i = 0; i < 8; i++) {
            ImprovedNoise n = this.mainNoise.getOctaveNoise(i);
            if (n != null) {
                mainAcc += n.noise(
                    PerlinNoise.wrap(fx * scale),
                    PerlinNoise.wrap(fy * scale),
                    PerlinNoise.wrap(fz * scale),
                    fSmear * scale,
                    fy * scale
                ) / scale;
            }
            scale /= 2.0D;
        }
        double t = (mainAcc / 10.0D + 1.0D) / 2.0D;
        boolean skipMin = t >= 1.0D;
        boolean skipMax = t <= 0.0D;
        scale = 1.0D;
        for (int i = 0; i < 16; i++) {
            double wx = PerlinNoise.wrap(dx * scale);
            double wy = PerlinNoise.wrap(dy * scale);
            double wz = PerlinNoise.wrap(dz * scale);
            double ys = smear * scale;
            if (!skipMin) {
                ImprovedNoise n = this.minLimitNoise.getOctaveNoise(i);
                if (n != null) {
                    minAcc += n.noise(wx, wy, wz, ys, dy * scale) / scale;
                }
            }
            if (!skipMax) {
                ImprovedNoise n = this.maxLimitNoise.getOctaveNoise(i);
                if (n != null) {
                    maxAcc += n.noise(wx, wy, wz, ys, dy * scale) / scale;
                }
            }
            scale /= 2.0D;
        }
        // MC 1.21.11 Mth.clampedLerp signature is (delta, start, end) — BL-53!
        return Mth.clampedLerp(t, minAcc / 512.0D, maxAcc / 512.0D) / 128.0D;
    }

    @Override
    public void fillArray(double[] array, DensityFunction.ContextProvider provider) {
        int len = array.length;
        if (len >= 4 && TachyonConfig.get().vectorizedNoiseEnabled) {
            TachyonBakedNoise.BakedBlended b = tachyon$getOrBake();
            if (b != null) {
                int[] ys = TACHYON_COL_YS.get();
                if (ys.length < len) {
                    ys = new int[Math.max(len, ys.length << 1)];
                    TACHYON_COL_YS.set(ys);
                }
                DensityFunction.FunctionContext first = provider.forIndex(0);
                int bx = first.blockX();
                int bz = first.blockZ();
                ys[0] = first.blockY();
                boolean sameColumn = true;
                for (int i = 1; i < len; i++) {
                    DensityFunction.FunctionContext fc = provider.forIndex(i);
                    if (fc.blockX() != bx || fc.blockZ() != bz) {
                        sameColumn = false;
                        break;
                    }
                    ys[i] = fc.blockY();
                }
                if (sameColumn) {
                    JavaSuperwordKernel.evalBakedBlendedColumn(
                        b.mainMask, b.mainPerm, b.mainXo, b.mainYo, b.mainZo,
                        b.minMask, b.minPerm, b.minXo, b.minYo, b.minZo,
                        b.maxMask, b.maxPerm, b.maxXo, b.maxYo, b.maxZo,
                        this.xzMultiplier, this.yMultiplier, this.xzFactor, this.yFactor, this.smearScaleMultiplier,
                        bx, ys, bz, len, array
                    );
                    return;
                }
            }
        }
        provider.fillAllDirectly(array, this);
    }
}
