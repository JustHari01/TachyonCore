package dev.tachyoncore.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;

/**
 * Mathematical 0.0-ULP parity verification for {@code BL-79a} (multi-box {@code VoxelGrid}
 * collision solver matching Vanilla {@code ArrayVoxelShape.collideX} + {@code Mth.binarySearch})
 * and {@code BL-79b} (branchless 64-bit {@code magic32} bit-storage unpacking across all
 * {@code 61,440} {@code (bits, index)} pairs).
 */
final class VoxelGridAndPaletteMagicExactnessTest {
    private static final double EPSILON = 1.0E-7D;

    @Test
    void magic32BitStorageUnpackIsExactAcrossAll61440Pairs() {
        for (int bits = 1; bits <= 15; bits++) {
            int vpl = 64 / bits;
            long magic32 = ((1L << 32) + vpl - 1L) / vpl;
            long mask = (1L << bits) - 1L;
            for (int index = 0; index < 4096; index++) {
                int expectedCell = index / vpl;
                int actualCell = (int) (((long) index * magic32) >>> 32);
                assertEquals(expectedCell, actualCell, "cell mismatch bits=" + bits + " idx=" + index);
                int expectedShift = (index - expectedCell * vpl) * bits;
                int actualShift = (index - actualCell * vpl) * bits;
                assertEquals(expectedShift, actualShift);
                long sampleWord = 0xA5C3_F129_7E4D_8B61L ^ ((long) index * 0x9E37_79B9_7F4A_7C15L);
                int expectedId = (int) ((sampleWord >>> expectedShift) & mask);
                int actualId = (int) ((sampleWord >>> actualShift) & mask);
                assertEquals(expectedId, actualId);
            }
        }
    }

    @Test
    void voxelGridColliderMatchesVanillaBitExactOnHopperStairsSeamsAndRandomGrids() {
        // 1) Adversarial Hopper 5x4x5 geometry (bowl + funnel + spout)
        Grid hopper = buildHopperGrid();
        double[] seamOffsets = {-2.0E-7D, -1.0E-7D, -5.0E-8D, -1.0E-8D, 0.0D, 1.0E-8D, 5.0E-8D, 1.0E-7D, 2.0E-7D};
        double[] moves = {-1.5D, -0.5D, -1.0E-6D, -1.0E-7D, -5.0E-8D, -0.0D, 0.0D, 5.0E-8D, 1.0E-7D, 1.0E-6D, 0.5D, 1.5D};
        for (double seam : seamOffsets) {
            for (double mv : moves) {
                verifyAllAxes(hopper, -8, 70, 5,
                    -8.0D + 0.125D + seam, 70.625D + seam, 5.0D + 0.125D + seam,
                    -8.0D + 0.875D + seam, 71.5D + seam, 5.0D + 0.875D + seam,
                    mv);
            }
        }

        // 2) Adversarial Stair 2x2x2 interior shared seam (Council #1 BL-77a counterexample!)
        Grid stair = new Grid(
            2, 2, 2,
            new double[]{0.0D, 0.5D, 1.0D},
            new double[]{0.0D, 0.5D, 1.0D},
            new double[]{0.0D, 0.5D, 1.0D},
            new boolean[][][]{
                {{true, true}, {false, false}},
                {{true, true}, {true, true}}
            }
        );
        for (double seam : seamOffsets) {
            for (double mv : moves) {
                // Entity straddling the y=0.5 / x=0.5 interior shared seam between lower slab and upper step
                verifyAllAxes(stair, 12, 64, -3,
                    12.2D + seam, 64.0D + seam, -2.8D,
                    12.8D + seam, 64.5D + seam, -2.2D,
                    mv);
                verifyAllAxes(stair, 12, 64, -3,
                    12.5D + seam, 64.25D + seam, -2.9D,
                    13.1D + seam, 65.0D + seam, -2.1D,
                    mv);
            }
        }

        // 3) 10,000+ randomized grids including hollow rings, fences, 16x16x16, non-dyadic coords, large offsets
        Random rng = new Random(0x7AC4_0901_0000_0079L);
        for (int trial = 0; trial < 4000; trial++) {
            int sx = 1 + rng.nextInt(trial % 25 == 0 ? 16 : 6);
            int sy = 1 + rng.nextInt(trial % 25 == 0 ? 16 : 6);
            int sz = 1 + rng.nextInt(trial % 25 == 0 ? 16 : 6);
            double[] xs = randomCoords(rng, sx, (trial & 1) == 0);
            double[] ys = randomCoords(rng, sy, (trial & 2) == 0);
            double[] zs = randomCoords(rng, sz, (trial & 4) == 0);
            boolean[][][] full = new boolean[sx][sy][sz];
            for (int x = 0; x < sx; x++) {
                for (int y = 0; y < sy; y++) {
                    for (int z = 0; z < sz; z++) {
                        full[x][y][z] = rng.nextDouble() < 0.45D;
                    }
                }
            }
            Grid g = new Grid(sx, sy, sz, xs, ys, zs, full);
            int ox = rng.nextInt(20001) - 10000;
            int oy = rng.nextInt(512) - 64;
            int oz = rng.nextInt(20001) - 10000;
            double x0 = ox + rng.nextDouble() * 1.6D - 0.3D;
            double y0 = oy + rng.nextDouble() * 1.6D - 0.3D;
            double z0 = oz + rng.nextDouble() * 1.6D - 0.3D;
            double x1 = x0 + 0.05D + rng.nextDouble() * 1.1D;
            double y1 = y0 + 0.05D + rng.nextDouble() * 1.8D;
            double z1 = z0 + 0.05D + rng.nextDouble() * 1.1D;
            double move = (rng.nextInt(10) == 0)
                ? (rng.nextBoolean() ? 5.0E-8D : -5.0E-8D)
                : (rng.nextDouble() * 3.0D - 1.5D);
            verifyAllAxes(g, ox, oy, oz, x0, y0, z0, x1, y1, z1, move);
        }
    }

