package dev.tachyoncore.engine.nativeaccel;

/**
 * Tier-2/3 Pure-Java HotSpot C2 Superword Auto-Vectorizable Kernels.
 * Guarantees 100% mathematical parity with Tier-1 Rust AVX2/FMA/BMI2 kernels across
 * all operating systems and CPU architectures (x86_64, ARM64, macOS, Linux, Windows).
 */
public final class JavaSuperwordKernel {
    private static final long MORTON_BIAS = 1L << 20;
    private static final long MORTON_MASK_21 = (1L << 21) - 1L;
    private static final double WRAP_PERIOD = 3.3554432E7; // 2^25
    private static final double WRAP_HALF_PERIOD = 1.6777216E7; // 2^24
    private static final double WRAP_INV_PERIOD = 1.0 / 3.3554432E7; // 2^-25 exact IEEE-754 exponent shift
    private static final double SIMPLEX_SQRT_3 = Math.sqrt(3.0);
    private static final double SIMPLEX_F2 = 0.5 * (SIMPLEX_SQRT_3 - 1.0);
    private static final double SIMPLEX_G2 = (3.0 - SIMPLEX_SQRT_3) / 6.0;
    private static final double SIMPLEX_F3 = 1.0 / 3.0;
    private static final double SIMPLEX_G3 = 1.0 / 6.0;
    private static final double INV_1024 = 1.0 / 1024.0; // Exact 2^-10 IEEE-754 exponent shift

