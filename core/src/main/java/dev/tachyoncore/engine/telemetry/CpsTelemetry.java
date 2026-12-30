package dev.tachyoncore.engine.telemetry;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lock-Free CPS (Chunks Per Second), Chunk Latency, Region I/O Dedup, Frustum Prefetch,
 * and Exact-Seed World Parity Telemetry Store.
 */
public final class CpsTelemetry {
    private static final CpsTelemetry INSTANCE = new CpsTelemetry();

    private volatile double vanillaBurstPreGenCps = 0.0;
    private volatile double tachyonBurstPreGenCps = 0.0;
    private volatile double vanillaBurstP50Ms = 0.0;
    private volatile double vanillaBurstP95Ms = 0.0;
    private volatile double tachyonBurstP50Ms = 0.0;
    private volatile double tachyonBurstP95Ms = 0.0;

    private volatile double vanillaGameplayUnderLoadCps = 0.0;
    private volatile double tachyonGameplayUnderLoadCps = 0.0;

    private volatile double coldDiskReloadCps = 0.0;
    private volatile int coldDiskReloadChunks = 0;

    private final AtomicLong stageBoosterTasksDrained = new AtomicLong(0);
    private final AtomicLong parallelStagesOffloaded = new AtomicLong(0);
    private final AtomicLong parallelFeatureDagTasks = new AtomicLong(0);
    private final AtomicLong frustumPrefetchesIssued = new AtomicLong(0);
    private final AtomicLong regionChunksRead = new AtomicLong(0);
    private final AtomicLong regionBytesWritten = new AtomicLong(0);
    private final AtomicLong regionWritesSkipped = new AtomicLong(0);
    private final AtomicLong regionBytesSaved = new AtomicLong(0);
    private final AtomicLong zeroCopyNettyBytes = new AtomicLong(0);

    private volatile long exactSeedBlocksVerified = 0L;
    private volatile long exactSeedBlockMismatches = 0L;
    private volatile long exactSeedBiomesVerified = 0L;
    private volatile long exactSeedBiomeMismatches = 0L;
    private volatile int exactSeedVoronoiSamples = 0;
    private volatile int exactSeedVoronoiMismatches = 0;
    private volatile int offThreadJournalMutationsVerified = 0;

    private CpsTelemetry() {}

    public static CpsTelemetry get() {
        return INSTANCE;
    }

    public void recordBurstPreGen(
        double vanillaCps,
        double tachyonCps,
        double vP50,
        double vP95,
        double tP50,
        double tP95
    ) {
        this.vanillaBurstPreGenCps = vanillaCps;
        this.tachyonBurstPreGenCps = tachyonCps;
        this.vanillaBurstP50Ms = vP50;
        this.vanillaBurstP95Ms = vP95;
        this.tachyonBurstP50Ms = tP50;
        this.tachyonBurstP95Ms = tP95;
    }

    public void recordGameplayUnderLoadCps(double vanillaCps, double tachyonCps) {
        this.vanillaGameplayUnderLoadCps = vanillaCps;
        this.tachyonGameplayUnderLoadCps = tachyonCps;
    }

    public void recordColdDiskReload(int chunks, double cps) {
        this.coldDiskReloadChunks = chunks;
        this.coldDiskReloadCps = cps;
    }

    public void recordStageBoosterTasks(int count) {
        if (count > 0) {
            stageBoosterTasksDrained.addAndGet(count);
        }
    }

    public void recordParallelStageOffload() {
        parallelStagesOffloaded.incrementAndGet();
    }

    public void recordParallelFeatureDagTask() {
        parallelFeatureDagTasks.incrementAndGet();
    }

    public void recordFrustumPrefetch() {
        frustumPrefetchesIssued.incrementAndGet();
    }

    public void recordRegionChunkRead() {
        regionChunksRead.incrementAndGet();
    }

    public void recordRegionBytesWritten(int bytes) {
        if (bytes > 0) {
            regionBytesWritten.addAndGet(bytes);
        }
    }

    public void recordRegionWriteSkipped(int bytes) {
        regionWritesSkipped.incrementAndGet();
        if (bytes > 0) {
            regionBytesSaved.addAndGet(bytes);
        }
    }

    public void recordZeroCopyNettyPacket(int uncompressedBytes) {
        TickTelemetry.get().recordZeroCopyNettyPacket();
        if (uncompressedBytes > 0) {
            zeroCopyNettyBytes.addAndGet(uncompressedBytes);
        }
    }

    public long getZeroCopyNettyBytes() {
        return zeroCopyNettyBytes.get();
    }

