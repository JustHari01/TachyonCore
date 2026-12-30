package dev.tachyoncore.mc;

import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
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
 * 0.0-ULP Dyadic Box-Array {@link VoxelShape} intersection/collision engine and zero-allocation
 * {@code ServerLevel.findSupportingBlock} sweeper (MC 1.21.1; {@code BL-75a}).
 * Active in BOTH Standalone and {@code +Lithium}.
 */
public final class TachyonVoxelShapeHelper {
    private static final double EPSILON = 1.0E-7D;
    private static final double GUARD_EPS = 3.0E-7D;
    private static final long MAX_SWEEP_VOLUME = 4096L;

    private static final ThreadLocal<SupportScratch> SUPPORT_SCRATCH = new ThreadLocal<>() {
        @Override
        protected SupportScratch initialValue() {
            return new SupportScratch();
        }
    };

    private TachyonVoxelShapeHelper() {}

    /**
     * Tests whether {@code shape.move(x, y, z)} intersects {@code [bMinX..bMaxZ]} with {@code 0.0-ULP}
     * exactness, avoiding {@code shape.move()}, {@code Shapes.create()}, and {@code IndirectMerger}
     * allocations via a {@code +-3.0E-7D} guard band around cached sub-boxes.
     */
    public static boolean intersectsMovedNonFull(
        VoxelShape shape,
        int x,
        int y,
        int z,
        double bMinX,
        double bMinY,
        double bMinZ,
        double bMaxX,
        double bMaxY,
        double bMaxZ
    ) {
        if (shape == Shapes.empty()) {
            return false;
        }
        if (!(bMaxX - bMinX >= EPSILON && bMaxY - bMinY >= EPSILON && bMaxZ - bMinZ >= EPSILON)) {
            return false;
        }
        if (shape == Shapes.block()) {
            return bMinX < x + 1.0D && bMaxX > (double) x
                && bMinY < y + 1.0D && bMaxY > (double) y
                && bMinZ < z + 1.0D && bMaxZ > (double) z;
        }
        if ((bMaxX - bMinX) > GUARD_EPS && (bMaxY - bMinY) > GUARD_EPS && (bMaxZ - bMinZ) > GUARD_EPS
            && ((Object) shape) instanceof TachyonVoxelShapeAccess acc) {
            double[] boxes = acc.tachyon$getFlatBoxes();
            if (boxes != null) {
                int len = boxes.length;
                if (len == 0) {
                    return false;
                }
                boolean ambiguous = false;
                for (int i = 0; i < len; i += 6) {
                    double x0 = boxes[i] + x;
                    double y0 = boxes[i + 1] + y;
                    double z0 = boxes[i + 2] + z;
                    double x1 = boxes[i + 3] + x;
                    double y1 = boxes[i + 4] + y;
                    double z1 = boxes[i + 5] + z;
                    if (bMaxX <= x0 - GUARD_EPS || bMinX >= x1 + GUARD_EPS
                        || bMaxY <= y0 - GUARD_EPS || bMinY >= y1 + GUARD_EPS
                        || bMaxZ <= z0 - GUARD_EPS || bMinZ >= z1 + GUARD_EPS) {
                        continue;
                    }
                    if (bMaxX > x0 + GUARD_EPS && bMinX < x1 - GUARD_EPS
                        && bMaxY > y0 + GUARD_EPS && bMinY < y1 - GUARD_EPS
                        && bMaxZ > z0 + GUARD_EPS && bMinZ < z1 - GUARD_EPS) {
                        return true;
                    }
                    ambiguous = true;
                    break;
                }
                if (!ambiguous) {
                    return false;
                }
            }
        }
        VoxelShape moved = shape.move(x, y, z);
        if (moved.isEmpty()) {
            return false;
        }
        return Shapes.joinIsNotEmpty(
            moved,
            Shapes.create(new AABB(bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ)),
            BooleanOp.AND
        );
    }

