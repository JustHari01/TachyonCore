package dev.tachyoncore.mc;

import org.jetbrains.annotations.Nullable;

/**
 * Duck interface on {@code VoxelShape} exposing lazily cached flat box coordinates
 * ({@code [minX, minY, minZ, maxX, maxY, maxZ, ...]}), single-cell dyadic exactness flag,
 * and a {@code 0.0-ULP} bit-packed {@link VoxelGrid} for multi-box shapes (hoppers, stairs,
 * fences, walls, cauldrons) via an immutable JLS 17.5 {@link CachedBoxes} holder
 * ({@code BL-75a}, {@code BL-77a}, {@code BL-79a}).
 */
public interface TachyonVoxelShapeAccess {
    final class VoxelGrid {
        public final int sx;
        public final int sy;
        public final int sz;
        public final double[] xs;
        public final double[] ys;
        public final double[] zs;
        public final long[] occupancy;

        public VoxelGrid(
            int sx,
            int sy,
            int sz,
            double[] xs,
            double[] ys,
            double[] zs,
            long[] occupancy
        ) {
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.xs = xs;
            this.ys = ys;
            this.zs = zs;
            this.occupancy = occupancy;
        }

        public boolean isFull(int ix, int iy, int iz) {
            int bit = (ix * this.sy + iy) * this.sz + iz;
            return ((this.occupancy[bit >>> 6] >>> (bit & 63)) & 1L) != 0L;
        }
    }

    final class CachedBoxes {
        public static final CachedBoxes UNSUPPORTED = new CachedBoxes(null, false, null);
        public static final CachedBoxes EMPTY = new CachedBoxes(new double[0], true, null);
        public static final CachedBoxes UNIT = new CachedBoxes(
            new double[]{0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D},
            true,
            null
        );

        @Nullable
        public final double[] boxes;
        public final boolean dyadicSingleCell;
        @Nullable
        public final VoxelGrid grid;

        public CachedBoxes(@Nullable double[] boxes, boolean dyadicSingleCell, @Nullable VoxelGrid grid) {
            this.boxes = boxes;
            this.dyadicSingleCell = dyadicSingleCell;
            this.grid = grid;
        }
    }

    @Nullable
    double[] tachyon$getFlatBoxes();

    boolean tachyon$isDyadicBoxes();

    @Nullable
    VoxelGrid tachyon$getVoxelGrid();
}
