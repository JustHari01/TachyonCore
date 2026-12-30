package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.worldgen.VectorizedNoiseAccelerator;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * 0.0-ULP Bit-Exact Aquifer$NoiseBasedAquifer Accelerator + TRIZ #5 12-Cell Unpacked Center Cache (MC 1.21.11+):
 * Zero-CallbackInfoReturnable {@link Overwrite} preserving 100% of MC 1.21.11's 4-center nearest tracking,
 * {@code skipSamplingAboveY}, {@code SharedConstants.DEBUG_DISABLE_FLUID_GENERATION}, and {@code FluidStatus.equals}
 * {@code shouldScheduleFluidUpdate} semantics.
 */
@Mixin(value = Aquifer.NoiseBasedAquifer.class, priority = 900)
public abstract class NoiseBasedAquiferMixin {
    @Unique private int tachyon$lastGxBase = Integer.MIN_VALUE;
    @Unique private int tachyon$lastGyBase = Integer.MIN_VALUE;
    @Unique private int tachyon$lastGzBase = Integer.MIN_VALUE;
    @Unique private final int[] tachyon$cIdx = new int[12];
    @Unique private final int[] tachyon$cX = new int[12];
    @Unique private final int[] tachyon$cY = new int[12];
    @Unique private final int[] tachyon$cZ = new int[12];

    @Shadow @Final private static double FLOWING_UPDATE_SIMULARITY;
    @Shadow @Final private DensityFunction barrierNoise;
    @Shadow @Final private PositionalRandomFactory positionalRandomFactory;
    @Shadow @Final private long[] aquiferLocationCache;
    @Shadow @Final private Aquifer.FluidPicker globalFluidPicker;
    @Shadow private boolean shouldScheduleFluidUpdate;
    @Shadow @Final private int skipSamplingAboveY;

