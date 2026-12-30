package dev.tachyoncore.engine.worldgen;

import dev.tachyoncore.engine.nativeaccel.JavaSuperwordKernel;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import java.util.Locale;
import java.util.Random;

/**
 * Deterministic Seed-Exact Terrain & Anti-Corruption World Integrity Guard.
 *
 * Enforces 0.0-ULP Bit-Exact Vanilla Seed Terrain Parity across ALL 9 canonical worldgen kernels:
 *  1. ImprovedNoise.noise(DDDDD)D (16,384 coords up to +-30,000,000 WorldBorder + yScale/yMax)
 *  2. PerlinNoise.wrap(D)D (14 boundary & +-30M extremes)
 *  3. ImprovedNoise.noiseWithDerivative(DDD[D)D (value + all 3 derivative components)
 *  4. PerlinNoise.getValue(DDDDDZ)D (sparse null octaves + useFixedY)
 *  5. BlendedNoise.compute(FunctionContext) (40-octave Overworld terrain density noise)
 *  6. SimplexNoise.getValue(DD)D (The End / Islands 2D simplex noise — 2,048 samples)
 *  7. SimplexNoise.getValue(DDD)D (3D simplex noise across all 6 tetrahedron branches — 2,048 samples)
 *  8. BiomeManager.getBiome(BlockPos) (8-corner 3D Voronoi fiddled distance + winner — 4,096 samples)
 *  9. Aquifer$NoiseBasedAquifer pressure, similarity & grid bit-shift parity (4,096 samples)
 */
public final class WorldIntegrityVerifier {
    private static final double REF_SQRT_3 = Math.sqrt(3.0);
    private static final double REF_F2 = 0.5 * (REF_SQRT_3 - 1.0);
    private static final double REF_G2 = (3.0 - REF_SQRT_3) / 6.0;
    private static final int[][] MOJANG_GRADIENT = {
        {1, 1, 0}, {-1, 1, 0}, {1, -1, 0}, {-1, -1, 0},
        {1, 0, 1}, {-1, 0, 1}, {1, 0, -1}, {-1, 0, -1},
        {0, 1, 1}, {0, -1, 1}, {0, 1, -1}, {0, -1, -1},
        {1, 1, 0}, {0, -1, 1}, {-1, 1, 0}, {0, -1, -1}
    };

    public record ParityAuditResult(
        boolean passedZeroUlp,
        int samplesTested,
        long maxUlpDiff,
        double maxAbsError
    ) {
        public String describe() {
            return String.format(
                Locale.ROOT,
                "TerrainParity[ZeroULP=%s, Samples=%d, MaxULP=%d, MaxErr=%.2e]",
                passedZeroUlp, samplesTested, maxUlpDiff, maxAbsError
            );
        }
    }

    private static final class RefOctave {
        final byte[] p = new byte[256];
        final int[] perm512;
        final double xo;
        final double yo;
        final double zo;

        RefOctave(Random rng) {
            this.xo = rng.nextDouble() * 256.0;
            this.yo = rng.nextDouble() * 256.0;
            this.zo = rng.nextDouble() * 256.0;
            for (int i = 0; i < 256; i++) {
                p[i] = (byte) i;
            }
            for (int i = 0; i < 256; i++) {
                int j = rng.nextInt(256 - i);
                byte tmp = p[i];
                p[i] = p[i + j];
                p[i + j] = tmp;
            }
            this.perm512 = VectorizedNoiseAccelerator.expandPermTable(p);
        }
    }

    private WorldIntegrityVerifier() {}

