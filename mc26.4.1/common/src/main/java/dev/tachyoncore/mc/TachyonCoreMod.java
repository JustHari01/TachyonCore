package dev.tachyoncore.mc;

import dev.tachyoncore.engine.client.ClientFpsEngine;
import dev.tachyoncore.engine.compat.CompanionModMatrix;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.hybrid.HybridComputeRouter;
import dev.tachyoncore.engine.memory.AdaptiveGcAdvisor;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import dev.tachyoncore.engine.scheduler.TopologyAwareScheduler;
import dev.tachyoncore.mc.panama.PanamaCriticalBridge;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Loader-agnostic TachyonCore bootstrap (12-Pillar Multi-Core + Hybrid OpenCL GPU + Multitasking EcoQoS).
 */
public final class TachyonCoreMod {
    public static final String MOD_ID = "tachyoncore";
    public static final String VERSION = "3.0.0";
    public static final String MC_VERSION = "26.4.1";

    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static volatile String activeLoader = "unknown";

    private TachyonCoreMod() {}

    public static void init(String loaderName) {
        activeLoader = loaderName;
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        EcosystemCompatController compat = EcosystemCompatController.get();
        if (compat.isBenchmarkObserverOnly()) {
            System.out.println(
                "[TachyonCore] Benchmark Observer-Only Mode (MC " + MC_VERSION + " / " + loaderName
                + ") | OptimizationMixins=0 | Workers=0 | Companions=[" + CompanionModMatrix.get().formatSummary() + "]"
            );
            return;
        }
        TachyonConfig.get().loadOrCreate(Paths.get("config", "tachyoncore.properties"));
        PanamaCriticalBridge panama = PanamaCriticalBridge.get();
        if (panama.isActive()) {
            ClientFpsEngine.get().setNativeBackend(panama);
            SimdKernel.setFastProvider(panama);
        }
        TopologyAwareScheduler scheduler = TopologyAwareScheduler.get();
        String hybrid = scheduler.isHybridDeferred() ? "deferred until requested" : HybridComputeRouter.get().describeHybridEngine();

        System.out.println(
            "[TachyonCore] Initialized v" + VERSION + " (MC " + MC_VERSION + " / " + loaderName + ")"
            + " | SIMD=" + SimdKernel.describeTier()
            + " | Panama=" + panama.getName()
            + " | Hybrid=" + hybrid
            + " | " + scheduler.describeTopology()
            + " | " + AdaptiveGcAdvisor.get().formatMemorySummary()
            + " | Companions=[" + CompanionModMatrix.get().formatSummary() + "]"
            + " | ReservedThreads=" + compat.computeReservedThreads(scheduler.getLogicalCores())
        );
        String advisor = compat.getAlphaAdvisorWarning();
        if (!advisor.isEmpty()) {
            System.out.println(advisor);
        }
    }

    public static String getActiveLoader() {
        return activeLoader;
    }
}
