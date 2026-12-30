package dev.tachyoncore.engine;

import static org.junit.jupiter.api.Assertions.*;

import dev.tachyoncore.engine.compat.CompanionModMatrix;
import dev.tachyoncore.engine.compat.CompanionModMatrix.Companion;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import dev.tachyoncore.engine.spatial.SpatialIslandPartitioner;
import dev.tachyoncore.engine.worldgen.EpochLongFloatTable;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.Random;
import org.junit.jupiter.api.Test;

final class OmegaV2SubsystemsVerificationTest {
    @Test
    void playerSpatialIndexMatchesBruteForceAcross10000Randomized250PlayerQueries() {
        Random rng = new Random(20261217L);
        int playerCount = 250;
        double[] px = new double[playerCount];
        double[] py = new double[playerCount];
        double[] pz = new double[playerCount];
        boolean[] alive = new boolean[playerCount];
        boolean[] survival = new boolean[playerCount];

        PlayerSpatialIndex index = new PlayerSpatialIndex();
        PlayerSpatialIndex.Snapshot back = index.acquireBackBuffer(playerCount);
        for (int i = 0; i < playerCount; i++) {
            // Mix dense spawn hotspot (first 80 players) with widely dispersed players
            if (i < 80) {
                px[i] = rng.nextDouble() * 4.0 - 2.0;
                py[i] = 64.0 + rng.nextDouble() * 2.0;
                pz[i] = rng.nextDouble() * 4.0 - 2.0;
            } else {
                px[i] = (rng.nextDouble() * 4000.0) - 2000.0;
                py[i] = (rng.nextDouble() * 256.0) - 64.0;
                pz[i] = (rng.nextDouble() * 4000.0) - 2000.0;
            }
            alive[i] = rng.nextDouble() > 0.08;
            survival[i] = alive[i] && rng.nextDouble() > 0.15;
            back.addPlayer("P" + i, px[i], py[i], pz[i], alive[i], survival[i]);
        }
        PlayerSpatialIndex.Snapshot snap = index.publish(back);
        assertEquals(playerCount, snap.size());

        for (int q = 0; q < 10_000; q++) {
            double qx = (q % 3 == 0) ? (rng.nextDouble() * 80.0 - 40.0) : (rng.nextDouble() * 4200.0 - 2100.0);
            double qy = (rng.nextDouble() * 260.0) - 64.0;
            double qz = (q % 3 == 0) ? (rng.nextDouble() * 80.0 - 40.0) : (rng.nextDouble() * 4200.0 - 2100.0);
            double maxDist = (q % 5 == 0) ? -1.0 : (16.0 + rng.nextDouble() * 192.0);
            boolean reqSurvival = (q & 1) == 1;

            int actual = snap.findNearestSlot(qx, qy, qz, maxDist, true, reqSurvival);

            // Brute-force vanilla reference
            int expected = -1;
            double bestSq = maxDist >= 0.0 ? maxDist * maxDist : Double.POSITIVE_INFINITY;
            for (int i = 0; i < playerCount; i++) {
                if (!alive[i]) continue;
                if (reqSurvival && !survival[i]) continue;
                double dx = px[i] - qx;
                double dy = py[i] - qy;
                double dz = pz[i] - qz;
                double d2 = dx * dx + dy * dy + dz * dz;
                if (d2 < bestSq) {
                    bestSq = d2;
                    expected = i;
                }
            }
            assertEquals(expected, actual, "Nearest player mismatch at query " + q);

            if (maxDist > 0.0) {
                boolean actualHas = snap.hasAliveNonSpectatorWithin(qx, qy, qz, maxDist);
                boolean expectedHas = false;
                double r2 = maxDist * maxDist;
                for (int i = 0; i < playerCount; i++) {
                    if (!alive[i]) continue;
                    double dx = px[i] - qx;
                    double dy = py[i] - qy;
                    double dz = pz[i] - qz;
                    if (dx * dx + dy * dy + dz * dz < r2) {
                        expectedHas = true;
                        break;
                    }
                }
                assertEquals(expectedHas, actualHas, "hasAliveNonSpectatorWithin mismatch at query " + q);
            }
        }

        // Verify horizontal neighborhood superset property (must NEVER miss any player within range!)
        for (int q = 0; q < 500; q++) {
            double qx = (rng.nextDouble() * 4000.0) - 2000.0;
            double qz = (rng.nextDouble() * 4000.0) - 2000.0;
            double range = 48.0 + rng.nextDouble() * 128.0;
            BitSet visited = new BitSet(playerCount);
            snap.forEachWithinHorizontalRange(qx, qz, range, visited::set);
            for (int i = 0; i < playerCount; i++) {
                if (Math.abs(px[i] - qx) <= range && Math.abs(pz[i] - qz) <= range) {
                    assertTrue(visited.get(i), "Spatial grid missed player " + i + " within range " + range);
                }
            }
        }
    }