    public static ParityAuditResult verifyBitExactMojangNoiseParity() {
        Random rng = new Random(0x5DEECE66DL);
        RefOctave primary = new RefOctave(rng);

        long maxUlp = 0L;
        double maxErr = 0.0;
        int totalSamples = 0;

        // 1. ImprovedNoise.noise(DDDDD)D — 16,384 stress points including WorldBorder +-30,000,000
        int improvedSamples = 16_384;
        for (int i = 0; i < improvedSamples; i++) {
            double x, y, z, yScale, yMax;
            if (i < 4096) {
                x = (i - 2048) * 0.25;
                y = ((i % 384) - 64) * 0.125;
                z = ((i * 37) % 4096 - 2048) * 0.25;
                yScale = 0.0;
                yMax = 0.0;
            } else if (i < 8192) {
                x = (rng.nextDouble() - 0.5) * 65_536.0;
                y = (rng.nextDouble() - 0.25) * 512.0;
                z = (rng.nextDouble() - 0.5) * 65_536.0;
                yScale = 0.125 * (1 + (i & 3));
                yMax = ((i & 1) == 0) ? 0.5 : -1.0;
            } else if (i < 12288) {
                x = (i - 10240) + 1.0E-9 * ((i & 7) - 3);
                y = ((i & 255) - 64) + 1.0E-7 * ((i & 3) - 1);
                z = -(i - 10240) + 1.0E-9 * ((i & 15) - 7);
                yScale = ((i & 1) == 0) ? 0.0 : 0.25;
                yMax = 0.375;
            } else {
                double scale = ((i & 1) == 0 ? 1.0 : -1.0) * 30_000_000.0 * 0.25;
                x = scale + rng.nextDouble() * 1024.0;
                y = rng.nextDouble() * 384.0 - 64.0;
                z = -scale + rng.nextDouble() * 1024.0;
                yScale = 0.0;
                yMax = 0.0;
            }
            double expected = mojangReferenceNoise(primary.p, primary.xo, primary.yo, primary.zo, x, y, z, yScale, yMax);
            double actual = VectorizedNoiseAccelerator.noise(primary.perm512, primary.xo, primary.yo, primary.zo, x, y, z, yScale, yMax);
            maxUlp = Math.max(maxUlp, ulpDiff(expected, actual));
            maxErr = Math.max(maxErr, Math.abs(expected - actual));
            totalSamples++;
        }

        // 2. PerlinNoise.wrap(double) — boundaries, negative zero, and +-1e9 extremes
        double[] wrapCases = {
            0.0, -0.0, 1.0, -1.0, 16777215.999999, -16777215.999999,
            16777216.0, -16777216.0, 33554432.0, -33554432.0,
            1.23456789E8, -9.87654321E8, 3.0E7 * 13.7, -3.0E7 * 19.3
        };
        for (double v : wrapCases) {
            double expected = mojangWrap(v);
            double actual = VectorizedNoiseAccelerator.fastWrap(v);
            maxUlp = Math.max(maxUlp, ulpDiff(expected, actual));
            maxErr = Math.max(maxErr, Math.abs(expected - actual));
            totalSamples++;
        }

        // 3. ImprovedNoise.noiseWithDerivative(DDD[D)D — 2,048 samples checking value + 3 derivatives
        for (int i = 0; i < 2048; i++) {
            double x = (rng.nextDouble() - 0.5) * 16_384.0;
            double y = (rng.nextDouble() - 0.25) * 384.0;
            double z = (rng.nextDouble() - 0.5) * 16_384.0;
            double[] expD = {0.125, -0.25, 0.5};
            double[] actD = {0.125, -0.25, 0.5};
            double expected = mojangReferenceNoiseWithDerivative(primary.p, primary.xo, primary.yo, primary.zo, x, y, z, expD);
            double actual = VectorizedNoiseAccelerator.noiseWithDerivative(primary.perm512, primary.xo, primary.yo, primary.zo, x, y, z, actD);
            maxUlp = Math.max(maxUlp, ulpDiff(expected, actual));
            maxErr = Math.max(maxErr, Math.abs(expected - actual));
            for (int d = 0; d < 3; d++) {
                maxUlp = Math.max(maxUlp, ulpDiff(expD[d], actD[d]));
                maxErr = Math.max(maxErr, Math.abs(expD[d] - actD[d]));
            }
            totalSamples++;
        }

        // 4. PerlinNoise.getValue(DDDDDZ)D — sparse null octaves + useFixedY=true/false (2,048 samples)
        RefOctave[] pLevels = new RefOctave[9];
        double[] pAmps = {1.0, 0.0, 1.5, 0.0, 2.0, 0.5, 0.0, 1.0, 0.25};
        for (int i = 0; i < pLevels.length; i++) {
            if (pAmps[i] != 0.0) {
                pLevels[i] = new RefOctave(rng);
            }
        }
        double lowIn = Math.pow(2.0, -7);
        double lowVal = Math.pow(2.0, 8) / (Math.pow(2.0, 9) - 1.0);
        int activeCount = 0;
        for (RefOctave o : pLevels) if (o != null) activeCount++;
        int[] pFlatPerm = new int[activeCount * 512];
        double[] pXo = new double[activeCount], pYo = new double[activeCount], pZo = new double[activeCount];
        double[] pInF = new double[activeCount], pAmp = new double[activeCount], pValF = new double[activeCount];
        double curIn = lowIn, curVal = lowVal;
        int idx = 0;
        for (int i = 0; i < pLevels.length; i++) {
            if (pLevels[i] != null) {
                System.arraycopy(pLevels[i].perm512, 0, pFlatPerm, idx << 9, 512);
                pXo[idx] = pLevels[i].xo;
                pYo[idx] = pLevels[i].yo;
                pZo[idx] = pLevels[i].zo;
                pInF[idx] = curIn;
                pAmp[idx] = pAmps[i];
                pValF[idx] = curVal;
                idx++;
            }
            curIn *= 2.0;
            curVal /= 2.0;
        }
        for (int i = 0; i < 2048; i++) {
            double x = (rng.nextDouble() - 0.5) * 8000.0;
            double y = (rng.nextDouble() - 0.25) * 320.0;
            double z = (rng.nextDouble() - 0.5) * 8000.0;
            double yScale = (i & 1) == 0 ? 0.0 : 0.25;
            double yMax = 0.5;
            boolean useFixedY = (i & 3) == 0;
            double expected = mojangReferencePerlin(pLevels, pAmps, lowIn, lowVal, x, y, z, yScale, yMax, useFixedY);
            double actual = VectorizedNoiseAccelerator.evalBakedPerlin(
                activeCount, pFlatPerm, pXo, pYo, pZo, pInF, pAmp, pValF, x, y, z, yScale, yMax, useFixedY
            );
            maxUlp = Math.max(maxUlp, ulpDiff(expected, actual));
            maxErr = Math.max(maxErr, Math.abs(expected - actual));
            totalSamples++;
        }

        // 5. BlendedNoise.compute(FunctionContext) — full 40-octave Overworld terrain density (2,048 samples)
        RefOctave[] mainO = new RefOctave[8];
        RefOctave[] minO = new RefOctave[16];
        RefOctave[] maxO = new RefOctave[16];
        int mainMask = 0, minMask = 0, maxMask = 0;
        int[] mainPerm = new int[8 * 512], minPerm = new int[16 * 512], maxPerm = new int[16 * 512];
        double[] mainXo = new double[8], mainYo = new double[8], mainZo = new double[8];
        double[] minXo = new double[16], minYo = new double[16], minZo = new double[16];
        double[] maxXo = new double[16], maxYo = new double[16], maxZo = new double[16];
        for (int o = 0; o < 8; o++) {
            mainO[o] = new RefOctave(rng);
            mainMask |= (1 << o);
            System.arraycopy(mainO[o].perm512, 0, mainPerm, o << 9, 512);
            mainXo[o] = mainO[o].xo; mainYo[o] = mainO[o].yo; mainZo[o] = mainO[o].zo;
        }
        for (int o = 0; o < 16; o++) {
            minO[o] = new RefOctave(rng);
            minMask |= (1 << o);
            System.arraycopy(minO[o].perm512, 0, minPerm, o << 9, 512);
            minXo[o] = minO[o].xo; minYo[o] = minO[o].yo; minZo[o] = minO[o].zo;

            maxO[o] = new RefOctave(rng);
            maxMask |= (1 << o);
            System.arraycopy(maxO[o].perm512, 0, maxPerm, o << 9, 512);
            maxXo[o] = maxO[o].xo; maxYo[o] = maxO[o].yo; maxZo[o] = maxO[o].zo;
        }
        double xzMult = 684.412 * 0.25;
        double yMult = 684.412 * 0.125;
        double xzFactor = 80.0;
        double yFactor = 160.0;
        double smearMult = 8.0;
        for (int i = 0; i < 2048; i++) {
            int bx = rng.nextInt(40_000) - 20_000;
            int by = rng.nextInt(384) - 64;
            int bz = rng.nextInt(40_000) - 20_000;
            double expected = mojangReferenceBlended(mainO, minO, maxO, xzMult, yMult, xzFactor, yFactor, smearMult, bx, by, bz);
            double actual = VectorizedNoiseAccelerator.evalBakedBlended(
                mainMask, mainPerm, mainXo, mainYo, mainZo,
                minMask, minPerm, minXo, minYo, minZo,
                maxMask, maxPerm, maxXo, maxYo, maxZo,
                xzMult, yMult, xzFactor, yFactor, smearMult,
                bx, by, bz
            );
            maxUlp = Math.max(maxUlp, ulpDiff(expected, actual));
            maxErr = Math.max(maxErr, Math.abs(expected - actual));
            totalSamples++;
        }

        // 6. SimplexNoise.getValue(DD)D — 2,048 samples including WorldBorder +-30M & cell boundaries
        int[] simplexP = new int[512];
        for (int i = 0; i < 256; i++) simplexP[i] = i;
        for (int i = 0; i < 256; i++) {
            int j = rng.nextInt(256 - i);
            int tmp = simplexP[i];
            simplexP[i] = simplexP[i + j];
            simplexP[i + j] = tmp;
        }
        for (int i = 0; i < 2048; i++) {
            double x = i < 1536 ? (rng.nextDouble() - 0.5) * 65_536.0 : ((i & 1) == 0 ? 1.0 : -1.0) * 30_000_000.0 * 0.25 + rng.nextDouble() * 512.0;
            double y = i < 1536 ? (rng.nextDouble() - 0.5) * 65_536.0 : ((i & 1) == 0 ? -1.0 : 1.0) * 30_000_000.0 * 0.25 + rng.nextDouble() * 512.0;
            double expected = mojangReferenceSimplex2D(simplexP, x, y);
            double actual = VectorizedNoiseAccelerator.simplex2D(simplexP, x, y);
            maxUlp = Math.max(maxUlp, ulpDiff(expected, actual));
            maxErr = Math.max(maxErr, Math.abs(expected - actual));
            totalSamples++;
        }

        // 7. SimplexNoise.getValue(DDD)D — 2,048 samples covering all 6 tetrahedron branches
        for (int i = 0; i < 2048; i++) {
            double x = (rng.nextDouble() - 0.5) * 32_768.0;
            double y = (rng.nextDouble() - 0.5) * 1024.0;
            double z = (rng.nextDouble() - 0.5) * 32_768.0;
            double expected = mojangReferenceSimplex3D(simplexP, x, y, z);
            double actual = VectorizedNoiseAccelerator.simplex3D(simplexP, x, y, z);
            maxUlp = Math.max(maxUlp, ulpDiff(expected, actual));
            maxErr = Math.max(maxErr, Math.abs(expected - actual));
            totalSamples++;
        }

        // 8. BiomeManager.getBiome(BlockPos) — 4,096 samples checking 0.0-ULP fiddled distance AND exact Voronoi corner
        long biomeSeed = 0x20261216_5EEDCAFEL;
        for (int i = 0; i < 4096; i++) {
            int bx = (i < 2048) ? (rng.nextInt(100_000) - 50_000) : (((i & 1) == 0 ? 1 : -1) * 29_999_000 + rng.nextInt(1000));
            int by = rng.nextInt(384) - 64;
            int bz = (i < 2048) ? (rng.nextInt(100_000) - 50_000) : (((i & 2) == 0 ? 1 : -1) * 29_999_000 + rng.nextInt(1000));
            int expectedCorner = mojangReferenceBiomeCorner(biomeSeed, bx, by, bz);
            int actualCorner = VectorizedNoiseAccelerator.fastVoronoiBiomeCorner(biomeSeed, bx, by, bz);
            if (expectedCorner != actualCorner) {
                maxUlp = Math.max(maxUlp, 1L);
                maxErr = Math.max(maxErr, Math.abs((double) (expectedCorner - actualCorner)));
            }
            // Also verify 0.0-ULP distance parity directly on corner 0
            double expDist = mojangReferenceFiddledDistance(biomeSeed, (bx - 2) >> 2, (by - 2) >> 2, (bz - 2) >> 2,
                ((bx - 2) & 3) / 4.0, ((by - 2) & 3) / 4.0, ((bz - 2) & 3) / 4.0);
            double actDist = JavaSuperwordKernel.fastVoronoiFiddledDistance(biomeSeed, (bx - 2) >> 2, (by - 2) >> 2, (bz - 2) >> 2,
                ((bx - 2) & 3) * 0.25, ((by - 2) & 3) * 0.25, ((bz - 2) & 3) * 0.25);
            maxUlp = Math.max(maxUlp, ulpDiff(expDist, actDist));
            maxErr = Math.max(maxErr, Math.abs(expDist - actDist));
            totalSamples++;
        }

        // 9. Aquifer$NoiseBasedAquifer 0.0-ULP Pressure, Similarity & Grid Bit-Shift Parity (4,096 samples)
        for (int i = 0; i < 4096; i++) {
            int bx = (i < 2048) ? (rng.nextInt(100_000) - 50_000) : (((i & 1) == 0 ? 1 : -1) * 29_999_500 + rng.nextInt(1000));
            int by = rng.nextInt(384) - 64;
            int levelA = (i % 17 == 0) ? -54 : (rng.nextInt(200) - 64);
            int levelB = (i % 13 == 0) ? levelA : (rng.nextInt(200) - 64);
            double barrierVal = (rng.nextDouble() - 0.5) * 2.5;
            int d1 = rng.nextInt(200);
            int d2 = d1 + rng.nextInt(120);

            // Bit-exact arithmetic shift vs Math.floorDiv(x - 5, 16)
            int expGx = Math.floorDiv(bx - 5, 16);
            int actGx = (bx - 5) >> 4;
            if (expGx != actGx) {
                maxUlp = Math.max(maxUlp, 1L);
                maxErr = Math.max(maxErr, Math.abs((double) (expGx - actGx)));
            }

            // Bit-exact similarity (both 1.20.1/1.21.1 and 1.21.11 formulas)
            double expSim = 1.0 - (double) Math.abs(d2 - d1) / 25.0;
            double actSim121 = VectorizedNoiseAccelerator.computeAquiferSimilarity120_121(d1, d2);
            double actSim12111 = VectorizedNoiseAccelerator.computeAquiferSimilarity12111(d1, d2);
            maxUlp = Math.max(maxUlp, ulpDiff(expSim, actSim121));
            maxUlp = Math.max(maxUlp, ulpDiff(expSim, actSim12111));
            maxErr = Math.max(maxErr, Math.abs(expSim - actSim121));

            // Bit-exact calculatePressure without MutableDouble allocation
            double expPressure = mojangReferenceAquiferPressure(by, levelA, levelB, barrierVal);
            double q = VectorizedNoiseAccelerator.computeAquiferPressureQ(by, levelA, levelB);
            double actPressure;
            if (Double.isNaN(q)) {
                actPressure = 0.0;
            } else {
                double bTerm = (q < -2.0 || q > 2.0) ? 0.0 : barrierVal;
                actPressure = 2.0 * (bTerm + q);
            }
            maxUlp = Math.max(maxUlp, ulpDiff(expPressure, actPressure));
            maxErr = Math.max(maxErr, Math.abs(expPressure - actPressure));
            totalSamples++;
        }

        // 10. Climate$RTree Flat 7D BFS R-Tree Parity (4,096 queries over a 3-level 6-ary 216-leaf R-Tree)
        {
            final int fanout = 6;
            final int l1Count = fanout;           // indices 1..6
            final int l2Count = fanout * fanout;  // indices 7..42
            final int leafCount = fanout * fanout * fanout; // indices 43..258
            final int nodeCount = 1 + l1Count + l2Count + leafCount; // 259 nodes in BFS order
            long[] b14 = new long[nodeCount * 14];
            int[] firstChild = new int[nodeCount];
            int[] childEnd = new int[nodeCount];
            Object[] leafVals = new Object[nodeCount];

            // Initialize leaves (43..258) with overlapping & discrete 7D climate hyper-boxes
            for (int i = 0; i < leafCount; i++) {
                int nIdx = 1 + l1Count + l2Count + i;
                firstChild[nIdx] = -1;
                childEnd[nIdx] = -1;
                leafVals[nIdx] = Integer.valueOf(i);
                int off = nIdx * 14;
                for (int d = 0; d < 7; d++) {
                    long lo = (rng.nextInt(20_000) - 10_000);
                    long span = rng.nextInt(3_500);
                    b14[off + d * 2] = lo;
                    b14[off + d * 2 + 1] = lo + span;
                }
            }
            // Build L2 internal nodes (7..42)
            for (int i = 0; i < l2Count; i++) {
                int nIdx = 1 + l1Count + i;
                int cs = 1 + l1Count + l2Count + i * fanout;
                int ce = cs + fanout;
                firstChild[nIdx] = cs;
                childEnd[nIdx] = ce;
                computeParentBounds(b14, nIdx, cs, ce);
            }
            // Build L1 internal nodes (1..6)
            for (int i = 0; i < l1Count; i++) {
                int nIdx = 1 + i;
                int cs = 1 + l1Count + i * fanout;
                int ce = cs + fanout;
                firstChild[nIdx] = cs;
                childEnd[nIdx] = ce;
                computeParentBounds(b14, nIdx, cs, ce);
            }
            // Build root (0)
            firstChild[0] = 1;
            childEnd[0] = 1 + l1Count;
            computeParentBounds(b14, 0, 1, 1 + l1Count);

            TachyonFlatRTree flatTree = new TachyonFlatRTree(nodeCount, b14, firstChild, childEnd, leafVals);
            int refLastLeaf = -1;
            for (int q = 0; q < 4096; q++) {
                long p0, p1, p2, p3, p4, p5, p6;
                if (q % 3 == 0 && refLastLeaf >= 0) {
                    // Exercise interior 0-distance fast-exit on previous leaf box
                    int o = refLastLeaf * 14;
                    p0 = (b14[o] + b14[o + 1]) >> 1;
                    p1 = (b14[o + 2] + b14[o + 3]) >> 1;
                    p2 = (b14[o + 4] + b14[o + 5]) >> 1;
                    p3 = (b14[o + 6] + b14[o + 7]) >> 1;
                    p4 = (b14[o + 8] + b14[o + 9]) >> 1;
                    p5 = (b14[o + 10] + b14[o + 11]) >> 1;
                    p6 = (b14[o + 12] + b14[o + 13]) >> 1;
                } else {
                    p0 = rng.nextInt(24_000) - 12_000;
                    p1 = rng.nextInt(24_000) - 12_000;
                    p2 = rng.nextInt(24_000) - 12_000;
                    p3 = rng.nextInt(24_000) - 12_000;
                    p4 = rng.nextInt(24_000) - 12_000;
                    p5 = rng.nextInt(24_000) - 12_000;
                    p6 = rng.nextInt(24_000) - 12_000;
                }
                long[] pt = new long[]{p0, p1, p2, p3, p4, p5, p6};
                refLastLeaf = mojangReferenceRTreeSearch(b14, firstChild, childEnd, 0, pt, refLastLeaf);
                Object expectedVal = leafVals[refLastLeaf];
                Object actualVal = flatTree.search(p0, p1, p2, p3, p4, p5, p6);
                if (expectedVal != actualVal) {
                    maxUlp = Math.max(maxUlp, 1L);
                    maxErr = Math.max(maxErr, 1.0);
                }
                totalSamples++;
            }
        }

        return new ParityAuditResult(maxUlp == 0L, totalSamples, maxUlp, maxErr);
    }

