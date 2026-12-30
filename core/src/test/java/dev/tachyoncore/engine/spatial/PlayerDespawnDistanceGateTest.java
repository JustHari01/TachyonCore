package dev.tachyoncore.engine.spatial;

import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerDespawnDistanceGateTest {
    private static final double LIMIT = 112.0 * 112.0;

    @Test
    void radiusIsInclusiveAndIgnoresDeadAndSpectatorPlayers() {
        PlayerSpatialIndex.Snapshot s = new PlayerSpatialIndex.Snapshot();
        s.beginBuild(4);
        assertFalse(s.nearestAliveNonSpectatorAtMostSq(0, 0, 0, LIMIT));
        s.addPlayer("spectator", 0, 0, 0, false, false);
        s.addPlayer("dead", 1, 1, 1, false, false);
        s.addPlayer("outside", Math.nextUp(112.0), 0, 0, true, true);
        assertFalse(s.nearestAliveNonSpectatorAtMostSq(0, 0, 0, LIMIT));
        s.addPlayer("boundary", 0, -112.0, 0, true, false);
        assertTrue(s.nearestAliveNonSpectatorAtMostSq(0, 0, 0, LIMIT));
    }

    @Test
    void snapshotReuseDropsPreviousEligiblePlayers() {
        PlayerSpatialIndex.Snapshot s = new PlayerSpatialIndex.Snapshot();
        s.beginBuild(1);
        s.addPlayer("previous player", 1, 1, 1, true, true);
        assertTrue(s.nearestAliveNonSpectatorAtMostSq(0, 0, 0, LIMIT));
        s.beginBuild(2);
        s.addPlayer("spectator", 0, 0, 0, false, false);
        s.addPlayer("dead", 1, 1, 1, false, false);
        assertFalse(s.nearestAliveNonSpectatorAtMostSq(0, 0, 0, LIMIT));
        assertTrue(s.nearestAliveNonSpectatorAtMostSq(0, 0, 0, Double.MAX_VALUE));
    }

    @Test
    void matchesOldScanForRandomPositionsAndNonFiniteValues() {
        PlayerSpatialIndex.Snapshot s = new PlayerSpatialIndex.Snapshot();
        Random random = new Random(20261216999L);
        for (int n = 0; n <= 128; n++) {
            s.beginBuild(n);
            for (int i = 0; i < n; i++) {
                double x = i == 0 ? Double.NaN : random.nextDouble() * 500.0 - 250.0;
                s.addPlayer(i, x, random.nextDouble() * 120.0, random.nextDouble() * 500.0 - 250.0,
                        random.nextBoolean(), false);
            }
            for (int q = 0; q < 100; q++) {
                double x = q == 1 ? Double.POSITIVE_INFINITY : random.nextDouble() * 1000.0 - 500.0;
                double y = random.nextDouble() * 120.0;
                double z = random.nextDouble() * 1000.0 - 500.0;
                double bound = q < 2 ? Double.MAX_VALUE : (q == 2 ? Double.NaN : LIMIT);
                assertEquals(s.nearestAliveNonSpectatorDistSq(x, y, z) <= bound,
                        s.nearestAliveNonSpectatorAtMostSq(x, y, z, bound), "n=" + n + ", q=" + q);
            }
        }
    }
}
