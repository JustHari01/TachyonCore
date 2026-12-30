package dev.tachyoncore.engine.spatial;

/**
 * Bit-exact precomputed 1,352 perimeter ray step vectors for vanilla Minecraft explosions.
 *
 * <p>Uses the exact IEEE-754 operation order from {@code net.minecraft.world.level.Explosion#explode()}
 * in {@code (j, k, l)} cube-surface iteration order ({@code 16^3 - 14^3 = 1,352} rays) so ray
 * marching coordinates and {@code level.random.nextFloat()} consumption match vanilla bit-for-bit.
 */
public final class ExplosionRayTable {
    public static final int GRID_SIZE = 16;
    public static final int RAY_COUNT = 1352;
    public static final double RAY_STEP_SCALE = 0.30000001192092896D;
    public static final float POWER_STEP_DECAY = 0.22500001F;

    public static final double[] STEP_X = new double[RAY_COUNT];
    public static final double[] STEP_Y = new double[RAY_COUNT];
    public static final double[] STEP_Z = new double[RAY_COUNT];

    static {
        int idx = 0;
        for (int j = 0; j < GRID_SIZE; j++) {
            for (int k = 0; k < GRID_SIZE; k++) {
                for (int l = 0; l < GRID_SIZE; l++) {
                    if (j == 0 || j == 15 || k == 0 || k == 15 || l == 0 || l == 15) {
                        double d0 = (double) ((float) j / 15.0F * 2.0F - 1.0F);
                        double d1 = (double) ((float) k / 15.0F * 2.0F - 1.0F);
                        double d2 = (double) ((float) l / 15.0F * 2.0F - 1.0F);
                        double d3 = Math.sqrt(d0 * d0 + d1 * d1 + d2 * d2);
                        d0 /= d3;
                        d1 /= d3;
                        d2 /= d3;
                        STEP_X[idx] = d0 * RAY_STEP_SCALE;
                        STEP_Y[idx] = d1 * RAY_STEP_SCALE;
                        STEP_Z[idx] = d2 * RAY_STEP_SCALE;
                        idx++;
                    }
                }
            }
        }
        if (idx != RAY_COUNT) {
            throw new IllegalStateException("Expected " + RAY_COUNT + " perimeter rays, built " + idx);
        }
    }

    private ExplosionRayTable() {}
}