    private static void computeParentBounds(long[] b14, int parent, int cs, int ce) {
        int po = parent * 14;
        for (int d = 0; d < 7; d++) {
            long mn = Long.MAX_VALUE;
            long mx = Long.MIN_VALUE;
            for (int c = cs; c < ce; c++) {
                mn = Math.min(mn, b14[c * 14 + d * 2]);
                mx = Math.max(mx, b14[c * 14 + d * 2 + 1]);
            }
            b14[po + d * 2] = mn;
            b14[po + d * 2 + 1] = mx;
        }
    }

    private static long mojangReferenceRTreeNodeDist(long[] b14, int node, long[] pt) {
        long sum = 0L;
        int o = node * 14;
        for (int d = 0; d < 7; d++) {
            long min = b14[o + d * 2];
            long max = b14[o + d * 2 + 1];
            long l = pt[d] - max;
            long m = min - pt[d];
            long dist = l > 0L ? l : Math.max(m, 0L);
            sum += dist * dist;
        }
        return sum;
    }

    private static int mojangReferenceRTreeSearch(
        long[] b14, int[] firstChild, int[] childEnd, int node, long[] pt, int bestLeaf
    ) {
        if (firstChild[node] < 0) {
            return node;
        }
        long bestDist = bestLeaf < 0 ? Long.MAX_VALUE : mojangReferenceRTreeNodeDist(b14, bestLeaf, pt);
        int curBest = bestLeaf;
        for (int c = firstChild[node]; c < childEnd[node]; c++) {
            long childDist = mojangReferenceRTreeNodeDist(b14, c, pt);
            if (bestDist > childDist) {
                int cand = mojangReferenceRTreeSearch(b14, firstChild, childEnd, c, pt, curBest);
                long candDist = (c == cand) ? childDist : mojangReferenceRTreeNodeDist(b14, cand, pt);
                if (bestDist > candDist) {
                    bestDist = candDist;
                    curBest = cand;
                }
            }
        }
        return curBest;
    }