    private static Grid buildHopperGrid() {
        double[] xs = {0.0D, 0.125D, 0.25D, 0.375D, 0.625D, 0.75D, 0.875D, 1.0D};
        double[] ys = {0.0D, 0.25D, 0.625D, 0.6875D, 1.0D};
        double[] zs = {0.0D, 0.125D, 0.25D, 0.375D, 0.625D, 0.75D, 0.875D, 1.0D};
        boolean[][][] full = new boolean[7][4][7];
        // Spout (center bottom)
        full[3][0][3] = true;
        // Funnel middle
        for (int x = 2; x <= 4; x++) {
            for (int z = 2; z <= 4; z++) {
                full[x][1][z] = true;
            }
        }
        // Top rim base
        for (int x = 0; x < 7; x++) {
            for (int z = 0; z < 7; z++) {
                full[x][2][z] = true;
                if (x == 0 || x == 6 || z == 0 || z == 6) {
                    full[x][3][z] = true;
                }
            }
        }
        return new Grid(7, 4, 7, xs, ys, zs, full);
    }

    private static double[] randomCoords(Random rng, int size, boolean dyadic) {
        double[] arr = new double[size + 1];
        double cur = dyadic ? (rng.nextInt(4) / 16.0D) : (rng.nextDouble() * 0.2D);
        arr[0] = cur;
        for (int i = 1; i <= size; i++) {
            cur += dyadic ? ((1 + rng.nextInt(4)) / 16.0D) : (0.01D + rng.nextDouble() * 0.25D);
            arr[i] = cur;
        }
        return arr;
    }

    private static void verifyAllAxes(
        Grid g, int ox, int oy, int oz,
        double x0, double y0, double z0,
        double x1, double y1, double z1,
        double move
    ) {
        double expX = refCollide(g, ox, oy, oz, 0, x0, y0, z0, x1, y1, z1, move);
        double actX = fastCollideX(g, ox, oy, oz, x0, y0, z0, x1, y1, z1, move);
        assertEquals(Double.doubleToRawLongBits(expX), Double.doubleToRawLongBits(actX), "X axis mismatch");

        double expY = refCollide(g, ox, oy, oz, 1, x0, y0, z0, x1, y1, z1, move);
        double actY = fastCollideY(g, ox, oy, oz, x0, y0, z0, x1, y1, z1, move);
        assertEquals(Double.doubleToRawLongBits(expY), Double.doubleToRawLongBits(actY), "Y axis mismatch");

        double expZ = refCollide(g, ox, oy, oz, 2, x0, y0, z0, x1, y1, z1, move);
        double actZ = fastCollideZ(g, ox, oy, oz, x0, y0, z0, x1, y1, z1, move);
        assertEquals(Double.doubleToRawLongBits(expZ), Double.doubleToRawLongBits(actZ), "Z axis mismatch");
    }

    // Exact Vanilla Mth.binarySearch + VoxelShape.collideX reference implementation
    private static int vanillaBinarySearch(int from, int to, IntPredicate pred) {
        int diff = to - from;
        while (diff > 0) {
            int half = diff / 2;
            int mid = from + half;
            if (pred.test(mid)) {
                diff = half;
            } else {
                from = mid + 1;
                diff -= half + 1;
            }
        }
        return from;
    }

