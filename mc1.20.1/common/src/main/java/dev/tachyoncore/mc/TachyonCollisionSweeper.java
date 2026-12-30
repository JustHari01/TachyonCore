package dev.tachyoncore.mc;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.PowderSnowBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/**
 * Standalone-only zero-allocation {@code Entity.collideBoundingBox} direct chunk-section sweeper
 * and {@code 0.0-ULP} primitive full-cube axis solver (MC 1.20.1; lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>Eliminates {@code AABB.expandTowards}, {@code ImmutableList.Builder}, {@code BlockCollisions},
 * {@code Cursor3D} (4 {@code idiv}/{@code irem} per voxel), {@code EntityCollisionContext}, and
 * {@code TachyonSimpleBoxVoxelShape} allocations while matching Vanilla {@code Cursor3D} encounter
 * order and IEEE-754 {@code Shapes.collide} bit-for-bit.
 */
public final class TachyonCollisionSweeper {
    private static final double EPSILON = 1.0E-7D;
    private static final long MAX_SWEEP_VOLUME = 4096L;
    private static final int INITIAL_COLLIDER_CAP = 64;
    private static final int SHRINK_COLLIDER_CAP = 512;

    private static final String GET_COLLISION_SHAPE_NAME = resolveGetCollisionShapeMethodName();

