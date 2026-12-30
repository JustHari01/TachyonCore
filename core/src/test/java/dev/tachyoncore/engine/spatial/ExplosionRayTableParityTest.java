package dev.tachyoncore.engine.spatial;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExplosionRayTableParityTest {
    @Test
    void all1352StepVectorsMatchVanillaBitForBit() {
        assertEquals(1352, ExplosionRayTable.RAY_COUNT);
        assertEquals(1352, ExplosionRayTable.STEP_X.length);
        assertEquals(1352, ExplosionRayTable.STEP_Y.length);
        assertEquals(1352, ExplosionRayTable.STEP_Z.length);

        int idx = 0;
        for (int j = 0; j < 16; j++) {
            for (int k = 0; k < 16; k++) {
                for (int l = 0; l < 16; l++) {
                    if (j == 0 || j == 15 || k == 0 || k == 15 || l == 0 || l == 15) {
                        double d0 = (double) ((float) j / 15.0F * 2.0F - 1.0F);
                        double d1 = (double) ((float) k / 15.0F * 2.0F - 1.0F);
                        double d2 = (double) ((float) l / 15.0F * 2.0F - 1.0F);
                        double d3 = Math.sqrt(d0 * d0 + d1 * d1 + d2 * d2);
                        d0 /= d3;
                        d1 /= d3;
                        d2 /= d3;

                        double expectedX = d0 * 0.30000001192092896D;
                        double expectedY = d1 * 0.30000001192092896D;
                        double expectedZ = d2 * 0.30000001192092896D;

                        assertEquals(
                            Double.doubleToRawLongBits(expectedX),
                            Double.doubleToRawLongBits(ExplosionRayTable.STEP_X[idx]),
                            "STEP_X bit mismatch at idx=" + idx + " (" + j + "," + k + "," + l + ")"
                        );
                        assertEquals(
                            Double.doubleToRawLongBits(expectedY),
                            Double.doubleToRawLongBits(ExplosionRayTable.STEP_Y[idx]),
                            "STEP_Y bit mismatch at idx=" + idx + " (" + j + "," + k + "," + l + ")"
                        );
                        assertEquals(
                            Double.doubleToRawLongBits(expectedZ),
                            Double.doubleToRawLongBits(ExplosionRayTable.STEP_Z[idx]),
                            "STEP_Z bit mismatch at idx=" + idx + " (" + j + "," + k + "," + l + ")"
                        );

                        double norm = Math.sqrt(
                            expectedX * expectedX + expectedY * expectedY + expectedZ * expectedZ
                        );
                        assertTrue(Double.isFinite(norm));
                        assertEquals(ExplosionRayTable.RAY_STEP_SCALE, norm, 1.0e-12D);
                        idx++;
                    }
                }
            }
        }
        assertEquals(1352, idx);
    }

    @Test
    void multiStepRayMarchingMatchesVanillaBitForBit() {
        double[][] origins = {
            { 240.5D, 180.5D, 240.5D },
            { 16.5D, 230.25D, 16.5D },
            { -123.375D, -12.125D, 987.625D }
        };

        for (double[] origin : origins) {
            int idx = 0;
            for (int j = 0; j < 16; j++) {
                for (int k = 0; k < 16; k++) {
                    for (int l = 0; l < 16; l++) {
                        if (j == 0 || j == 15 || k == 0 || k == 15 || l == 0 || l == 15) {
                            double d0 = (double) ((float) j / 15.0F * 2.0F - 1.0F);
                            double d1 = (double) ((float) k / 15.0F * 2.0F - 1.0F);
                            double d2 = (double) ((float) l / 15.0F * 2.0F - 1.0F);
                            double d3 = Math.sqrt(d0 * d0 + d1 * d1 + d2 * d2);
                            d0 /= d3;
                            d1 /= d3;
                            d2 /= d3;

                            double vx = origin[0];
                            double vy = origin[1];
                            double vz = origin[2];
                            double tx = origin[0];
                            double ty = origin[1];
                            double tz = origin[2];

                            double sx = ExplosionRayTable.STEP_X[idx];
                            double sy = ExplosionRayTable.STEP_Y[idx];
                            double sz = ExplosionRayTable.STEP_Z[idx];

                            for (int step = 0; step < 32; step++) {
                                assertEquals(Double.doubleToRawLongBits(vx), Double.doubleToRawLongBits(tx));
                                assertEquals(Double.doubleToRawLongBits(vy), Double.doubleToRawLongBits(ty));
                                assertEquals(Double.doubleToRawLongBits(vz), Double.doubleToRawLongBits(tz));

                                vx += d0 * 0.30000001192092896D;
                                vy += d1 * 0.30000001192092896D;
                                vz += d2 * 0.30000001192092896D;

                                tx += sx;
                                ty += sy;
                                tz += sz;
                            }
                            idx++;
                        }
                    }
                }
            }
            assertEquals(1352, idx);
        }
    }
}
