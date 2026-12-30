package dev.tachyoncore.engine.worldgen;

/**
 * 0.0-ULP Precomputed Mojang Explosion Perimeter Ray Step Vectors (1,352 Rays).
 *
 * <p>Precomputes {@code (dx / len) * 0.30000001192092896D} in exact Mojang {@code (k, j, l)}
 * cube-surface iteration order so {@code level.random.nextFloat()} consumption and IEEE-754
 * ray marching coordinates match Vanilla bit-for-bit ({@code MaxULP == 0}).
 */
public final class ExplosionRayTable {
    public static final int RAY_COUNT = 1352;
    public static final double RAY_STEP_SCALE = 0.30000001192092896D;

    public static final double[] STEP_X = new double[RAY_COUNT];
    public static final double[] STEP_Y = new double[RAY_COUNT];
    public static final double[] STEP_Z = new double[RAY_COUNT];

    static {
        int idx = 0;
        for (int k = 0; k < 16; k++) {
            for (int j = 0; j < 16; j++) {
                for (int l = 0; l < 16; l++) {
                    if (k != 0 && k != 15 && j != 0 && j != 15 && l != 0 && l != 15) {
                        continue;
                    }
                    double dx = (double) ((float) k / 15.0F * 2.0F - 1.0F);
                    double dy = (double) ((float) j / 15.0F * 2.0F - 1.0F);
                    double dz = (double) ((float) l / 15.0F * 2.0F - 1.0F);
                    double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    STEP_X[idx] = (dx / len) * RAY_STEP_SCALE;
                    STEP_Y[idx] = (dy / len) * RAY_STEP_SCALE;
                    STEP_Z[idx] = (dz / len) * RAY_STEP_SCALE;
                    idx++;
                }
            }
        }
    }

    private ExplosionRayTable() {}
}