    private static final ClassValue<Boolean> CONTEXT_FREE_COLLISION_BLOCK = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (type == Block.class) {
                return Boolean.TRUE;
            }
            if (GET_COLLISION_SHAPE_NAME == null || !Block.class.isAssignableFrom(type)) {
                return Boolean.FALSE;
            }
            try {
                for (Class<?> c = type; c != null && c != BlockBehaviour.class; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (GET_COLLISION_SHAPE_NAME.equals(m.getName()) && isFourArgShapeMethod(m)) {
                            return Boolean.FALSE;
                        }
                    }
                }
                return Boolean.TRUE;
            } catch (Throwable ignored) {
                return Boolean.FALSE;
            }
        }
    };

    private static final ThreadLocal<SweepScratch> SCRATCH = ThreadLocal.withInitial(SweepScratch::new);

    private TachyonCollisionSweeper() {}

    public static boolean isContextFreeBlock(Block block) {
        return block != null && CONTEXT_FREE_COLLISION_BLOCK.get(block.getClass());
    }

    private static boolean isFourArgShapeMethod(Method m) {
        if (m.getReturnType() != VoxelShape.class) {
            return false;
        }
        Class<?>[] p = m.getParameterTypes();
        return p.length == 4
            && p[0] == BlockState.class
            && p[1] == BlockGetter.class
            && p[2] == BlockPos.class
            && p[3] == CollisionContext.class;
    }

    private static String resolveGetCollisionShapeMethodName() {
        try {
            String visualName = null;
            int fenceMatches = 0;
            for (Method m : FenceBlock.class.getDeclaredMethods()) {
                if (isFourArgShapeMethod(m)) {
                    visualName = m.getName();
                    fenceMatches++;
                }
            }
            if (fenceMatches != 1 || visualName == null) {
                return null;
            }
            String collisionName = null;
            int collisionMatches = 0;
            for (Method m : PowderSnowBlock.class.getDeclaredMethods()) {
                if (isFourArgShapeMethod(m) && !visualName.equals(m.getName())) {
                    collisionName = m.getName();
                    collisionMatches++;
                }
            }
            return collisionMatches == 1 ? collisionName : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    public static Vec3 tryCollideBoundingBox(
        @Nullable Entity entity,
        Vec3 movement,
        AABB box,
        Level level,
        List<VoxelShape> entityShapes
    ) {
        if (movement == null || box == null || level == null || entityShapes == null) {
            return null;
        }
        double dx = movement.x;
        double dy = movement.y;
        double dz = movement.z;
        if ((Double.doubleToRawLongBits(dx) | Double.doubleToRawLongBits(dy) | Double.doubleToRawLongBits(dz)) == 0L
            && entityShapes.isEmpty()) {
            return movement;
        }
        if (level.getClass() != ServerLevel.class || !entityShapes.isEmpty()) {
            return null;
        }
        ServerLevel serverLevel = (ServerLevel) level;
        if (serverLevel.isDebug()) {
            return null;
        }
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) {
            return null;
        }

        double eMinX = box.minX;
        double eMinY = box.minY;
        double eMinZ = box.minZ;
        double eMaxX = box.maxX;
        double eMaxY = box.maxY;
        double eMaxZ = box.maxZ;
        if (dx < 0.0D) eMinX += dx;
        else if (dx > 0.0D) eMaxX += dx;
        if (dy < 0.0D) eMinY += dy;
        else if (dy > 0.0D) eMaxY += dy;
        if (dz < 0.0D) eMinZ += dz;
        else if (dz > 0.0D) eMaxZ += dz;

        if (!Double.isFinite(eMinX) || !Double.isFinite(eMaxX)
            || !Double.isFinite(eMinY) || !Double.isFinite(eMaxY)
            || !Double.isFinite(eMinZ) || !Double.isFinite(eMaxZ)) {
            return null;
        }
        if (entity != null) {
            double borderThresh = Math.max(Mth.absMax(eMaxX - eMinX, eMaxZ - eMinZ), 1.0D) * 2.0D;
            if (!(serverLevel.getWorldBorder().getDistanceToBorder(entity) >= borderThresh)) {
                return null;
            }
        }

        int originX = Mth.floor(eMinX - EPSILON) - 1;
        int endX = Mth.floor(eMaxX + EPSILON) + 1;
        int originY = Mth.floor(eMinY - EPSILON) - 1;
        int endY = Mth.floor(eMaxY + EPSILON) + 1;
        int originZ = Mth.floor(eMinZ - EPSILON) - 1;
        int endZ = Mth.floor(eMaxZ + EPSILON) + 1;

        long spanX = (long) endX - (long) originX + 1L;
        long spanY = (long) endY - (long) originY + 1L;
        long spanZ = (long) endZ - (long) originZ + 1L;
        if (spanX <= 0L || spanY <= 0L || spanZ <= 0L
            || spanX * spanY > MAX_SWEEP_VOLUME
            || spanX * spanY * spanZ > MAX_SWEEP_VOLUME) {
            return null;
        }

        SweepScratch s = SCRATCH.get();
        if (s.inUse) {
            return null;
        }
        s.inUse = true;
        int count = 0;
        boolean hasPartials = false;
        boolean hasDyadics = false;
        boolean hasGrids = false;
        try {
            int minBuildY = serverLevel.getMinBuildHeight();
            int maxBuildY = serverLevel.getMaxBuildHeight();
            BlockPos.MutableBlockPos pos = s.pos;
            CollisionContext lazyCtx = null;

            boolean chunkValid = false;
            int lastCx = 0;
            int lastCz = 0;
            BlockGetter lastChunk = null;
            LevelChunk lastLc = null;
            int lastSecIdx = Integer.MIN_VALUE;
            LevelChunkSection lastSec = null;

            for (int z = originZ; z <= endZ; z++) {
                int zBoundary = (z == originZ || z == endZ) ? 1 : 0;
                int cz = z >> 4;
                for (int y = originY; y <= endY; y++) {
                    if (y < minBuildY || y >= maxBuildY) {
                        continue;
                    }
                    int yzBoundary = zBoundary + ((y == originY || y == endY) ? 1 : 0);
                    int localY = y & 15;
                    int localZ = z & 15;

                    for (int x = originX; x <= endX; x++) {
                        int boundary = yzBoundary + ((x == originX || x == endX) ? 1 : 0);
                        if (boundary == 3) {
                            continue;
                        }
                        int cx = x >> 4;
                        BlockGetter chunk;
                        if (chunkValid && cx == lastCx && cz == lastCz) {
                            chunk = lastChunk;
                        } else {
                            chunk = serverLevel.getChunkForCollisions(cx, cz);
                            lastCx = cx;
                            lastCz = cz;
                            lastChunk = chunk;
                            lastLc = (chunk != null && chunk.getClass() == LevelChunk.class) ? (LevelChunk) chunk : null;
                            lastSecIdx = Integer.MIN_VALUE;
                            lastSec = null;
                            chunkValid = true;
                        }
                        if (chunk == null) {
                            int nextX = ((cx + 1) << 4) - 1;
                            if (nextX > x) {
                                x = nextX;
                            }
                            continue;
                        }

                        BlockState state;
                        if (lastLc != null) {
                            int secIdx = lastLc.getSectionIndex(y);
                            LevelChunkSection sec;
                            if (secIdx == lastSecIdx) {
                                sec = lastSec;
                            } else {
                                LevelChunkSection[] sections = lastLc.getSections();
                                sec = (secIdx >= 0 && secIdx < sections.length) ? sections[secIdx] : null;
                                lastSecIdx = secIdx;
                                lastSec = sec;
                            }
                            if (sec == null || sec.hasOnlyAir()) {
                                int nextX = ((cx + 1) << 4) - 1;
                                if (nextX > x) {
                                    x = nextX;
                                }
                                continue;
                            }
                            state = sec.getBlockState(x & 15, localY, localZ);
                        } else {
                            pos.set(x, y, z);
                            state = chunk.getBlockState(pos);
                        }

                        Block block = state.getBlock();
                        if (block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR) {
                            continue;
                        }
                        if (boundary == 1 && !state.hasLargeCollisionShape()) {
                            continue;
                        }
                        if (boundary == 2 && !state.is(Blocks.MOVING_PISTON)) {
                            continue;
                        }

                        pos.set(x, y, z);
                        VoxelShape shape;
                        if (CONTEXT_FREE_COLLISION_BLOCK.get(block.getClass())) {
                            shape = state.getCollisionShape(serverLevel, pos);
                        } else {
                            if (lazyCtx == null) {
                                lazyCtx = (entity == null) ? CollisionContext.empty() : CollisionContext.of(entity);
                            }
                            shape = state.getCollisionShape(serverLevel, pos, lazyCtx);
                        }
                        if (shape == Shapes.empty()) {
                            continue;
                        }
                        if (shape == Shapes.block()) {
                            if (eMinX < x + 1.0D && eMaxX > (double) x
                                && eMinY < y + 1.0D && eMaxY > (double) y
                                && eMinZ < z + 1.0D && eMaxZ > (double) z) {
                                s.recordFullCube(count, x, y, z);
                                count++;
                            }
                            continue;
                        }
                        if (!TachyonVoxelShapeHelper.intersectsMovedNonFull(
                            shape, x, y, z, eMinX, eMinY, eMinZ, eMaxX, eMaxY, eMaxZ
                        )) {
                            continue;
                        }
                        if (((Object) shape) instanceof TachyonVoxelShapeAccess acc) {
                            if (acc.tachyon$isDyadicBoxes()) {
                                double[] flat = acc.tachyon$getFlatBoxes();
                                if (flat != null && flat.length > 0) {
                                    s.recordDyadic(count, x, y, z, flat);
                                    count++;
                                    hasDyadics = true;
                                    continue;
                                }
                            } else {
                                TachyonVoxelShapeAccess.VoxelGrid grid = acc.tachyon$getVoxelGrid();
                                if (grid != null) {
                                    s.recordGrid(count, x, y, z, grid);
                                    count++;
                                    hasGrids = true;
                                    continue;
                                }
                            }
                        }
                        s.recordPartial(count, shape.move(x, y, z));
                        count++;
                        hasPartials = true;
                    }
                }
            }

            if (count == 0) {
                return movement;
            }

            int[] cubes = s.fullCubes;
            VoxelShape[] partials = s.partials;
            double[][] dyadics = s.dyadicBoxes;
            TachyonVoxelShapeAccess.VoxelGrid[] grids = s.grids;
            double bMinX = box.minX;
            double bMinY = box.minY;
            double bMinZ = box.minZ;
            double bMaxX = box.maxX;
            double bMaxY = box.maxY;
            double bMaxZ = box.maxZ;

            if (dy != 0.0D) {
                dy = collideY(bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, count, cubes, partials, hasPartials, dyadics, hasDyadics, grids, hasGrids, dy);
                if (dy != 0.0D) {
                    bMinX += 0.0D;
                    bMinY += dy;
                    bMinZ += 0.0D;
                    bMaxX += 0.0D;
                    bMaxY += dy;
                    bMaxZ += 0.0D;
                }
            }
            boolean zFirst = Math.abs(dx) < Math.abs(dz);
            if (zFirst && dz != 0.0D) {
                dz = collideZ(bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, count, cubes, partials, hasPartials, dyadics, hasDyadics, grids, hasGrids, dz);
                if (dz != 0.0D) {
                    bMinX += 0.0D;
                    bMinY += 0.0D;
                    bMinZ += dz;
                    bMaxX += 0.0D;
                    bMaxY += 0.0D;
                    bMaxZ += dz;
                }
            }
            if (dx != 0.0D) {
                dx = collideX(bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, count, cubes, partials, hasPartials, dyadics, hasDyadics, grids, hasGrids, dx);
                if (!zFirst && dx != 0.0D) {
                    bMinX += dx;
                    bMinY += 0.0D;
                    bMinZ += 0.0D;
                    bMaxX += dx;
                    bMaxY += 0.0D;
                    bMaxZ += 0.0D;
                }
            }
            if (!zFirst && dz != 0.0D) {
                dz = collideZ(bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, count, cubes, partials, hasPartials, dyadics, hasDyadics, grids, hasGrids, dz);
            }
            return new Vec3(dx, dy, dz);
        } finally {
            s.release(count, hasPartials, hasDyadics, hasGrids);
        }
    }

    private static double collideY(
        double bMinX,
        double bMinY,
        double bMinZ,
        double bMaxX,
        double bMaxY,
        double bMaxZ,
        int count,
        int[] cubes,
        VoxelShape[] partials,
        boolean hasPartials,
        double[][] dyadics,
        boolean hasDyadics,
        TachyonVoxelShapeAccess.VoxelGrid[] grids,
        boolean hasGrids,
        double move
    ) {
        if (!hasPartials && !hasDyadics && !hasGrids) {
            for (int k = 0; k < count; k++) {
                if (Math.abs(move) < EPSILON) {
                    return 0.0D;
                }
                int base = k * 3;
                int cx = cubes[base];
                if (!(bMinX + EPSILON < cx + 1.0D && !(bMaxX - EPSILON < (double) cx))) {
                    continue;
                }
                int cz = cubes[base + 2];
                if (!(bMinZ + EPSILON < cz + 1.0D && !(bMaxZ - EPSILON < (double) cz))) {
                    continue;
                }
                int cy = cubes[base + 1];
                if (move > 0.0D) {
                    double sMin = cy;
                    if (bMaxY - EPSILON < sMin) {
                        double d = sMin - bMaxY;
                        if (d >= -EPSILON) {
                            move = Math.min(move, d);
                        }
                    }
                } else if (move < 0.0D) {
                    double sMax = cy + 1.0D;
                    if (!(bMinY + EPSILON < sMax)) {
                        double d = sMax - bMinY;
                        if (d <= EPSILON) {
                            move = Math.max(move, d);
                        }
                    }
                }
            }
            return move;
        }
        AABB curBox = hasPartials ? new AABB(bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ) : null;
        for (int k = 0; k < count; k++) {
            if (Math.abs(move) < EPSILON) {
                return 0.0D;
            }
            double[] db = hasDyadics ? dyadics[k] : null;
            if (db != null) {
                int base = k * 3;
                move = TachyonVoxelShapeHelper.collideDyadicY(
                    bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ,
                    db, cubes[base], cubes[base + 1], cubes[base + 2], move
                );
                continue;
            }
            TachyonVoxelShapeAccess.VoxelGrid gr = hasGrids ? grids[k] : null;
            if (gr != null) {
                int base = k * 3;
                move = TachyonVoxelShapeHelper.collideGridY(
                    bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ,
                    gr, cubes[base], cubes[base + 1], cubes[base + 2], move
                );
                continue;
            }
            VoxelShape sh = hasPartials ? partials[k] : null;
            if (sh != null) {
                move = sh.collide(Direction.Axis.Y, curBox, move);
                continue;
            }
            int base = k * 3;
            int cx = cubes[base];
            if (!(bMinX + EPSILON < cx + 1.0D && !(bMaxX - EPSILON < (double) cx))) {
                continue;
            }
            int cz = cubes[base + 2];
            if (!(bMinZ + EPSILON < cz + 1.0D && !(bMaxZ - EPSILON < (double) cz))) {
                continue;
            }
            int cy = cubes[base + 1];
            if (move > 0.0D) {
                double sMin = cy;
                if (bMaxY - EPSILON < sMin) {
                    double d = sMin - bMaxY;
                    if (d >= -EPSILON) {
                        move = Math.min(move, d);
                    }
                }
            } else if (move < 0.0D) {
                double sMax = cy + 1.0D;
                if (!(bMinY + EPSILON < sMax)) {
                    double d = sMax - bMinY;
                    if (d <= EPSILON) {
                        move = Math.max(move, d);
                    }
                }
            }
        }
        return move;
    }

    private static double collideX(
        double bMinX,
        double bMinY,
        double bMinZ,
        double bMaxX,
        double bMaxY,
        double bMaxZ,
        int count,
        int[] cubes,
        VoxelShape[] partials,
        boolean hasPartials,
        double[][] dyadics,
        boolean hasDyadics,
        TachyonVoxelShapeAccess.VoxelGrid[] grids,
        boolean hasGrids,
        double move
    ) {
        if (!hasPartials && !hasDyadics && !hasGrids) {
            for (int k = 0; k < count; k++) {
                if (Math.abs(move) < EPSILON) {
                    return 0.0D;
                }
                int base = k * 3;
                int cy = cubes[base + 1];
                if (!(bMinY + EPSILON < cy + 1.0D && !(bMaxY - EPSILON < (double) cy))) {
                    continue;
                }
                int cz = cubes[base + 2];
                if (!(bMinZ + EPSILON < cz + 1.0D && !(bMaxZ - EPSILON < (double) cz))) {
                    continue;
                }
                int cx = cubes[base];
                if (move > 0.0D) {
                    double sMin = cx;
                    if (bMaxX - EPSILON < sMin) {
                        double d = sMin - bMaxX;
                        if (d >= -EPSILON) {
                            move = Math.min(move, d);
                        }
                    }
                } else if (move < 0.0D) {
                    double sMax = cx + 1.0D;
                    if (!(bMinX + EPSILON < sMax)) {
                        double d = sMax - bMinX;
                        if (d <= EPSILON) {
                            move = Math.max(move, d);
                        }
                    }
                }
            }
            return move;
        }
        AABB curBox = hasPartials ? new AABB(bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ) : null;
        for (int k = 0; k < count; k++) {
            if (Math.abs(move) < EPSILON) {
                return 0.0D;
            }
            double[] db = hasDyadics ? dyadics[k] : null;
            if (db != null) {
                int base = k * 3;
                move = TachyonVoxelShapeHelper.collideDyadicX(
                    bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ,
                    db, cubes[base], cubes[base + 1], cubes[base + 2], move
                );
                continue;
            }
            TachyonVoxelShapeAccess.VoxelGrid gr = hasGrids ? grids[k] : null;
            if (gr != null) {
                int base = k * 3;
                move = TachyonVoxelShapeHelper.collideGridX(
                    bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ,
                    gr, cubes[base], cubes[base + 1], cubes[base + 2], move
                );
                continue;
            }
            VoxelShape sh = hasPartials ? partials[k] : null;
            if (sh != null) {
                move = sh.collide(Direction.Axis.X, curBox, move);
                continue;
            }
            int base = k * 3;
            int cy = cubes[base + 1];
            if (!(bMinY + EPSILON < cy + 1.0D && !(bMaxY - EPSILON < (double) cy))) {
                continue;
            }
            int cz = cubes[base + 2];
            if (!(bMinZ + EPSILON < cz + 1.0D && !(bMaxZ - EPSILON < (double) cz))) {
                continue;
            }
            int cx = cubes[base];
            if (move > 0.0D) {
                double sMin = cx;
                if (bMaxX - EPSILON < sMin) {
                    double d = sMin - bMaxX;
                    if (d >= -EPSILON) {
                        move = Math.min(move, d);
                    }
                }
            } else if (move < 0.0D) {
                double sMax = cx + 1.0D;
                if (!(bMinX + EPSILON < sMax)) {
                    double d = sMax - bMinX;
                    if (d <= EPSILON) {
                        move = Math.max(move, d);
                    }
                }
            }
        }
        return move;
    }

    private static double collideZ(
        double bMinX,
        double bMinY,
        double bMinZ,
        double bMaxX,
        double bMaxY,
        double bMaxZ,
        int count,
        int[] cubes,
        VoxelShape[] partials,
        boolean hasPartials,
        double[][] dyadics,
        boolean hasDyadics,
        TachyonVoxelShapeAccess.VoxelGrid[] grids,
        boolean hasGrids,
        double move
    ) {
        if (!hasPartials && !hasDyadics && !hasGrids) {
            for (int k = 0; k < count; k++) {
                if (Math.abs(move) < EPSILON) {
                    return 0.0D;
                }
                int base = k * 3;
                int cx = cubes[base];
                if (!(bMinX + EPSILON < cx + 1.0D && !(bMaxX - EPSILON < (double) cx))) {
                    continue;
                }
                int cy = cubes[base + 1];
                if (!(bMinY + EPSILON < cy + 1.0D && !(bMaxY - EPSILON < (double) cy))) {
                    continue;
                }
                int cz = cubes[base + 2];
                if (move > 0.0D) {
                    double sMin = cz;
                    if (bMaxZ - EPSILON < sMin) {
                        double d = sMin - bMaxZ;
                        if (d >= -EPSILON) {
                            move = Math.min(move, d);
                        }
                    }
                } else if (move < 0.0D) {
                    double sMax = cz + 1.0D;
                    if (!(bMinZ + EPSILON < sMax)) {
                        double d = sMax - bMinZ;
                        if (d <= EPSILON) {
                            move = Math.max(move, d);
                        }
                    }
                }
            }
            return move;
        }
        AABB curBox = hasPartials ? new AABB(bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ) : null;
        for (int k = 0; k < count; k++) {
            if (Math.abs(move) < EPSILON) {
                return 0.0D;
            }
            double[] db = hasDyadics ? dyadics[k] : null;
            if (db != null) {
                int base = k * 3;
                move = TachyonVoxelShapeHelper.collideDyadicZ(
                    bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ,
                    db, cubes[base], cubes[base + 1], cubes[base + 2], move
                );
                continue;
            }
            TachyonVoxelShapeAccess.VoxelGrid gr = hasGrids ? grids[k] : null;
            if (gr != null) {
                int base = k * 3;
                move = TachyonVoxelShapeHelper.collideGridZ(
                    bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ,
                    gr, cubes[base], cubes[base + 1], cubes[base + 2], move
                );
                continue;
            }
            VoxelShape sh = hasPartials ? partials[k] : null;
            if (sh != null) {
                move = sh.collide(Direction.Axis.Z, curBox, move);
                continue;
            }
            int base = k * 3;
            int cx = cubes[base];
            if (!(bMinX + EPSILON < cx + 1.0D && !(bMaxX - EPSILON < (double) cx))) {
                continue;
            }
            int cy = cubes[base + 1];
            if (!(bMinY + EPSILON < cy + 1.0D && !(bMaxY - EPSILON < (double) cy))) {
                continue;
            }
            int cz = cubes[base + 2];
            if (move > 0.0D) {
                double sMin = cz;
                if (bMaxZ - EPSILON < sMin) {
                    double d = sMin - bMaxZ;
                    if (d >= -EPSILON) {
                        move = Math.min(move, d);
                    }
                }
            } else if (move < 0.0D) {
                double sMax = cz + 1.0D;
                if (!(bMinZ + EPSILON < sMax)) {
                    double d = sMax - bMinZ;
                    if (d <= EPSILON) {
                        move = Math.max(move, d);
                    }
                }
            }
        }
        return move;
    }

    private static final class SweepScratch {
        boolean inUse;
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int[] fullCubes = new int[INITIAL_COLLIDER_CAP * 3];
        VoxelShape[] partials = new VoxelShape[INITIAL_COLLIDER_CAP];
        double[][] dyadicBoxes = new double[INITIAL_COLLIDER_CAP][];
        TachyonVoxelShapeAccess.VoxelGrid[] grids = new TachyonVoxelShapeAccess.VoxelGrid[INITIAL_COLLIDER_CAP];

        void ensureCap(int idx) {
            if (idx < this.partials.length) {
                return;
            }
            int newCap = Math.max(idx + 1, this.partials.length << 1);
            this.fullCubes = Arrays.copyOf(this.fullCubes, newCap * 3);
            this.partials = Arrays.copyOf(this.partials, newCap);
            this.dyadicBoxes = Arrays.copyOf(this.dyadicBoxes, newCap);
            this.grids = Arrays.copyOf(this.grids, newCap);
        }

        void recordFullCube(int idx, int x, int y, int z) {
            ensureCap(idx);
            int base = idx * 3;
            this.fullCubes[base] = x;
            this.fullCubes[base + 1] = y;
            this.fullCubes[base + 2] = z;
            this.partials[idx] = null;
            this.dyadicBoxes[idx] = null;
            this.grids[idx] = null;
        }

        void recordDyadic(int idx, int x, int y, int z, double[] flat) {
            ensureCap(idx);
            int base = idx * 3;
            this.fullCubes[base] = x;
            this.fullCubes[base + 1] = y;
            this.fullCubes[base + 2] = z;
            this.partials[idx] = null;
            this.dyadicBoxes[idx] = flat;
            this.grids[idx] = null;
        }

        void recordGrid(int idx, int x, int y, int z, TachyonVoxelShapeAccess.VoxelGrid grid) {
            ensureCap(idx);
            int base = idx * 3;
            this.fullCubes[base] = x;
            this.fullCubes[base + 1] = y;
            this.fullCubes[base + 2] = z;
            this.partials[idx] = null;
            this.dyadicBoxes[idx] = null;
            this.grids[idx] = grid;
        }

        void recordPartial(int idx, VoxelShape moved) {
            ensureCap(idx);
            this.partials[idx] = moved;
            this.dyadicBoxes[idx] = null;
            this.grids[idx] = null;
        }

        void release(int count, boolean hasPartials, boolean hasDyadics, boolean hasGrids) {
            if (this.partials.length > SHRINK_COLLIDER_CAP) {
                this.fullCubes = new int[INITIAL_COLLIDER_CAP * 3];
                this.partials = new VoxelShape[INITIAL_COLLIDER_CAP];
                this.dyadicBoxes = new double[INITIAL_COLLIDER_CAP][];
                this.grids = new TachyonVoxelShapeAccess.VoxelGrid[INITIAL_COLLIDER_CAP];
            } else if (count > 0) {
                if (hasPartials) {
                    Arrays.fill(this.partials, 0, count, null);
                }
                if (hasDyadics) {
                    Arrays.fill(this.dyadicBoxes, 0, count, null);
                }
                if (hasGrids) {
                    Arrays.fill(this.grids, 0, count, null);
                }
            }
            this.inUse = false;
        }
    }
}
