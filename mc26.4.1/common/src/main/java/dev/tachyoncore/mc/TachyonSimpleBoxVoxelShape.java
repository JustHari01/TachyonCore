package dev.tachyoncore.mc;

import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.AxisCycle;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Zero-DoubleList single-box {@link VoxelShape} (lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>Replaces the 4-object {@code ArrayVoxelShape + 3x OffsetDoubleList} allocation produced by
 * {@code Shapes.block().move(x, y, z)} inside {@code BlockCollisions.computeNext()} with a single
 * compact 6-double instance whose {@link #collideX} is bit-for-bit {@code 0.0-ULP} identical to
 * Vanilla {@code VoxelShape.collideX} (including {@code 1.0E-7D} epsilon and {@code NaN} semantics)
 * while eliminating all 6 binary searches and lambda allocations per collision sweep.
 */
public final class TachyonSimpleBoxVoxelShape extends VoxelShape {
    private static final DiscreteVoxelShape UNIT_SHAPE =
        BitSetDiscreteVoxelShape.withFilledBounds(1, 1, 1, 0, 0, 0, 1, 1, 1);

    private final double minX;
    private final double minY;
    private final double minZ;
    private final double maxX;
    private final double maxY;
    private final double maxZ;

    private volatile DoubleList xs;
    private volatile DoubleList ys;
    private volatile DoubleList zs;

    public TachyonSimpleBoxVoxelShape(
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
    ) {
        super(UNIT_SHAPE);
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
    }

    @Override
    public boolean isEmpty() {
        return false;
    }

    @Override
    public double min(Direction.Axis axis) {
        return switch (axis) {
            case X -> this.minX;
            case Y -> this.minY;
            case Z -> this.minZ;
        };
    }

    @Override
    public double max(Direction.Axis axis) {
        return switch (axis) {
            case X -> this.maxX;
            case Y -> this.maxY;
            case Z -> this.maxZ;
        };
    }

    @Override
    protected double get(Direction.Axis axis, int index) {
        return index == 0 ? this.min(axis) : this.max(axis);
    }

    @Override
    protected int findIndex(Direction.Axis axis, double position) {
        if (position < this.min(axis)) {
            return -1;
        }
        return position < this.max(axis) ? 0 : 1;
    }

    @Override
    public DoubleList getCoords(Direction.Axis axis) {
        return switch (axis) {
            case X -> {
                DoubleList list = this.xs;
                if (list == null) {
                    list = DoubleArrayList.wrap(new double[]{this.minX, this.maxX});
                    this.xs = list;
                }
                yield list;
            }
            case Y -> {
                DoubleList list = this.ys;
                if (list == null) {
                    list = DoubleArrayList.wrap(new double[]{this.minY, this.maxY});
                    this.ys = list;
                }
                yield list;
            }
            case Z -> {
                DoubleList list = this.zs;
                if (list == null) {
                    list = DoubleArrayList.wrap(new double[]{this.minZ, this.maxZ});
                    this.zs = list;
                }
                yield list;
            }
        };
    }

    @Override
    public AABB bounds() {
        return new AABB(this.minX, this.minY, this.minZ, this.maxX, this.maxY, this.maxZ);
    }

    @Override
    public VoxelShape move(double dx, double dy, double dz) {
        return new TachyonSimpleBoxVoxelShape(
            this.minX + dx, this.minY + dy, this.minZ + dz,
            this.maxX + dx, this.maxY + dy, this.maxZ + dz
        );
    }

    @Override
    public VoxelShape optimize() {
        return this;
    }

    @Override
    public VoxelShape singleEncompassing() {
        return this;
    }

    @Override
    public void forAllBoxes(Shapes.DoubleLineConsumer consumer) {
        consumer.consume(this.minX, this.minY, this.minZ, this.maxX, this.maxY, this.maxZ);
    }

    @Override
    public List<AABB> toAabbs() {
        ArrayList<AABB> out = new ArrayList<>(1);
        out.add(this.bounds());
        return out;
    }

    @Override
    protected double collideX(AxisCycle cycle, AABB box, double movement) {
        if (Math.abs(movement) < 1.0E-7D) {
            return 0.0D;
        }
        AxisCycle inv = cycle.inverse();
        Direction.Axis ax = inv.cycle(Direction.Axis.X);
        Direction.Axis ay = inv.cycle(Direction.Axis.Y);
        Direction.Axis az = inv.cycle(Direction.Axis.Z);

        double sMinY = this.min(ay);
        double sMaxY = this.max(ay);
        if (!(box.min(ay) + 1.0E-7D < sMaxY && !(box.max(ay) - 1.0E-7D < sMinY))) {
            return movement;
        }
        double sMinZ = this.min(az);
        double sMaxZ = this.max(az);
        if (!(box.min(az) + 1.0E-7D < sMaxZ && !(box.max(az) - 1.0E-7D < sMinZ))) {
            return movement;
        }
        if (movement > 0.0D) {
            double boxMaxX = box.max(ax);
            double sMinX = this.min(ax);
            if (boxMaxX - 1.0E-7D < sMinX) {
                double d = sMinX - boxMaxX;
                if (d >= -1.0E-7D) {
                    return Math.min(movement, d);
                }
            }
            return movement;
        } else if (movement < 0.0D) {
            double boxMinX = box.min(ax);
            double sMaxX = this.max(ax);
            if (!(boxMinX + 1.0E-7D < sMaxX)) {
                double d = sMaxX - boxMinX;
                if (d <= 1.0E-7D) {
                    return Math.max(movement, d);
                }
            }
            return movement;
        }
        return movement;
    }
}
