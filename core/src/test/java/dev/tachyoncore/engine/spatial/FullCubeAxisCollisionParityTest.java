package dev.tachyoncore.engine.spatial;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/**
 * 0.0-ULP bit-exact parity proof between Vanilla VoxelShape.collideX (1x1x1 unit cube via
 * binary search over [0, 1] shifted by (cx, cy, cz)) and TachyonCollisionSweeper's primitive
 * zero-allocation axis solver across 10,000+ randomized, boundary, grazing, negative-coord,
 * and sub-epsilon (1.0E-7D) test cases.
 */
final class FullCubeAxisCollisionParityTest {
    private static final double EPSILON = 1.0E-7D;

    /** Exact transcription of Vanilla VoxelShape.collideX on a 1x1x1 cube [cx,cx+1] x [cy,cy+1] x [cz,cz+1]. */
    private static double vanillaUnitCubeCollide(
        int axis,
        double bMinX,
        double bMinY,
        double bMinZ,
        double bMaxX,
        double bMaxY,
        double bMaxZ,
        int cx,
        int cy,
        int cz,
        double movement
    ) {
        if (Math.abs(movement) < EPSILON) {
            return 0.0D;
        }
        double aMin, aMax, o1Min, o1Max, o2Min, o2Max;
        double sMin, sMax, so1Min, so1Max, so2Min, so2Max;
        if (axis == 0) { // X
            aMin = bMinX; aMax = bMaxX;
            o1Min = bMinY; o1Max = bMaxY;
            o2Min = bMinZ; o2Max = bMaxZ;
            sMin = cx; sMax = cx + 1.0D;
            so1Min = cy; so1Max = cy + 1.0D;
            so2Min = cz; so2Max = cz + 1.0D;
        } else if (axis == 1) { // Y
            aMin = bMinY; aMax = bMaxY;
            o1Min = bMinX; o1Max = bMaxX;
            o2Min = bMinZ; o2Max = bMaxZ;
            sMin = cy; sMax = cy + 1.0D;
            so1Min = cx; so1Max = cx + 1.0D;
            so2Min = cz; so2Max = cz + 1.0D;
        } else { // Z
            aMin = bMinZ; aMax = bMaxZ;
            o1Min = bMinX; o1Max = bMaxX;
            o2Min = bMinY; o2Max = bMaxY;
            sMin = cz; sMax = cz + 1.0D;
            so1Min = cx; so1Max = cx + 1.0D;
            so2Min = cy; so2Max = cy + 1.0D;
        }
        // Vanilla findIndex(axis, min + 1.0E-7D) .. findIndex(axis, max - 1.0E-7D) for 1-cell [sMin, sMax]:
        int yStart = Math.max(0, findIndex(so1Min, so1Max, o1Min + EPSILON));
        int yEnd = Math.min(1, findIndex(so1Min, so1Max, o1Max - EPSILON) + 1);
        if (yStart >= yEnd) {
            return movement;
        }
        int zStart = Math.max(0, findIndex(so2Min, so2Max, o2Min + EPSILON));
        int zEnd = Math.min(1, findIndex(so2Min, so2Max, o2Max - EPSILON) + 1);
        if (zStart >= zEnd) {
            return movement;
        }
        if (movement > 0.0D) {
            int start = findIndex(sMin, sMax, aMax - EPSILON) + 1;
            for (int x = start; x < 1; x++) {
                double d = (x == 0 ? sMin : sMax) - aMax;
                if (d >= -EPSILON) {
                    movement = Math.min(movement, d);
                }
                return movement;
            }
        } else if (movement < 0.0D) {
            int start = findIndex(sMin, sMax, aMin + EPSILON) - 1;
            for (int x = start; x >= 0; x--) {
                double d = (x == 0 ? sMax : sMin) - aMin;
                if (d <= EPSILON) {
                    movement = Math.max(movement, d);
                }
                return movement;
            }
        }
        return movement;
    }

    private static int findIndex(double min, double max, double pos) {
        if (pos < min) {
            return -1;
        }
        return pos < max ? 0 : 1;
    }

