package dev.tachyoncore.engine.worldgen;

import dev.tachyoncore.engine.nativeaccel.JavaSuperwordKernel;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;

/**
 * Mojang-Exact Flattened & Vectorized 3D Perlin/ImprovedNoise Accelerator.
 * Eliminates:
 *  - 2D heap int[][] SimplexNoise.GRADIENT dereferences (24 pointer indirections -> pure registers).
 *  - Repeated signed-byte `& 255` wrap masking via pre-expanded `int[512]` unsigned table.
 *  - Unfused multiply-add chains via hardware FMA (`Math.fma` / Rust AVX2+FMA `_mm256_fmadd_pd`).
 */
public final class VectorizedNoiseAccelerator {
    private static final ThreadLocal<long[]> CLIMATE_PARAM_BUFFER = ThreadLocal.withInitial(() -> new long[7]);

    private VectorizedNoiseAccelerator() {}

    public static int[] expandPermTable(byte[] p256) {
        int[] perm512 = new int[512];
        for (int i = 0; i < 256; i++) {
            int v = p256[i] & 0xFF;
            perm512[i] = v;
            perm512[i + 256] = v;
        }
        return perm512;
    }

    public static double noise(
        int[] perm512,
        double xo,
        double yo,
        double zo,
        double x,
        double y,
        double z,
        double yScale,
        double yMax
    ) {
        return JavaSuperwordKernel.improvedNoiseSingle(perm512, xo, yo, zo, x, y, z, yScale, yMax);
    }

    public static double noiseWithDerivative(
        int[] perm512,
        double xo,
        double yo,
        double zo,
        double x,
        double y,
        double z,
        double[] derivativeOut
    ) {
        return JavaSuperwordKernel.improvedNoiseWithDerivative(perm512, xo, yo, zo, x, y, z, derivativeOut);
    }

    public static double fastWrap(double value) {
        return JavaSuperwordKernel.fastWrap(value);
    }

    public static double evalBakedPerlin(
        int octaveCount,
        int[] flatPerm512,
        double[] xos,
        double[] yos,
        double[] zos,
        double[] inputFactors,
        double[] amplitudes,
        double[] valueFactors,
        double x,
        double y,
        double z,
        double yScale,
        double yMax,
        boolean useFixedY
    ) {
        return JavaSuperwordKernel.evalBakedPerlin(
            octaveCount, flatPerm512, xos, yos, zos, inputFactors, amplitudes, valueFactors,
            x, y, z, yScale, yMax, useFixedY
        );
    }

    public static double evalBakedBlended(
        int mainMask,
        int[] mainPerm,
        double[] mainXo,
        double[] mainYo,
        double[] mainZo,
        int minMask,
        int[] minPerm,
        double[] minXo,
        double[] minYo,
        double[] minZo,
        int maxMask,
        int[] maxPerm,
        double[] maxXo,
        double[] maxYo,
        double[] maxZo,
        double xzMult,
        double yMult,
        double xzFactor,
        double yFactor,
        double smearMult,
        int blockX,
        int blockY,
        int blockZ
    ) {
        return JavaSuperwordKernel.evalBakedBlended(
            mainMask, mainPerm, mainXo, mainYo, mainZo,
            minMask, minPerm, minXo, minYo, minZo,
            maxMask, maxPerm, maxXo, maxYo, maxZo,
            xzMult, yMult, xzFactor, yFactor, smearMult,
            blockX, blockY, blockZ
        );
    }

    public static double simplex2D(int[] p, double x, double y) {
        return JavaSuperwordKernel.simplexNoise2D(p, x, y);
    }

    public static double simplex3D(int[] p, double x, double y, double z) {
        return JavaSuperwordKernel.simplexNoise3D(p, x, y, z);
    }

    public static int fastVoronoiBiomeCorner(long biomeZoomSeed, int blockX, int blockY, int blockZ) {
        return JavaSuperwordKernel.fastVoronoiBiomeCorner(biomeZoomSeed, blockX, blockY, blockZ);
    }

    /**
     * Zero-allocation ThreadLocal 7-element parameter buffer for Climate$TargetPoint.toParameterArray().
     * Climate$RTree.search consumes the returned long[7] synchronously within the same call frame.
     */
    public static long[] borrowClimateParamBuffer(
        long temperature,
        long humidity,
        long continentalness,
        long erosion,
        long depth,
        long weirdness
    ) {
        long[] buf = CLIMATE_PARAM_BUFFER.get();
        buf[0] = temperature;
        buf[1] = humidity;
        buf[2] = continentalness;
        buf[3] = erosion;
        buf[4] = depth;
        buf[5] = weirdness;
        buf[6] = 0L;
        return buf;
    }

    /**
     * 0.0-ULP Mojang-exact Aquifer similarity formula for MC 1.20.1 & 1.21.1.
     */
    public static double computeAquiferSimilarity120_121(int distA, int distB) {
        return 1.0 - (double) Math.abs(distB - distA) / 25.0;
    }

    /**
     * 0.0-ULP Mojang-exact Aquifer similarity formula for MC 1.21.11+.
     */
    public static double computeAquiferSimilarity12111(int distA, int distB) {
        return 1.0 - (double) (distB - distA) / 25.0;
    }

    /**
     * 0.0-ULP Mojang-exact Aquifer pressure base term {@code q} without MutableDouble/Double boxing.
     * Returns {@code Double.NaN} when {@code levelA == levelB} (caller must return {@code 0.0}).
     * Otherwise, if {@code q < -2.0 || q > 2.0}, barrier noise is skipped (0.0) and pressure is
     * {@code 2.0 * (0.0 + q)}; else caller evaluates {@code barrierNoise.compute(ctx)} once per
     * voxel into a primitive local and returns {@code 2.0 * (barrier + q)}.
     */
    public static double computeAquiferPressureQ(int blockY, int levelA, int levelB) {
        int absDiff = Math.abs(levelA - levelB);
        if (absDiff == 0) {
            return Double.NaN;
        }
        double d = 0.5 * (double) (levelA + levelB);
        double e = (double) blockY + 0.5 - d;
        double f = (double) absDiff / 2.0;
        double o = f - Math.abs(e);
        if (e > 0.0) {
            double p = 0.0 + o;
            return p > 0.0 ? p / 1.5 : p / 2.5;
        } else {
            double p = 3.0 + o;
            return p > 0.0 ? p / 3.0 : p / 10.0;
        }
    }

    public static void batchNoise(
        int[] perm512,
        double xo,
        double yo,
        double zo,
        double[] xs,
        double[] ys,
        double[] zs,
        double[] outValues,
        int count
    ) {
        SimdKernel.batchImprovedNoise(perm512, xo, yo, zo, xs, ys, zs, outValues, count);
    }
}
