package dev.tachyoncore.engine.ai;

/**
 * Distance-Stratified Temporal AI LOD Controller with Golden-Ratio Phase Staggering.
 * Smoothly distributes non-critical distant ambient AI evaluations across ticks with zero
 * sawtooth spikes, while waking immediately to full 20 TPS on damage, combat target,
 * leashing, player proximity, or vehicle/ship interaction.
 */
public final class TemporalAiLodController {
    private static final int GOLDEN_RATIO_32 = 0x9E3779B9;
    public static final double NEAR_RANGE_SQ = 36.0 * 36.0;
    public static final double MID_RANGE_SQ = 64.0 * 64.0;

    private TemporalAiLodController() {}

    /**
     * Returns true if this distant ambient mob may safely skip its heavy AI sensor step
     * on `serverTick` without noticeable gameplay impact.
     */
    public static boolean shouldSkipAmbientAiStep(
        int entityId,
        long serverTick,
        double nearestPlayerDistSq,
        boolean hasCombatTarget,
        boolean recentlyHurt,
        boolean isLeashedOrRiding,
        boolean isPersistentSpecial
    ) {
        if (hasCombatTarget || recentlyHurt || isLeashedOrRiding || isPersistentSpecial) {
            return false;
        }
        if (nearestPlayerDistSq <= NEAR_RANGE_SQ) {
            return false; // Full 20 TPS within 36 blocks of any player
        }
        int phase = entityId * GOLDEN_RATIO_32;
        if (nearestPlayerDistSq <= MID_RANGE_SQ) {
            // 36..64 blocks: 10 TPS staggered evenly across 2 phases
            return (((int) serverTick + phase) & 1) != 0;
        }
        // >64 blocks: 5 TPS staggered evenly across 4 phases
        return (((int) serverTick + phase) & 3) != 0;
    }
}