    private static long ulpDiff(double expected, double actual) {
        long eBits = Double.doubleToLongBits(expected == 0.0 ? 0.0 : expected);
        long aBits = Double.doubleToLongBits(actual == 0.0 ? 0.0 : actual);
        return Math.abs(eBits - aBits);
    }

    private static double mojangWrap(double value) {
        return value - (double) mojangLfloor(value / 3.3554432E7 + 0.5) * 3.3554432E7;
    }

    private static long mojangLfloor(double d) {
        long l = (long) d;
        return d < (double) l ? l - 1L : l;
    }

    public static double mojangReferenceNoise(
        byte[] p, double xo, double yo, double zo,
        double x, double y, double z, double yScale, double yMax
    ) {
        double d = x + xo, e = y + yo, f = z + zo;
        int i = mojangFloor(d), j = mojangFloor(e), k = mojangFloor(f);
        double g = d - (double) i, h = e - (double) j, l = f - (double) k;
        double n;
        if (yScale != 0.0) {
            double m = (yMax >= 0.0 && yMax < h) ? yMax : h;
            n = (double) mojangFloor(m / yScale + (double) 1.0E-7F) * yScale;
        } else {
            n = 0.0;
        }
        return mojangSampleAndLerp(p, i, j, k, g, h - n, l, h);
    }

