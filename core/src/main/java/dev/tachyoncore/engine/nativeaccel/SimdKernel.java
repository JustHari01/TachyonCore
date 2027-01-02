package dev.tachyoncore.engine.nativeaccel;

/**
 * Automatic 4-Tier Hardware Dispatch Facade:
 * - Tier-0: Java 25 Project Panama Zero-Copy Critical FFI ({@link FastNativeProvider}) at ultra-low batch thresholds (8/8/8/32).
 * - Tier-1: Batch size >= JNI crossing threshold &amp; Native Rust active -> AVX2/FMA/BMI2/SSE4.2 Native JNI.
 * - Tier-2/3: Small arrays or non-x86_64 platforms -> HotSpot C2 Superword Java 17 kernels (zero native overhead).
 */
public final class SimdKernel {
    public interface FastNativeProvider {
        String getName();

        void batchMorton3D(int[] xs, int[] ys, int[] zs, long[] outKeys, int count);

        int batchAabbBroadphase(
            float[] minX, float[] minY, float[] minZ,
            float[] maxX, float[] maxY, float[] maxZ,
            int[] origIndices, int count, int maxPairsPerEntity,
            int[] outPairs, int maxTotalPairs
        );

        void batchImprovedNoise(
            int[] perm512, double xo, double yo, double zo,
            double[] xs, double[] ys, double[] zs, double[] outValues, int count
        );

        long fastHash64(byte[] bytes, int offset, int len, long seed);
    }

    private static final int PANAMA_MORTON_THRESHOLD = 8;
    private static final int PANAMA_AABB_THRESHOLD = 8;
    private static final int PANAMA_NOISE_THRESHOLD = 8;
    private static final int PANAMA_HASH_THRESHOLD = 32;

    private static final int JNI_MORTON_THRESHOLD = 64;
    private static final int JNI_AABB_THRESHOLD = 32;
    private static final int JNI_NOISE_THRESHOLD = 32;
    private static final int JNI_HASH_THRESHOLD = 128;

    private static volatile FastNativeProvider fastProvider = null;

    private SimdKernel() {}

    public static void setFastProvider(FastNativeProvider provider) {
        fastProvider = provider;
    }

    public static FastNativeProvider getFastProvider() {
        return fastProvider;
    }

    public static boolean isNativeAccelerated() {
        return fastProvider != null || NativeBridge.isNativeActive();
    }

    public static String describeTier() {
        FastNativeProvider fp = fastProvider;
        if (fp != null) {
            return "Tier-0 " + fp.getName();
        }
        if (NativeBridge.isNativeActive()) {
            return "Tier-1 Rust Native (" + NativeBridge.formatCapabilities(NativeBridge.getSimdCapabilities()) + ")";
        }
        return "Tier-2/3 JVM Superword (" + NativeBridge.getLoadStatus() + ")";
    }

    public static void batchMorton3D(int[] xs, int[] ys, int[] zs, long[] outKeys, int count) {
        if (count <= 0) {
            return;
        }
        FastNativeProvider fp = fastProvider;
        if (fp != null && count >= PANAMA_MORTON_THRESHOLD) {
            fp.batchMorton3D(xs, ys, zs, outKeys, count);
            return;
        }
        if (NativeBridge.isNativeActive() && count >= JNI_MORTON_THRESHOLD) {
            NativeBridge.nativeBatchMorton3D(xs, ys, zs, outKeys, count);
        } else {
            JavaSuperwordKernel.batchMorton3D(xs, ys, zs, outKeys, count);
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
        if (count <= 1) {
            return 0;
        }
        FastNativeProvider fp = fastProvider;
        if (fp != null && count >= PANAMA_AABB_THRESHOLD) {
            int res = fp.batchAabbBroadphase(
                minX, minY, minZ, maxX, maxY, maxZ, origIndices,
                count, maxPairsPerEntity, outPairs, maxTotalPairs
            );
            if (res >= 0) {
                return res;
            }
        }
        if (NativeBridge.isNativeActive() && count >= JNI_AABB_THRESHOLD) {
            // BL-22 / BL-33: Native returns -1 when count > 4096; seamlessly fall back to Java kernel.
            int res = NativeBridge.nativeBatchAabbBroadphase(
                minX, minY, minZ, maxX, maxY, maxZ, origIndices,
                count, maxPairsPerEntity, outPairs, maxTotalPairs
            );
            if (res >= 0) {
                return res;
            }
        }
        return JavaSuperwordKernel.batchAabbBroadphase(
            minX, minY, minZ, maxX, maxY, maxZ, origIndices,
            count, maxPairsPerEntity, outPairs, maxTotalPairs
        );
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
        if (count <= 0) {
            return;
        }
        FastNativeProvider fp = fastProvider;
        if (fp != null && count >= PANAMA_NOISE_THRESHOLD) {
            fp.batchImprovedNoise(perm512, xo, yo, zo, xs, ys, zs, outValues, count);
            return;
        }
        if (NativeBridge.isNativeActive() && count >= JNI_NOISE_THRESHOLD) {
            NativeBridge.nativeBatchImprovedNoise(perm512, xo, yo, zo, xs, ys, zs, outValues, count);
        } else {
            JavaSuperwordKernel.batchImprovedNoise(perm512, xo, yo, zo, xs, ys, zs, outValues, count);
        }
    }

    public static long fastHash64(byte[] bytes, int offset, int len, long seed) {
        if (len <= 0 || bytes == null) {
            return seed;
        }
        FastNativeProvider fp = fastProvider;
        if (fp != null && len >= PANAMA_HASH_THRESHOLD) {
            return fp.fastHash64(bytes, offset, len, seed);
        }
        if (NativeBridge.isNativeActive() && len >= JNI_HASH_THRESHOLD) {
            return NativeBridge.nativeFastHash64(bytes, offset, len, seed);
        }
        return JavaSuperwordKernel.fastHash64(bytes, offset, len, seed);
    }
}
