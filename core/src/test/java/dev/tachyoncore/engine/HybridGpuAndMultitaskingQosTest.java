package dev.tachyoncore.engine;

import static org.junit.jupiter.api.Assertions.*;

import dev.tachyoncore.engine.hybrid.HardwareTierClassifier;
import dev.tachyoncore.engine.hybrid.HardwareTierClassifier.HardwareTier;
import dev.tachyoncore.engine.hybrid.HybridComputeRouter;
import dev.tachyoncore.engine.hybrid.MultitaskingQosGovernor;
import dev.tachyoncore.engine.nativeaccel.JavaSuperwordKernel;
import dev.tachyoncore.engine.nativeaccel.NativeBridge;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

final class HybridGpuAndMultitaskingQosTest {
    @Test
    void deferralKeepsCpuBudgetsWithoutCalibratingHardware() {
        HybridComputeRouter router=HybridComputeRouter.get();
        boolean calibrated=router.isCalibrated();
        for (int cores : new int[]{2,4,6,8,12,16,20,32,48}) {
            var schedule=HardwareTierClassifier.topology(cores,2);
            var details=HardwareTierClassifier.classifyForSpecs(cores,schedule.systemRamMb(),2,true,"external",12,8192);
            assertEquals(schedule.tier(),details.tier());
            assertEquals(schedule.optimalPWaveWorkers(),details.optimalPWaveWorkers());
            assertEquals(schedule.optimalBgEcoWorkers(),details.optimalBgEcoWorkers());
            assertEquals(schedule.regionCacheMb(),details.regionCacheMb());
            assertEquals("probe deferred",schedule.gpuSummary());
        }
        assertEquals(calibrated,router.isCalibrated());
    }

    @Test
    void disableGpuAlsoBlocksSummaryAndDirectDispatch() {
        String original=System.getProperty("tachyon.disableGpu");
        try {
            System.setProperty("tachyon.disableGpu","true");
            assertFalse(NativeBridge.isGpuAvailable());
            assertEquals("GPU disabled by property",NativeBridge.getGpuSummary());
            assertEquals(0,NativeBridge.getGpuComputeUnits());
            assertEquals(0L,NativeBridge.getGpuVramMb());
            float[] field={0f};
            assertFalse(NativeBridge.gpuBatchPerlinF32(new int[512],0,0,0,field,field,field,new float[1],1));
        } finally {
            if (original==null) System.clearProperty("tachyon.disableGpu");
            else System.setProperty("tachyon.disableGpu",original);
        }
    }

    @Test
    void hardwareClassifierScalesCleanlyFromEntryLaptopToExtremeWorkstation() {
        var entry = HardwareTierClassifier.classifyForSpecs(4, 4096, 1, false, "None", 0, 0);
        assertEquals(HardwareTier.ENTRY_LEAN, entry.tier());
        assertTrue(entry.optimalPWaveWorkers() <= 2);
        assertEquals(1, entry.optimalBgEcoWorkers());

        var mid = HardwareTierClassifier.classifyForSpecs(8, 16384, 2, true, "GTX 1050 Ti", 6, 4095);
        assertEquals(HardwareTier.MID_BALANCED, mid.tier());
        assertTrue(mid.optimalPWaveWorkers() >= 2 && mid.optimalPWaveWorkers() <= 4);

        var high = HardwareTierClassifier.classifyForSpecs(16, 32768, 2, true, "RTX 4070", 46, 12288);
        assertEquals(HardwareTier.HIGH_PERFORMANCE, high.tier());
        assertTrue(high.optimalPWaveWorkers() >= 6);

        var extreme = HardwareTierClassifier.classifyForSpecs(32, 65536, 2, true, "GTX 1050 Ti", 6, 4095);
        assertEquals(HardwareTier.EXTREME_HYBRID, extreme.tier());
        assertEquals(16, extreme.optimalPWaveWorkers());
        assertTrue(extreme.useWin32EcoQosForBackground());
    }

    @Test
    void multitaskingQosGovernorYieldsCleanlyWhenExternalAppsLoadCpu() {
        // Focused gaming (<18% external CPU): 100% worker budget
        assertEquals(1.00, MultitaskingQosGovernor.computeScaleForExternalLoad(0.05), 1e-6);
        assertEquals(1.00, MultitaskingQosGovernor.computeScaleForExternalLoad(0.18), 1e-6);

        // Moderate multitasking (e.g. Chrome + Discord at 41.5% external CPU): ~67.5% share
        double midScale = MultitaskingQosGovernor.computeScaleForExternalLoad(0.415);
        assertTrue(midScale > 0.60 && midScale < 0.75, "Mid multitasking scale=" + midScale);

        // Heavy background app (e.g. OBS 4K encoding / compiling at 70% CPU): polite 35% floor
        assertEquals(0.35, MultitaskingQosGovernor.computeScaleForExternalLoad(0.70), 1e-6);

        // Verify live Win32 EcoQoS thread tagging works on Windows hosts
        if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            boolean ecoOk = MultitaskingQosGovernor.get().tagCurrentThreadAsBackgroundEco();
            boolean restoreOk = MultitaskingQosGovernor.get().tagCurrentThreadAsForegroundWave(false);
            assertTrue(ecoOk && restoreOk, "Win32 EcoQoS + HighQoS toggle must succeed via JNI");
        }
    }

    @Test
    void hybridCpuGpuCoExecutionProducesAccuratePerlinFieldOnLiveHardware() {
        System.out.println("Host GPU Summary: " + NativeBridge.getGpuSummary());
        HybridComputeRouter router = HybridComputeRouter.get();
        router.ensureCalibrated();
        System.out.println("Hybrid Router   : " + router.describeHybridEngine());

        boolean hasGpu = NativeBridge.isGpuAvailable();
        if (hasGpu) {
            assertTrue(router.isGpuActive(), "Expected HybridComputeRouter to activate GPU co-execution");
        } else {
            assertFalse(router.isGpuActive(), "Expected pure-CPU fallback on headless hosts without OpenCL GPU");
        }

        int[] perm512 = new int[512];
        for (int i = 0; i < 256; i++) {
            perm512[i] = (i * 173 + 29) & 255;
            perm512[i + 256] = perm512[i];
        }
        int n = 32_768;
        float[] xs = new float[n];
        float[] ys = new float[n];
        float[] zs = new float[n];
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            xs[i] = (i & 127) * 0.0625f - 8.25f;
            ys[i] = ((i >>> 7) & 15) * 0.125f + 1.5f;
            zs[i] = (i >>> 11) * 0.0625f + 4.75f;
        }

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            long beforeDispatches = router.getHybridDispatches();
            router.evaluateHybridPerlinFieldF32(perm512, 3.25f, -1.5f, 7.75f, xs, ys, zs, out, n, pool);
            if (hasGpu) {
                assertTrue(router.getHybridDispatches() > beforeDispatches, "Expected hybrid GPU+CPU dispatch");
                assertTrue(router.getGpuSamplesEvaluated() > 0, "Expected OpenCL GPU to process split slice");
            }

            // Check accuracy across BOTH the GPU slice (head) and CPU slice (tail)
            for (int idx = 0; idx < n; idx += 251) {
                float expected = (float) JavaSuperwordKernel.improvedNoiseSingle(
                    perm512, 3.25, -1.5, 7.75, xs[idx], ys[idx], zs[idx], 0.0, 0.0
                );
                assertEquals(expected, out[idx], 2e-4f, "Hybrid mismatch at index " + idx);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