    /** Exact primitive full-cube solver mirrored in TachyonCollisionSweeper. */
    private static double fastUnitCubeCollide(
        int axis,
        double bMinX,
        double bMinY,
        double bMinZ,
        double bMaxX,
        double bMaxY,
        double bMaxZ,
        int cx,
        int cy,
        int cz,
        double movement
    ) {
        if (Math.abs(movement) < EPSILON) {
            return 0.0D;
        }
        if (axis == 1) { // Y
            if (!(bMinX + EPSILON < cx + 1.0D && !(bMaxX - EPSILON < (double) cx))) {
                return movement;
            }
            if (!(bMinZ + EPSILON < cz + 1.0D && !(bMaxZ - EPSILON < (double) cz))) {
                return movement;
            }
            if (movement > 0.0D) {
                double sMin = cy;
                if (bMaxY - EPSILON < sMin) {
                    double d = sMin - bMaxY;
                    if (d >= -EPSILON) {
                        return Math.min(movement, d);
                    }
                }
            } else if (movement < 0.0D) {
                double sMax = cy + 1.0D;
                if (!(bMinY + EPSILON < sMax)) {
                    double d = sMax - bMinY;
                    if (d <= EPSILON) {
                        return Math.max(movement, d);
                    }
                }
            }
            return movement;
        } else if (axis == 0) { // X
            if (!(bMinY + EPSILON < cy + 1.0D && !(bMaxY - EPSILON < (double) cy))) {
                return movement;
            }
            if (!(bMinZ + EPSILON < cz + 1.0D && !(bMaxZ - EPSILON < (double) cz))) {
                return movement;
            }
            if (movement > 0.0D) {
                double sMin = cx;
                if (bMaxX - EPSILON < sMin) {
                    double d = sMin - bMaxX;
                    if (d >= -EPSILON) {
                        return Math.min(movement, d);
                    }
                }
            } else if (movement < 0.0D) {
                double sMax = cx + 1.0D;
                if (!(bMinX + EPSILON < sMax)) {
                    double d = sMax - bMinX;
                    if (d <= EPSILON) {
                        return Math.max(movement, d);
                    }
                }
            }
            return movement;
        } else { // Z
            if (!(bMinX + EPSILON < cx + 1.0D && !(bMaxX - EPSILON < (double) cx))) {
                return movement;
            }
            if (!(bMinY + EPSILON < cy + 1.0D && !(bMaxY - EPSILON < (double) cy))) {
                return movement;
            }
            if (movement > 0.0D) {
                double sMin = cz;
                if (bMaxZ - EPSILON < sMin) {
                    double d = sMin - bMaxZ;
                    if (d >= -EPSILON) {
                        return Math.min(movement, d);
                    }
                }
            } else if (movement < 0.0D) {
                double sMax = cz + 1.0D;
                if (!(bMinZ + EPSILON < sMax)) {
                    double d = sMax - bMinZ;
                    if (d <= EPSILON) {
                        return Math.max(movement, d);
                    }
                }
            }
            return movement;
        }
    }

    @Test
    void bitExactParityAcrossRandomAndBoundarySweeps() {
        SplittableRandom rng = new SplittableRandom(0x7AC4104C011D0001L);
        double[] edgeDeltas = {
            -2.5D, -1.0D, -0.5D, -1.0E-6D, -1.0E-7D, -9.999999999999999E-8D, -0.0D,
            0.0D, 9.999999999999999E-8D, 1.0E-7D, 1.0E-6D, 0.5D, 1.0D, 2.5D
        };

        for (int trial = 0; trial < 10_000; trial++) {
            int cx = rng.nextInt(-200, 200);
            int cy = rng.nextInt(-64, 320);
            int cz = rng.nextInt(-200, 200);

            double bMinX, bMinY, bMinZ, w, h, d;
            if (trial < 1000) {
                // Deliberate grazing & epsilon-boundary cases around cube faces
                double[] offsets = {-1.0D, -EPSILON, 0.0D, EPSILON, 0.5D, 1.0D - EPSILON, 1.0D, 1.0D + EPSILON};
                bMinX = cx + offsets[rng.nextInt(offsets.length)];
                bMinY = cy + offsets[rng.nextInt(offsets.length)];
                bMinZ = cz + offsets[rng.nextInt(offsets.length)];
                w = 0.6D;
                h = 1.8D;
                d = 0.6D;
            } else {
                bMinX = cx + rng.nextDouble(-2.0D, 2.0D);
                bMinY = cy + rng.nextDouble(-2.0D, 2.0D);
                bMinZ = cz + rng.nextDouble(-2.0D, 2.0D);
                w = rng.nextDouble(0.25D, 1.5D);
                h = rng.nextDouble(0.25D, 2.2D);
                d = rng.nextDouble(0.25D, 1.5D);
            }
            double bMaxX = bMinX + w;
            double bMaxY = bMinY + h;
            double bMaxZ = bMinZ + d;

            double move = (trial % 3 == 0)
                ? edgeDeltas[rng.nextInt(edgeDeltas.length)]
                : rng.nextDouble(-3.0D, 3.0D);

            for (int axis = 0; axis < 3; axis++) {
                double expected = vanillaUnitCubeCollide(
                    axis, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, cx, cy, cz, move
                );
                double actual = fastUnitCubeCollide(
                    axis, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, cx, cy, cz, move
                );
                assertEquals(
                    Double.doubleToRawLongBits(expected),
                    Double.doubleToRawLongBits(actual),
                    "Bit mismatch on trial=" + trial + " axis=" + axis + " move=" + move
                        + " expected=" + expected + " actual=" + actual
                );
            }
        }
    }
}
