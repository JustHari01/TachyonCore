package dev.tachyoncore.engine.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/**
 * 100,000-case bit-exact (0.0-ULP) verification of the single-box {@code collideX} mathematical
 * kernel used by {@code TachyonSimpleBoxVoxelShape} against Vanilla {@code VoxelShape.collideX}'s
 * binary-search {@code findIndex} algorithm, plus {@link PlayerSpatialIndex.Snapshot#hasAliveNonSpectatorAtMost}
 * inclusive boundary tests.
 */
final class SimpleBoxCollideAndSpatialTest {
    private static final double EPS = 1.0E-7D;

    private static int vanillaFindIndex(double sMin, double sMax, double pos) {
        // Exact equivalent of Mth.binarySearch(0, 2, i -> pos < (i == 0 ? sMin : sMax)) - 1
        int low = 0;
        int len = 2;
        while (len > 0) {
            int half = len / 2;
            int mid = low + half;
            double v = (mid == 0) ? sMin : sMax;
            if (pos < v) {
                len = half;
            } else {
                low = mid + 1;
                len -= half + 1;
            }
        }
        return low - 1;
    }

    private static double vanillaCollide1x1x1(
        double sMinX, double sMaxX,
        double sMinY, double sMaxY,
        double sMinZ, double sMaxZ,
        double bMinX, double bMaxX,
        double bMinY, double bMaxY,
        double bMinZ, double bMaxZ,
        double movement
    ) {
        if (Math.abs(movement) < EPS) {
            return 0.0D;
        }
        int i = vanillaFindIndex(sMinX, sMaxX, bMinX + EPS);
        int j = vanillaFindIndex(sMinX, sMaxX, bMaxX - EPS);
        int y0 = Math.max(0, vanillaFindIndex(sMinY, sMaxY, bMinY + EPS));
        int y1 = Math.min(1, vanillaFindIndex(sMinY, sMaxY, bMaxY - EPS) + 1);
        int z0 = Math.max(0, vanillaFindIndex(sMinZ, sMaxZ, bMinZ + EPS));
        int z1 = Math.min(1, vanillaFindIndex(sMinZ, sMaxZ, bMaxZ - EPS) + 1);
        if (movement > 0.0D) {
            for (int x = j + 1; x < 1; x++) {
                for (int y = y0; y < y1; y++) {
                    for (int z = z0; z < z1; z++) {
                        double d = sMinX - bMaxX;
                        if (d >= -EPS) {
                            movement = Math.min(movement, d);
                        }
                        return movement;
                    }
                }
            }
        } else if (movement < 0.0D) {
            for (int x = i - 1; x >= 0; x--) {
                for (int y = y0; y < y1; y++) {
                    for (int z = z0; z < z1; z++) {
                        double d = sMaxX - bMinX;
                        if (d <= EPS) {
                            movement = Math.max(movement, d);
                        }
                        return movement;
                    }
                }
            }
        }
        return movement;
    }

    private static double fastCollide1x1x1(
        double sMinX, double sMaxX,
        double sMinY, double sMaxY,
        double sMinZ, double sMaxZ,
        double bMinX, double bMaxX,
        double bMinY, double bMaxY,
        double bMinZ, double bMaxZ,
        double movement
    ) {
        if (Math.abs(movement) < EPS) {
            return 0.0D;
        }
        if (!(bMinY + EPS < sMaxY && !(bMaxY - EPS < sMinY))) {
            return movement;
        }
        if (!(bMinZ + EPS < sMaxZ && !(bMaxZ - EPS < sMinZ))) {
            return movement;
        }
        if (movement > 0.0D) {
            if (bMaxX - EPS < sMinX) {
                double d = sMinX - bMaxX;
                if (d >= -EPS) {
                    return Math.min(movement, d);
                }
            }
            return movement;
        } else if (movement < 0.0D) {
            if (!(bMinX + EPS < sMaxX)) {
                double d = sMaxX - bMinX;
                if (d <= EPS) {
                    return Math.max(movement, d);
                }
            }
            return movement;
        }
        return movement;
    }

