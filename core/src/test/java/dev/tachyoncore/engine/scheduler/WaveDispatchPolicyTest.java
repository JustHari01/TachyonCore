package dev.tachyoncore.engine.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class WaveDispatchPolicyTest {
    @Test
    void defaultMinWaveEntitiesIs64UnlessOverridden() {
        if (System.getProperty("tachyon.minParallelWaveEntities") == null) {
            assertEquals(64, WaveDispatchPolicy.DEFAULT_MIN_WAVE_ENTITIES);
        } else {
            assertEquals(
                Integer.getInteger("tachyon.minParallelWaveEntities", 64).intValue(),
                WaveDispatchPolicy.DEFAULT_MIN_WAVE_ENTITIES
            );
        }
    }

    @Test
    void normalModeRequiresAtLeastTwoTasksAndThresholdEntitiesAndDensity() {
        // Single-task or empty waves never dispatch to workers in normal mode
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(0, 128, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(-1, 128, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(1, 0, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(1, 64, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(1, 500, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(1, Integer.MAX_VALUE, 64, false));

        // Multi-task micro-waves below the entity threshold stay sequential on server thread
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(2, 0, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(2, -5, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(2, 63, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(12, 20, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(23, 21, 64, false));

        // Fragmented waves (64..95 entities split across > 4 tasks => < 16 entities/task) stay sequential
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(8, 64, 64, false));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(6, 90, 64, false));

        // Dense waves (>= 16 entities/task) or large waves (>= 96 entities) dispatch to workers
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(2, 64, 64, false));
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(4, 64, 64, false));
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(8, 96, 64, false));
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(8, 320, 64, false));
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(2, Integer.MAX_VALUE, Integer.MAX_VALUE, false));
    }

    @Test
    void normalModeFloorsMinWaveEntitiesAtTwo() {
        int[] smallThresholds = {Integer.MIN_VALUE, -100, -1, 0, 1, 2};
        for (int minEntities : smallThresholds) {
            assertFalse(
                WaveDispatchPolicy.shouldDispatchToWorkers(2, 1, minEntities, false),
                "Expected floor of 2 for minWaveEntities=" + minEntities
            );
            assertTrue(
                WaveDispatchPolicy.shouldDispatchToWorkers(2, 2, minEntities, false),
                "Expected dispatch at 2 entities for minWaveEntities=" + minEntities
            );
            assertFalse(
                WaveDispatchPolicy.shouldDispatchToWorkers(1, 2, minEntities, false),
                "Single task must still stay sequential for minWaveEntities=" + minEntities
            );
        }
    }

    @Test
    void selftestModeDispatchesAnyNonEmptyWaveRegardlessOfMinEntities() {
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(1, 1, 64, true));
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(1, 20, 64, true));
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(2, 10, 64, true));
        assertTrue(WaveDispatchPolicy.shouldDispatchToWorkers(4, 1, Integer.MAX_VALUE, true));

        // Invalid or empty waves still do not dispatch
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(0, 10, 64, true));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(-1, 10, 64, true));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(1, 0, 64, true));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(4, 0, 64, true));
        assertFalse(WaveDispatchPolicy.shouldDispatchToWorkers(2, -1, 64, true));
    }
}
