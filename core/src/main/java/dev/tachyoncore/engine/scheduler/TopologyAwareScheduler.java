package dev.tachyoncore.engine.scheduler;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.hybrid.HardwareTierClassifier;
import dev.tachyoncore.engine.hybrid.HybridComputeRouter;
import dev.tachyoncore.engine.hybrid.MultitaskingQosGovernor;
import dev.tachyoncore.engine.spatial.DeferredMutationJournal;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * Hardware-Topology-Aware 3-Lane Scheduler:
 *  - Lane 1 (P-Tier Critical Barrier): Sub-5us spin-then-park ParallelWaveBarrier workers
 *    ("Tachyon-PWorker-N") for conflict-free Spatial Island Entity & BlockEntity waves.
 *  - Lane 2 (Throughput-Tier Worldgen/Chunk): PID-governed bounded background pool
 *    ("Tachyon-BgWorker-N") respecting Valkyrien Skies, Distant Horizons & createportal core budgets.
 *  - Lane 3 (Async I/O): Java 21 Virtual Threads (via VirtualThreadBridge) or daemon I/O pool.
 */
public final class TopologyAwareScheduler {
    private static volatile TopologyAwareScheduler INSTANCE;

    private final int logicalCores;
    private final int reservedCores;
    private final int pTierWorkerCount;
    private final int bgWorkerCount;
    private final HardwareTierClassifier.ProfileSpec hardwareSpec;
    private final boolean deferHybrid = !"false".equalsIgnoreCase(System.getProperty("tachyon.lazyHybrid"));

    private final ParallelWaveBarrier waveBarrier;
    private final ExecutorService backgroundPool;
    private final ExecutorService ioPool;
    private final PidGovernor pidGovernor;
    private final DeferredMutationJournal[] workerJournals;

    private TopologyAwareScheduler() {
        this.logicalCores = Math.max(2, Runtime.getRuntime().availableProcessors());
        EcosystemCompatController compat = EcosystemCompatController.get();
        this.reservedCores = compat.computeReservedThreads(this.logicalCores);
        HardwareTierClassifier.ProfileSpec baseSpec = deferHybrid
                ? HardwareTierClassifier.topology(logicalCores,reservedCores) : HardwareTierClassifier.detect();
        this.hardwareSpec = HardwareTierClassifier.classifyForSpecs(
            this.logicalCores,
            baseSpec.systemRamMb(),
            this.reservedCores,
            baseSpec.gpuAvailable(),
            baseSpec.gpuSummary(),
            baseSpec.gpuComputeUnits(),
            baseSpec.gpuVramMb()
        );

        int explicit = TachyonConfig.get().explicitWorkerThreads;
        if (explicit > 0) {
            int usableCores = Math.max(2, this.logicalCores - this.reservedCores);
            this.pTierWorkerCount = Math.min(explicit, Math.max(1, usableCores));
        } else {
            this.pTierWorkerCount = this.hardwareSpec.optimalPWaveWorkers();
        }
        this.bgWorkerCount = this.hardwareSpec.optimalBgEcoWorkers();

        this.waveBarrier = new ParallelWaveBarrier(this.pTierWorkerCount, "Tachyon-PWorker-");
        TachyonWorkerThread[] workers = this.waveBarrier.getWorkers();
        this.workerJournals = new DeferredMutationJournal[workers.length];
        for (int i = 0; i < workers.length; i++) {
            this.workerJournals[i] = workers[i].getJournal();
        }

        AtomicInteger bgSeq = new AtomicInteger(1);
        ThreadFactory bgFactory = r -> {
            Thread t = new Thread(() -> {
                // Pin background worker to Win32 EcoQoS (E-Cores on hybrid CPUs + BELOW_NORMAL)
                // so user multitasking (Browser, OBS, Discord, IDE) is NEVER starved!
                MultitaskingQosGovernor.get().tagCurrentThreadAsBackgroundEco();
                r.run();
            }, "Tachyon-BgWorker-" + bgSeq.getAndIncrement());
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return t;
        };
        this.backgroundPool = Executors.newFixedThreadPool(this.bgWorkerCount, bgFactory);
        // No eager driver, benchmark arrays or thread solely for unused calibration.
        if (!deferHybrid) this.backgroundPool.execute(() -> HybridComputeRouter.get().ensureCalibrated());
        this.ioPool = VirtualThreadBridge.createIoExecutor(Math.max(2, this.bgWorkerCount / 2));
        this.pidGovernor = new PidGovernor(1, this.bgWorkerCount, TachyonConfig.get().targetMspt);
    }

