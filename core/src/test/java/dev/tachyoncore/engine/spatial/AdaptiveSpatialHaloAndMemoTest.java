package dev.tachyoncore.engine.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Verifies adaptive Chebyshev-3 short-range passive halo partitioning vs Chebyshev-5 default,
 * pairwise distance invariants, and memoization key isolation across separation modes.
 */
final class AdaptiveSpatialHaloAndMemoTest {
    @Test
    void eightPassiveIslandsAtDistanceThreeDispatchInSingleParallelWave() {
        int[][] islands = {
            {-3, -3}, {-3, 0}, {-3, 3},
            {0, -3}, {0, 3},
            {3, -3}, {3, 0}, {3, 3}
        };
        int perIsland = 40;
        int total = islands.length * perIsland;
        int[] cx = new int[total];
        int[] cz = new int[total];
        int idx = 0;
        for (int[] pos : islands) {
            for (int k = 0; k < perIsland; k++) {
                cx[idx] = pos[0];
                cz[idx] = pos[1];
                idx++;
            }
        }

        SpatialIslandPartitioner partitioner = new SpatialIslandPartitioner();

        // At separation 3 (short-range vanilla passives): 8 disjoint islands in 1 single Wave 0!
        SpatialIslandPartitioner.ExecutionPlan plan3 =
            partitioner.partitionMemoized(cx, cz, total, SpatialIslandPartitioner.SHORT_RANGE_CHEBYSHEV_SEPARATION);
        assertEquals(8, plan3.islandCount, "All 8 islands at Chebyshev distance 3 must stay disjoint");
        assertEquals(1, plan3.waveCount, "All 8 islands must dispatch in a single Wave 0 barrier");
        assertEquals(8, plan3.waveTaskEnd[0] - plan3.waveTaskStart[0], "Wave 0 must contain 8 parallel tasks");

        // Second call with same separation hits memo
        SpatialIslandPartitioner.ExecutionPlan plan3Hit =
            partitioner.partitionMemoized(cx, cz, total, SpatialIslandPartitioner.SHORT_RANGE_CHEBYSHEV_SEPARATION);
        assertEquals(1, partitioner.getPartitionMemoHits());
        assertEquals(8, plan3Hit.islandCount);

        // Switching to separation 5 on identical coordinates MUST miss memo and enforce >=5 separation!
        SpatialIslandPartitioner.ExecutionPlan plan5 =
            partitioner.partitionMemoized(cx, cz, total, SpatialIslandPartitioner.MIN_CHEBYSHEV_SEPARATION);
        assertEquals(1, plan5.islandCount, "At separation 5, Chebyshev-3 islands merge into 1 mega-island");
        assertEquals(8, plan5.waveCount, "At separation 5, 5x5 coloring places the 8 chunks in 8 separate waves");
        assertEquals(2, partitioner.getPartitionMemoMisses());
    }

    @Test
    void denseMegaClusterAtSeparationThreeMaintainsPairwiseDistanceAtLeastThree() {
        int side = 9; // 9x9 = 81 chunks, 3 entities/chunk = 243 entities
        int total = side * side * 3;
        int[] cx = new int[total];
        int[] cz = new int[total];
        int idx = 0;
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                for (int k = 0; k < 3; k++) {
                    cx[idx] = x;
                    cz[idx] = z;
                    idx++;
                }
            }
        }

        SpatialIslandPartitioner partitioner = new SpatialIslandPartitioner();
        SpatialIslandPartitioner.ExecutionPlan plan =
            partitioner.partition(cx, cz, total, SpatialIslandPartitioner.SHORT_RANGE_CHEBYSHEV_SEPARATION);
        assertTrue(plan.waveCount >= 1 && plan.waveCount <= 9);

        for (int w = 0; w < plan.waveCount; w++) {
            int ws = plan.waveTaskStart[w];
            int we = plan.waveTaskEnd[w];
            for (int a = ws; a < we; a++) {
                for (int b = a + 1; b < we; b++) {
                    int dist = Math.max(
                        Math.abs(plan.taskChunkX[a] - plan.taskChunkX[b]),
                        Math.abs(plan.taskChunkZ[a] - plan.taskChunkZ[b])
                    );
                    assertTrue(
                        dist >= SpatialIslandPartitioner.SHORT_RANGE_CHEBYSHEV_SEPARATION,
                        "Tasks in same wave had Chebyshev distance " + dist + " < 3"
                    );
                }
            }
        }
    }
}
