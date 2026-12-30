package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.mc.TachyonVoxelShapeAccess;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.ArrayVoxelShape;
import net.minecraft.world.phys.shapes.CubeVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.SliceShape;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Pure-duck JLS 17.5 immutable box-array cache on {@link VoxelShape} ({@code BL-75a}, {@code BL-77a}):
 * zero {@code @Overwrite}, zero {@code @Inject}, zero lambdas. Restricts {@code dyadicSingleCell}
 * strictly to 1x1x1 filled discrete cells ({@code lastFull - firstFull == 1} on X, Y, Z) so multi-box
 * and multi-segment shapes preserve exact Vanilla/Lithium internal-face collision physics.
 */
@Mixin(value = VoxelShape.class, priority = 950)
public abstract class VoxelShapeBoxesMixin implements TachyonVoxelShapeAccess {
    @Shadow
    @Final
    protected DiscreteVoxelShape shape;

    @Shadow
    protected abstract double get(Direction.Axis axis, int index);

    @Unique
    private static final double TACHYON_MIN_BOX_THICKNESS = 3.0E-7D;

    @Unique
    private volatile CachedBoxes tachyon$boxCache;

    @Unique
    private static boolean tachyon$isDyadicCoord(double v) {
        return Math.abs(v) <= 16.0D && (v * 1024.0D) == Math.rint(v * 1024.0D);
    }

    @Unique
    @Nullable
    private VoxelGrid tachyon$buildVoxelGrid() {
        try {
            DiscreteVoxelShape ds = this.shape;
            if (ds == null || ds.isEmpty()) {
                return null;
            }
            int sx = ds.getSize(Direction.Axis.X);
            int sy = ds.getSize(Direction.Axis.Y);
            int sz = ds.getSize(Direction.Axis.Z);
            if (sx <= 0 || sy <= 0 || sz <= 0 || sx > 32 || sy > 32 || sz > 32) {
                return null;
            }
            int total = sx * sy * sz;
            if (total <= 0 || total > 4096) {
                return null;
            }
            double[] xs = new double[sx + 1];
            for (int i = 0; i <= sx; i++) {
                double v = this.get(Direction.Axis.X, i);
                if (!Double.isFinite(v) || (i > 0 && v < xs[i - 1])) {
                    return null;
                }
                xs[i] = v;
            }
            double[] ys = new double[sy + 1];
            for (int j = 0; j <= sy; j++) {
                double v = this.get(Direction.Axis.Y, j);
                if (!Double.isFinite(v) || (j > 0 && v < ys[j - 1])) {
                    return null;
                }
                ys[j] = v;
            }
            double[] zs = new double[sz + 1];
            for (int k = 0; k <= sz; k++) {
                double v = this.get(Direction.Axis.Z, k);
                if (!Double.isFinite(v) || (k > 0 && v < zs[k - 1])) {
                    return null;
                }
                zs[k] = v;
            }
            long[] occ = new long[(total + 63) >>> 6];
            for (int ix = 0; ix < sx; ix++) {
                int xBase = ix * sy;
                for (int iy = 0; iy < sy; iy++) {
                    int xyBase = (xBase + iy) * sz;
                    for (int iz = 0; iz < sz; iz++) {
                        if (ds.isFull(ix, iy, iz)) {
                            int bit = xyBase + iz;
                            occ[bit >>> 6] |= (1L << (bit & 63));
                        }
                    }
                }
            }
            return new VoxelGrid(sx, sy, sz, xs, ys, zs, occ);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Unique
    private CachedBoxes tachyon$initBoxCache() {
        VoxelShape self = (VoxelShape) (Object) this;
        CachedBoxes result;
        if (self == Shapes.empty()) {
            result = CachedBoxes.EMPTY;
        } else if (self == Shapes.block()) {
            result = CachedBoxes.UNIT;
        } else if (self == Shapes.INFINITY) {
            result = CachedBoxes.UNSUPPORTED;
        } else {
            result = this.tachyon$computeBoxes(self);
        }
        this.tachyon$boxCache = result;
        return result;
    }

    @Unique
    private CachedBoxes tachyon$computeBoxes(VoxelShape self) {
        try {
            Class<?> cls = self.getClass();
            if (cls != ArrayVoxelShape.class && cls != CubeVoxelShape.class && cls != SliceShape.class) {
                return CachedBoxes.UNSUPPORTED;
            }
            List<AABB> list = self.toAabbs();
            if (list == null || list.size() > 32) {
                return CachedBoxes.UNSUPPORTED;
            }
            int n = list.size();
            if (n == 0) {
                return CachedBoxes.EMPTY;
            }
            double[] flat = new double[n * 6];
            for (int i = 0; i < n; i++) {
                AABB a = list.get(i);
                double x0 = a.minX;
                double y0 = a.minY;
                double z0 = a.minZ;
                double x1 = a.maxX;
                double y1 = a.maxY;
                double z1 = a.maxZ;
                if (!Double.isFinite(x0) || !Double.isFinite(y0) || !Double.isFinite(z0)
                    || !Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(z1)
                    || !((x1 - x0) > TACHYON_MIN_BOX_THICKNESS
                        && (y1 - y0) > TACHYON_MIN_BOX_THICKNESS
                        && (z1 - z0) > TACHYON_MIN_BOX_THICKNESS)) {
                    return CachedBoxes.UNSUPPORTED;
                }
                int base = i * 6;
                flat[base] = x0;
                flat[base + 1] = y0;
                flat[base + 2] = z0;
                flat[base + 3] = x1;
                flat[base + 4] = y1;
                flat[base + 5] = z1;
            }
            boolean dyadicSingleCell = false;
            if (n == 1 && this.shape != null
                && (this.shape.lastFull(Direction.Axis.X) - this.shape.firstFull(Direction.Axis.X)) == 1
                && (this.shape.lastFull(Direction.Axis.Y) - this.shape.firstFull(Direction.Axis.Y)) == 1
                && (this.shape.lastFull(Direction.Axis.Z) - this.shape.firstFull(Direction.Axis.Z)) == 1
                && tachyon$isDyadicCoord(flat[0]) && tachyon$isDyadicCoord(flat[1]) && tachyon$isDyadicCoord(flat[2])
                && tachyon$isDyadicCoord(flat[3]) && tachyon$isDyadicCoord(flat[4]) && tachyon$isDyadicCoord(flat[5])) {
                dyadicSingleCell = true;
            }
            VoxelGrid grid = (!dyadicSingleCell && this.shape != null
                && !EcosystemCompatController.get().getMatrix().isLithiumOrHariumPresent())
                ? this.tachyon$buildVoxelGrid()
                : null;
            return new CachedBoxes(flat, dyadicSingleCell, grid);
        } catch (Throwable ignored) {
            return CachedBoxes.UNSUPPORTED;
        }
    }

    @Override
    @Nullable
    public double[] tachyon$getFlatBoxes() {
        CachedBoxes c = this.tachyon$boxCache;
        if (c == null) {
            c = this.tachyon$initBoxCache();
        }
        return c.boxes;
    }

    @Override
    public boolean tachyon$isDyadicBoxes() {
        CachedBoxes c = this.tachyon$boxCache;
        if (c == null) {
            c = this.tachyon$initBoxCache();
        }
        return c.dyadicSingleCell;
    }

    @Override
    @Nullable
    public VoxelGrid tachyon$getVoxelGrid() {
        CachedBoxes c = this.tachyon$boxCache;
        if (c == null) {
            c = this.tachyon$initBoxCache();
        }
        return c.grid;
    }
}