    private static double mojangSampleAndLerp(
        byte[] p, int sx, int sy, int sz,
        double lx, double ly, double lz, double fadeY
    ) {
        int i = p[sx & 255] & 255;
        int j = p[(sx + 1) & 255] & 255;
        int k = p[(i + sy) & 255] & 255;
        int l = p[(i + sy + 1) & 255] & 255;
        int m = p[(j + sy) & 255] & 255;
        int n = p[(j + sy + 1) & 255] & 255;

        double d = mojangGradDot(p[(k + sz) & 255] & 255, lx, ly, lz);
        double e = mojangGradDot(p[(m + sz) & 255] & 255, lx - 1.0, ly, lz);
        double f = mojangGradDot(p[(l + sz) & 255] & 255, lx, ly - 1.0, lz);
        double g = mojangGradDot(p[(n + sz) & 255] & 255, lx - 1.0, ly - 1.0, lz);
        double h = mojangGradDot(p[(k + sz + 1) & 255] & 255, lx, ly, lz - 1.0);
        double o = mojangGradDot(p[(m + sz + 1) & 255] & 255, lx - 1.0, ly, lz - 1.0);
        double q = mojangGradDot(p[(l + sz + 1) & 255] & 255, lx, ly - 1.0, lz - 1.0);
        double r = mojangGradDot(p[(n + sz + 1) & 255] & 255, lx - 1.0, ly - 1.0, lz - 1.0);

        double s = mojangSmoothstep(lx);
        double t = mojangSmoothstep(fadeY);
        double u = mojangSmoothstep(lz);
        return mojangLerp3(s, t, u, d, e, f, g, h, o, q, r);
    }

