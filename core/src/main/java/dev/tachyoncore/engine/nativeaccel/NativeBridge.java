package dev.tachyoncore.engine.nativeaccel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.zip.CRC32;

/**
 * Tier-1 Native Hardware SIMD Bridge (Rust AVX2 / FMA / BMI2 / SSE4.2).
 * Automatically extracts and loads the embedded native library for the host OS/architecture
 * using a deterministic CRC-stamped cache path (never accumulating stale temp DLLs).
 * Safely degrades to pure Java Superword kernels on unsupported OS/architectures.
 */
public final class NativeBridge {
    public static final int CAP_AVX2 = 1 << 0;
    public static final int CAP_FMA = 1 << 1;
    public static final int CAP_BMI2 = 1 << 2;
    public static final int CAP_SSE42 = 1 << 3;
    public static final int CAP_POPCNT = 1 << 4;

    private static volatile boolean loaded;
    private static volatile int capabilities;
    private static volatile String loadStatus = "UNINITIALIZED";
    private static volatile String extractedLibraryPath;

    static {
        init();
    }

    private NativeBridge() {}

    private static void init() {
        if (Boolean.getBoolean("tachyon.disableNative")) {
            loaded = false;
            capabilities = 0;
            loadStatus = "DISABLED_BY_PROPERTY";
            return;
        }
        String resourcePath = resolveNativeResourcePath();
        if (resourcePath == null) {
            loaded = false;
            capabilities = 0;
            loadStatus = "UNSUPPORTED_PLATFORM_" + System.getProperty("os.name") + "_" + System.getProperty("os.arch");
            return;
        }
        try (InputStream in = NativeBridge.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                loaded = false;
                capabilities = 0;
                loadStatus = "RESOURCE_NOT_FOUND:" + resourcePath;
                return;
            }
            byte[] dllBytes = in.readAllBytes();
            CRC32 crc = new CRC32();
            crc.update(dllBytes);
            long expectedCrc = crc.getValue();
            String crcHex = Long.toHexString(expectedCrc);

            String ext = resourcePath.substring(resourcePath.lastIndexOf('.'));
            Path[] candidateDirs = new Path[]{
                Paths.get(System.getProperty("java.io.tmpdir"), "tachyoncore-native-3.0.0"),
                Paths.get(System.getProperty("user.home", "."), ".tachyoncore-native-3.0.0")
            };
            Throwable lastErr = null;
            for (Path cacheDir : candidateDirs) {
                try {
                    Files.createDirectories(cacheDir);
                    Path targetFile = cacheDir.resolve("tachyon_native_" + crcHex + ext);
                    if (!verifyFileCrc32(targetFile, dllBytes.length, expectedCrc)) {
                        Path tmp = cacheDir.resolve("tachyon_native_" + crcHex + "_" + ProcessHandle.current().pid() + ".tmp");
                        Files.write(tmp, dllBytes);
                        try {
                            Files.move(tmp, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                        } catch (IOException atomicUnsupported) {
                            try {
                                Files.move(tmp, targetFile, StandardCopyOption.REPLACE_EXISTING);
                            } catch (IOException raceWithOtherProcess) {
                                Files.deleteIfExists(tmp);
                                if (!verifyFileCrc32(targetFile, dllBytes.length, expectedCrc)) {
                                    throw raceWithOtherProcess;
                                }
                            }
                        }
                    }
                    String absPath = targetFile.toAbsolutePath().toString();
                    System.load(absPath);
                    extractedLibraryPath = absPath;
                    int caps = nativeGetSimdCapabilities();
                    capabilities = caps;
                    loaded = true;
                    loadStatus = "LOADED_NATIVE[" + formatCapabilities(caps) + "]";
                    return;
                } catch (Throwable dirErr) {
                    lastErr = dirErr;
                }
            }
            if (lastErr != null) {
                throw lastErr;
            }
        } catch (Throwable t) {
            loaded = false;
            capabilities = 0;
            loadStatus = "FALLBACK_JAVA(" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")";
        }
    }