    public static double collideDyadicY(
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        double[] boxes, int ox, int oy, int oz,
        double move
    ) {
        if (Math.abs(move) < EPSILON) {
            return 0.0D;
        }
        for (int i = 0, len = boxes.length; i < len; i += 6) {
            double x0 = boxes[i] + ox;
            double x1 = boxes[i + 3] + ox;
            if (!(bMinX + EPSILON < x1 && !(bMaxX - EPSILON < x0))) {
                continue;
            }
            double z0 = boxes[i + 2] + oz;
            double z1 = boxes[i + 5] + oz;
            if (!(bMinZ + EPSILON < z1 && !(bMaxZ - EPSILON < z0))) {
                continue;
            }
            if (move > 0.0D) {
                double y0 = boxes[i + 1] + oy;
                if (bMaxY - EPSILON < y0) {
                    double d = y0 - bMaxY;
                    if (d >= -EPSILON) {
                        move = Math.min(move, d);
                    }
                }
            } else if (move < 0.0D) {
                double y1 = boxes[i + 4] + oy;
                if (!(bMinY + EPSILON < y1)) {
                    double d = y1 - bMinY;
                    if (d <= EPSILON) {
                        move = Math.max(move, d);
                    }
                }
            }
        }
        return move;
    }

    public static double collideDyadicX(
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        double[] boxes, int ox, int oy, int oz,
        double move
    ) {
        if (Math.abs(move) < EPSILON) {
            return 0.0D;
        }
        for (int i = 0, len = boxes.length; i < len; i += 6) {
            double y0 = boxes[i + 1] + oy;
            double y1 = boxes[i + 4] + oy;
            if (!(bMinY + EPSILON < y1 && !(bMaxY - EPSILON < y0))) {
                continue;
            }
            double z0 = boxes[i + 2] + oz;
            double z1 = boxes[i + 5] + oz;
            if (!(bMinZ + EPSILON < z1 && !(bMaxZ - EPSILON < z0))) {
                continue;
            }
            if (move > 0.0D) {
                double x0 = boxes[i] + ox;
                if (bMaxX - EPSILON < x0) {
                    double d = x0 - bMaxX;
                    if (d >= -EPSILON) {
                        move = Math.min(move, d);
                    }
                }
            } else if (move < 0.0D) {
                double x1 = boxes[i + 3] + ox;
                if (!(bMinX + EPSILON < x1)) {
                    double d = x1 - bMinX;
                    if (d <= EPSILON) {
                        move = Math.max(move, d);
                    }
                }
            }
        }
        return move;
    }

    public static double collideDyadicZ(
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        double[] boxes, int ox, int oy, int oz,
        double move
    ) {
        if (Math.abs(move) < EPSILON) {
            return 0.0D;
        }
        for (int i = 0, len = boxes.length; i < len; i += 6) {
            double x0 = boxes[i] + ox;
            double x1 = boxes[i + 3] + ox;
            if (!(bMinX + EPSILON < x1 && !(bMaxX - EPSILON < x0))) {
                continue;
            }
            double y0 = boxes[i + 1] + oy;
            double y1 = boxes[i + 4] + oy;
            if (!(bMinY + EPSILON < y1 && !(bMaxY - EPSILON < y0))) {
                continue;
            }
            if (move > 0.0D) {
                double z0 = boxes[i + 2] + oz;
                if (bMaxZ - EPSILON < z0) {
                    double d = z0 - bMaxZ;
                    if (d >= -EPSILON) {
                        move = Math.min(move, d);
                    }
                }
            } else if (move < 0.0D) {
                double z1 = boxes[i + 5] + oz;
                if (!(bMinZ + EPSILON < z1)) {
                    double d = z1 - bMinZ;
                    if (d <= EPSILON) {
                        move = Math.max(move, d);
                    }
                }
            }
        }
        return move;
    }

