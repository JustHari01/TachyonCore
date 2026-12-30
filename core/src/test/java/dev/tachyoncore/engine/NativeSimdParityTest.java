package dev.tachyoncore.engine;

import static org.junit.jupiter.api.Assertions.*;

import dev.tachyoncore.engine.nativeaccel.JavaSuperwordKernel;
import dev.tachyoncore.engine.nativeaccel.NativeBridge;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import dev.tachyoncore.engine.worldgen.VectorizedNoiseAccelerator;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

final class NativeSimdParityTest {
    @Test
    void nativeRustSimdLoadsOnWindowsX64() {
        System.out.println("NativeBridge status: " + NativeBridge.getLoadStatus());
        System.out.println("SimdKernel tier    : " + SimdKernel.describeTier());
        assertTrue(NativeBridge.isNativeActive(), "Expected Rust AVX2/FMA/BMI2 native DLL to load on host");
        assertTrue((NativeBridge.getSimdCapabilities() & NativeBridge.CAP_AVX2) != 0, "Expected AVX2");
        assertTrue((NativeBridge.getSimdCapabilities() & NativeBridge.CAP_FMA) != 0, "Expected FMA");
        assertTrue((NativeBridge.getSimdCapabilities() & NativeBridge.CAP_BMI2) != 0, "Expected BMI2");
    }

    @Test
    void morton3dNativeMatchesJavaBitForBit() {
        int n = 4096;
        Random rng = new Random(12345L);
        int[] xs = new int[n];
        int[] ys = new int[n];
        int[] zs = new int[n];
        for (int i = 0; i < n; i++) {
            xs[i] = rng.nextInt(200_000) - 100_000;
            ys[i] = rng.nextInt(400) - 64;
            zs[i] = rng.nextInt(200_000) - 100_000;
        }
        long[] nativeOut = new long[n];
        long[] javaOut = new long[n];
        SimdKernel.batchMorton3D(xs, ys, zs, nativeOut, n);
        JavaSuperwordKernel.batchMorton3D(xs, ys, zs, javaOut, n);
        assertArrayEquals(javaOut, nativeOut, "BMI2 Morton3D must match Java Superword bit-for-bit");
    }

    @Test
    void aabbBroadphaseNativeMatchesJavaExactly() {
        int n = 513;
        float[] minX = new float[n], minY = new float[n], minZ = new float[n];
        float[] maxX = new float[n], maxY = new float[n], maxZ = new float[n];
        int[] idx = new int[n];
        for (int i = 0; i < n; i++) {
            float x = i * 0.22f;
            float y = (i % 6) * 0.35f;
            float z = (i % 5) * 0.35f;
            minX[i] = x;
            minY[i] = y;
            minZ[i] = z;
            maxX[i] = x + 0.75f;
            maxY[i] = y + 1.8f;
            maxZ[i] = z + 0.75f;
            idx[i] = i * 3;
        }
        int maxPairs = 12_000;
        int[] nativePairs = new int[maxPairs * 2];
        int[] javaPairs = new int[maxPairs * 2];

        int nc = SimdKernel.batchAabbBroadphase(minX, minY, minZ, maxX, maxY, maxZ, idx, n, 24, nativePairs, maxPairs);
        int jc = JavaSuperwordKernel.batchAabbBroadphase(minX, minY, minZ, maxX, maxY, maxZ, idx, n, 24, javaPairs, maxPairs);

        assertEquals(jc, nc, "AVX2 pair count must equal scalar reference");
        assertTrue(nc > 500, "Expected substantial collision pairs");
        assertArrayEquals(Arrays.copyOf(javaPairs, jc * 2), Arrays.copyOf(nativePairs, nc * 2));
    }

    @Test
    void improvedNoiseNativeAvx2FmaMatchesJavaReference() {
        byte[] p256 = new byte[256];
        Random rng = new Random(999L);
        for (int i = 0; i < 256; i++) p256[i] = (byte) i;
        for (int i = 255; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            byte t = p256[i]; p256[i] = p256[j]; p256[j] = t;
        }
        int[] perm512 = VectorizedNoiseAccelerator.expandPermTable(p256);

        int n = 1029;
        double[] xs = new double[n], ys = new double[n], zs = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = i * 0.173 - 71.25;
            ys[i] = i * 0.089 + 4.125;
            zs[i] = -i * 0.141 + 19.75;
        }
        double[] nativeOut = new double[n];
        double[] javaOut = new double[n];
        SimdKernel.batchImprovedNoise(perm512, 11.5, -7.25, 43.125, xs, ys, zs, nativeOut, n);
        JavaSuperwordKernel.batchImprovedNoise(perm512, 11.5, -7.25, 43.125, xs, ys, zs, javaOut, n);

        for (int i = 0; i < n; i++) {
            assertEquals(
                Double.doubleToRawLongBits(javaOut[i]),
                Double.doubleToRawLongBits(nativeOut[i]),
                "BL-21 exact 0-ULP ImprovedNoise mismatch at " + i + ": java=" + javaOut[i] + " native=" + nativeOut[i]
            );
        }
    }

    @Test
    void fastHash64DeterministicAndAvalanching() {
        byte[] a = new byte[512];
        byte[] b = new byte[512];
        for (int i = 0; i < 512; i++) {
            a[i] = (byte) (i * 31 + 7);
            b[i] = a[i];
        }
        b[257] ^= 1;
        long ha1 = SimdKernel.fastHash64(a, 0, a.length, 0xCAFEBABEL);
        long ha2 = SimdKernel.fastHash64(a, 0, a.length, 0xCAFEBABEL);
        long hb = SimdKernel.fastHash64(b, 0, b.length, 0xCAFEBABEL);
        assertEquals(ha1, ha2);
        assertNotEquals(ha1, hb);
    }

    @Test
    void worldIntegrityVerifierProvesZeroUlpBitExactMojangTerrainParity() {
        dev.tachyoncore.engine.worldgen.WorldIntegrityVerifier.ParityAuditResult audit =
            dev.tachyoncore.engine.worldgen.WorldIntegrityVerifier.verifyBitExactMojangNoiseParity();
        System.out.println("Terrain Parity Audit: " + audit.describe());
        assertTrue(audit.passedZeroUlp(), "Canonical worldgen noise MUST be 0.0 ULP bit-exact with Mojang: " + audit.describe());
        assertTrue(audit.samplesTested() >= 34_830, "Expected >= 34,830 samples across all 9 kernels, got " + audit.samplesTested());
        assertEquals(0L, audit.maxUlpDiff());
        assertEquals(0.0, audit.maxAbsError());
    }
}
