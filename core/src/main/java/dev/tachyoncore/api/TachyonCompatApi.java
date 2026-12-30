package dev.tachyoncore.api;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;

/**
 * Public zero-dependency compatibility API for third-party and bridge mods
 * (including createportal, Valkyrien Skies addons, Create addons, and Distant Horizons bridges).
 */
public final class TachyonCompatApi {
    private TachyonCompatApi() {}

    public static boolean isTachyonWorkerThread() {
        return Thread.currentThread() instanceof TachyonWorkerThread;
    }

    public static void pinEntityClass(Class<?> entityClass) {
        if (entityClass != null) {
            EcosystemCompatController.get().pinEntityClassPrefix(entityClass.getName());
        }
    }

    public static void pinEntityClassPrefix(String packageOrClassPrefix) {
        EcosystemCompatController.get().pinEntityClassPrefix(packageOrClassPrefix);
    }

    public static void pinEntityNamespace(String namespace) {
        EcosystemCompatController.get().pinEntityNamespace(namespace);
    }

    public static void pinEntityId(String entityTypeId) {
        EcosystemCompatController.get().pinEntityId(entityTypeId);
    }

    public static void registerReservedThreadBudget(String modId, int threads) {
        EcosystemCompatController.get().registerReservedThreadBudget(modId, threads);
    }

    public static boolean isShipyardChunk(int chunkX, int chunkZ) {
        return EcosystemCompatController.isShipyardChunk(chunkX, chunkZ);
    }

    public static boolean isNativeSimdActive() {
        return SimdKernel.isNativeAccelerated();
    }

    public static String getActiveCompatReport() {
        return EcosystemCompatController.get().buildDiagnosticReport(
            Runtime.getRuntime().availableProcessors()
        );
    }

    public static String getHybridComputeReport() {
        return dev.tachyoncore.engine.hybrid.HybridComputeRouter.get().describeHybridEngine();
    }

    public static String getMultitaskingQosReport() {
        return dev.tachyoncore.engine.hybrid.MultitaskingQosGovernor.get().describeQosState();
    }
}
