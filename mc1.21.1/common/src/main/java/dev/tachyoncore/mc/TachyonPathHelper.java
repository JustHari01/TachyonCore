package dev.tachyoncore.mc;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.mc.mixin.WalkNodeEvaluatorInvoker;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/**
 * Tag-epoch-validated O(1) {@code isBurningBlock}, intrinsic {@link PathType} / neighbor-hazard cache,
 * and zero-allocation {@code WalkNodeEvaluator.hasCollisions} chunk-section sweeper (MC 1.21.1;
 * lives outside {@code .mixin} per {@code BL-07}, zero lambdas per {@code BL-35}).
 */
public final class TachyonPathHelper {
    private static final double EPSILON = 1.0E-7D;
    private static final long MAX_COLLISION_VOLUME = 4096L;
    private static final Object DYNAMIC_SENTINEL = new Object();

    private static final byte HAZ_UNKNOWN = 0;
    private static final byte HAZ_NONE = 1;
    private static final byte HAZ_DANGER_OTHER = 2;
    private static final byte HAZ_DANGER_FIRE = 3;
    private static final byte HAZ_WATER_BORDER = 4;
    private static final byte HAZ_DAMAGE_CAUTIOUS = 5;
    private static final byte HAZ_DYNAMIC = 6;

    private static final AtomicInteger TAG_EPOCH = new AtomicInteger(1);