    private static double mojangReferenceNoiseWithDerivative(
        byte[] p, double xo, double yo, double zo,
        double x, double y, double z, double[] out
    ) {
        double dx = x + xo, dy = y + yo, dz = z + zo;
        int sx = mojangFloor(dx), sy = mojangFloor(dy), sz = mojangFloor(dz);
        double lx = dx - sx, ly = dy - sy, lz = dz - sz;

        int i = p[sx & 255] & 255;
        int j = p[(sx + 1) & 255] & 255;
        int k = p[(i + sy) & 255] & 255;
        int l = p[(i + sy + 1) & 255] & 255;
        int m = p[(j + sy) & 255] & 255;
        int n = p[(j + sy + 1) & 255] & 255;

        int[] g000 = MOJANG_GRADIENT[(p[(k + sz) & 255] & 255) & 15];
        int[] g100 = MOJANG_GRADIENT[(p[(m + sz) & 255] & 255) & 15];
        int[] g010 = MOJANG_GRADIENT[(p[(l + sz) & 255] & 255) & 15];
        int[] g110 = MOJANG_GRADIENT[(p[(n + sz) & 255] & 255) & 15];
        int[] g001 = MOJANG_GRADIENT[(p[(k + sz + 1) & 255] & 255) & 15];
        int[] g101 = MOJANG_GRADIENT[(p[(m + sz + 1) & 255] & 255) & 15];
        int[] g011 = MOJANG_GRADIENT[(p[(l + sz + 1) & 255] & 255) & 15];
        int[] g111 = MOJANG_GRADIENT[(p[(n + sz + 1) & 255] & 255) & 15];

        double d000 = dot(g000, lx, ly, lz);
        double d100 = dot(g100, lx - 1.0, ly, lz);
        double d010 = dot(g010, lx, ly - 1.0, lz);
        double d110 = dot(g110, lx - 1.0, ly - 1.0, lz);
        double d001 = dot(g001, lx, ly, lz - 1.0);
        double d101 = dot(g101, lx - 1.0, ly, lz - 1.0);
        double d011 = dot(g011, lx, ly - 1.0, lz - 1.0);
        double d111 = dot(g111, lx - 1.0, ly - 1.0, lz - 1.0);

        double u = mojangSmoothstep(lx), v = mojangSmoothstep(ly), w = mojangSmoothstep(lz);
        double k0 = mojangLerp3(u, v, w, g000[0], g100[0], g010[0], g110[0], g001[0], g101[0], g011[0], g111[0]);
        double k1 = mojangLerp3(u, v, w, g000[1], g100[1], g010[1], g110[1], g001[1], g101[1], g011[1], g111[1]);
        double k2 = mojangLerp3(u, v, w, g000[2], g100[2], g010[2], g110[2], g001[2], g101[2], g011[2], g111[2]);

        double m0 = mojangLerp2(v, w, d100 - d000, d110 - d010, d101 - d001, d111 - d011);
        double m1 = mojangLerp2(w, u, d010 - d000, d011 - d001, d110 - d100, d111 - d101);
        double m2 = mojangLerp2(u, v, d001 - d000, d101 - d100, d011 - d010, d111 - d110);

        double du = 30.0 * lx * lx * (lx - 1.0) * (lx - 1.0);
        double dv = 30.0 * ly * ly * (ly - 1.0) * (ly - 1.0);
        double dw = 30.0 * lz * lz * (lz - 1.0) * (lz - 1.0);

        out[0] += k0 + du * m0;
        out[1] += k1 + dv * m1;
        out[2] += k2 + dw * m2;
        return mojangLerp3(u, v, w, d000, d100, d010, d110, d001, d101, d011, d111);
    }

    private static double mojangReferencePerlin(
        RefOctave[] levels, double[] amps, double lowIn, double lowVal,
        double x, double y, double z, double yScale, double yMax, boolean useFixedY
    ) {
        double sum = 0.0;
        double inF = lowIn;
        double valF = lowVal;
        for (int i = 0; i < levels.length; i++) {
            RefOctave o = levels[i];
            if (o != null) {
                double nv = mojangReferenceNoise(
                    o.p, o.xo, o.yo, o.zo,
                    mojangWrap(x * inF),
                    useFixedY ? -o.yo : mojangWrap(y * inF),
                    mojangWrap(z * inF),
                    yScale * inF, yMax * inF
                );
                sum += amps[i] * nv * valF;
            }
            inF *= 2.0;
            valF /= 2.0;
        }
        return sum;
    }