    public static TopologyAwareScheduler get() {
        TopologyAwareScheduler inst = INSTANCE;
        if (inst == null) {
            synchronized (TopologyAwareScheduler.class) {
                inst = INSTANCE;
                if (inst == null) {
                    inst = new TopologyAwareScheduler();
                    INSTANCE = inst;
                }
            }
        }
        return inst;
    }

    public void executeWave(int count, IntConsumer task, BooleanSupplier queueOnlyPump) {
        executeWave(count, 0, task, queueOnlyPump);
    }

    public void executeWave(int taskCount, int totalWorkUnits, IntConsumer task, BooleanSupplier queueOnlyPump) {
        waveBarrier.executeWave(taskCount, totalWorkUnits, task, queueOnlyPump);
        DeferredMutationJournal.replayDeterministically(workerJournals);
    }

    public void submitBackground(Runnable task) {
        backgroundPool.execute(task);
    }

    public void submitIo(Runnable task) {
        ioPool.execute(task);
    }

    public int updatePidGovernor(double tickMspt) {
        double qosScale = MultitaskingQosGovernor.get().sampleAndComputeConcurrencyScale();
        int pidPermits = pidGovernor.update(tickMspt);
        return Math.max(1, (int) Math.round(pidPermits * qosScale));
    }

    public ExecutorService getBackgroundPool() {
        return backgroundPool;
    }

    public HardwareTierClassifier.ProfileSpec getHardwareSpec() {
        if (!deferHybrid) return hardwareSpec;
        // Explicit detailed queries still return real GPU capabilities and use original worker sizing.
        var probe=HardwareTierClassifier.detect();
        return HardwareTierClassifier.classifyForSpecs(logicalCores,hardwareSpec.systemRamMb(),reservedCores,
            probe.gpuAvailable(),probe.gpuSummary(),probe.gpuComputeUnits(),probe.gpuVramMb());
    }

    public boolean isHybridDeferred() { return deferHybrid; }

    public PidGovernor getPidGovernor() {
        return pidGovernor;
    }

    public int getLogicalCores() {
        return logicalCores;
    }

    public int getReservedCores() {
        return reservedCores;
    }

    public int getPTierWorkerCount() {
        return pTierWorkerCount;
    }

    public int getBgWorkerCount() {
        return bgWorkerCount;
    }

    public String describeTopology() {
        return "Tier=" + hardwareSpec.tier().name()
            + " | CPU=" + logicalCores + "T/" + (hardwareSpec.systemRamMb() / 1024) + "GB"
            + " (Reserved=" + reservedCores
            + ", P-Wave=" + pTierWorkerCount
            + ", BgEco=" + bgWorkerCount
            + ", IO=" + (VirtualThreadBridge.isVirtualThreadsSupported() ? "Java21-VT" : "DaemonPool")
            + ") | " + MultitaskingQosGovernor.get().describeQosState();
    }

    /**
     * Clears per-worker L1 chunk references on server/world shutdown so old ServerLevels can be GC'd (BL-17).
     */
    public void clearAllWorkerCaches() {
        waveBarrier.clearAllWorkerChunkCaches();
    }

    public void shutdown() {
        clearAllWorkerCaches();
        waveBarrier.shutdown();
        backgroundPool.shutdownNow();
        ioPool.shutdownNow();
    }
}
