package dev.tachyoncore.engine.hybrid;

import dev.tachyoncore.engine.nativeaccel.NativeBridge;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;

/**
 * Universal 4-Tier Hardware Auto-Classifier.
 * Tunes TachyonCore automatically for ANY PC from 4-thread 8GB laptops to 32-thread
 * Hybrid P+E Core desktops with Discrete OpenCL GPUs so every machine achieves maximum
 * smoothness without memory thrashing or desktop multitasking lag.
 */
public final class HardwareTierClassifier {
    public enum HardwareTier {
        /** 2-4 logical threads or <= 6 GB system RAM (Ultrabooks, budget PCs, VPS). */
        ENTRY_LEAN,
        /** 5-8 logical threads (Mainstream Core i5 / Ryzen 5 laptops & desktops). */
        MID_BALANCED,
        /** 9-16 logical threads (High-end Core i7 / Ryzen 7 gaming rigs). */
        HIGH_PERFORMANCE,
        /** 17+ logical threads (Hybrid P+E Core i9-13900K/14900K, Ryzen 9 7950X/9950X, Threadripper). */
        EXTREME_HYBRID
    }

    public record ProfileSpec(
        HardwareTier tier,
        int logicalCores,
        long systemRamMb,
        boolean gpuAvailable,
        String gpuSummary,
        int gpuComputeUnits,
        long gpuVramMb,
        int optimalPWaveWorkers,
        int optimalBgEcoWorkers,
        int regionCacheMb,
        boolean useWin32EcoQosForBackground
    ) {}

    private static volatile ProfileSpec DETECTED;

    private HardwareTierClassifier() {}

    /** Topology depends on CPU and RAM. Never open an OpenCL context solely to size a pool. */
    public static ProfileSpec topology(int logicalCores,int reservedCores) {
        return classifyForSpecs(logicalCores,queryPhysicalMemoryMb(),reservedCores,false,"probe deferred",0,0);
    }

    public static ProfileSpec detect() {
        ProfileSpec spec = DETECTED;
        if (spec == null) {
            synchronized (HardwareTierClassifier.class) {
                spec = DETECTED;
                if (spec == null) {
                    spec = computeSpec();
                    DETECTED = spec;
                }
            }
        }
        return spec;
    }

    public static ProfileSpec classifyForSpecs(
        int logicalCores,
        long systemRamMb,
        int reservedCores,
        boolean gpuAvailable,
        String gpuSummary,
        int gpuCus,
        long gpuVramMb
    ) {
        int usable = Math.max(1, logicalCores - reservedCores);
        HardwareTier tier;
        int pWorkers;
        int bgWorkers;
        int cacheMb;

        if (logicalCores <= 4 || systemRamMb <= 6144) {
            tier = HardwareTier.ENTRY_LEAN;
            pWorkers = Math.max(1, Math.min(2, usable));
            bgWorkers = 1;
            cacheMb = 16;
        } else if (logicalCores <= 8 || systemRamMb <= 12288) {
            tier = HardwareTier.MID_BALANCED;
            pWorkers = Math.max(2, Math.min(4, usable));
            bgWorkers = Math.max(2, Math.min(3, usable - 1));
            cacheMb = 32;
        } else if (logicalCores <= 16) {
            tier = HardwareTier.HIGH_PERFORMANCE;
            pWorkers = Math.max(4, Math.min(10, usable));
            bgWorkers = Math.max(3, Math.min(6, usable / 2));
            cacheMb = 64;
        } else {
            tier = HardwareTier.EXTREME_HYBRID;
            pWorkers = Math.max(6, Math.min(16, usable));
            bgWorkers = Math.max(4, Math.min(12, usable / 2));
            cacheMb = 96;
        }

        return new ProfileSpec(
            tier,
            logicalCores,
            systemRamMb,
            gpuAvailable,
            gpuSummary,
            gpuCus,
            gpuVramMb,
            pWorkers,
            bgWorkers,
            cacheMb,
            true // Background workers ALWAYS use EcoQoS / BELOW_NORMAL to protect user multitasking!
        );
    }

    private static ProfileSpec computeSpec() {
        int cores = Math.max(2, Runtime.getRuntime().availableProcessors());
        long ramMb = queryPhysicalMemoryMb();
        boolean gpu = NativeBridge.isGpuAvailable();
        String gpuName = NativeBridge.getGpuSummary();
        int cus = gpu ? NativeBridge.getGpuComputeUnits() : 0;
        long vram = gpu ? NativeBridge.getGpuVramMb() : 0;
        return classifyForSpecs(cores, ramMb, 2, gpu, gpuName, cus, vram);
    }

    private static long queryPhysicalMemoryMb() {
        try {
            Object osBean = ManagementFactory.getOperatingSystemMXBean();
            Class<?> pubIface = Class.forName("com.sun.management.OperatingSystemMXBean");
            if (pubIface.isInstance(osBean)) {
                for (String methodName : new String[]{"getTotalMemorySize", "getTotalPhysicalMemorySize"}) {
                    try {
                        Method m = pubIface.getMethod(methodName);
                        Object val = m.invoke(osBean);
                        if (val instanceof Number num && num.longValue() > 0) {
                            return num.longValue() / (1024L * 1024L);
                        }
                    } catch (NoSuchMethodException ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return Math.max(8192L, (Runtime.getRuntime().maxMemory() * 4L) / (1024L * 1024L));
    }
}