    private static boolean verifyFileCrc32(Path file, int expectedLen, long expectedCrc) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) != expectedLen) {
                return false;
            }
            byte[] existing = Files.readAllBytes(file);
            if (existing.length != expectedLen) {
                return false;
            }
            CRC32 check = new CRC32();
            check.update(existing);
            return check.getValue() == expectedCrc;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static String resolveNativeResourcePath() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean isX64 = arch.equals("amd64") || arch.equals("x86_64");
        if (os.contains("win") && isX64) {
            return "/natives/windows-x86_64/tachyon_native.dll";
        }
        if (os.contains("linux") && isX64) {
            return "/natives/linux-x86_64/libtachyon_native.so";
        }
        if (os.contains("mac") && (arch.equals("aarch64") || arch.equals("arm64"))) {
            return "/natives/macos-aarch64/libtachyon_native.dylib";
        }
        return null;
    }

    public static boolean isNativeActive() {
        return loaded;
    }

    public static int getSimdCapabilities() {
        return capabilities;
    }

    public static String getLoadStatus() {
        return loadStatus;
    }

    public static String getExtractedLibraryPath() {
        return extractedLibraryPath;
    }

    public static int batchFrustumCull(
        float[] planes24,
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        byte[] outVis,
        int count
    ) {
        if (count <= 0 || planes24 == null || planes24.length < 24) {
            return 0;
        }
        if (loaded) {
            try {
                return nativeBatchFrustumCull(planes24, minX, minY, minZ, maxX, maxY, maxZ, outVis, count);
            } catch (UnsatisfiedLinkError ignored) {
            }
        }
        return batchFrustumCullJava(planes24, minX, minY, minZ, maxX, maxY, maxZ, outVis, count);
    }

    public static int batchFrustumCullJava(
        float[] planes24,
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        byte[] outVis,
        int count
    ) {
        int visible = 0;
        for (int i = 0; i < count; i++) {
            float x0 = minX[i], y0 = minY[i], z0 = minZ[i];
            float x1 = maxX[i], y1 = maxY[i], z1 = maxZ[i];
            boolean vis = true;
            for (int p = 0; p < 24; p += 4) {
                float nx = planes24[p];
                float ny = planes24[p + 1];
                float nz = planes24[p + 2];
                float nd = planes24[p + 3];
                float px = nx >= 0.0f ? x1 : x0;
                float py = ny >= 0.0f ? y1 : y0;
                float pz = nz >= 0.0f ? z1 : z0;
                float dot = (nx * px + ny * py) + (nz * pz + nd);
                if (!(dot >= 0.0f)) {
                    vis = false;
                    break;
                }
            }
            outVis[i] = (byte) (vis ? 1 : 0);
            if (vis) {
                visible++;
            }
        }
        return visible;
    }

    public static int batchVoxelOcclusionDda(
        float camX,
        float camY,
        float camZ,
        long[] secKeys,
        long[] secBits,
        int tableMask,
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        byte[] outVis,
        int count,
        int maxSteps
    ) {
        if (count <= 0) {
            return 0;
        }
        if (loaded) {
            try {
                return nativeBatchVoxelOcclusionDda(
                    camX, camY, camZ, secKeys, secBits, tableMask,
                    minX, minY, minZ, maxX, maxY, maxZ, outVis, count, maxSteps
                );
            } catch (UnsatisfiedLinkError ignored) {
            }
        }
        return batchVoxelOcclusionDdaJava(
            camX, camY, camZ, secKeys, secBits, tableMask,
            minX, minY, minZ, maxX, maxY, maxZ, outVis, count, maxSteps
        );
    }

    public static int batchVoxelOcclusionDdaJava(
        float camX,
        float camY,
        float camZ,
        long[] secKeys,
        long[] secBits,
        int tableMask,
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        byte[] outVis,
        int count,
        int maxSteps
    ) {
        if (secKeys == null || secBits == null || tableMask <= 0) {
            for (int i = 0; i < count; i++) {
                outVis[i] = 1;
            }
            return count;
        }
        int steps = maxSteps <= 0 ? 96 : Math.min(maxSteps, 192);
        int visible = 0;
        for (int i = 0; i < count; i++) {
            float x0 = minX[i], y0 = minY[i], z0 = minZ[i];
            float x1 = maxX[i], y1 = maxY[i], z1 = maxZ[i];
            float cx = camX < x0 ? x0 : (camX > x1 ? x1 : camX);
            float cy = camY < y0 ? y0 : (camY > y1 ? y1 : camY);
            float cz = camZ < z0 ? z0 : (camZ > z1 ? z1 : camZ);
            float ddx = cx - camX, ddy = cy - camY, ddz = cz - camZ;
            float extX = x1 - x0, extY = y1 - y0, extZ = z1 - z0;
            if (ddx * ddx + ddy * ddy + ddz * ddz <= 36.0f
                || extX > 8.0f || extY > 8.0f || extZ > 8.0f
                || extX < 0.0f || extY < 0.0f || extZ < 0.0f) {
                outVis[i] = 1;
                visible++;
                continue;
            }
            float ex = Math.min(extX * 0.1f, 0.02f);
            float ey = Math.min(extY * 0.1f, 0.02f);
            float ez = Math.min(extZ * 0.1f, 0.02f);
            float ix0 = x0 + ex, iy0 = y0 + ey, iz0 = z0 + ez;
            float ix1 = x1 - ex, iy1 = y1 - ey, iz1 = z1 - ez;
            int tMinBx = floorF32(ix0), tMinBy = floorF32(iy0), tMinBz = floorF32(iz0);
            int tMaxBx = floorF32(ix1), tMaxBy = floorF32(iy1), tMaxBz = floorF32(iz1);

            boolean anyVis =
                !rayBlockedJava(camX, camY, camZ, (x0 + x1) * 0.5f, (y0 + y1) * 0.5f, (z0 + z1) * 0.5f, tMinBx, tMinBy, tMinBz, tMaxBx, tMaxBy, tMaxBz, secKeys, secBits, tableMask, steps)
                || !rayBlockedJava(camX, camY, camZ, ix0, iy1, iz0, tMinBx, tMinBy, tMinBz, tMaxBx, tMaxBy, tMaxBz, secKeys, secBits, tableMask, steps)
                || !rayBlockedJava(camX, camY, camZ, ix1, iy1, iz1, tMinBx, tMinBy, tMinBz, tMaxBx, tMaxBy, tMaxBz, secKeys, secBits, tableMask, steps)
                || !rayBlockedJava(camX, camY, camZ, ix0, iy0, iz1, tMinBx, tMinBy, tMinBz, tMaxBx, tMaxBy, tMaxBz, secKeys, secBits, tableMask, steps)
                || !rayBlockedJava(camX, camY, camZ, ix1, iy0, iz0, tMinBx, tMinBy, tMinBz, tMaxBx, tMaxBy, tMaxBz, secKeys, secBits, tableMask, steps);
            if (anyVis) {
                outVis[i] = 1;
                visible++;
            } else {
                outVis[i] = 0;
            }
        }
        return visible;
    }

    private static int floorF32(float x) {
        int xi = (int) x;
        return x < xi ? xi - 1 : xi;
    }

    private static boolean rayBlockedJava(
        float camX, float camY, float camZ,
        float tx, float ty, float tz,
        int tMinBx, int tMinBy, int tMinBz,
        int tMaxBx, int tMaxBy, int tMaxBz,
        long[] secKeys, long[] secBits, int tableMask, int maxSteps
    ) {
        int vx = floorF32(camX), vy = floorF32(camY), vz = floorF32(camZ);
        int ex = floorF32(tx), ey = floorF32(ty), ez = floorF32(tz);
        if (vx == ex && vy == ey && vz == ez) {
            return false;
        }
        float dx = tx - camX, dy = ty - camY, dz = tz - camZ;
        int stepX = dx > 0.0f ? 1 : (dx < 0.0f ? -1 : 0);
        int stepY = dy > 0.0f ? 1 : (dy < 0.0f ? -1 : 0);
        int stepZ = dz > 0.0f ? 1 : (dz < 0.0f ? -1 : 0);
        final float BIG_T = 1.0e30f;
        float tDeltaX = stepX != 0 ? Math.abs(1.0f / dx) : BIG_T;
        float tDeltaY = stepY != 0 ? Math.abs(1.0f / dy) : BIG_T;
        float tDeltaZ = stepZ != 0 ? Math.abs(1.0f / dz) : BIG_T;
        float tMaxX = stepX > 0 ? ((vx + 1) - camX) * tDeltaX : (stepX < 0 ? (camX - vx) * tDeltaX : BIG_T);
        float tMaxY = stepY > 0 ? ((vy + 1) - camY) * tDeltaY : (stepY < 0 ? (camY - vy) * tDeltaY : BIG_T);
        float tMaxZ = stepZ > 0 ? ((vz + 1) - camZ) * tDeltaZ : (stepZ < 0 ? (camZ - vz) * tDeltaZ : BIG_T);

        long cachedKey = Long.MAX_VALUE;
        int cachedSlot = -1;
        for (int s = 0; s < maxSteps; s++) {
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                if (tMaxX > 1.0f) return false;
                vx += stepX;
                tMaxX += tDeltaX;
            } else if (tMaxY <= tMaxZ) {
                if (tMaxY > 1.0f) return false;
                vy += stepY;
                tMaxY += tDeltaY;
            } else {
                if (tMaxZ > 1.0f) return false;
                vz += stepZ;
                tMaxZ += tDeltaZ;
            }
            if (vx >= tMinBx && vx <= tMaxBx && vy >= tMinBy && vy <= tMaxBy && vz >= tMinBz && vz <= tMaxBz) {
                return false;
            }
            if (vx == ex && vy == ey && vz == ez) {
                return false;
            }
            long key = ((((vx >> 4) & 0x3F_FFFFL) << 42) | (((vz >> 4) & 0x3F_FFFFL) << 20) | ((vy >> 4) & 0xF_FFFFL));
            int slot;
            if (key == cachedKey) {
                slot = cachedSlot;
            } else {
                long mix = key * 0x9E37_79B9_7F4A_7C15L;
                mix ^= (mix >>> 32);
                int idx = ((int) mix) & tableMask;
                slot = -1;
                for (int p = 0; p < 24; p++) {
                    long k = secKeys[idx];
                    if (k == key) {
                        slot = idx;
                        break;
                    }
                    if (k == Long.MAX_VALUE) {
                        break;
                    }
                    idx = (idx + 1) & tableMask;
                }
                cachedKey = key;
                cachedSlot = slot;
            }
            if (slot >= 0) {
                int bitIdx = ((vy & 15) << 8) | ((vz & 15) << 4) | (vx & 15);
                if (((secBits[(slot << 6) + (bitIdx >>> 6)] >>> (bitIdx & 63)) & 1L) != 0L) {
                    return true;
                }
            }
        }
        return false;
    }

    public static int batchParticleCull(
        float[] planes24,
        float camX,
        float camY,
        float camZ,
        float[] px,
        float[] py,
        float[] pz,
        float[] radius,
        float minTanSq,
        float maxDistSq,
        byte[] outVis,
        int count
    ) {
        if (count <= 0 || planes24 == null || planes24.length < 24) {
            return 0;
        }
        if (loaded) {
            try {
                return nativeBatchParticleCull(
                    planes24, camX, camY, camZ, px, py, pz, radius, minTanSq, maxDistSq, outVis, count
                );
            } catch (UnsatisfiedLinkError ignored) {
            }
        }
        return batchParticleCullJava(
            planes24, camX, camY, camZ, px, py, pz, radius, minTanSq, maxDistSq, outVis, count
        );
    }

    public static int batchParticleCullJava(
        float[] planes24,
        float camX,
        float camY,
        float camZ,
        float[] px,
        float[] py,
        float[] pz,
        float[] radius,
        float minTanSq,
        float maxDistSq,
        byte[] outVis,
        int count
    ) {
        int visible = 0;
        for (int i = 0; i < count; i++) {
            float rx = px[i] - camX;
            float ry = py[i] - camY;
            float rz = pz[i] - camZ;
            float r = radius[i];
            float distSq = (rx * rx + ry * ry) + rz * rz;
            boolean vis = (distSq <= maxDistSq) && (distSq <= 16.0f || (r * r >= minTanSq * distSq));
            if (vis) {
                float negR = -r;
                for (int p = 0; p < 24; p += 4) {
                    float dot = (planes24[p] * rx + planes24[p + 1] * ry) + (planes24[p + 2] * rz + planes24[p + 3]);
                    if (!(dot >= negR)) {
                        vis = false;
                        break;
                    }
                }
            }
            outVis[i] = (byte) (vis ? 1 : 0);
            if (vis) {
                visible++;
            }
        }
        return visible;
    }

    public static boolean applyCurrentThreadEcoQos(boolean ecoMode) {
        if (!loaded) {
            return false;
        }
        try {
            return nativeApplyThreadEcoQos(ecoMode);
        } catch (UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    public static boolean isGpuAvailable() {
        if (!loaded || Boolean.getBoolean("tachyon.disableGpu")) {
            return false;
        }
        try {
            return nativeIsGpuAvailable();
        } catch (UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    public static int getGpuComputeUnits() {
        if (!loaded || Boolean.getBoolean("tachyon.disableGpu")) return 0;
        try {
            return nativeGetGpuComputeUnits();
        } catch (UnsatisfiedLinkError ignored) {
            return 0;
        }
    }

    public static long getGpuVramMb() {
        if (!loaded || Boolean.getBoolean("tachyon.disableGpu")) return 0L;
        try {
            return nativeGetGpuVramMb();
        } catch (UnsatisfiedLinkError ignored) {
            return 0L;
        }
    }

    public static String getGpuSummary() {
        if (Boolean.getBoolean("tachyon.disableGpu")) return "GPU disabled by property";
        if (!loaded) {
            return "GPU Disabled (Pure JVM SIMD)";
        }
        try {
            byte[] buf = new byte[256];
            int len = nativeWriteGpuSummaryUtf8(buf);
            if (len <= 0) {
                return "No OpenCL GPU";
            }
            return new String(buf, 0, len, java.nio.charset.StandardCharsets.UTF_8);
        } catch (UnsatisfiedLinkError ignored) {
            return "GPU Probe Unavailable";
        }
    }

    public static boolean gpuBatchPerlinF32(
        int[] perm512,
        float xo,
        float yo,
        float zo,
        float[] xs,
        float[] ys,
        float[] zs,
        float[] out,
        int count
    ) {
        if (!loaded || count <= 0 || Boolean.getBoolean("tachyon.disableGpu")) {
            return false;
        }
        try {
            return nativeGpuBatchPerlinF32(perm512, xo, yo, zo, xs, ys, zs, out, count);
        } catch (UnsatisfiedLinkError ignored) {
            return false;
        }
    }

    public static String formatCapabilities(int mask) {
        if (mask == 0) {
            return "JAVA_SUPERWORD_SCALAR";
        }
        StringBuilder sb = new StringBuilder();
        if ((mask & CAP_AVX2) != 0) sb.append("AVX2+");
        if ((mask & CAP_FMA) != 0) sb.append("FMA+");
        if ((mask & CAP_BMI2) != 0) sb.append("BMI2+");
        if ((mask & CAP_SSE42) != 0) sb.append("SSE4.2+");
        if ((mask & CAP_POPCNT) != 0) sb.append("POPCNT+");
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '+') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    static native int nativeGetSimdCapabilities();

    static native void nativeBatchMorton3D(int[] xs, int[] ys, int[] zs, long[] outKeys, int count);

    static native int nativeBatchAabbBroadphase(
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
    );

    static native void nativeBatchImprovedNoise(
        int[] perm512,
        double xo,
        double yo,
        double zo,
        double[] xs,
        double[] ys,
        double[] zs,
        double[] outValues,
        int count
    );

    static native long nativeFastHash64(byte[] bytes, int offset, int len, long seed);

    static native boolean nativeApplyThreadEcoQos(boolean ecoMode);

    static native boolean nativeIsGpuAvailable();

    static native int nativeGetGpuComputeUnits();

    static native long nativeGetGpuVramMb();

    static native int nativeWriteGpuSummaryUtf8(byte[] outUtf8);

    static native boolean nativeGpuBatchPerlinF32(
        int[] perm512,
        float xo,
        float yo,
        float zo,
        float[] xs,
        float[] ys,
        float[] zs,
        float[] out,
        int count
    );

    static native int nativeBatchFrustumCull(
        float[] planes24,
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        byte[] outVis,
        int count
    );

    static native int nativeBatchVoxelOcclusionDda(
        float camX,
        float camY,
        float camZ,
        long[] secKeys,
        long[] secBits,
        int tableMask,
        float[] minX,
        float[] minY,
        float[] minZ,
        float[] maxX,
        float[] maxY,
        float[] maxZ,
        byte[] outVis,
        int count,
        int maxSteps
    );

    static native int nativeBatchParticleCull(
        float[] planes24,
        float camX,
        float camY,
        float camZ,
        float[] px,
        float[] py,
        float[] pz,
        float[] radius,
        float minTanSq,
        float maxDistSq,
        byte[] outVis,
        int count
    );
}
