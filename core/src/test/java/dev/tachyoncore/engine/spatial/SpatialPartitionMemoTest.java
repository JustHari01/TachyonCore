package dev.tachyoncore.engine.spatial;

import dev.tachyoncore.engine.spatial.SpatialIslandPartitioner.ExecutionPlan;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpatialPartitionMemoTest {
    private final SpatialIslandPartitioner baseline = new SpatialIslandPartitioner();
    private final SpatialIslandPartitioner memo = new SpatialIslandPartitioner();

    @Test
    void exactActivePrefixesOnlyEvenWhenArrayHashCollides() {
        int[] x = {0, 31, 99};
        int[] z = {-4, 9, 99};
        check(x, z, 2);
        x[2] = -999;
        z[2] = 42;
        check(x, z, 2); // unused tail cannot invalidate the active key
        assertEquals(1, memo.getPartitionMemoHits());
        assertEquals(Arrays.hashCode(new int[]{0, 31}), Arrays.hashCode(new int[]{1, 0}));
        x[0] = 1;
        x[1] = 0;
        check(x, z, 2); // same backing array, same prefix hash, different positions
        z[1]++;
        check(x, z, 2);
        check(x, z, 3);
        check(x, z, 2);
        assertEquals(5, memo.getPartitionMemoMisses());
        assertEquals(1, memo.getPartitionMemoHits());
        memo.resetPartitionMemoStats();
        check(new int[]{1, 0}, new int[]{-4, 10}, 2); // fresh arrays, warmed prefix
        assertEquals(1, memo.getPartitionMemoHits());
        assertEquals(0, memo.getPartitionMemoMisses());
    }

    @Test
    void restoresRawOrderBeforeEverySortWithTiesAndNewOccupants() {
        int n = 128;
        int[] x = new int[n];
        int[] z = new int[n];
        for (int i = 0; i < n; i++) x[i] = (i / 32) * 5 - 10;
        long[] keys = new long[n];
        int[] currentIds = new int[n];
        for (int frame = 0; frame < 12; frame++) {
            for (int i = 0; i < n; i++) {
                // Positions move within the chunk. Whole slices tie on alternate frames.
                keys[i] = frame % 2 == 0 ? (i * 13 + frame) % 17 : 3;
                currentIds[i] = frame * n + (frame % 2 == 0 ? i : n - 1 - i);
            }
            ExecutionPlan fresh = baseline.partition(x, z, n);
            ExecutionPlan cached = memo.partitionMemoized(x.clone(), z.clone(), n);
            assertSameLayout(fresh, cached);
            sortAsRunner(fresh, keys);
            sortAsRunner(cached, keys);
            assertSameLayout(fresh, cached);
            for (int j = 0; j < n; j++) {
                assertEquals(currentIds[fresh.entityIndices[j]], currentIds[cached.entityIndices[j]]);
            }
            // No array from the working plan may reach the private pristine copy.
            cached.taskStart[0] = cached.taskEnd[0] = cached.taskChunkX[0] = cached.taskChunkZ[0] = -999;
            cached.waveTaskStart[0] = cached.waveTaskEnd[0] = -999;
        }
        assertEquals(11, memo.getPartitionMemoHits());
        assertEquals(1, memo.getPartitionMemoMisses());
    }

    @Test
    void clusteredHotspotAndCrossingChunkBoundariesMatchFreshDispatch() {
        int[] x = new int[320];
        int[] z = new int[320];
        int n = 0;
        for (int cx = -48; cx <= 48; cx += 48) {
            for (int cz = -48; cz <= 48; cz += 48) {
                if (cx == 0 && cz == 0) continue;
                for (int k = 0; k < 40; k++) {
                    x[n] = ((int) Math.floor(cx + k % 8 * 1.4D - 4.0D)) >> 4;
                    z[n] = ((int) Math.floor(cz + k / 8 * 1.4D - 3.0D)) >> 4;
                    n++;
                }
            }
        }
        assertEquals(320, n);
        ExecutionPlan initial = check(x, z, n);
        assertTrue(initial.waveCount > 1);
        Random random = new Random(20261216999L);
        long[] keys = new long[n];
        for (int frame = 0; frame < 96; frame++) {
            if (frame % 3 == 2) {
                // Move one slot across a chunk boundary or to a separate island.
                int slot = random.nextInt(n);
                x[slot] += (frame % 2 == 0 ? -1 : 17);
                z[slot] -= 1;
            }
            for (int i = 0; i < n; i++) keys[i] = random.nextInt(8);
            ExecutionPlan fresh = baseline.partition(x, z, n);
            ExecutionPlan cached = memo.partitionMemoized(x, z, n);
            assertSameLayout(fresh, cached);
            sortAsRunner(fresh, keys);
            sortAsRunner(cached, keys);
            assertSameLayout(fresh, cached);
        }
        assertEquals(64, memo.getPartitionMemoHits());
        assertEquals(33, memo.getPartitionMemoMisses());
    }

    @Test
    void oversizedPlansAreNotRetainedAndMemoHitsStillShrinkScratch() {
        int[] x = new int[8192];
        int[] z = new int[x.length];
        check(x, z, 32);
        check(x, z, x.length);
        check(x, z, x.length);
        assertEquals(0, memo.getPartitionMemoHits());
        int spike = memo.getEntityScratchCapacity();
        for (int i = 0; i < 512; i++) check(x, z, 32);
        assertEquals(511, memo.getPartitionMemoHits());
        assertEquals(4, memo.getPartitionMemoMisses());
        assertTrue(memo.getEntityScratchCapacity() < spike);
        assertEquals(baseline.getEntityScratchCapacity(), memo.getEntityScratchCapacity());
        check(x, z, 0);
        check(x, z, 32);
        assertEquals(5, memo.getPartitionMemoMisses());
        assertEquals(511, memo.getPartitionMemoHits());
    }

    private ExecutionPlan check(int[] x, int[] z, int count) {
        ExecutionPlan plan = memo.partitionMemoized(x, z, count);
        assertSameLayout(baseline.partition(x, z, count), plan);
        return plan;
    }

    private static void sortAsRunner(ExecutionPlan plan, long[] keys) {
        for (int w = 0; w < plan.waveCount; w++) {
            for (int t = plan.waveTaskStart[w]; t < plan.waveTaskEnd[w]; t++) {
                int start = plan.taskStart[t], end = plan.taskEnd[t];
                if (end - start > 4) Morton3D.sortSubRangeByKey(plan.entityIndices, keys, start, end);
            }
        }
    }

    private static void assertSameLayout(ExecutionPlan expected, ExecutionPlan actual) {
        assertEquals(expected.waveCount, actual.waveCount);
        assertEquals(expected.islandCount, actual.islandCount);
        assertArrayEquals(expected.entityIndices, actual.entityIndices);
        assertArrayEquals(expected.taskStart, actual.taskStart);
        assertArrayEquals(expected.taskEnd, actual.taskEnd);
        assertArrayEquals(expected.taskChunkX, actual.taskChunkX);
        assertArrayEquals(expected.taskChunkZ, actual.taskChunkZ);
        assertArrayEquals(expected.waveTaskStart, actual.waveTaskStart);
        assertArrayEquals(expected.waveTaskEnd, actual.waveTaskEnd);
    }
}