    private static final ClassValue<Boolean> PURE_VANILLA_CLASS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return type.getName().startsWith("net.minecraft.") ? Boolean.TRUE : Boolean.FALSE;
        }
    };

    private static final ThreadLocal<SingleBlockGetter> SINGLE_GETTER = new ThreadLocal<>() {
        @Override
        protected SingleBlockGetter initialValue() {
            return new SingleBlockGetter();
        }
    };

    private static final ThreadLocal<BlockPos.MutableBlockPos> COLLISION_POS = new ThreadLocal<>() {
        @Override
        protected BlockPos.MutableBlockPos initialValue() {
            return new BlockPos.MutableBlockPos();
        }
    };

    public static final java.util.function.Predicate<BlockState> HAS_NEIGHBOR_HAZARD =
        new java.util.function.Predicate<BlockState>() {
            @Override
            public boolean test(BlockState state) {
                return hasNeighborHazard(state);
            }
        };

    private TachyonPathHelper() {}

    public static int currentTagEpoch() {
        return TAG_EPOCH.get();
    }

    public static boolean hasNeighborHazard(BlockState state) {
        return state != null && !state.isAir() && getOrComputeNeighborHazard(state) != HAZ_NONE;
    }

    public static void bumpTagEpoch() {
        int next = TAG_EPOCH.incrementAndGet();
        if (next == 0) {
            TAG_EPOCH.incrementAndGet();
        }
    }

    public static boolean isLithiumAiPathingEnabled() {
        return EcosystemCompatController.get().getMatrix().isLithiumAiPathingEnabled();
    }

    public static boolean isPureVanillaState(BlockState state) {
        if (!PURE_VANILLA_CLASS.get(state.getBlock().getClass())) {
            return false;
        }
        FluidState fs = state.getFluidState();
        return fs.isEmpty() || PURE_VANILLA_CLASS.get(fs.getType().getClass());
    }

    public static boolean isBurningFast(BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }
        if ((Object) state instanceof TachyonBlockPathStateAccess acc) {
            int ep = TAG_EPOCH.get();
            TachyonBlockPathStateAccess.CachedPathState c = acc.tachyon$getPathCache();
            if (c != null && c.epoch == ep) {
                return c.burningCode == (byte) 2;
            }
            boolean burning = computeBurningVanilla(state);
            if (TAG_EPOCH.get() == ep) {
                byte bCode = burning ? (byte) 2 : (byte) 1;
                TachyonBlockPathStateAccess.CachedPathState cur = acc.tachyon$getPathCache();
                if (cur == null || cur.epoch != ep) {
                    acc.tachyon$setPathCache(
                        new TachyonBlockPathStateAccess.CachedPathState(ep, bCode, HAZ_UNKNOWN, null)
                    );
                }
            }
            return burning;
        }
        return computeBurningVanilla(state);
    }

    private static boolean computeBurningVanilla(BlockState state) {
        return state.is(BlockTags.FIRE)
            || state.is(Blocks.LAVA)
            || state.is(Blocks.MAGMA_BLOCK)
            || CampfireBlock.isLitCampfire(state)
            || state.is(Blocks.LAVA_CAULDRON);
    }

    private static byte classifyHazardFromPathType(BlockState state, @Nullable PathType pt, boolean burning) {
        if (pt == null) {
            return HAZ_DYNAMIC;
        }
        if (pt == PathType.DAMAGE_OTHER || state.is(Blocks.SWEET_BERRY_BUSH)) {
            return HAZ_DANGER_OTHER;
        }
        if (pt == PathType.DAMAGE_FIRE || pt == PathType.LAVA || burning) {
            return HAZ_DANGER_FIRE;
        }
        if (pt == PathType.WATER) {
            return HAZ_WATER_BORDER;
        }
        if (pt == PathType.DAMAGE_CAUTIOUS) {
            return HAZ_DAMAGE_CAUTIOUS;
        }
        return HAZ_NONE;
    }

    @Nullable
    public static PathType tryGetPathTypeFromState(BlockGetter level, BlockPos pos) {
        if (level == null || pos == null || level.getClass() == SingleBlockGetter.class) {
            return null;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return PathType.OPEN;
        }
        return getOrComputeIntrinsicPathType(state);
    }

    @Nullable
    public static PathType getOrComputeIntrinsicPathType(BlockState state) {
        if (state.isAir()) {
            return PathType.OPEN;
        }
        if (!((Object) state instanceof TachyonBlockPathStateAccess acc)) {
            return null;
        }
        int ep = TAG_EPOCH.get();
        TachyonBlockPathStateAccess.CachedPathState c = acc.tachyon$getPathCache();
        if (c != null && c.epoch == ep && c.intrinsicPathType != null) {
            return c.intrinsicPathType == DYNAMIC_SENTINEL ? null : (PathType) c.intrinsicPathType;
        }
        byte bCode = (c != null && c.epoch == ep)
            ? c.burningCode
            : (computeBurningVanilla(state) ? (byte) 2 : (byte) 1);
        if (!isPureVanillaState(state)) {
            if (TAG_EPOCH.get() == ep) {
                acc.tachyon$setPathCache(
                    new TachyonBlockPathStateAccess.CachedPathState(ep, bCode, HAZ_DYNAMIC, DYNAMIC_SENTINEL)
                );
            }
            return null;
        }
        SingleBlockGetter sg = SINGLE_GETTER.get();
        if (sg.inUse) {
            return null;
        }
        sg.inUse = true;
        sg.state = state;
        try {
            PathType computed;
            try {
                computed = WalkNodeEvaluatorInvoker.tachyon$invokeGetPathTypeFromState(sg, BlockPos.ZERO);
            } catch (Throwable ignored) {
                computed = null;
            }
            Object rawPt = (computed != null) ? computed : DYNAMIC_SENTINEL;
            byte haz = classifyHazardFromPathType(state, computed, bCode == (byte) 2);
            if (TAG_EPOCH.get() == ep) {
                acc.tachyon$setPathCache(
                    new TachyonBlockPathStateAccess.CachedPathState(ep, bCode, haz, rawPt)
                );
            }
            return computed;
        } finally {
            sg.state = null;
            sg.inUse = false;
        }
    }

    private static byte getOrComputeNeighborHazard(BlockState state) {
        if (state.isAir()) {
            return HAZ_NONE;
        }
        if (!((Object) state instanceof TachyonBlockPathStateAccess acc)) {
            return HAZ_DYNAMIC;
        }
        int ep = TAG_EPOCH.get();
        TachyonBlockPathStateAccess.CachedPathState c = acc.tachyon$getPathCache();
        if (c != null && c.epoch == ep && c.neighborHazardCode != HAZ_UNKNOWN) {
            return c.neighborHazardCode;
        }
        if (!isPureVanillaState(state)) {
            byte bCode = (c != null && c.epoch == ep)
                ? c.burningCode
                : (computeBurningVanilla(state) ? (byte) 2 : (byte) 1);
            if (TAG_EPOCH.get() == ep) {
                acc.tachyon$setPathCache(
                    new TachyonBlockPathStateAccess.CachedPathState(ep, bCode, HAZ_DYNAMIC, DYNAMIC_SENTINEL)
                );
            }
            return HAZ_DYNAMIC;
        }
        PathType pt = getOrComputeIntrinsicPathType(state);
        TachyonBlockPathStateAccess.CachedPathState after = acc.tachyon$getPathCache();
        if (after != null && after.epoch == ep && after.neighborHazardCode != HAZ_UNKNOWN) {
            return after.neighborHazardCode;
        }
        return classifyHazardFromPathType(state, pt, computeBurningVanilla(state));
    }

    @Nullable
    public static PathType tryCheckNeighbourBlocks(
        PathfindingContext ctx,
        int x,
        int y,
        int z,
        PathType pathType
    ) {
        if (ctx == null) {
            return null;
        }
        CollisionGetter getter = ctx.level();
        if (!(getter instanceof TachyonNavRegionAccess nav)) {
            return null;
        }
        Level underlying = nav.tachyon$getLevel();
        if (underlying != null && underlying.isDebug()) {
            return null;
        }
        ChunkAccess[][] chunks = nav.tachyon$getChunks();
        int xLen = chunks.length;
        if (xLen == 0) {
            return pathType;
        }
        int centerX = nav.tachyon$getCenterX();
        int centerZ = nav.tachyon$getCenterZ();
        int minY = getter.getMinBuildHeight();
        int maxY = getter.getMaxBuildHeight();

        // O(1) single-section hasOnlyAir() fast exit for the entire 3x3x3 neighborhood
        int cxMin = (x - 1) >> 4;
        int cxMax = (x + 1) >> 4;
        int czMin = (z - 1) >> 4;
        int czMax = (z + 1) >> 4;
        int syMin = (y - 1) >> 4;
        int syMax = (y + 1) >> 4;
        if (cxMin == cxMax && czMin == czMax && syMin == syMax) {
            if (y + 1 < minY || y - 1 >= maxY) {
                return pathType;
            }
            int ix = cxMin - centerX;
            if (ix < 0 || ix >= xLen) {
                return pathType;
            }
            ChunkAccess[] col = chunks[ix];
            int iz = czMin - centerZ;
            if (iz < 0 || iz >= col.length) {
                return pathType;
            }
            ChunkAccess c = col[iz];
            if (c == null) {
                return pathType;
            }
            if (c.getClass() == LevelChunk.class) {
                LevelChunk lc = (LevelChunk) c;
                int sIdx = lc.getSectionIndex(y);
                LevelChunkSection[] secs = lc.getSections();
                LevelChunkSection sec = (sIdx >= 0 && sIdx < secs.length) ? secs[sIdx] : null;
                if (sec == null || sec.hasOnlyAir()
                    || (sec instanceof TachyonSectionFluidAccess fa && fa.tachyon$isPathHazardEmpty())) {
                    return pathType;
                }
                for (int dx = -1; dx <= 1; dx++) {
                    int lx = (x + dx) & 15;
                    for (int dy = -1; dy <= 1; dy++) {
                        int ly = (y + dy) & 15;
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dx == 0 && dz == 0) {
                                continue;
                            }
                            BlockState ns = sec.getBlockState(lx, ly, (z + dz) & 15);
                            if (ns.isAir()) {
                                continue;
                            }
                            byte haz = getOrComputeNeighborHazard(ns);
                            if (haz == HAZ_NONE) {
                                continue;
                            }
                            if (haz == HAZ_DYNAMIC) {
                                return null;
                            }
                            return hazardToPathType(haz);
                        }
                    }
                }
                return pathType;
            }
        }

        // O(1) multi-section palette pre-check: if all 2..8 touched sections are hazard-free, skip all 24 block reads!
        boolean allClean = true;
        outerPrecheck:
        for (int ncx = cxMin; ncx <= cxMax; ncx++) {
            int ix = ncx - centerX;
            if (ix < 0 || ix >= xLen) {
                continue;
            }
            ChunkAccess[] col = chunks[ix];
            for (int ncz = czMin; ncz <= czMax; ncz++) {
                int iz = ncz - centerZ;
                if (iz < 0 || iz >= col.length) {
                    continue;
                }
                ChunkAccess c = col[iz];
                if (c == null) {
                    continue;
                }
                if (c.getClass() != LevelChunk.class) {
                    allClean = false;
                    break outerPrecheck;
                }
                LevelChunk lc = (LevelChunk) c;
                LevelChunkSection[] secs = lc.getSections();
                for (int nsy = syMin; nsy <= syMax; nsy++) {
                    int secBaseY = nsy << 4;
                    if (secBaseY + 15 < minY || secBaseY >= maxY) {
                        continue;
                    }
                    int sIdx = lc.getSectionIndex(secBaseY);
                    LevelChunkSection sec = (sIdx >= 0 && sIdx < secs.length) ? secs[sIdx] : null;
                    if (sec != null && !sec.hasOnlyAir()
                        && (!(sec instanceof TachyonSectionFluidAccess fa) || !fa.tachyon$isPathHazardEmpty())) {
                        allClean = false;
                        break outerPrecheck;
                    }
                }
            }
        }
        if (allClean) {
            return pathType;
        }

        // General multi-section 24-neighbor direct section scan preserving exact Vanilla dx/dy/dz order
        int lastCx = Integer.MIN_VALUE;
        int lastCz = Integer.MIN_VALUE;
        LevelChunk lastLc = null;
        int lastSecIdx = Integer.MIN_VALUE;
        LevelChunkSection lastSec = null;

        for (int dx = -1; dx <= 1; dx++) {
            int nx = x + dx;
            int ncx = nx >> 4;
            int ix = ncx - centerX;
            ChunkAccess[] col = (ix >= 0 && ix < xLen) ? chunks[ix] : null;
            int lx = nx & 15;
            for (int dy = -1; dy <= 1; dy++) {
                int ny = y + dy;
                if (ny < minY || ny >= maxY) {
                    continue;
                }
                int ly = ny & 15;
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    if (col == null) {
                        continue;
                    }
                    int nz = z + dz;
                    int ncz = nz >> 4;
                    if (ncx != lastCx || ncz != lastCz) {
                        int iz = ncz - centerZ;
                        ChunkAccess c = (iz >= 0 && iz < col.length) ? col[iz] : null;
                        lastCx = ncx;
                        lastCz = ncz;
                        lastSecIdx = Integer.MIN_VALUE;
                        lastSec = null;
                        if (c == null) {
                            lastLc = null;
                            continue;
                        }
                        if (c.getClass() != LevelChunk.class) {
                            return null;
                        }
                        lastLc = (LevelChunk) c;
                    }
                    if (lastLc == null) {
                        continue;
                    }
                    int sIdx = lastLc.getSectionIndex(ny);
                    LevelChunkSection sec;
                    if (sIdx == lastSecIdx) {
                        sec = lastSec;
                    } else {
                        LevelChunkSection[] secs = lastLc.getSections();
                        sec = (sIdx >= 0 && sIdx < secs.length) ? secs[sIdx] : null;
                        lastSecIdx = sIdx;
                        lastSec = sec;
                    }
                    if (sec == null || sec.hasOnlyAir()
                        || (sec instanceof TachyonSectionFluidAccess fa && fa.tachyon$isPathHazardEmpty())) {
                        continue;
                    }
                    BlockState ns = sec.getBlockState(lx, ly, nz & 15);
                    if (ns.isAir()) {
                        continue;
                    }
                    byte haz = getOrComputeNeighborHazard(ns);
                    if (haz == HAZ_NONE) {
                        continue;
                    }
                    if (haz == HAZ_DYNAMIC) {
                        return null;
                    }
                    return hazardToPathType(haz);
                }
            }
        }
        return pathType;
    }

    private static PathType hazardToPathType(byte haz) {
        return switch (haz) {
            case HAZ_DANGER_OTHER -> PathType.DANGER_OTHER;
            case HAZ_DANGER_FIRE -> PathType.DANGER_FIRE;
            case HAZ_WATER_BORDER -> PathType.WATER_BORDER;
            case HAZ_DAMAGE_CAUTIOUS -> PathType.DAMAGE_CAUTIOUS;
            default -> PathType.OPEN;
        };
    }

    /**
     * Zero-allocation direct section check for {@code WalkNodeEvaluator.hasCollisions(AABB)}
     * (active in BOTH Standalone AND {@code +Lithium} when {@code getter} is a {@link TachyonNavRegionAccess},
     * eliminating {@code BlockCollisions} + Guava {@code AbstractIterator} + {@code Shapes.create} churn).
     */
    @Nullable
    public static Boolean tryHasCollisions(CollisionGetter getter, @Nullable Entity mob, AABB box) {
        if (getter == null || box == null) {
            return null;
        }
        if (!(getter instanceof TachyonNavRegionAccess nav)) {
            return null;
        }
        Level underlying = nav.tachyon$getLevel();
        if (underlying != null && underlying.isDebug()) {
            return null;
        }
        if (!Double.isFinite(box.minX + box.maxX + box.minY + box.maxY + box.minZ + box.maxZ)) {
            return null;
        }
        if (mob != null) {
            double borderThresh = Math.max(Mth.absMax(box.getXsize(), box.getZsize()), 1.0D) * 2.0D;
            if (!getter.getWorldBorder().isWithinBounds(box)
                || !(getter.getWorldBorder().getDistanceToBorder(mob) >= borderThresh)) {
                return null;
            }
        }
        int originX = Mth.floor(box.minX - EPSILON) - 1;
        int endX = Mth.floor(box.maxX + EPSILON) + 1;
        int originY = Mth.floor(box.minY - EPSILON) - 1;
        int endY = Mth.floor(box.maxY + EPSILON) + 1;
        int originZ = Mth.floor(box.minZ - EPSILON) - 1;
        int endZ = Mth.floor(box.maxZ + EPSILON) + 1;

        long spanX = (long) endX - (long) originX + 1L;
        long spanY = (long) endY - (long) originY + 1L;
        long spanZ = (long) endZ - (long) originZ + 1L;
        if (spanX <= 0L || spanY <= 0L || spanZ <= 0L
            || spanX * spanY > MAX_COLLISION_VOLUME
            || spanX * spanY * spanZ > MAX_COLLISION_VOLUME) {
            return null;
        }

        ChunkAccess[][] chunks = nav.tachyon$getChunks();
        int xLen = chunks.length;
        if (xLen == 0) {
            return Boolean.FALSE;
        }
        int centerX = nav.tachyon$getCenterX();
        int centerZ = nav.tachyon$getCenterZ();
        int minY = getter.getMinBuildHeight();
        int maxY = getter.getMaxBuildHeight();

        BlockPos.MutableBlockPos pos = COLLISION_POS.get();
        CollisionContext lazyCtx = null;

        int lastCx = Integer.MIN_VALUE;
        int lastCz = Integer.MIN_VALUE;
        ChunkAccess lastChunk = null;
        LevelChunk lastLc = null;
        int lastSecIdx = Integer.MIN_VALUE;
        LevelChunkSection lastSec = null;

        for (int z = originZ; z <= endZ; z++) {
            int zBoundary = (z == originZ || z == endZ) ? 1 : 0;
            int cz = z >> 4;
            int localZ = z & 15;
            for (int y = originY; y <= endY; y++) {
                if (y < minY || y >= maxY) {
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
                    if (cx != lastCx || cz != lastCz) {
                        int ix = cx - centerX;
                        ChunkAccess c = null;
                        if (ix >= 0 && ix < xLen) {
                            ChunkAccess[] col = chunks[ix];
                            int iz = cz - centerZ;
                            if (iz >= 0 && iz < col.length) {
                                c = col[iz];
                            }
                        }
                        lastCx = cx;
                        lastCz = cz;
                        lastChunk = c;
                        lastLc = (c != null && c.getClass() == LevelChunk.class) ? (LevelChunk) c : null;
                        lastSecIdx = Integer.MIN_VALUE;
                        lastSec = null;
                    }
                    if (lastChunk == null) {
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
                        state = lastChunk.getBlockState(pos);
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
                    if (lazyCtx == null) {
                        lazyCtx = (mob == null) ? CollisionContext.empty() : CollisionContext.of(mob);
                    }
                    VoxelShape shape = state.getCollisionShape(getter, pos, lazyCtx);
                    if (shape == Shapes.empty()) {
                        continue;
                    }
                    if (shape == Shapes.block()) {
                        if (box.minX < x + 1.0D && box.maxX > (double) x
                            && box.minY < y + 1.0D && box.maxY > (double) y
                            && box.minZ < z + 1.0D && box.maxZ > (double) z) {
                            return Boolean.TRUE;
                        }
                        continue;
                    }
                    if (TachyonVoxelShapeHelper.intersectsMovedNonFull(
                        shape, x, y, z,
                        box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ
                    )) {
                        return Boolean.TRUE;
                    }
                }
            }
        }
        return Boolean.FALSE;
    }

    private static final class SingleBlockGetter implements BlockGetter {
        boolean inUse;
        BlockState state;

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            return this.state != null ? this.state : Blocks.AIR.defaultBlockState();
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinBuildHeight() {
            return -64;
        }
    }
}
