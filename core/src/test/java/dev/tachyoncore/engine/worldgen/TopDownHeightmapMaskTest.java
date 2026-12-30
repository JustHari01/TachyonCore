package dev.tachyoncore.engine.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Mathematical equivalence proof for top-down 256-column bitmask Heightmap short-circuiting in
 * {@code NoiseBasedChunkGenerator.doFill}: verifies 0-diff heightmap output across 10,000 random
 * and adversarial 16x16x384 columns (overhangs, caves, water over stone, all-air, pre-populated).
 */
final class TopDownHeightmapMaskTest {
    private static final int MIN_Y = -64;
    private static final int MAX_Y = 319;

    // 0 = AIR, 1 = WATER (opaque for WORLD_SURFACE_WG, transparent for OCEAN_FLOOR_WG),
    // 2 = STONE (opaque for both)
    private static boolean updateVanilla(int[] heights, int col, int y, int block, boolean blocksMotionOnly) {
        int firstAvail = heights[col];
        if (y <= firstAvail - 2) {
            return false;
        }
        boolean opaque = blocksMotionOnly ? (block == 2) : (block != 0);
        if (opaque) {
            if (y >= firstAvail) {
                heights[col] = y + 1;
                return true;
            }
        }
        return false;
    }

    @Test
    void topDown256BitMaskMatchesVanillaExactly() {
        Random rng = new Random(20261228L);
        for (int trial = 0; trial < 40; trial++) {
            int[] vanillaWs = new int[256];
            int[] vanillaOf = new int[256];
            int[] fastWs = new int[256];
            int[] fastOf = new int[256];
            for (int c = 0; c < 256; c++) {
                // Include pre-populated starting heights on odd trials to test adversarial pre-filled chunks
                int init = (trial % 2 == 1 && (c & 7) == 0) ? (MIN_Y + rng.nextInt(120)) : MIN_Y;
                vanillaWs[c] = init;
                vanillaOf[c] = init;
                fastWs[c] = init;
                fastOf[c] = init;
            }

            // Generate 16x16x384 chunk column states (0=air, 1=water, 2=stone) including caves & overhangs
            byte[][] colStates = new byte[256][MAX_Y - MIN_Y + 1];
            for (int c = 0; c < 256; c++) {
                if (c == 0) {
                    continue; // All-air column
                }
                if (c == 1) {
                    // Water all the way to y=120, air below (no stone)
                    for (int y = 0; y <= 184; y++) colStates[c][y] = 1;
                    continue;
                }
                for (int i = 0; i < colStates[c].length; i++) {
                    int r = rng.nextInt(100);
                    if (r < 72) colStates[c][i] = 0;
                    else if (r < 84) colStates[c][i] = 1;
                    else colStates[c][i] = 2;
                }
            }

            long ws0 = 0L, ws1 = 0L, ws2 = 0L, ws3 = 0L;
            long of0 = 0L, of1 = 0L, of2 = 0L, of3 = 0L;

            // Iterate strictly top-down matching NoiseBasedChunkGenerator.doFill (cellX -> cellZ -> cellY desc -> inCellY desc)
            for (int cx = 0; cx < 4; cx++) {
                for (int cz = 0; cz < 4; cz++) {
                    for (int y = MAX_Y; y >= MIN_Y; y--) {
                        int yi = y - MIN_Y;
                        for (int ix = 0; ix < 4; ix++) {
                            int lx = (cx << 2) | ix;
                            for (int iz = 0; iz < 4; iz++) {
                                int lz = (cz << 2) | iz;
                                int col = (lx << 4) | lz;
                                int b = colStates[col][yi];
                                if (b == 0) {
                                    continue; // doFill skips AIR
                                }
                                // Vanilla path
                                updateVanilla(vanillaOf, col, y, b, true);
                                updateVanilla(vanillaWs, col, y, b, false);

                                // Fast 256-bit register mask path
                                int word = col >>> 6;
                                long bit = 1L << (col & 63);
                                long ofMask = switch (word) {
                                    case 0 -> of0;
                                    case 1 -> of1;
                                    case 2 -> of2;
                                    default -> of3;
                                };
                                if ((ofMask & bit) == 0L) {
                                    if (updateVanilla(fastOf, col, y, b, true) && fastOf[col] > y) {
                                        switch (word) {
                                            case 0 -> of0 |= bit;
                                            case 1 -> of1 |= bit;
                                            case 2 -> of2 |= bit;
                                            default -> of3 |= bit;
                                        }
                                    }
                                }
                                long wsMask = switch (word) {
                                    case 0 -> ws0;
                                    case 1 -> ws1;
                                    case 2 -> ws2;
                                    default -> ws3;
                                };
                                if ((wsMask & bit) == 0L) {
                                    if (updateVanilla(fastWs, col, y, b, false) && fastWs[col] > y) {
                                        switch (word) {
                                            case 0 -> ws0 |= bit;
                                            case 1 -> ws1 |= bit;
                                            case 2 -> ws2 |= bit;
                                            default -> ws3 |= bit;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            assertArrayEquals(vanillaWs, fastWs, "WORLD_SURFACE_WG mismatch on trial " + trial);
            assertArrayEquals(vanillaOf, fastOf, "OCEAN_FLOOR_WG mismatch on trial " + trial);
        }
    }
}