    // Flat L1-cache-resident Mojang SimplexNoise.GRADIENT[16] components (zero 2D int[][] derefs)
    private static final double[] FLAT_GRAD_X = {
         1, -1,  1, -1,  1, -1,  1, -1,  0,  0,  0,  0,  1,  0, -1,  0
    };
    private static final double[] FLAT_GRAD_Y = {
         1,  1, -1, -1,  0,  0,  0,  0,  1, -1,  1, -1,  1, -1,  1, -1
    };
    private static final double[] FLAT_GRAD_Z = {
         0,  0,  0,  0,  1,  1, -1, -1,  1,  1, -1, -1,  0,  1,  0, -1
    };
    private static final int[] MOD12_256 = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            MOD12_256[i] = i % 12;
        }
    }

    private JavaSuperwordKernel() {}

    public static long splitBy3(long v) {
        long x = v & MORTON_MASK_21;
        x = (x | (x << 32)) & 0x001F00000000FFFFL;
        x = (x | (x << 16)) & 0x001F0000FF0000FFL;
        x = (x | (x << 8)) & 0x100F00F00F00F00FL;
        x = (x | (x << 4)) & 0x10C30C30C30C30C3L;
        x = (x | (x << 2)) & 0x1249249249249249L;
        return x;
    }

    public static long morton3D(int x, int y, int z) {
        long ux = (x + MORTON_BIAS) & MORTON_MASK_21;
        long uy = (y + MORTON_BIAS) & MORTON_MASK_21;
        long uz = (z + MORTON_BIAS) & MORTON_MASK_21;
        return splitBy3(ux) | (splitBy3(uy) << 1) | (splitBy3(uz) << 2);
    }

    public static void batchMorton3D(int[] xs, int[] ys, int[] zs, long[] outKeys, int count) {
        for (int i = 0; i < count; i++) {
            outKeys[i] = morton3D(xs[i], ys[i], zs[i]);
        }
    }

    public static int batchAabbBroadphase(
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        int[] origIndices,
        int count,
        int maxPairsPerEntity,
        int[] outPairs,
        int maxTotalPairs
    ) {
        if (count <= 1 || maxPairsPerEntity <= 0 || maxTotalPairs <= 0) {
            return 0;
        }
        int totalPairs = 0;
        int[] counts = new int[count];

        for (int i = 0; i < count; i++) {
            if (totalPairs >= maxTotalPairs) {
                break;
            }
            if (counts[i] >= maxPairsPerEntity) {
                continue;
            }
            float ix0 = minX[i];
            float iy0 = minY[i];
            float iz0 = minZ[i];
            float ix1 = maxX[i];
            float iy1 = maxY[i];
            float iz1 = maxZ[i];
            int idI = origIndices[i];

            for (int j = i + 1; j < count; j++) {
                if (minX[j] > ix1) {
                    break; // Sweep-and-Prune early exit
                }
                if (counts[i] >= maxPairsPerEntity || totalPairs >= maxTotalPairs) {
                    break;
                }
                if (maxX[j] >= ix0
                    && minY[j] <= iy1
                    && maxY[j] >= iy0
                    && minZ[j] <= iz1
                    && maxZ[j] >= iz0
                    && counts[j] < maxPairsPerEntity) {
                    int base = totalPairs << 1;
                    outPairs[base] = idI;
                    outPairs[base + 1] = origIndices[j];
                    totalPairs++;
                    counts[i]++;
                    counts[j]++;
                }
            }
        }
        return totalPairs;
    }

    /**
     * Exact Mojang SimplexNoise.GRADIENT dot product without 2D int[][] heap dereferences.
     */
    public static double mojangGradDot(int hash, double x, double y, double z) {
        return switch (hash & 15) {
            case 0, 12 -> x + y;
            case 1, 14 -> -x + y;
            case 2 -> x - y;
            case 3 -> -x - y;
            case 4 -> x + z;
            case 5 -> -x + z;
            case 6 -> x - z;
            case 7 -> -x - z;
            case 8 -> y + z;
            case 9, 13 -> -y + z;
            case 10 -> y - z;
            default -> -y - z; // 11, 15
        };
    }

    public static double improvedNoiseSingle(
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
        return improvedNoiseSingleAtOffset(perm512, 0, xo, yo, zo, x, y, z, yScale, yMax);
    }

    public static double improvedNoiseSingleAtOffset(
        int[] flatPerm,
        int offset,
        double xo,
        double yo,
        double zo,
        double x,
        double y,
        double z,
        double yScale,
        double yMax
    ) {
        double dx = x + xo;
        double dy = y + yo;
        double dz = z + zo;
        int ix = fastFloor(dx);
        int iy = fastFloor(dy);
        int iz = fastFloor(dz);
        double fx = dx - ix;
        double fy = dy - iy;
        double fz = dz - iz;

        double yOffset;
        if (yScale != 0.0) {
            double clampedY = (yMax >= 0.0 && yMax < fy) ? yMax : fy;
            // Exact Mojang ImprovedNoise.SHIFT_UP_EPSILON is float 1.0E-7F promoted to double!
            yOffset = fastFloor(clampedY / yScale + (double) 1.0E-7F) * yScale;
        } else {
            yOffset = 0.0;
        }
        return sampleAndLerpAtOffset(flatPerm, offset, ix, iy, iz, fx, fy - yOffset, fz, fy);
    }

    public static double sampleAndLerp(
        int[] perm512,
        int ix,
        int iy,
        int iz,
        double fx,
        double fySmear,
        double fz,
        double fyFade
    ) {
        return sampleAndLerpAtOffset(perm512, 0, ix, iy, iz, fx, fySmear, fz, fyFade);
    }

    public static double sampleAndLerpAtOffset(
        int[] flatPerm,
        int offset,
        int ix,
        int iy,
        int iz,
        double fx,
        double fySmear,
        double fz,
        double fyFade
    ) {
        int px = ix & 255;
        int py = iy & 255;
        int pz = iz & 255;

        int a = flatPerm[offset + px];
        int b = flatPerm[offset + px + 1];
        int aa = flatPerm[offset + a + py];
        int ab = flatPerm[offset + a + py + 1];
        int ba = flatPerm[offset + b + py];
        int bb = flatPerm[offset + b + py + 1];

        double fx1 = fx - 1.0;
        double fy1 = fySmear - 1.0;
        double fz1 = fz - 1.0;

        double g000 = mojangGradDot(flatPerm[offset + aa + pz], fx, fySmear, fz);
        double g100 = mojangGradDot(flatPerm[offset + ba + pz], fx1, fySmear, fz);
        double g010 = mojangGradDot(flatPerm[offset + ab + pz], fx, fy1, fz);
        double g110 = mojangGradDot(flatPerm[offset + bb + pz], fx1, fy1, fz);
        double g001 = mojangGradDot(flatPerm[offset + aa + pz + 1], fx, fySmear, fz1);
        double g101 = mojangGradDot(flatPerm[offset + ba + pz + 1], fx1, fySmear, fz1);
        double g011 = mojangGradDot(flatPerm[offset + ab + pz + 1], fx, fy1, fz1);
        double g111 = mojangGradDot(flatPerm[offset + bb + pz + 1], fx1, fy1, fz1);

        // 0.0-ULP Bit-Exact Mojang Mth.smoothstep & Mth.lerp3 IEEE-754 evaluation order:
        double u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
        double v = fyFade * fyFade * fyFade * (fyFade * (fyFade * 6.0 - 15.0) + 10.0);
        double w = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);

        double x00 = g000 + u * (g100 - g000);
        double x10 = g010 + u * (g110 - g010);
        double x01 = g001 + u * (g101 - g001);
        double x11 = g011 + u * (g111 - g011);

        double y0 = x00 + v * (x10 - x00);
        double y1 = x01 + v * (x11 - x01);
        return y0 + w * (y1 - y0);
    }

    /**
     * 0.0-ULP Bit-Exact Mojang PerlinNoise.wrap(double) eliminating 14-cycle ddiv on normal coordinates.
     */
    public static double fastWrap(double value) {
        if (value > -WRAP_HALF_PERIOD && value < WRAP_HALF_PERIOD) {
            return value;
        }
        double scaled = value * WRAP_INV_PERIOD + 0.5;
        long lf = (long) scaled;
        if (scaled < (double) lf) {
            lf -= 1L;
        }
        return value - (double) lf * WRAP_PERIOD;
    }

    private static double lerp2Exact(double d1, double d2, double a, double b, double c, double d) {
        double p = a + d1 * (b - a);
        double q = c + d1 * (d - c);
        return p + d2 * (q - p);
    }

    private static double lerp3Exact(
        double d1, double d2, double d3,
        double a, double b, double c, double d,
        double e, double f, double g, double h
    ) {
        double y0 = lerp2Exact(d1, d2, a, b, c, d);
        double y1 = lerp2Exact(d1, d2, e, f, g, h);
        return y0 + d3 * (y1 - y0);
    }

    /**
     * 0.0-ULP Bit-Exact Mojang ImprovedNoise.noiseWithDerivative eliminating 48 2D int[][] derefs.
     */
    public static double improvedNoiseWithDerivative(
        int[] perm512,
        double xo,
        double yo,
        double zo,
        double x,
        double y,
        double z,
        double[] derivativeOut
    ) {
        double dx = x + xo;
        double dy = y + yo;
        double dz = z + zo;
        int ix = fastFloor(dx);
        int iy = fastFloor(dy);
        int iz = fastFloor(dz);
        double fx = dx - ix;
        double fy = dy - iy;
        double fz = dz - iz;

        int px = ix & 255;
        int py = iy & 255;
        int pz = iz & 255;

        int a = perm512[px];
        int b = perm512[px + 1];
        int aa = perm512[a + py];
        int ab = perm512[a + py + 1];
        int ba = perm512[b + py];
        int bb = perm512[b + py + 1];

        int h000 = perm512[aa + pz] & 15;
        int h100 = perm512[ba + pz] & 15;
        int h010 = perm512[ab + pz] & 15;
        int h110 = perm512[bb + pz] & 15;
        int h001 = perm512[aa + pz + 1] & 15;
        int h101 = perm512[ba + pz + 1] & 15;
        int h011 = perm512[ab + pz + 1] & 15;
        int h111 = perm512[bb + pz + 1] & 15;

        double fx1 = fx - 1.0;
        double fy1 = fy - 1.0;
        double fz1 = fz - 1.0;

        double gx000 = FLAT_GRAD_X[h000], gy000 = FLAT_GRAD_Y[h000], gz000 = FLAT_GRAD_Z[h000];
        double gx100 = FLAT_GRAD_X[h100], gy100 = FLAT_GRAD_Y[h100], gz100 = FLAT_GRAD_Z[h100];
        double gx010 = FLAT_GRAD_X[h010], gy010 = FLAT_GRAD_Y[h010], gz010 = FLAT_GRAD_Z[h010];
        double gx110 = FLAT_GRAD_X[h110], gy110 = FLAT_GRAD_Y[h110], gz110 = FLAT_GRAD_Z[h110];
        double gx001 = FLAT_GRAD_X[h001], gy001 = FLAT_GRAD_Y[h001], gz001 = FLAT_GRAD_Z[h001];
        double gx101 = FLAT_GRAD_X[h101], gy101 = FLAT_GRAD_Y[h101], gz101 = FLAT_GRAD_Z[h101];
        double gx011 = FLAT_GRAD_X[h011], gy011 = FLAT_GRAD_Y[h011], gz011 = FLAT_GRAD_Z[h011];
        double gx111 = FLAT_GRAD_X[h111], gy111 = FLAT_GRAD_Y[h111], gz111 = FLAT_GRAD_Z[h111];

        double d000 = (gx000 * fx + gy000 * fy) + gz000 * fz;
        double d100 = (gx100 * fx1 + gy100 * fy) + gz100 * fz;
        double d010 = (gx010 * fx + gy010 * fy1) + gz010 * fz;
        double d110 = (gx110 * fx1 + gy110 * fy1) + gz110 * fz;
        double d001 = (gx001 * fx + gy001 * fy) + gz001 * fz1;
        double d101 = (gx101 * fx1 + gy101 * fy) + gz101 * fz1;
        double d011 = (gx011 * fx + gy011 * fy1) + gz011 * fz1;
        double d111 = (gx111 * fx1 + gy111 * fy1) + gz111 * fz1;

        double u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
        double v = fy * fy * fy * (fy * (fy * 6.0 - 15.0) + 10.0);
        double w = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);

        double k0 = lerp3Exact(u, v, w, gx000, gx100, gx010, gx110, gx001, gx101, gx011, gx111);
        double k1 = lerp3Exact(u, v, w, gy000, gy100, gy010, gy110, gy001, gy101, gy011, gy111);
        double k2 = lerp3Exact(u, v, w, gz000, gz100, gz010, gz110, gz001, gz101, gz011, gz111);

        double m0 = lerp2Exact(v, w, d100 - d000, d110 - d010, d101 - d001, d111 - d011);
        double m1 = lerp2Exact(w, u, d010 - d000, d011 - d001, d110 - d100, d111 - d101);
        double m2 = lerp2Exact(u, v, d001 - d000, d101 - d100, d011 - d010, d111 - d110);

        double du = 30.0 * fx * fx * (fx - 1.0) * (fx - 1.0);
        double dv = 30.0 * fy * fy * (fy - 1.0) * (fy - 1.0);
        double dw = 30.0 * fz * fz * (fz - 1.0) * (fz - 1.0);

        derivativeOut[0] += k0 + du * m0;
        derivativeOut[1] += k1 + dv * m1;
        derivativeOut[2] += k2 + dw * m2;

        return lerp3Exact(u, v, w, d000, d100, d010, d110, d001, d101, d011, d111);
    }

    /**
     * 0.0-ULP Bit-Exact Mojang PerlinNoise.getValue(DDDDDZ)D over compact non-null baked octaves.
     */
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
        double sum = 0.0;
        for (int k = 0; k < octaveCount; k++) {
            double inFactor = inputFactors[k];
            double wx = fastWrap(x * inFactor);
            double wy = useFixedY ? -yos[k] : fastWrap(y * inFactor);
            double wz = fastWrap(z * inFactor);
            double nv = improvedNoiseSingleAtOffset(
                flatPerm512, k << 9, xos[k], yos[k], zos[k],
                wx, wy, wz, yScale * inFactor, yMax * inFactor
            );
            sum += amplitudes[k] * nv * valueFactors[k];
        }
        return sum;
    }

    /**
     * 0.0-ULP Bit-Exact Mojang BlendedNoise.compute(FunctionContext) eliminating 72 ddiv wraps,
     * 40 virtual getOctaveNoise calls, and dead-branch coordinate wraps.
     */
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
        double sx = (double) blockX * xzMult;
        double sy = (double) blockY * yMult;
        double sz = (double) blockZ * xzMult;
        double mx = sx / xzFactor;
        double my = sy / yFactor;
        double mz = sz / xzFactor;
        double smear = yMult * smearMult;
        double mainSmear = smear / yFactor;

        double mainAcc = 0.0;
        double factor = 1.0;
        double invFactor = 1.0;
        for (int o = 0; o < 8; o++) {
            if (((mainMask >>> o) & 1) != 0) {
                double nv = improvedNoiseSingleAtOffset(
                    mainPerm, o << 9, mainXo[o], mainYo[o], mainZo[o],
                    fastWrap(mx * factor),
                    fastWrap(my * factor),
                    fastWrap(mz * factor),
                    mainSmear * factor,
                    my * factor
                );
                mainAcc += nv * invFactor;
            }
            factor *= 0.5;
            invFactor *= 2.0;
        }

        double blend = (mainAcc / 10.0 + 1.0) * 0.5;
        boolean skipMin = blend >= 1.0;
        boolean skipMax = blend <= 0.0;

        double minAcc = 0.0;
        double maxAcc = 0.0;
        factor = 1.0;
        invFactor = 1.0;
        for (int o = 0; o < 16; o++) {
            boolean doMin = !skipMin && (((minMask >>> o) & 1) != 0);
            boolean doMax = !skipMax && (((maxMask >>> o) & 1) != 0);
            if (doMin || doMax) {
                double wx = fastWrap(sx * factor);
                double wy = fastWrap(sy * factor);
                double wz = fastWrap(sz * factor);
                double sm = smear * factor;
                double yMaxArg = sy * factor;
                if (doMin) {
                    minAcc += improvedNoiseSingleAtOffset(
                        minPerm, o << 9, minXo[o], minYo[o], minZo[o],
                        wx, wy, wz, sm, yMaxArg
                    ) * invFactor;
                }
                if (doMax) {
                    maxAcc += improvedNoiseSingleAtOffset(
                        maxPerm, o << 9, maxXo[o], maxYo[o], maxZo[o],
                        wx, wy, wz, sm, yMaxArg
                    ) * invFactor;
                }
            }
            factor *= 0.5;
            invFactor *= 2.0;
        }

        double minScaled = minAcc * (1.0 / 512.0);
        double maxScaled = maxAcc * (1.0 / 512.0);
        double blended;
        if (blend < 0.0) {
            blended = minScaled;
        } else if (blend > 1.0) {
            blended = maxScaled;
        } else {
            blended = minScaled + blend * (maxScaled - minScaled);
        }
        return blended * (1.0 / 128.0);
    }

    /**
     * Thread-local scratch arrays for octave-outer {@link #evalBakedBlendedColumn} (grows dynamically if len > 64).
     */
    private static final class BlendedColumnScratch {
        double[] mainAcc = new double[64];
        double[] minAcc = new double[64];
        double[] maxAcc = new double[64];
        double[] blend = new double[64];

        void ensureCapacity(int len) {
            if (mainAcc.length < len) {
                int cap = Math.max(len, mainAcc.length << 1);
                mainAcc = new double[cap];
                minAcc = new double[cap];
                maxAcc = new double[cap];
                blend = new double[cap];
            }
        }
    }

    private static final ThreadLocal<BlendedColumnScratch> BLENDED_COL_SCRATCH =
        ThreadLocal.withInitial(BlendedColumnScratch::new);

    /**
     * 0.0-ULP Bit-Exact Mojang ImprovedNoise over compact {@code byte[512]} perm tables
     * (40 octaves = 20 KB < L1D cache), masking every load with {@code & 0xFF} ({@code BL-20}).
     */
    public static double improvedNoiseSingleAtOffsetBytes(
        byte[] flatPerm,
        int offset,
        double xo,
        double yo,
        double zo,
        double x,
        double y,
        double z,
        double yScale,
        double yMax
    ) {
        double dx = x + xo;
        double dy = y + yo;
        double dz = z + zo;
        int ix = fastFloor(dx);
        int iy = fastFloor(dy);
        int iz = fastFloor(dz);
        double fx = dx - ix;
        double fy = dy - iy;
        double fz = dz - iz;

        double yOffset;
        if (yScale != 0.0) {
            double clampedY = (yMax >= 0.0 && yMax < fy) ? yMax : fy;
            yOffset = fastFloor(clampedY / yScale + (double) 1.0E-7F) * yScale;
        } else {
            yOffset = 0.0;
        }
        double fySmear = fy - yOffset;

        int px = ix & 255;
        int py = iy & 255;
        int pz = iz & 255;

        int a = flatPerm[offset + px] & 0xFF;
        int b = flatPerm[offset + px + 1] & 0xFF;
        int aa = flatPerm[offset + a + py] & 0xFF;
        int ab = flatPerm[offset + a + py + 1] & 0xFF;
        int ba = flatPerm[offset + b + py] & 0xFF;
        int bb = flatPerm[offset + b + py + 1] & 0xFF;

        double fx1 = fx - 1.0;
        double fy1 = fySmear - 1.0;
        double fz1 = fz - 1.0;

        double g000 = mojangGradDot(flatPerm[offset + aa + pz] & 0xFF, fx, fySmear, fz);
        double g100 = mojangGradDot(flatPerm[offset + ba + pz] & 0xFF, fx1, fySmear, fz);
        double g010 = mojangGradDot(flatPerm[offset + ab + pz] & 0xFF, fx, fy1, fz);
        double g110 = mojangGradDot(flatPerm[offset + bb + pz] & 0xFF, fx1, fy1, fz);
        double g001 = mojangGradDot(flatPerm[offset + aa + pz + 1] & 0xFF, fx, fySmear, fz1);
        double g101 = mojangGradDot(flatPerm[offset + ba + pz + 1] & 0xFF, fx1, fySmear, fz1);
        double g011 = mojangGradDot(flatPerm[offset + ab + pz + 1] & 0xFF, fx, fy1, fz1);
        double g111 = mojangGradDot(flatPerm[offset + bb + pz + 1] & 0xFF, fx1, fy1, fz1);

        double u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
        double v = fy * fy * fy * (fy * (fy * 6.0 - 15.0) + 10.0);
        double w = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);

        double x00 = g000 + u * (g100 - g000);
        double x10 = g010 + u * (g110 - g010);
        double x01 = g001 + u * (g101 - g001);
        double x11 = g011 + u * (g111 - g011);

        double y0 = x00 + v * (x10 - x00);
        double y1 = x01 + v * (x11 - x01);
        return y0 + w * (y1 - y0);
    }

    /**
     * 0.0-ULP Bit-Exact Mojang BlendedNoise.compute over compact {@code byte[512]} perm tables (TRIZ #5).
     */
    public static double evalBakedBlendedBytes(
        int mainMask,
        byte[] mainPerm,
        double[] mainXo,
        double[] mainYo,
        double[] mainZo,
        int minMask,
        byte[] minPerm,
        double[] minXo,
        double[] minYo,
        double[] minZo,
        int maxMask,
        byte[] maxPerm,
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
        double sx = (double) blockX * xzMult;
        double sy = (double) blockY * yMult;
        double sz = (double) blockZ * xzMult;
        double mx = sx / xzFactor;
        double my = sy / yFactor;
        double mz = sz / xzFactor;
        double smear = yMult * smearMult;
        double mainSmear = smear / yFactor;

        double mainAcc = 0.0;
        double factor = 1.0;
        double invFactor = 1.0;
        for (int o = 0; o < 8; o++) {
            if (((mainMask >>> o) & 1) != 0) {
                double nv = improvedNoiseSingleAtOffsetBytes(
                    mainPerm, o << 9, mainXo[o], mainYo[o], mainZo[o],
                    fastWrap(mx * factor),
                    fastWrap(my * factor),
                    fastWrap(mz * factor),
                    mainSmear * factor,
                    my * factor
                );
                mainAcc += nv * invFactor;
            }
            factor *= 0.5;
            invFactor *= 2.0;
        }

        double blend = (mainAcc / 10.0 + 1.0) * 0.5;
        boolean skipMin = blend >= 1.0;
        boolean skipMax = blend <= 0.0;

        double minAcc = 0.0;
        double maxAcc = 0.0;
        factor = 1.0;
        invFactor = 1.0;
        for (int o = 0; o < 16; o++) {
            boolean doMin = !skipMin && (((minMask >>> o) & 1) != 0);
            boolean doMax = !skipMax && (((maxMask >>> o) & 1) != 0);
            if (doMin || doMax) {
                double wx = fastWrap(sx * factor);
                double wy = fastWrap(sy * factor);
                double wz = fastWrap(sz * factor);
                double sm = smear * factor;
                double yMaxArg = sy * factor;
                if (doMin) {
                    minAcc += improvedNoiseSingleAtOffsetBytes(
                        minPerm, o << 9, minXo[o], minYo[o], minZo[o],
                        wx, wy, wz, sm, yMaxArg
                    ) * invFactor;
                }
                if (doMax) {
                    maxAcc += improvedNoiseSingleAtOffsetBytes(
                        maxPerm, o << 9, maxXo[o], maxYo[o], maxZo[o],
                        wx, wy, wz, sm, yMaxArg
                    ) * invFactor;
                }
            }
            factor *= 0.5;
            invFactor *= 2.0;
        }

        double minScaled = minAcc * (1.0 / 512.0);
        double maxScaled = maxAcc * (1.0 / 512.0);
        double blended;
        if (blend < 0.0) {
            blended = minScaled;
        } else if (blend > 1.0) {
            blended = maxScaled;
        } else {
            blended = minScaled + blend * (maxScaled - minScaled);
        }
        return blended * (1.0 / 128.0);
    }

    /**
     * TRIZ #5: 0.0-ULP Loop-Inverted Octave-Outer BlendedNoise Column Evaluator ({@code blockX, blockZ} constant
     * across {@code len} Y samples). Hoists XZ wraps, floors, smoothsteps, and {@code perm[px]} ONCE per octave
     * and streams each 512-byte octave table hot inside L1D cache while preserving exact IEEE-754 bit order.
     */
    public static void evalBakedBlendedColumn(
        int mainMask,
        byte[] mainPerm,
        double[] mainXo,
        double[] mainYo,
        double[] mainZo,
        int minMask,
        byte[] minPerm,
        double[] minXo,
        double[] minYo,
        double[] minZo,
        int maxMask,
        byte[] maxPerm,
        double[] maxXo,
        double[] maxYo,
        double[] maxZo,
        double xzMult,
        double yMult,
        double xzFactor,
        double yFactor,
        double smearMult,
        int blockX,
        int[] blockYs,
        int blockZ,
        int len,
        double[] out
    ) {
        if (len <= 0) {
            return;
        }
        BlendedColumnScratch scratch = BLENDED_COL_SCRATCH.get();
        scratch.ensureCapacity(len);
        double[] mainAcc = scratch.mainAcc;
        double[] minAcc = scratch.minAcc;
        double[] maxAcc = scratch.maxAcc;
        double[] blendArr = scratch.blend;
        for (int i = 0; i < len; i++) {
            mainAcc[i] = 0.0;
            minAcc[i] = 0.0;
            maxAcc[i] = 0.0;
        }

        double sx = (double) blockX * xzMult;
        double sz = (double) blockZ * xzMult;
        double mx = sx / xzFactor;
        double mz = sz / xzFactor;
        double smear = yMult * smearMult;
        double mainSmear = smear / yFactor;

        // Pass 1: 8 mainNoise octaves outer, Y-column inner
        double factor = 1.0;
        double invFactor = 1.0;
        for (int o = 0; o < 8; o++) {
            if (((mainMask >>> o) & 1) != 0) {
                int base = o << 9;
                double dx = fastWrap(mx * factor) + mainXo[o];
                double dz = fastWrap(mz * factor) + mainZo[o];
                int ix = fastFloor(dx);
                int iz = fastFloor(dz);
                double fx = dx - ix;
                double fz = dz - iz;
                double fx1 = fx - 1.0;
                double fz1 = fz - 1.0;
                double u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
                double w = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);
                int px = ix & 255;
                int pz = iz & 255;
                int a = mainPerm[base + px] & 0xFF;
                int b = mainPerm[base + px + 1] & 0xFF;
                double yo = mainYo[o];
                double yScale = mainSmear * factor;

                for (int i = 0; i < len; i++) {
                    double sy = (double) blockYs[i] * yMult;
                    double my = sy / yFactor;
                    double yMax = my * factor;
                    double dy = fastWrap(yMax) + yo;
                    int iy = fastFloor(dy);
                    double fy = dy - iy;
                    double yOffset;
                    if (yScale != 0.0) {
                        double clampedY = (yMax >= 0.0 && yMax < fy) ? yMax : fy;
                        yOffset = fastFloor(clampedY / yScale + (double) 1.0E-7F) * yScale;
                    } else {
                        yOffset = 0.0;
                    }
                    double fySmear = fy - yOffset;
                    double fy1 = fySmear - 1.0;
                    int py = iy & 255;

                    int aa = mainPerm[base + a + py] & 0xFF;
                    int ab = mainPerm[base + a + py + 1] & 0xFF;
                    int ba = mainPerm[base + b + py] & 0xFF;
                    int bb = mainPerm[base + b + py + 1] & 0xFF;

                    double g000 = mojangGradDot(mainPerm[base + aa + pz] & 0xFF, fx, fySmear, fz);
                    double g100 = mojangGradDot(mainPerm[base + ba + pz] & 0xFF, fx1, fySmear, fz);
                    double g010 = mojangGradDot(mainPerm[base + ab + pz] & 0xFF, fx, fy1, fz);
                    double g110 = mojangGradDot(mainPerm[base + bb + pz] & 0xFF, fx1, fy1, fz);
                    double g001 = mojangGradDot(mainPerm[base + aa + pz + 1] & 0xFF, fx, fySmear, fz1);
                    double g101 = mojangGradDot(mainPerm[base + ba + pz + 1] & 0xFF, fx1, fySmear, fz1);
                    double g011 = mojangGradDot(mainPerm[base + ab + pz + 1] & 0xFF, fx, fy1, fz1);
                    double g111 = mojangGradDot(mainPerm[base + bb + pz + 1] & 0xFF, fx1, fy1, fz1);

                    double v = fy * fy * fy * (fy * (fy * 6.0 - 15.0) + 10.0);
                    double x00 = g000 + u * (g100 - g000);
                    double x10 = g010 + u * (g110 - g010);
                    double x01 = g001 + u * (g101 - g001);
                    double x11 = g011 + u * (g111 - g011);
                    double y0 = x00 + v * (x10 - x00);
                    double y1 = x01 + v * (x11 - x01);
                    mainAcc[i] += (y0 + w * (y1 - y0)) * invFactor;
                }
            }
            factor *= 0.5;
            invFactor *= 2.0;
        }

        boolean anyMin = false;
        boolean anyMax = false;
        for (int i = 0; i < len; i++) {
            double bl = (mainAcc[i] / 10.0 + 1.0) * 0.5;
            blendArr[i] = bl;
            if (bl < 1.0) anyMin = true;
            if (bl > 0.0) anyMax = true;
        }

        // Pass 2: 16 minLimit & 16 maxLimit octaves outer, evaluating strictly active blend indices
        if (anyMin || anyMax) {
            factor = 1.0;
            invFactor = 1.0;
            for (int o = 0; o < 16; o++) {
                boolean doMin = anyMin && (((minMask >>> o) & 1) != 0);
                boolean doMax = anyMax && (((maxMask >>> o) & 1) != 0);
                if (doMin || doMax) {
                    int base = o << 9;
                    double wx = fastWrap(sx * factor);
                    double wz = fastWrap(sz * factor);
                    double yScale = smear * factor;

                    if (doMin) {
                        double dx = wx + minXo[o];
                        double dz = wz + minZo[o];
                        int ix = fastFloor(dx);
                        int iz = fastFloor(dz);
                        double fx = dx - ix;
                        double fz = dz - iz;
                        double fx1 = fx - 1.0;
                        double fz1 = fz - 1.0;
                        double u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
                        double w = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);
                        int px = ix & 255;
                        int pz = iz & 255;
                        int a = minPerm[base + px] & 0xFF;
                        int b = minPerm[base + px + 1] & 0xFF;
                        double yo = minYo[o];

                        for (int i = 0; i < len; i++) {
                            if (blendArr[i] >= 1.0) {
                                continue;
                            }
                            double yMax = ((double) blockYs[i] * yMult) * factor;
                            double dy = fastWrap(yMax) + yo;
                            int iy = fastFloor(dy);
                            double fy = dy - iy;
                            double yOffset;
                            if (yScale != 0.0) {
                                double clampedY = (yMax >= 0.0 && yMax < fy) ? yMax : fy;
                                yOffset = fastFloor(clampedY / yScale + (double) 1.0E-7F) * yScale;
                            } else {
                                yOffset = 0.0;
                            }
                            double fySmear = fy - yOffset;
                            double fy1 = fySmear - 1.0;
                            int py = iy & 255;

                            int aa = minPerm[base + a + py] & 0xFF;
                            int ab = minPerm[base + a + py + 1] & 0xFF;
                            int ba = minPerm[base + b + py] & 0xFF;
                            int bb = minPerm[base + b + py + 1] & 0xFF;

                            double g000 = mojangGradDot(minPerm[base + aa + pz] & 0xFF, fx, fySmear, fz);
                            double g100 = mojangGradDot(minPerm[base + ba + pz] & 0xFF, fx1, fySmear, fz);
                            double g010 = mojangGradDot(minPerm[base + ab + pz] & 0xFF, fx, fy1, fz);
                            double g110 = mojangGradDot(minPerm[base + bb + pz] & 0xFF, fx1, fy1, fz);
                            double g001 = mojangGradDot(minPerm[base + aa + pz + 1] & 0xFF, fx, fySmear, fz1);
                            double g101 = mojangGradDot(minPerm[base + ba + pz + 1] & 0xFF, fx1, fySmear, fz1);
                            double g011 = mojangGradDot(minPerm[base + ab + pz + 1] & 0xFF, fx, fy1, fz1);
                            double g111 = mojangGradDot(minPerm[base + bb + pz + 1] & 0xFF, fx1, fy1, fz1);

                            double v = fy * fy * fy * (fy * (fy * 6.0 - 15.0) + 10.0);
                            double x00 = g000 + u * (g100 - g000);
                            double x10 = g010 + u * (g110 - g010);
                            double x01 = g001 + u * (g101 - g001);
                            double x11 = g011 + u * (g111 - g011);
                            double y0 = x00 + v * (x10 - x00);
                            double y1 = x01 + v * (x11 - x01);
                            minAcc[i] += (y0 + w * (y1 - y0)) * invFactor;
                        }
                    }

                    if (doMax) {
                        double dx = wx + maxXo[o];
                        double dz = wz + maxZo[o];
                        int ix = fastFloor(dx);
                        int iz = fastFloor(dz);
                        double fx = dx - ix;
                        double fz = dz - iz;
                        double fx1 = fx - 1.0;
                        double fz1 = fz - 1.0;
                        double u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
                        double w = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);
                        int px = ix & 255;
                        int pz = iz & 255;
                        int a = maxPerm[base + px] & 0xFF;
                        int b = maxPerm[base + px + 1] & 0xFF;
                        double yo = maxYo[o];

                        for (int i = 0; i < len; i++) {
                            if (blendArr[i] <= 0.0) {
                                continue;
                            }
                            double yMax = ((double) blockYs[i] * yMult) * factor;
                            double dy = fastWrap(yMax) + yo;
                            int iy = fastFloor(dy);
                            double fy = dy - iy;
                            double yOffset;
                            if (yScale != 0.0) {
                                double clampedY = (yMax >= 0.0 && yMax < fy) ? yMax : fy;
                                yOffset = fastFloor(clampedY / yScale + (double) 1.0E-7F) * yScale;
                            } else {
                                yOffset = 0.0;
                            }
                            double fySmear = fy - yOffset;
                            double fy1 = fySmear - 1.0;
                            int py = iy & 255;

                            int aa = maxPerm[base + a + py] & 0xFF;
                            int ab = maxPerm[base + a + py + 1] & 0xFF;
                            int ba = maxPerm[base + b + py] & 0xFF;
                            int bb = maxPerm[base + b + py + 1] & 0xFF;

                            double g000 = mojangGradDot(maxPerm[base + aa + pz] & 0xFF, fx, fySmear, fz);
                            double g100 = mojangGradDot(maxPerm[base + ba + pz] & 0xFF, fx1, fySmear, fz);
                            double g010 = mojangGradDot(maxPerm[base + ab + pz] & 0xFF, fx, fy1, fz);
                            double g110 = mojangGradDot(maxPerm[base + bb + pz] & 0xFF, fx1, fy1, fz);
                            double g001 = mojangGradDot(maxPerm[base + aa + pz + 1] & 0xFF, fx, fySmear, fz1);
                            double g101 = mojangGradDot(maxPerm[base + ba + pz + 1] & 0xFF, fx1, fySmear, fz1);
                            double g011 = mojangGradDot(maxPerm[base + ab + pz + 1] & 0xFF, fx, fy1, fz1);
                            double g111 = mojangGradDot(maxPerm[base + bb + pz + 1] & 0xFF, fx1, fy1, fz1);

                            double v = fy * fy * fy * (fy * (fy * 6.0 - 15.0) + 10.0);
                            double x00 = g000 + u * (g100 - g000);
                            double x10 = g010 + u * (g110 - g010);
                            double x01 = g001 + u * (g101 - g001);
                            double x11 = g011 + u * (g111 - g011);
                            double y0 = x00 + v * (x10 - x00);
                            double y1 = x01 + v * (x11 - x01);
                            maxAcc[i] += (y0 + w * (y1 - y0)) * invFactor;
                        }
                    }
                }
                factor *= 0.5;
                invFactor *= 2.0;
            }
        }

        for (int i = 0; i < len; i++) {
            double bl = blendArr[i];
            double minScaled = minAcc[i] * (1.0 / 512.0);
            double maxScaled = maxAcc[i] * (1.0 / 512.0);
            double blended;
            if (bl < 0.0) {
                blended = minScaled;
            } else if (bl > 1.0) {
                blended = maxScaled;
            } else {
                blended = minScaled + bl * (maxScaled - minScaled);
            }
            out[i] = blended * (1.0 / 128.0);
        }
    }

    /**
     * 0.0-ULP Bit-Exact Mojang SimplexNoise.getCornerNoise3D eliminating 2D int[][] GRADIENT derefs.
     */
    private static double simplexCornerNoise3D(int gradIdx, double x, double y, double z, double falloff) {
        double t = falloff - x * x - y * y - z * z;
        if (t < 0.0) {
            return 0.0;
        }
        t *= t;
        double dot = (FLAT_GRAD_X[gradIdx] * x + FLAT_GRAD_Y[gradIdx] * y) + FLAT_GRAD_Z[gradIdx] * z;
        return t * t * dot;
    }

    /**
     * 0.0-ULP Bit-Exact Mojang SimplexNoise.getValue(double, double) (The End / Islands)
     * eliminating hardware irem-12 divisions and 2D GRADIENT[][] pointer chasing.
     */
    public static double simplexNoise2D(int[] p, double x, double y) {
        double s = (x + y) * SIMPLEX_F2;
        int i = fastFloor(x + s);
        int j = fastFloor(y + s);
        double t = (double) (i + j) * SIMPLEX_G2;
        double x0 = (double) i - t;
        double y0 = (double) j - t;
        double dx0 = x - x0;
        double dy0 = y - y0;
        int i1;
        int j1;
        if (dx0 > dy0) {
            i1 = 1;
            j1 = 0;
        } else {
            i1 = 0;
            j1 = 1;
        }
        double dx1 = dx0 - (double) i1 + SIMPLEX_G2;
        double dy1 = dy0 - (double) j1 + SIMPLEX_G2;
        double dx2 = dx0 - 1.0 + 2.0 * SIMPLEX_G2;
        double dy2 = dy0 - 1.0 + 2.0 * SIMPLEX_G2;
        int ii = i & 255;
        int jj = j & 255;
        int gi0 = MOD12_256[p[(ii + p[jj]) & 255] & 255];
        int gi1 = MOD12_256[p[(ii + i1 + p[(jj + j1) & 255]) & 255] & 255];
        int gi2 = MOD12_256[p[(ii + 1 + p[(jj + 1) & 255]) & 255] & 255];
        double n0 = simplexCornerNoise3D(gi0, dx0, dy0, 0.0, 0.5);
        double n1 = simplexCornerNoise3D(gi1, dx1, dy1, 0.0, 0.5);
        double n2 = simplexCornerNoise3D(gi2, dx2, dy2, 0.0, 0.5);
        return 70.0 * (n0 + n1 + n2);
    }

    /**
     * 0.0-ULP Bit-Exact Mojang SimplexNoise.getValue(double, double, double).
     */
    public static double simplexNoise3D(int[] p, double x, double y, double z) {
        double s = (x + y + z) * SIMPLEX_F3;
        int i = fastFloor(x + s);
        int j = fastFloor(y + s);
        int k = fastFloor(z + s);
        double t = (double) (i + j + k) * SIMPLEX_G3;
        double x0 = (double) i - t;
        double y0 = (double) j - t;
        double z0 = (double) k - t;
        double dx0 = x - x0;
        double dy0 = y - y0;
        double dz0 = z - z0;
        int i1, j1, k1, i2, j2, k2;
        if (dx0 >= dy0) {
            if (dy0 >= dz0) {
                i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 1; k2 = 0;
            } else if (dx0 >= dz0) {
                i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 0; k2 = 1;
            } else {
                i1 = 0; j1 = 0; k1 = 1; i2 = 1; j2 = 0; k2 = 1;
            }
        } else if (dy0 < dz0) {
            i1 = 0; j1 = 0; k1 = 1; i2 = 0; j2 = 1; k2 = 1;
        } else if (dx0 < dz0) {
            i1 = 0; j1 = 1; k1 = 0; i2 = 0; j2 = 1; k2 = 1;
        } else {
            i1 = 0; j1 = 1; k1 = 0; i2 = 1; j2 = 1; k2 = 0;
        }
        double dx1 = dx0 - (double) i1 + SIMPLEX_G3;
        double dy1 = dy0 - (double) j1 + SIMPLEX_G3;
        double dz1 = dz0 - (double) k1 + SIMPLEX_G3;
        double dx2 = dx0 - (double) i2 + SIMPLEX_F3;
        double dy2 = dy0 - (double) j2 + SIMPLEX_F3;
        double dz2 = dz0 - (double) k2 + SIMPLEX_F3;
        double dx3 = dx0 - 1.0 + 0.5;
        double dy3 = dy0 - 1.0 + 0.5;
        double dz3 = dz0 - 1.0 + 0.5;

        int ii = i & 255;
        int jj = j & 255;
        int kk = k & 255;
        int gi0 = MOD12_256[p[(ii + p[(jj + p[kk]) & 255]) & 255] & 255];
        int gi1 = MOD12_256[p[(ii + i1 + p[(jj + j1 + p[(kk + k1) & 255]) & 255]) & 255] & 255];
        int gi2 = MOD12_256[p[(ii + i2 + p[(jj + j2 + p[(kk + k2) & 255]) & 255]) & 255] & 255];
        int gi3 = MOD12_256[p[(ii + 1 + p[(jj + 1 + p[(kk + 1) & 255]) & 255]) & 255] & 255];

        double n0 = simplexCornerNoise3D(gi0, dx0, dy0, dz0, 0.6);
        double n1 = simplexCornerNoise3D(gi1, dx1, dy1, dz1, 0.6);
        double n2 = simplexCornerNoise3D(gi2, dx2, dy2, dz2, 0.6);
        double n3 = simplexCornerNoise3D(gi3, dx3, dy3, dz3, 0.6);
        return 32.0 * (n0 + n1 + n2 + n3);
    }

    /**
     * 0.0-ULP Bit-Exact Mojang BiomeManager.getFiddledDistance scalarized with power-of-two bitmask.
     * Preserves exact Z -> Y -> X addition order `(sz*sz + sy*sy) + sx*sx` from Mojang bytecode.
     */
    public static double fastVoronoiFiddledDistance(
        long seed,
        int cx,
        int cy,
        int cz,
        double dx,
        double dy,
        double dz
    ) {
        long s = seed;
        s = s * (s * 6364136223846793005L + 1442695040888963407L) + (long) cx;
        s = s * (s * 6364136223846793005L + 1442695040888963407L) + (long) cy;
        s = s * (s * 6364136223846793005L + 1442695040888963407L) + (long) cz;
        s = s * (s * 6364136223846793005L + 1442695040888963407L) + (long) cx;
        s = s * (s * 6364136223846793005L + 1442695040888963407L) + (long) cy;
        s = s * (s * 6364136223846793005L + 1442695040888963407L) + (long) cz;
        double fidX = ((double) (((int) (s >> 24)) & 1023) * INV_1024 - 0.5) * 0.9;
        s = s * (s * 6364136223846793005L + 1442695040888963407L) + seed;
        double fidY = ((double) (((int) (s >> 24)) & 1023) * INV_1024 - 0.5) * 0.9;
        s = s * (s * 6364136223846793005L + 1442695040888963407L) + seed;
        double fidZ = ((double) (((int) (s >> 24)) & 1023) * INV_1024 - 0.5) * 0.9;

        double sz = dz + fidZ;
        double sy = dy + fidY;
        double sx = dx + fidX;
        return (sz * sz + sy * sy) + sx * sx;
    }

    /**
     * 0.0-ULP Bit-Exact Mojang BiomeManager.getBiome 8-corner Voronoi winner index (0..7).
     */
    public static int fastVoronoiBiomeCorner(long biomeZoomSeed, int blockX, int blockY, int blockZ) {
        int i = blockX - 2;
        int j = blockY - 2;
        int k = blockZ - 2;
        int qx = i >> 2;
        int qy = j >> 2;
        int qz = k >> 2;
        double fx = (double) (i & 3) * 0.25;
        double fy = (double) (j & 3) * 0.25;
        double fz = (double) (k & 3) * 0.25;

        int qx1 = qx + 1;
        int qy1 = qy + 1;
        int qz1 = qz + 1;
        double fx1 = fx - 1.0;
        double fy1 = fy - 1.0;
        double fz1 = fz - 1.0;

        int bestCorner = 0;
        double bestDist = fastVoronoiFiddledDistance(biomeZoomSeed, qx, qy, qz, fx, fy, fz);

        double d = fastVoronoiFiddledDistance(biomeZoomSeed, qx, qy, qz1, fx, fy, fz1);
        if (bestDist > d) { bestCorner = 1; bestDist = d; }

        d = fastVoronoiFiddledDistance(biomeZoomSeed, qx, qy1, qz, fx, fy1, fz);
        if (bestDist > d) { bestCorner = 2; bestDist = d; }

        d = fastVoronoiFiddledDistance(biomeZoomSeed, qx, qy1, qz1, fx, fy1, fz1);
        if (bestDist > d) { bestCorner = 3; bestDist = d; }

        d = fastVoronoiFiddledDistance(biomeZoomSeed, qx1, qy, qz, fx1, fy, fz);
        if (bestDist > d) { bestCorner = 4; bestDist = d; }

        d = fastVoronoiFiddledDistance(biomeZoomSeed, qx1, qy, qz1, fx1, fy, fz1);
        if (bestDist > d) { bestCorner = 5; bestDist = d; }

        d = fastVoronoiFiddledDistance(biomeZoomSeed, qx1, qy1, qz, fx1, fy1, fz);
        if (bestDist > d) { bestCorner = 6; bestDist = d; }

        d = fastVoronoiFiddledDistance(biomeZoomSeed, qx1, qy1, qz1, fx1, fy1, fz1);
        if (bestDist > d) { bestCorner = 7; }

        return bestCorner;
    }

    public static void batchImprovedNoise(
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
        for (int i = 0; i < count; i++) {
            outValues[i] = improvedNoiseSingle(perm512, xo, yo, zo, xs[i], ys[i], zs[i], 0.0, 0.0);
        }
    }

    public static long fastHash64(byte[] bytes, int offset, int len, long seed) {
        long h = seed ^ (len * 0x9E3779B97F4A7C15L);
        int i = offset;
        int end8 = offset + (len & ~7);
        while (i < end8) {
            long v = (bytes[i] & 0xFFL)
                | ((bytes[i + 1] & 0xFFL) << 8)
                | ((bytes[i + 2] & 0xFFL) << 16)
                | ((bytes[i + 3] & 0xFFL) << 24)
                | ((bytes[i + 4] & 0xFFL) << 32)
                | ((bytes[i + 5] & 0xFFL) << 40)
                | ((bytes[i + 6] & 0xFFL) << 48)
                | ((bytes[i + 7] & 0xFFL) << 56);
            h ^= v * 0xBF58476D1CE4E5B9L;
            h = Long.rotateLeft(h, 29) * 0x94D049BB133111EBL;
            i += 8;
        }
        int end = offset + len;
        while (i < end) {
            h ^= (bytes[i] & 0xFFL) * 0x9E3779B97F4A7C15L;
            h = Long.rotateLeft(h, 13);
            i++;
        }
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        h *= 0xC4CEB9FE1A85EC53L;
        return h ^ (h >>> 33);
    }

    public static int fastFloor(double v) {
        int i = (int) v;
        return v < (double) i ? i - 1 : i;
    }
}