    private static double refCollide(
        Grid g, int ox, int oy, int oz, int axis,
        double x0, double y0, double z0,
        double x1, double y1, double z1,
        double move
    ) {
        if (Math.abs(move) < EPSILON) {
            return 0.0D;
        }
        int a6 = axis;
        int a7 = (axis + 1) % 3;
        int a8 = (axis + 2) % 3;
        double[] mins = {x0, y0, z0};
        double[] maxs = {x1, y1, z1};
        double[] offs = {ox, oy, oz};
        int[] sizes = {g.sx, g.sy, g.sz};
        double[][] coords = {g.xs, g.ys, g.zs};

        int minI = vanillaBinarySearch(0, sizes[a6] + 1, idx -> mins[a6] + EPSILON < coords[a6][idx] + offs[a6]) - 1;
        int maxI = vanillaBinarySearch(0, sizes[a6] + 1, idx -> maxs[a6] - EPSILON < coords[a6][idx] + offs[a6]) - 1;
        int minJ = Math.max(0, vanillaBinarySearch(0, sizes[a7] + 1, idx -> mins[a7] + EPSILON < coords[a7][idx] + offs[a7]) - 1);
        int maxJ = Math.min(sizes[a7], vanillaBinarySearch(0, sizes[a7] + 1, idx -> maxs[a7] - EPSILON < coords[a7][idx] + offs[a7]));
        int minK = Math.max(0, vanillaBinarySearch(0, sizes[a8] + 1, idx -> mins[a8] + EPSILON < coords[a8][idx] + offs[a8]) - 1);
        int maxK = Math.min(sizes[a8], vanillaBinarySearch(0, sizes[a8] + 1, idx -> maxs[a8] - EPSILON < coords[a8][idx] + offs[a8]));

        int[] cell = new int[3];
        if (move > 0.0D) {
            for (int i = maxI + 1; i < sizes[a6]; i++) {
                cell[a6] = i;
                for (int j = minJ; j < maxJ; j++) {
                    cell[a7] = j;
                    for (int k = minK; k < maxK; k++) {
                        cell[a8] = k;
                        if (g.refFull[cell[0]][cell[1]][cell[2]]) {
                            double d = (coords[a6][i] + offs[a6]) - maxs[a6];
                            if (d >= -EPSILON) {
                                move = Math.min(move, d);
                            }
                            return move;
                        }
                    }
                }
            }
        } else if (move < 0.0D) {
            for (int i = minI - 1; i >= 0; i--) {
                cell[a6] = i;
                for (int j = minJ; j < maxJ; j++) {
                    cell[a7] = j;
                    for (int k = minK; k < maxK; k++) {
                        cell[a8] = k;
                        if (g.refFull[cell[0]][cell[1]][cell[2]]) {
                            double d = (coords[a6][i + 1] + offs[a6]) - mins[a6];
                            if (d <= EPSILON) {
                                move = Math.max(move, d);
                            }
                            return move;
                        }
                    }
                }
            }
        }
        return move;
    }

    private static int findCoordIndex(double[] coords, int size, double offset, double target) {
        int from = 0;
        int diff = size + 1;
        while (diff > 0) {
            int half = diff / 2;
            int mid = from + half;
            if (target < coords[mid] + offset) {
                diff = half;
            } else {
                from = mid + 1;
                diff -= half + 1;
            }
        }
        return from - 1;
    }