    public static int findCoordIndex(double[] coords, int size, double offset, double target) {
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

    public static double collideGridX(
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        TachyonVoxelShapeAccess.VoxelGrid g, int ox, int oy, int oz,
        double move
    ) {
        if (Math.abs(move) < EPSILON) {
            return 0.0D;
        }
        double dx = ox;
        double dy = oy;
        double dz = oz;
        int sx = g.sx;
        int sy = g.sy;
        int sz = g.sz;
        double[] xs = g.xs;
        int minI = findCoordIndex(xs, sx, dx, bMinX + EPSILON);
        int maxI = findCoordIndex(xs, sx, dx, bMaxX - EPSILON);
        int minJ = Math.max(0, findCoordIndex(g.ys, sy, dy, bMinY + EPSILON));
        int maxJ = Math.min(sy, findCoordIndex(g.ys, sy, dy, bMaxY - EPSILON) + 1);
        int minK = Math.max(0, findCoordIndex(g.zs, sz, dz, bMinZ + EPSILON));
        int maxK = Math.min(sz, findCoordIndex(g.zs, sz, dz, bMaxZ - EPSILON) + 1);
        if (move > 0.0D) {
            for (int i = maxI + 1; i < sx; i++) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(i, j, k)) {
                            double d = (xs[i] + dx) - bMaxX;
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
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(i, j, k)) {
                            double d = (xs[i + 1] + dx) - bMinX;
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

    public static double collideGridY(
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        TachyonVoxelShapeAccess.VoxelGrid g, int ox, int oy, int oz,
        double move
    ) {
        if (Math.abs(move) < EPSILON) {
            return 0.0D;
        }
        double dx = ox;
        double dy = oy;
        double dz = oz;
        int sx = g.sx;
        int sy = g.sy;
        int sz = g.sz;
        double[] ys = g.ys;
        int minI = findCoordIndex(ys, sy, dy, bMinY + EPSILON);
        int maxI = findCoordIndex(ys, sy, dy, bMaxY - EPSILON);
        int minJ = Math.max(0, findCoordIndex(g.zs, sz, dz, bMinZ + EPSILON));
        int maxJ = Math.min(sz, findCoordIndex(g.zs, sz, dz, bMaxZ - EPSILON) + 1);
        int minK = Math.max(0, findCoordIndex(g.xs, sx, dx, bMinX + EPSILON));
        int maxK = Math.min(sx, findCoordIndex(g.xs, sx, dx, bMaxX - EPSILON) + 1);
        if (move > 0.0D) {
            for (int i = maxI + 1; i < sy; i++) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(k, i, j)) {
                            double d = (ys[i] + dy) - bMaxY;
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
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(k, i, j)) {
                            double d = (ys[i + 1] + dy) - bMinY;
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

    public static double collideGridZ(
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        TachyonVoxelShapeAccess.VoxelGrid g, int ox, int oy, int oz,
        double move
    ) {
        if (Math.abs(move) < EPSILON) {
            return 0.0D;
        }
        double dx = ox;
        double dy = oy;
        double dz = oz;
        int sx = g.sx;
        int sy = g.sy;
        int sz = g.sz;
        double[] zs = g.zs;
        int minI = findCoordIndex(zs, sz, dz, bMinZ + EPSILON);
        int maxI = findCoordIndex(zs, sz, dz, bMaxZ - EPSILON);
        int minJ = Math.max(0, findCoordIndex(g.xs, sx, dx, bMinX + EPSILON));
        int maxJ = Math.min(sx, findCoordIndex(g.xs, sx, dx, bMaxX - EPSILON) + 1);
        int minK = Math.max(0, findCoordIndex(g.ys, sy, dy, bMinY + EPSILON));
        int maxK = Math.min(sy, findCoordIndex(g.ys, sy, dy, bMaxY - EPSILON) + 1);
        if (move > 0.0D) {
            for (int i = maxI + 1; i < sz; i++) {
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(j, k, i)) {
                            double d = (zs[i] + dz) - bMaxZ;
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
                for (int j = minJ; j < maxJ; j++) {
                    for (int k = minK; k < maxK; k++) {
                        if (g.isFull(j, k, i)) {
                            double d = (zs[i + 1] + dz) - bMinZ;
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

    /**
     * Zero-allocation exact replacement for {@code CollisionGetter.findSupportingBlock(Entity, AABB)}.
     * Returns {@code null} to fall back to Vanilla on debug worlds, border edges, or extreme boxes.
     */
    @Nullable
    public static Optional<BlockPos> tryFindSupportingBlock(ServerLevel level, Entity entity, AABB box) {
        if (entity == null || box == null || level == null || level.getClass() != ServerLevel.class || level.isDebug()) {
            return null;
        }
        double bMinX = box.minX;
        double bMinY = box.minY;
        double bMinZ = box.minZ;
        double bMaxX = box.maxX;
        double bMaxY = box.maxY;
        double bMaxZ = box.maxZ;
        if (!Double.isFinite(bMinX + bMaxX + bMinY + bMaxY + bMinZ + bMaxZ)) {
            return null;
        }
        Vec3 ep = entity.position();
        double px = ep.x;
        double py = ep.y;
        double pz = ep.z;
        if (!Double.isFinite(px + py + pz)) {
            return null;
        }
        double borderThresh = Math.max(Mth.absMax(box.getXsize(), box.getZsize()), 1.0D) * 2.0D;
        if (!level.getWorldBorder().isWithinBounds(box)
            || !(level.getWorldBorder().getDistanceToBorder(entity) >= borderThresh)) {
            return null;
        }

        int originX = Mth.floor(bMinX - EPSILON) - 1;
        int endX = Mth.floor(bMaxX + EPSILON) + 1;
        int originY = Mth.floor(bMinY - EPSILON) - 1;
        int endY = Mth.floor(bMaxY + EPSILON) + 1;
        int originZ = Mth.floor(bMinZ - EPSILON) - 1;
        int endZ = Mth.floor(bMaxZ + EPSILON) + 1;

        long spanX = (long) endX - (long) originX + 1L;
        long spanY = (long) endY - (long) originY + 1L;
        long spanZ = (long) endZ - (long) originZ + 1L;
        if (spanX <= 0L || spanY <= 0L || spanZ <= 0L
            || spanX * spanY > MAX_SWEEP_VOLUME
            || spanX * spanY * spanZ > MAX_SWEEP_VOLUME) {
            return null;
        }

        SupportScratch s = SUPPORT_SCRATCH.get();
        if (s.inUse) {
            return null;
        }
        s.inUse = true;
        try {
            int minBuildY = level.getMinBuildHeight();
            int maxBuildY = level.getMaxBuildHeight();
            BlockPos.MutableBlockPos pos = s.pos;
            CollisionContext lazyCtx = null;

            boolean chunkValid = false;
            int lastCx = 0;
            int lastCz = 0;
            BlockGetter lastChunk = null;
            LevelChunk lastLc = null;
            int lastSecIdx = Integer.MIN_VALUE;
            LevelChunkSection lastSec = null;

            boolean hasBest = false;
            double bestDistSq = Double.MAX_VALUE;
            int bestX = 0;
            int bestY = 0;
            int bestZ = 0;

            for (int z = originZ; z <= endZ; z++) {
                int zBoundary = (z == originZ || z == endZ) ? 1 : 0;
                int cz = z >> 4;
                int localZ = z & 15;
                for (int y = originY; y <= endY; y++) {
                    if (y < minBuildY || y >= maxBuildY) {
                        continue;
                    }
                    int yzBoundary = zBoundary + ((y == originY || y == endY) ? 1 : 0);
                    int localY = y & 15;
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
                            chunk = level.getChunkForCollisions(cx, cz);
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
                            int sIdx = lastLc.getSectionIndex(y);
                            LevelChunkSection sec;
                            if (sIdx == lastSecIdx) {
                                sec = lastSec;
                            } else {
                                LevelChunkSection[] secs = lastLc.getSections();
                                sec = (sIdx >= 0 && sIdx < secs.length) ? secs[sIdx] : null;
                                lastSecIdx = sIdx;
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
                        if (TachyonCollisionSweeper.isContextFreeBlock(block)) {
                            shape = state.getCollisionShape(level, pos);
                        } else {
                            if (lazyCtx == null) {
                                lazyCtx = CollisionContext.of(entity);
                            }
                            shape = state.getCollisionShape(level, pos, lazyCtx);
                        }
                        if (shape == Shapes.empty()) {
                            continue;
                        }
                        boolean hit;
                        if (shape == Shapes.block()) {
                            hit = bMinX < x + 1.0D && bMaxX > (double) x
                                && bMinY < y + 1.0D && bMaxY > (double) y
                                && bMinZ < z + 1.0D && bMaxZ > (double) z;
                        } else {
                            hit = intersectsMovedNonFull(shape, x, y, z, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ);
                        }
                        if (hit) {
                            double dx = (x + 0.5D) - px;
                            double dy = (y + 0.5D) - py;
                            double dz = (z + 0.5D) - pz;
                            double distSq = dx * dx + dy * dy + dz * dz;
                            if (distSq < bestDistSq
                                || (distSq == bestDistSq && (!hasBest || bestY < y
                                    || (bestY == y && (bestZ < z || (bestZ == z && bestX < x)))))) {
                                hasBest = true;
                                bestDistSq = distSq;
                                bestX = x;
                                bestY = y;
                                bestZ = z;
                            }
                        }
                    }
                }
            }
            return hasBest ? Optional.of(new BlockPos(bestX, bestY, bestZ)) : Optional.empty();
        } finally {
            s.inUse = false;
        }
    }

    private static final class SupportScratch {
        boolean inUse;
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    }
}