    @Shadow private int getIndex(int gx, int gy, int gz) { throw new AssertionError(); }
    @Shadow private Aquifer.FluidStatus getAquiferStatus(int index) { throw new AssertionError(); }
    @Shadow private static int fromGridX(int gx, int offset) { throw new AssertionError(); }
    @Shadow private static int fromGridY(int gy, int offset) { throw new AssertionError(); }
    @Shadow private static int fromGridZ(int gz, int offset) { throw new AssertionError(); }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 0.0-ULP computeSubstance (MC 1.21.11 4-center tracking + 12-cell cache).
     */
    @Overwrite
    public BlockState computeSubstance(DensityFunction.FunctionContext ctx, double substance) {
        if (substance > 0.0) {
            this.shouldScheduleFluidUpdate = false;
            return null;
        }

        int x = ctx.blockX();
        int y = ctx.blockY();
        int z = ctx.blockZ();

        Aquifer.FluidStatus globalFluid = this.globalFluidPicker.computeFluid(x, y, z);
        if (y > this.skipSamplingAboveY) {
            this.shouldScheduleFluidUpdate = false;
            return globalFluid.at(y);
        }
        if (globalFluid.at(y).is(Blocks.LAVA)) {
            this.shouldScheduleFluidUpdate = false;
            return SharedConstants.DEBUG_DISABLE_FLUID_GENERATION
                ? Blocks.AIR.defaultBlockState()
                : Blocks.LAVA.defaultBlockState();
        }

        int gxBase = (x - 5) >> 4;
        int gyBase = Math.floorDiv(y + 1, 12);
        int gzBase = (z - 5) >> 4;

        int dist1 = Integer.MAX_VALUE;
        int dist2 = Integer.MAX_VALUE;
        int dist3 = Integer.MAX_VALUE;
        int dist4 = Integer.MAX_VALUE;
        int idx1 = 0;
        int idx2 = 0;
        int idx3 = 0;
        int idx4 = 0;

        int[] cIdx = this.tachyon$cIdx;
        int[] cX = this.tachyon$cX;
        int[] cY = this.tachyon$cY;
        int[] cZ = this.tachyon$cZ;
        if (gxBase != this.tachyon$lastGxBase || gyBase != this.tachyon$lastGyBase || gzBase != this.tachyon$lastGzBase) {
            this.tachyon$lastGxBase = gxBase;
            this.tachyon$lastGyBase = gyBase;
            this.tachyon$lastGzBase = gzBase;
            long[] locCache = this.aquiferLocationCache;
            int k = 0;
            for (int dx = 0; dx <= 1; dx++) {
                int gx = gxBase + dx;
                for (int dy = -1; dy <= 1; dy++) {
                    int gy = gyBase + dy;
                    for (int dz = 0; dz <= 1; dz++) {
                        int gz = gzBase + dz;
                        int idx = this.getIndex(gx, gy, gz);
                        long loc = locCache[idx];
                        if (loc == Long.MAX_VALUE) {
                            RandomSource rng = this.positionalRandomFactory.at(gx, gy, gz);
                            loc = BlockPos.asLong(
                                fromGridX(gx, rng.nextInt(10)),
                                fromGridY(gy, rng.nextInt(9)),
                                fromGridZ(gz, rng.nextInt(10))
                            );
                            locCache[idx] = loc;
                        }
                        cIdx[k] = idx;
                        cX[k] = BlockPos.getX(loc);
                        cY[k] = BlockPos.getY(loc);
                        cZ[k] = BlockPos.getZ(loc);
                        k++;
                    }
                }
            }
        }
        for (int k = 0; k < 12; k++) {
            int rx = cX[k] - x;
            int ry = cY[k] - y;
            int rz = cZ[k] - z;
            int distSq = rx * rx + ry * ry + rz * rz;
            int idx = cIdx[k];
            if (dist1 >= distSq) {
                idx4 = idx3;
                idx3 = idx2;
                idx2 = idx1;
                idx1 = idx;
                dist4 = dist3;
                dist3 = dist2;
                dist2 = dist1;
                dist1 = distSq;
            } else if (dist2 >= distSq) {
                idx4 = idx3;
                idx3 = idx2;
                idx2 = idx;
                dist4 = dist3;
                dist3 = dist2;
                dist2 = distSq;
            } else if (dist3 >= distSq) {
                idx4 = idx3;
                idx3 = idx;
                dist4 = dist3;
                dist3 = distSq;
            } else if (dist4 >= distSq) {
                idx4 = idx;
                dist4 = distSq;
            }
        }

        Aquifer.FluidStatus status1 = this.getAquiferStatus(idx1);
        double sim12 = VectorizedNoiseAccelerator.computeAquiferSimilarity12111(dist1, dist2);
        BlockState state1 = status1.at(y);
        BlockState resultState = SharedConstants.DEBUG_DISABLE_FLUID_GENERATION
            ? Blocks.AIR.defaultBlockState()
            : state1;

        if (sim12 <= 0.0) {
            if (sim12 >= FLOWING_UPDATE_SIMULARITY) {
                Aquifer.FluidStatus status2 = this.getAquiferStatus(idx2);
                this.shouldScheduleFluidUpdate = !status1.equals(status2);
            } else {
                this.shouldScheduleFluidUpdate = false;
            }
            return resultState;
        }
        if (state1.is(Blocks.WATER) && this.globalFluidPicker.computeFluid(x, y - 1, z).at(y - 1).is(Blocks.LAVA)) {
            this.shouldScheduleFluidUpdate = true;
            return resultState;
        }

        double barrierCache = Double.NaN;
        Aquifer.FluidStatus status2 = this.getAquiferStatus(idx2);
        BlockState state2 = status2.at(y);
        int lvl1 = status1.fluidLevel();
        int lvl2 = status2.fluidLevel();

        double p12;
        if ((state1.is(Blocks.LAVA) && state2.is(Blocks.WATER)) || (state1.is(Blocks.WATER) && state2.is(Blocks.LAVA))) {
            p12 = 2.0;
        } else {
            double q = VectorizedNoiseAccelerator.computeAquiferPressureQ(y, lvl1, lvl2);
            if (Double.isNaN(q)) {
                p12 = 0.0;
            } else if (q < -2.0 || q > 2.0) {
                p12 = 2.0 * (0.0 + q);
            } else {
                barrierCache = this.barrierNoise.compute(ctx);
                p12 = 2.0 * (barrierCache + q);
            }
        }
        if (substance + sim12 * p12 > 0.0) {
            this.shouldScheduleFluidUpdate = false;
            return null;
        }

        Aquifer.FluidStatus status3 = this.getAquiferStatus(idx3);
        double sim13 = VectorizedNoiseAccelerator.computeAquiferSimilarity12111(dist1, dist3);
        BlockState state3 = null;
        int lvl3 = 0;
        if (sim13 > 0.0) {
            state3 = status3.at(y);
            lvl3 = status3.fluidLevel();
            double p13;
            if ((state1.is(Blocks.LAVA) && state3.is(Blocks.WATER)) || (state1.is(Blocks.WATER) && state3.is(Blocks.LAVA))) {
                p13 = 2.0;
            } else {
                double q = VectorizedNoiseAccelerator.computeAquiferPressureQ(y, lvl1, lvl3);
                if (Double.isNaN(q)) {
                    p13 = 0.0;
                } else if (q < -2.0 || q > 2.0) {
                    p13 = 2.0 * (0.0 + q);
                } else {
                    if (Double.isNaN(barrierCache)) {
                        barrierCache = this.barrierNoise.compute(ctx);
                    }
                    p13 = 2.0 * (barrierCache + q);
                }
            }
            if (substance + sim12 * sim13 * p13 > 0.0) {
                this.shouldScheduleFluidUpdate = false;
                return null;
            }
        }

        double sim23 = VectorizedNoiseAccelerator.computeAquiferSimilarity12111(dist2, dist3);
        if (sim23 > 0.0) {
            if (state3 == null) {
                state3 = status3.at(y);
                lvl3 = status3.fluidLevel();
            }
            double p23;
            if ((state2.is(Blocks.LAVA) && state3.is(Blocks.WATER)) || (state2.is(Blocks.WATER) && state3.is(Blocks.LAVA))) {
                p23 = 2.0;
            } else {
                double q = VectorizedNoiseAccelerator.computeAquiferPressureQ(y, lvl2, lvl3);
                if (Double.isNaN(q)) {
                    p23 = 0.0;
                } else if (q < -2.0 || q > 2.0) {
                    p23 = 2.0 * (0.0 + q);
                } else {
                    if (Double.isNaN(barrierCache)) {
                        barrierCache = this.barrierNoise.compute(ctx);
                    }
                    p23 = 2.0 * (barrierCache + q);
                }
            }
            if (substance + sim12 * sim23 * p23 > 0.0) {
                this.shouldScheduleFluidUpdate = false;
                return null;
            }
        }

        boolean diff12 = !status1.equals(status2);
        boolean diff23 = sim23 >= FLOWING_UPDATE_SIMULARITY && !status2.equals(status3);
        boolean diff13 = sim13 >= FLOWING_UPDATE_SIMULARITY && !status1.equals(status3);
        if (diff12 || diff23 || diff13) {
            this.shouldScheduleFluidUpdate = true;
        } else {
            this.shouldScheduleFluidUpdate = sim13 >= FLOWING_UPDATE_SIMULARITY
                && VectorizedNoiseAccelerator.computeAquiferSimilarity12111(dist1, dist4) >= FLOWING_UPDATE_SIMULARITY
                && !status1.equals(this.getAquiferStatus(idx4));
        }
        return resultState;
    }
}
