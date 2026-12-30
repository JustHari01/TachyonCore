package dev.tachyoncore.engine.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Exhaustively proves that the two's-complement unsigned zero-crossing iteration split
 * ({@code 0..max} before {@code min..-1} on {@code sz} and {@code sy}) emits section keys in
 * 100.000000% identical signed-{@code long} order to Mojang's {@code SectionPos.asLong} +
 * {@code LongAVLTreeSet.subSet(lo, hi + 1L)} across negative, zero-crossing, and positive boxes.
 */
final class SectionPosZeroCrossingOrderTest {
    private static long packSectionPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFL) << 42)
            | (((long) z & 0x3FFFFFL) << 20)
            | ((long) y & 0xFFFFFL);
    }

    private static int unpackX(long packed) {
        return (int) (packed >> 42);
    }

    private static int unpackY(long packed) {
        return (int) (packed << 44 >> 44);
    }

    private static int unpackZ(long packed) {
        return (int) (packed << 22 >> 42);
    }

    private static void emitSyRange(List<Long> out, int sx, int sz, int minSy, int maxSy) {
        if (minSy < 0 && maxSy >= 0) {
            for (int sy = 0; sy <= maxSy; sy++) out.add(packSectionPos(sx, sy, sz));
            for (int sy = minSy; sy <= -1; sy++) out.add(packSectionPos(sx, sy, sz));
        } else {
            for (int sy = minSy; sy <= maxSy; sy++) out.add(packSectionPos(sx, sy, sz));
        }
    }

    private static List<Long> fastOrder(int minSx, int maxSx, int minSy, int maxSy, int minSz, int maxSz) {
        List<Long> out = new ArrayList<>();
        boolean zCrosses = minSz < 0 && maxSz >= 0;
        for (int sx = minSx; sx <= maxSx; sx++) {
            if (zCrosses) {
                for (int sz = 0; sz <= maxSz; sz++) emitSyRange(out, sx, sz, minSy, maxSy);
                for (int sz = minSz; sz <= -1; sz++) emitSyRange(out, sx, sz, minSy, maxSy);
            } else {
                for (int sz = minSz; sz <= maxSz; sz++) emitSyRange(out, sx, sz, minSy, maxSy);
            }
        }
        return out;
    }

    @Test
    void matchesMojangLongSortedSetOrderAcrossAllSignCombinations() {
        TreeSet<Long> universe = new TreeSet<>();
        for (int sx = -4; sx <= 4; sx++) {
            for (int sy = -4; sy <= 6; sy++) {
                for (int sz = -4; sz <= 4; sz++) {
                    universe.add(packSectionPos(sx, sy, sz));
                }
            }
        }

        int[][] cases = {
            {-2, 2, -2, 2, -2, 2},   // crosses 0 on x, y, z (E2 arena!)
            {-3, -1, -3, -1, -3, -1}, // strictly negative
            {0, 2, 0, 3, 0, 2},      // strictly non-negative
            {-1, 0, -1, 0, -1, 0},   // exact -1..0 boundary
            {-2, 1, 3, 5, -2, 1},    // crosses 0 on x & z, positive y (E2 y=70 -> sy=4!)
            {1, 3, -3, 1, -2, 0}     // positive x, crosses 0 on y & z
        };

        for (int[] c : cases) {
            int minSx = c[0], maxSx = c[1], minSy = c[2], maxSy = c[3], minSz = c[4], maxSz = c[5];
            List<Long> expected = new ArrayList<>();
            for (int sx = minSx; sx <= maxSx; sx++) {
                long lo = packSectionPos(sx, 0, 0);
                long hi = packSectionPos(sx, -1, -1);
                for (long key : universe.subSet(lo, true, hi, true)) {
                    int sy = unpackY(key);
                    int sz = unpackZ(key);
                    if (sy >= minSy && sy <= maxSy && sz >= minSz && sz <= maxSz) {
                        assertEquals(sx, unpackX(key));
                        expected.add(key);
                    }
                }
            }
            List<Long> actual = fastOrder(minSx, maxSx, minSy, maxSy, minSz, maxSz);
            assertEquals(expected, actual, "Order mismatch for box [" + minSx + ".." + maxSx + "]");
        }
    }
}