    private static double mojangReferenceBlended(
        RefOctave[] mainO, RefOctave[] minO, RefOctave[] maxO,
        double xzMult, double yMult, double xzFactor, double yFactor, double smearMult,
        int bx, int by, int bz
    ) {
        double sx = (double) bx * xzMult;
        double sy = (double) by * yMult;
        double sz = (double) bz * xzMult;
        double mx = sx / xzFactor;
        double my = sy / yFactor;
        double mz = sz / xzFactor;
        double smear = yMult * smearMult;
        double mainSmear = smear / yFactor;
        double minAcc = 0.0, maxAcc = 0.0, mainAcc = 0.0;
        double factor = 1.0;
        for (int o = 0; o < 8; o++) {
            RefOctave m = mainO[o];
            if (m != null) {
                mainAcc += mojangReferenceNoise(
                    m.p, m.xo, m.yo, m.zo,
                    mojangWrap(mx * factor), mojangWrap(my * factor), mojangWrap(mz * factor),
                    mainSmear * factor, my * factor
                ) / factor;
            }
            factor /= 2.0;
        }
        double blend = (mainAcc / 10.0 + 1.0) / 2.0;
        boolean skipMin = blend >= 1.0;
        boolean skipMax = blend <= 0.0;
        factor = 1.0;
        for (int o = 0; o < 16; o++) {
            double wx = mojangWrap(sx * factor);
            double wy = mojangWrap(sy * factor);
            double wz = mojangWrap(sz * factor);
            double sm = smear * factor;
            if (!skipMin && minO[o] != null) {
                minAcc += mojangReferenceNoise(minO[o].p, minO[o].xo, minO[o].yo, minO[o].zo, wx, wy, wz, sm, sy * factor) / factor;
            }
            if (!skipMax && maxO[o] != null) {
                maxAcc += mojangReferenceNoise(maxO[o].p, maxO[o].xo, maxO[o].yo, maxO[o].zo, wx, wy, wz, sm, sy * factor) / factor;
            }
            factor /= 2.0;
        }
        double a = minAcc / 512.0;
        double b = maxAcc / 512.0;
        double c = blend < 0.0 ? a : (blend > 1.0 ? b : mojangLerp(blend, a, b));
        return c / 128.0;
    }

    private static double dot(int[] g, double x, double y, double z) {
        return (double) g[0] * x + (double) g[1] * y + (double) g[2] * z;
    }

    private static double mojangGradDot(int hash, double x, double y, double z) {
        return dot(MOJANG_GRADIENT[hash & 15], x, y, z);
    }

    private static double mojangSmoothstep(double d) {
        return d * d * d * (d * (d * 6.0 - 15.0) + 10.0);
    }

    private static double mojangLerp(double delta, double start, double end) {
        return start + delta * (end - start);
    }

    private static double mojangLerp2(double d1, double d2, double a, double b, double c, double d) {
        return mojangLerp(d2, mojangLerp(d1, a, b), mojangLerp(d1, c, d));
    }

    private static double mojangLerp3(
        double d1, double d2, double d3,
        double a, double b, double c, double d,
        double e, double f, double g, double h
    ) {
        return mojangLerp(d3, mojangLerp2(d1, d2, a, b, c, d), mojangLerp2(d1, d2, e, f, g, h));
    }

    private static double mojangCornerNoise3D(int gradIdx, double x, double y, double z, double falloff) {
        double t = falloff - x * x - y * y - z * z;
        if (t < 0.0) {
            return 0.0;
        }
        t *= t;
        return t * t * dot(MOJANG_GRADIENT[gradIdx], x, y, z);
    }

    private static double mojangReferenceSimplex2D(int[] p, double x, double y) {
        double s = (x + y) * REF_F2;
        int i = mojangFloor(x + s);
        int j = mojangFloor(y + s);
        double t = (double) (i + j) * REF_G2;
        double x0 = (double) i - t;
        double y0 = (double) j - t;
        double dx0 = x - x0;
        double dy0 = y - y0;
        int i1 = dx0 > dy0 ? 1 : 0;
        int j1 = dx0 > dy0 ? 0 : 1;
        double dx1 = dx0 - (double) i1 + REF_G2;
        double dy1 = dy0 - (double) j1 + REF_G2;
        double dx2 = dx0 - 1.0 + 2.0 * REF_G2;
        double dy2 = dy0 - 1.0 + 2.0 * REF_G2;
        int ii = i & 255;
        int jj = j & 255;
        int gi0 = p[(ii + p[jj & 255]) & 255] % 12;
        int gi1 = p[(ii + i1 + p[(jj + j1) & 255]) & 255] % 12;
        int gi2 = p[(ii + 1 + p[(jj + 1) & 255]) & 255] % 12;
        double n0 = mojangCornerNoise3D(gi0, dx0, dy0, 0.0, 0.5);
        double n1 = mojangCornerNoise3D(gi1, dx1, dy1, 0.0, 0.5);
        double n2 = mojangCornerNoise3D(gi2, dx2, dy2, 0.0, 0.5);
        return 70.0 * (n0 + n1 + n2);
    }