    public void recordExactSeedParity(
        long blocksVerified,
        long blockMismatches,
        long biomesVerified,
        long biomeMismatches,
        int voronoiSamples,
        int voronoiMismatches
    ) {
        this.exactSeedBlocksVerified = blocksVerified;
        this.exactSeedBlockMismatches = blockMismatches;
        this.exactSeedBiomesVerified = biomesVerified;
        this.exactSeedBiomeMismatches = biomeMismatches;
        this.exactSeedVoronoiSamples = voronoiSamples;
        this.exactSeedVoronoiMismatches = voronoiMismatches;
    }

    public void recordOffThreadJournalMutationsVerified(int count) {
        this.offThreadJournalMutationsVerified = count;
    }

    public double getVanillaBurstPreGenCps() { return vanillaBurstPreGenCps; }
    public double getTachyonBurstPreGenCps() { return tachyonBurstPreGenCps; }
    public double getBurstPreGenSpeedup() {
        return vanillaBurstPreGenCps > 0.001 ? tachyonBurstPreGenCps / vanillaBurstPreGenCps : 1.0;
    }
    public double getVanillaBurstP50Ms() { return vanillaBurstP50Ms; }
    public double getVanillaBurstP95Ms() { return vanillaBurstP95Ms; }
    public double getTachyonBurstP50Ms() { return tachyonBurstP50Ms; }
    public double getTachyonBurstP95Ms() { return tachyonBurstP95Ms; }

    public double getVanillaGameplayUnderLoadCps() { return vanillaGameplayUnderLoadCps; }
    public double getTachyonGameplayUnderLoadCps() { return tachyonGameplayUnderLoadCps; }
    public double getGameplayUnderLoadSpeedup() {
        return vanillaGameplayUnderLoadCps > 0.001 ? tachyonGameplayUnderLoadCps / vanillaGameplayUnderLoadCps : 1.0;
    }

    public double getColdDiskReloadCps() { return coldDiskReloadCps; }
    public int getColdDiskReloadChunks() { return coldDiskReloadChunks; }

    public long getStageBoosterTasksDrained() { return stageBoosterTasksDrained.get(); }
    public long getParallelStagesOffloaded() { return parallelStagesOffloaded.get(); }
    public long getParallelFeatureDagTasks() { return parallelFeatureDagTasks.get(); }
    public long getFrustumPrefetchesIssued() { return frustumPrefetchesIssued.get(); }
    public long getRegionChunksRead() { return regionChunksRead.get(); }
    public long getRegionBytesWritten() { return regionBytesWritten.get(); }
    public long getRegionWritesSkipped() { return regionWritesSkipped.get(); }
    public long getRegionBytesSaved() { return regionBytesSaved.get(); }

    public long getExactSeedBlocksVerified() { return exactSeedBlocksVerified; }
    public long getExactSeedBlockMismatches() { return exactSeedBlockMismatches; }
    public long getExactSeedBiomesVerified() { return exactSeedBiomesVerified; }
    public long getExactSeedBiomeMismatches() { return exactSeedBiomeMismatches; }
    public int getExactSeedVoronoiSamples() { return exactSeedVoronoiSamples; }
    public int getExactSeedVoronoiMismatches() { return exactSeedVoronoiMismatches; }
    public int getOffThreadJournalMutationsVerified() { return offThreadJournalMutationsVerified; }

    public String formatSummary() {
        return String.format(
            Locale.ROOT,
            "CPS[BurstPreGen=%.1f vs %.1f CPS (%.2fx) | UnderLoad=%.1f vs %.1f CPS (%.2fx) | DiskReload=%.1f CPS | ParWorldgen=%d+%d | StageBoost=%d | FrustumPrefetch=%d | RegionDedup=%d skips (%.1f KB saved) | SeedParity=%d/%d blk err, %d/%d bio err]",
            tachyonBurstPreGenCps, vanillaBurstPreGenCps, getBurstPreGenSpeedup(),
            tachyonGameplayUnderLoadCps, vanillaGameplayUnderLoadCps, getGameplayUnderLoadSpeedup(),
            coldDiskReloadCps,
            parallelStagesOffloaded.get(),
            parallelFeatureDagTasks.get(),
            stageBoosterTasksDrained.get(),
            frustumPrefetchesIssued.get(),
            regionWritesSkipped.get(),
            regionBytesSaved.get() / 1024.0,
            exactSeedBlockMismatches, exactSeedBlocksVerified,
            exactSeedBiomeMismatches, exactSeedBiomesVerified
        );
    }
}