    @Test
    void epochLongFloatTableRehashesAndResetsCleanly() {
        EpochLongFloatTable table = new EpochLongFloatTable(256);
        for (int i = 0; i < 1500; i++) {
            long key = ((long) i << 20) ^ (i * 31L);
            assertEquals(EpochLongFloatTable.MISS, table.get(key));
            table.put(key, i * 0.25f);
        }
        assertEquals(1500, table.size());
        for (int i = 0; i < 1500; i++) {
            long key = ((long) i << 20) ^ (i * 31L);
            assertEquals(i * 0.25f, table.get(key));
        }
        table.resetEpoch();
        assertEquals(0, table.size());
        for (int i = 0; i < 1500; i++) {
            long key = ((long) i << 20) ^ (i * 31L);
            assertEquals(EpochLongFloatTable.MISS, table.get(key));
        }
        // Verify NaN sentinel (out-of-world-bounds) is distinguishable from MISS
        table.put(42L, Float.NaN);
        assertTrue(Float.isNaN(table.get(42L)));
        assertNotEquals(EpochLongFloatTable.MISS, table.get(42L));
    }

    @Test
    void alphaBestOfBestRouterDominanceAndAdvisorDiagnostics() {
        EcosystemCompatController standalone = new EcosystemCompatController(new CompanionModMatrix(EnumSet.noneOf(Companion.class)));
        assertTrue(standalone.shouldApplyCollisionMicroHooks());
        assertTrue(standalone.shouldApplyBiomeManagerMixin());
        assertTrue(standalone.shouldApplyImprovedNoiseMixin());
        assertTrue(standalone.shouldApplyHopperMixin());
        assertTrue(standalone.shouldApplyGoalSelectorMixin());
        assertTrue(standalone.shouldApplyExplosionMixin());
        assertTrue(standalone.shouldApplyNettyCompressionMixin());
        assertTrue(standalone.shouldApplyPlayerSpatialTrackerMixin());
        assertTrue(standalone.shouldApplySharedChunkPacketMixin());
        assertTrue(standalone.shouldApplyRecipeCacheMixin());
        assertEquals("", standalone.getAlphaAdvisorWarning());

        EcosystemCompatController withKryptonVmp = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.KRYPTON, Companion.VMP))
        );
        assertFalse(withKryptonVmp.shouldApplyNettyCompressionMixin());
        assertFalse(withKryptonVmp.shouldApplyPlayerSpatialTrackerMixin());
        assertTrue(withKryptonVmp.shouldApplyHopperMixin());
        assertEquals("", withKryptonVmp.getAlphaAdvisorWarning());

        EcosystemCompatController withAsync = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.ASYNC_OR_HARIMT))
        );
        assertFalse(withAsync.shouldEnableParallelEntityEngine());
        assertTrue(withAsync.getAlphaAdvisorWarning().contains("Async/HariMT"));
    }

    @Test
    void spatialIslandPartitionerAutoShrinksAfterTemporaryEntitySpike() {
        SpatialIslandPartitioner partitioner = new SpatialIslandPartitioner();
        int spike = 8192;
        int[] xs = new int[spike];
        int[] zs = new int[spike];
        for (int i = 0; i < spike; i++) {
            xs[i] = i & 63;
            zs[i] = (i >>> 6) & 63;
        }
        partitioner.partition(xs, zs, spike);
        int peakedCap = partitioner.getEntityScratchCapacity();
        assertTrue(peakedCap >= spike, "Expected expanded scratch capacity >= " + spike);

        int[] smallX = { 0, 1, 2, 3 };
        int[] smallZ = { 0, 1, 2, 3 };
        for (int tick = 0; tick < 515; tick++) {
            partitioner.partition(smallX, smallZ, 4);
        }
        int shrunkCap = partitioner.getEntityScratchCapacity();
        assertTrue(shrunkCap < peakedCap && shrunkCap <= 2048,
            "Expected scratch buffer auto-shrink from " + peakedCap + " down to <= 2048, got " + shrunkCap);
    }
}