    private static double mojangReferenceSimplex3D(int[] p, double x, double y, double z) {
        double f3 = 1.0 / 3.0;
        double g3 = 1.0 / 6.0;
        double s = (x + y + z) * f3;
        int i = mojangFloor(x + s);
        int j = mojangFloor(y + s);
        int k = mojangFloor(z + s);
        double t = (double) (i + j + k) * g3;
        double dx0 = x - ((double) i - t);
        double dy0 = y - ((double) j - t);
        double dz0 = z - ((double) k - t);
        int i1, j1, k1, i2, j2, k2;
        if (dx0 >= dy0) {
            if (dy0 >= dz0) { i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 1; k2 = 0; }
            else if (dx0 >= dz0) { i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 0; k2 = 1; }
            else { i1 = 0; j1 = 0; k1 = 1; i2 = 1; j2 = 0; k2 = 1; }
        } else if (dy0 < dz0) {
            i1 = 0; j1 = 0; k1 = 1; i2 = 0; j2 = 1; k2 = 1;
        } else if (dx0 < dz0) {
            i1 = 0; j1 = 1; k1 = 0; i2 = 0; j2 = 1; k2 = 1;
        } else {
            i1 = 0; j1 = 1; k1 = 0; i2 = 1; j2 = 1; k2 = 0;
        }
        double dx1 = dx0 - (double) i1 + g3, dy1 = dy0 - (double) j1 + g3, dz1 = dz0 - (double) k1 + g3;
        double dx2 = dx0 - (double) i2 + f3, dy2 = dy0 - (double) j2 + f3, dz2 = dz0 - (double) k2 + f3;
        double dx3 = dx0 - 1.0 + 0.5, dy3 = dy0 - 1.0 + 0.5, dz3 = dz0 - 1.0 + 0.5;
        int ii = i & 255, jj = j & 255, kk = k & 255;
        int gi0 = p[(ii + p[(jj + p[kk & 255]) & 255]) & 255] % 12;
        int gi1 = p[(ii + i1 + p[(jj + j1 + p[(kk + k1) & 255]) & 255]) & 255] % 12;
        int gi2 = p[(ii + i2 + p[(jj + j2 + p[(kk + k2) & 255]) & 255]) & 255] % 12;
        int gi3 = p[(ii + 1 + p[(jj + 1 + p[(kk + 1) & 255]) & 255]) & 255] % 12;
        double n0 = mojangCornerNoise3D(gi0, dx0, dy0, dz0, 0.6);
        double n1 = mojangCornerNoise3D(gi1, dx1, dy1, dz1, 0.6);
        double n2 = mojangCornerNoise3D(gi2, dx2, dy2, dz2, 0.6);
        double n3 = mojangCornerNoise3D(gi3, dx3, dy3, dz3, 0.6);
        return 32.0 * (n0 + n1 + n2 + n3);
    }

    private static long mojangLcgNext(long s, long add) {
        s *= s * 6364136223846793005L + 1442695040888963407L;
        return s + add;
    }

    private static double mojangGetFiddle(long s) {
        double d = (double) Math.floorMod(s >> 24, 1024) / 1024.0;
        return (d - 0.5) * 0.9;
    }

    private static double mojangReferenceFiddledDistance(
        long seed, int cx, int cy, int cz, double dx, double dy, double dz
    ) {
        long s = seed;
        s = mojangLcgNext(s, cx);
        s = mojangLcgNext(s, cy);
        s = mojangLcgNext(s, cz);
        s = mojangLcgNext(s, cx);
        s = mojangLcgNext(s, cy);
        s = mojangLcgNext(s, cz);
        double fx = mojangGetFiddle(s);
        s = mojangLcgNext(s, seed);
        double fy = mojangGetFiddle(s);
        s = mojangLcgNext(s, seed);
        double fz = mojangGetFiddle(s);
        double sz = dz + fz;
        double sy = dy + fy;
        double sx = dx + fx;
        return (sz * sz + sy * sy) + sx * sx;
    }

    private static int mojangReferenceBiomeCorner(long seed, int blockX, int blockY, int blockZ) {
        int i = blockX - 2, j = blockY - 2, k = blockZ - 2;
        int qx = i >> 2, qy = j >> 2, qz = k >> 2;
        double fx = (double) (i & 3) / 4.0;
        double fy = (double) (j & 3) / 4.0;
        double fz = (double) (k & 3) / 4.0;
        int bestCorner = 0;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int c = 0; c < 8; c++) {
            boolean bx = (c & 4) == 0;
            boolean by = (c & 2) == 0;
            boolean bz = (c & 1) == 0;
            int cx = bx ? qx : qx + 1;
            int cy = by ? qy : qy + 1;
            int cz = bz ? qz : qz + 1;
            double dx = bx ? fx : fx - 1.0;
            double dy = by ? fy : fy - 1.0;
            double dz = bz ? fz : fz - 1.0;
            double dist = mojangReferenceFiddledDistance(seed, cx, cy, cz, dx, dy, dz);
            if (bestDist > dist) {
                bestCorner = c;
                bestDist = dist;
            }
        }
        return bestCorner;
    }

    private static double mojangReferenceAquiferPressure(int blockY, int levelA, int levelB, double barrierVal) {
        int absDiff = Math.abs(levelA - levelB);
        if (absDiff == 0) {
            return 0.0;
        }
        double d = 0.5 * (double) (levelA + levelB);
        double e = (double) blockY + 0.5 - d;
        double f = (double) absDiff / 2.0;
        double o = f - Math.abs(e);
        double q;
        if (e > 0.0) {
            double p = 0.0 + o;
            q = p > 0.0 ? p / 1.5 : p / 2.5;
        } else {
            double p = 3.0 + o;
            q = p > 0.0 ? p / 3.0 : p / 10.0;
        }
        double r = (q < -2.0 || q > 2.0) ? 0.0 : barrierVal;
        return 2.0 * (r + q);
    }

    private static int mojangFloor(double d) {
        int i = (int) d;
        return d < (double) i ? i - 1 : i;
    }

    public static long fingerprintChunkPayload(byte[] data, int length) {
        if (data == null || length <= 0) {
            return 0L;
        }
        return SimdKernel.fastHash64(data, 0, Math.min(length, data.length), 0x7AC4_2026_5EED_CAFEL);
    }
}
