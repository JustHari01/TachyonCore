package dev.tachyoncore.engine.scheduler;

/**
 * Policy gate deciding whether a spatial entity wave carries enough work to justify
 * multi-threaded worker dispatch versus sequential server-thread execution.
 */
public final class WaveDispatchPolicy {
    public static final int DEFAULT_MIN_WAVE_ENTITIES =
        Integer.getInteger("tachyon.minParallelWaveEntities", 64);

    private WaveDispatchPolicy() {}

    /**
     * Returns {@code true} if the wave should be dispatched to worker threads.
     *
     * @param waveTasks       number of independent slices in the wave
     * @param entitiesInWave  total entities across all slices in the wave
     * @param minWaveEntities minimum entities required in normal mode (floored at 2)
     * @param selftestMode    whether selftest mode is active (forces dispatch for any non-empty wave)
     * @return {@code true} to dispatch via {@link TopologyAwareScheduler}
     */
    public static boolean shouldDispatchToWorkers(
        int waveTasks,
        int entitiesInWave,
        int minWaveEntities,
        boolean selftestMode
    ) {
        if (selftestMode) {
            return waveTasks >= 1 && entitiesInWave > 0;
        }
        int minEntities = Math.max(2, minWaveEntities);
        if (waveTasks < 2 || entitiesInWave < minEntities) {
            return false;
        }
        // Avoid micro-wave barrier overhead when a wave is fragmented into tiny per-task slices,
        // while keeping small explicit test thresholds (<= 16) directly controllable.
        return minWaveEntities <= 16
            || entitiesInWave >= 96
            || (entitiesInWave / waveTasks) >= 16;
    }
}