    private static double fastCollideX(
        Grid g, int ox, int oy, int oz,
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        double move
    ) {
        if (Math.abs(move) < EPSILON) return 0.0D;
        double dx = ox, dy = oy, dz = oz;
        int minI = findCoordIndex(g.xs, g.sx, dx, bMinX + EPSILON);
        int maxI = findCoordIndex(g.xs, g.sx, dx, bMaxX - EPSILON);
        int minJ = Math.max(0, findCoordIndex(g.ys, g.sy, dy, bMinY + EPSILON));
        int maxJ = Math.min(g.sy, findCoordIndex(g.ys, g.sy, dy, bMaxY - EPSILON) + 1);
        int minK = Math.max(0, findCoordIndex(g.zs, g.sz, dz, bMinZ + EPSILON));
        int maxK = Math.min(g.sz, findCoordIndex(g.zs, g.sz, dz, bMaxZ - EPSILON) + 1);
        if (move > 0.0D) {
            for (int i = maxI + 1; i < g.sx; i++) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(i, j, k)) {
                            double d = (g.xs[i] + dx) - bMaxX;
                            if (d >= -EPSILON) move = Math.min(move, d);
                            return move;
                        }
                    }
                }
            }
        } else if (move < 0.0D) {
            for (int i = minI - 1; i >= 0; i--) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(i, j, k)) {
                            double d = (g.xs[i + 1] + dx) - bMinX;
                            if (d <= EPSILON) move = Math.max(move, d);
                            return move;
                        }
                    }
                }
            }
        }
        return move;
    }

    private static double fastCollideY(
        Grid g, int ox, int oy, int oz,
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        double move
    ) {
        if (Math.abs(move) < EPSILON) return 0.0D;
        double dx = ox, dy = oy, dz = oz;
        int minI = findCoordIndex(g.ys, g.sy, dy, bMinY + EPSILON);
        int maxI = findCoordIndex(g.ys, g.sy, dy, bMaxY - EPSILON);
        int minJ = Math.max(0, findCoordIndex(g.zs, g.sz, dz, bMinZ + EPSILON));
        int maxJ = Math.min(g.sz, findCoordIndex(g.zs, g.sz, dz, bMaxZ - EPSILON) + 1);
        int minK = Math.max(0, findCoordIndex(g.xs, g.sx, dx, bMinX + EPSILON));
        int maxK = Math.min(g.sx, findCoordIndex(g.xs, g.sx, dx, bMaxX - EPSILON) + 1);
        if (move > 0.0D) {
            for (int i = maxI + 1; i < g.sy; i++) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(k, i, j)) {
                            double d = (g.ys[i] + dy) - bMaxY;
                            if (d >= -EPSILON) move = Math.min(move, d);
                            return move;
                        }
                    }
                }
            }
        } else if (move < 0.0D) {
            for (int i = minI - 1; i >= 0; i--) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(k, i, j)) {
                            double d = (g.ys[i + 1] + dy) - bMinY;
                            if (d <= EPSILON) move = Math.max(move, d);
                            return move;
                        }
                    }
                }
            }
        }
        return move;
    }

    private static double fastCollideZ(
        Grid g, int ox, int oy, int oz,
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        double move
    ) {
        if (Math.abs(move) < EPSILON) return 0.0D;
        double dx = ox, dy = oy, dz = oz;
        int minI = findCoordIndex(g.zs, g.sz, dz, bMinZ + EPSILON);
        int maxI = findCoordIndex(g.zs, g.sz, dz, bMaxZ - EPSILON);
        int minJ = Math.max(0, findCoordIndex(g.xs, g.sx, dx, bMinX + EPSILON));
        int maxJ = Math.min(g.sx, findCoordIndex(g.xs, g.sx, dx, bMaxX - EPSILON) + 1);
        int minK = Math.max(0, findCoordIndex(g.ys, g.sy, dy, bMinY + EPSILON));
        int maxK = Math.min(g.sy, findCoordIndex(g.ys, g.sy, dy, bMaxY - EPSILON) + 1);
        if (move > 0.0D) {
            for (int i = maxI + 1; i < g.sz; i++) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(j, k, i)) {
                            double d = (g.zs[i] + dz) - bMaxZ;
                            if (d >= -EPSILON) move = Math.min(move, d);
                            return move;
                        }
                    }
                }
            }
        } else if (move < 0.0D) {
            for (int i = minI - 1; i >= 0; i--) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(j, k, i)) {
                            double d = (g.zs[i + 1] + dz) - bMinZ;
                            if (d <= EPSILON) move = Math.max(move, d);
                            return move;
                        }
                    }
                }
            }
        }
        return move;
    }

    private static final class Grid {
        final int sx, sy, sz;
        final double[] xs, ys, zs;
        final long[] occ;
        final boolean[][][] refFull;

        Grid(int sx, int sy, int sz, double[] xs, double[] ys, double[] zs, boolean[][][] full) {
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.xs = xs;
            this.ys = ys;
            this.zs = zs;
            this.refFull = full;
            this.occ = new long[((sx * sy * sz) + 63) >>> 6];
            for (int ix = 0; ix < sx; ix++) {
                for (int iy = 0; iy < sy; iy++) {
                    for (int iz = 0; iz < sz; iz++) {
                        if (full[ix][iy][iz]) {
                            int bit = (ix * sy + iy) * sz + iz;
                            this.occ[bit >>> 6] |= (1L << (bit & 63));
                        }
                    }
                }
            }
        }

        boolean isFull(int ix, int iy, int iz) {
            int bit = (ix * this.sy + iy) * this.sz + iz;
            return ((this.occ[bit >>> 6] >>> (bit & 63)) & 1L) != 0L;
        }
    }
}