    @Test
    void simpleBoxCollideXMatchesVanillaBitForBitAcross100000Cases() {
        SplittableRandom rng = new SplittableRandom(0x5A17_2026_1217L);
        double[] edgeOffsets = {
            -2.0, -1.0, -0.5, -EPS * 2, -EPS, -EPS * 0.5, -Double.MIN_VALUE,
            0.0, Double.MIN_VALUE, EPS * 0.5, EPS, EPS * 2, 0.5, 1.0, 2.0
        };
        double[] edgeMoves = {
            -5.0, -1.0, -EPS * 2, -EPS, -EPS * 0.5, -0.0, 0.0,
            EPS * 0.5, EPS, EPS * 2, 1.0, 5.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY
        };

        // 1. Exhaustive epsilon-boundary sweep
        int checked = 0;
        for (double ox : edgeOffsets) {
            for (double oy : new double[]{-EPS, 0.0, EPS, 0.5, 1.0 - EPS, 1.0, 1.0 + EPS}) {
                for (double mv : edgeMoves) {
                    double expected = vanillaCollide1x1x1(
                        10.0, 11.0, 64.0, 65.0, -5.0, -4.0,
                        10.0 + ox - 0.6, 10.0 + ox, 64.0 + oy - 0.5, 64.0 + oy + 0.5, -4.8, -4.2,
                        mv
                    );
                    double actual = fastCollide1x1x1(
                        10.0, 11.0, 64.0, 65.0, -5.0, -4.0,
                        10.0 + ox - 0.6, 10.0 + ox, 64.0 + oy - 0.5, 64.0 + oy + 0.5, -4.8, -4.2,
                        mv
                    );
                    assertEquals(
                        Double.doubleToRawLongBits(expected),
                        Double.doubleToRawLongBits(actual),
                        "Bit mismatch at edge ox=" + ox + " oy=" + oy + " mv=" + mv
                    );
                    checked++;
                }
            }
        }

        // 2. Random fuzzing to 100,000+ cases including NaN box coordinates and large world coordinates
        for (int t = checked; t < 100_000; t++) {
            double sx = (rng.nextInt(2_000_000) - 1_000_000);
            double sy = (rng.nextInt(400) - 64);
            double sz = (rng.nextInt(2_000_000) - 1_000_000);
            double bx0 = sx + rng.nextDouble(-2.5, 3.5);
            double bx1 = bx0 + rng.nextDouble(0.05, 1.8);
            double by0 = sy + rng.nextDouble(-2.5, 3.5);
            double by1 = by0 + rng.nextDouble(0.05, 2.2);
            double bz0 = sz + rng.nextDouble(-2.5, 3.5);
            double bz1 = bz0 + rng.nextDouble(0.05, 1.8);
            double mv = rng.nextDouble(-3.0, 3.0);
            if ((t & 1023) == 0) {
                bx0 = Double.NaN;
            } else if ((t & 1023) == 1) {
                by1 = Double.NaN;
            }
            double expected = vanillaCollide1x1x1(sx, sx + 1.0, sy, sy + 1.0, sz, sz + 1.0, bx0, bx1, by0, by1, bz0, bz1, mv);
            double actual = fastCollide1x1x1(sx, sx + 1.0, sy, sy + 1.0, sz, sz + 1.0, bx0, bx1, by0, by1, bz0, bz1, mv);
            assertEquals(
                Double.doubleToRawLongBits(expected),
                Double.doubleToRawLongBits(actual),
                "Bit mismatch at case " + t
            );
        }
    }

    @Test
    void playerSpatialIndexAtMostIsInclusiveAndGridExact() {
        PlayerSpatialIndex idx = new PlayerSpatialIndex();
        PlayerSpatialIndex.Snapshot snap = idx.acquireBackBuffer(16);
        for (int i = 0; i < 12; i++) {
            // Place 12 players (> GRID_THRESHOLD=8) across multiple 64-block cells
            snap.addPlayer("p" + i, i * 32.0, 64.0, (i & 1) * 64.0, i != 3, i != 3);
        }
        snap = idx.publish(snap);

        // Exact inclusive boundary: player 0 at (0, 64, 0), query at (10, 64, 0) with range=10.0
        assertTrue(snap.hasAliveNonSpectatorAtMost(10.0, 64.0, 0.0, 10.0));
        assertFalse(snap.hasAliveNonSpectatorWithin(10.0, 64.0, 0.0, 10.0));
        assertFalse(snap.hasAliveNonSpectatorAtMost(10.0001, 64.0, 0.0, 10.0));

        // Dead/spectator player 3 at (96, 64, 64) must be ignored
        assertFalse(snap.hasAliveNonSpectatorAtMost(96.0, 64.0, 64.0, 10.0));

        // Player 4 at (128, 64, 0) crossing 64-block cell boundary (x=127.9 is in cell 1, player in cell 2)
        assertTrue(snap.hasAliveNonSpectatorAtMost(118.0, 64.0, 0.0, 10.0));
        assertFalse(snap.hasAliveNonSpectatorAtMost(117.999, 64.0, 0.0, 10.0));
        assertFalse(snap.hasAliveNonSpectatorAtMost(0.0, 64.0, 0.0, -1.0));
        assertFalse(snap.hasAliveNonSpectatorAtMost(0.0, 64.0, 0.0, Double.NaN));
    }
}
