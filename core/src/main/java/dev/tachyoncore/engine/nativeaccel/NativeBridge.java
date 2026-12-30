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
                Paths.get(System.getProperty("java.io.tmpdir"), "tachyoncore-native-2.0.0"),
                Paths.get(System.getProperty("user.home", "."), ".tachyoncore-native-2.0.0")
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
                    System.load(targetFile.toAbsolutePath().toString());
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
}
