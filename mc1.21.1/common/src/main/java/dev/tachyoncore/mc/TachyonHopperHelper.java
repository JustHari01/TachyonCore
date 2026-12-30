package dev.tachyoncore.mc;

import dev.tachyoncore.engine.telemetry.TickTelemetry;
import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.booleans.BooleanArrays;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Conservative section probes for hopper loose-item queries, zero-alloc AIR+empty-section hopper
 * fast paths, zero-ArrayList ItemEntity merge collection, center-first item/XP lookups, and
 * startup BlockState cache array interning pools (kept outside {@code .mixin} per {@code BL-07}).
 */
public final class TachyonHopperHelper {
    private static final EntityTypeTest<Entity, ItemEntity> ITEM_ENTITY_TYPE_TEST =
        EntityTypeTest.forClass(ItemEntity.class);

    private static final ThreadLocal<ItemMergeCollector> ITEM_MERGE_COLLECTOR =
        ThreadLocal.withInitial(ItemMergeCollector::new);

    private static final ObjectOpenCustomHashSet<boolean[]> FACE_STURDY_POOL =
        new ObjectOpenCustomHashSet<>(BooleanArrays.HASH_STRATEGY);

    private static final ObjectOpenCustomHashSet<VoxelShape[]> OCCLUSION_SHAPES_POOL =
        new ObjectOpenCustomHashSet<>(new Hash.Strategy<VoxelShape[]>() {
            @Override
            public int hashCode(VoxelShape[] arr) {
                if (arr == null) {
                    return 0;
                }
                int h = 1;
                for (int i = 0; i < arr.length; i++) {
                    h = 31 * h + System.identityHashCode(arr[i]);
                }
                return h;
            }

            @Override
            public boolean equals(VoxelShape[] a, VoxelShape[] b) {
                if (a == b) {
                    return true;
                }
                if (a == null || b == null || a.length != b.length) {
                    return false;
                }
                for (int i = 0; i < a.length; i++) {
                    if (a[i] != b[i]) {
                        return false;
                    }
                }
                return true;
            }
        });

    private static volatile Predicate<ServerLevel> platformNoPartEntitiesCheck;
    private static volatile boolean customVanillaEntityAutomationRegistered;
    private static final MethodHandle DRAGON_PARTS_GETTER;
    private static final MethodHandle PART_ENTITIES_GETTER;

    static {
        MethodHandle dragonPartsMh = null;
        MethodHandle partEntitiesMh = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            Field matched = null;
            Field uniqueFinalInt2Object = null;
            int finalInt2ObjectCount = 0;
            for (Field f : ServerLevel.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (Int2ObjectMap.class.isAssignableFrom(f.getType())) {
                    if ("dragonParts".equals(f.getName())) {
                        matched = f;
                        break;
                    }
                    String generic = f.getGenericType().getTypeName();
                    if (generic.contains("EnderDragonPart")
                        || generic.contains("PartEntity")
                        || generic.contains("class_1508")) {
                        matched = f;
                        break;
                    }
                    if (Modifier.isFinal(f.getModifiers())) {
                        uniqueFinalInt2Object = f;
                        finalInt2ObjectCount++;
                    }
                }
            }
            if (matched == null && finalInt2ObjectCount == 1) {
                matched = uniqueFinalInt2Object;
            }
            if (matched != null) {
                matched.setAccessible(true);
                dragonPartsMh = lookup.unreflectGetter(matched)
                    .asType(MethodType.methodType(Int2ObjectMap.class, ServerLevel.class));
            }
            try {
                Method m = ServerLevel.class.getMethod("getPartEntities");
                if (Collection.class.isAssignableFrom(m.getReturnType())) {
                    partEntitiesMh = lookup.unreflect(m)
                        .asType(MethodType.methodType(Collection.class, ServerLevel.class));
                }
            } catch (NoSuchMethodException ignored) {
                // Vanilla / Fabric do not define ServerLevel.getPartEntities(); dragonParts covers vanilla parts.
            }
        } catch (Throwable ignored) {
            // Conservative fallback below returns false if neither handle is resolved.
        }
        DRAGON_PARTS_GETTER = dragonPartsMh;
        PART_ENTITIES_GETTER = partEntitiesMh;
    }

    /**
     * Duck interface implemented by {@code ItemEntityFastMergeMixin} to invoke private vanilla
     * {@code ItemEntity.isMergable()}, {@code ItemEntity.tryToMerge(ItemEntity)}, and read
     * {@code ItemEntity.target} without reflection or inner classes in {@code .mixin}.
     */
    public interface ItemMergeAccess {
        boolean tachyon$isMergable();

        void tachyon$tryToMerge(ItemEntity other);

        UUID tachyon$getTarget();
    }

    private TachyonHopperHelper() {}

    /**
     * Optional platform override for verifying a {@link ServerLevel} has no multipart entities.
     */
    public static void registerNoPartEntitiesCheck(Predicate<ServerLevel> check) {
        platformNoPartEntitiesCheck = check;
    }

    public static void markCustomVanillaEntityAutomationRegistered() {
        customVanillaEntityAutomationRegistered = true;
    }

    /**
     * Returns {@code true} only when {@code server} is proven to contain zero multipart / dragon
     * part entities ({@code ServerLevel.dragonParts.isEmpty()} on NeoForge/Forge/Fabric/Vanilla).
     */
    public static boolean hasNoPartEntities(ServerLevel server) {
        Predicate<ServerLevel> custom = platformNoPartEntitiesCheck;
        if (custom != null) {
            return custom.test(server);
        }
        try {
            if (DRAGON_PARTS_GETTER != null) {
                Int2ObjectMap<?> parts = (Int2ObjectMap<?>) DRAGON_PARTS_GETTER.invokeExact(server);
                return parts != null && parts.isEmpty();
            }
            if (PART_ENTITIES_GETTER != null) {
                Collection<?> parts = (Collection<?>) PART_ENTITIES_GETTER.invokeExact(server);
                return parts != null && parts.isEmpty();
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    private static EntitySectionStorage<Entity> getSectionStorage(Level level) {
        return (level instanceof TachyonLevelSpatialAccess access)
            ? access.tachyon$getEntitySectionStorage()
            : null;
    }

    /**
     * Reads the {@link BlockState} at {@code (x, y, z)} directly from the chunk's
     * {@link LevelChunkSection} without allocating {@code new BlockPos(x, y, z)}, matching
     * {@link Level#getBlockState(BlockPos)} including build-height bounds, debug worlds, and
     * custom/empty chunk subclasses.
     */
    public static BlockState getBlockStateDirect(Level level, int x, int y, int z) {
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
            return Blocks.VOID_AIR.defaultBlockState();
        }
        if (level.isDebug()) {
            return level.getBlockState(new BlockPos(x, y, z));
        }
        LevelChunk chunk = level.getChunk(x >> 4, z >> 4);
        if (chunk.getClass() != LevelChunk.class) {
            return chunk.getBlockState(new BlockPos(x, y, z));
        }
        int sectionIndex = chunk.getSectionIndex(y);
        LevelChunkSection[] sections = chunk.getSections();
        if (sectionIndex >= 0 && sectionIndex < sections.length) {
            LevelChunkSection section = sections[sectionIndex];
            if (section != null && !section.hasOnlyAir()) {
                return section.getBlockState(x & 15, y & 15, z & 15);
            }
        }
        return Blocks.AIR.defaultBlockState();
    }

    /**
     * Certifies that ZERO entities of ANY type (ItemEntity, container minecarts, modded entities,
     * and multipart/dragon PartEntities) can overlap the given world-space box.
     * Uses the exact section padding of {@link EntitySectionStorage#forEachAccessibleNonEmptySection}
     * ({@code minX-2..maxX+2, minY-4..maxY+0, minZ-2..maxZ+2}).
     */
    public static boolean areAllOverlappingEntitySectionsEmpty(
        Level level,
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ
    ) {
        if (!(level instanceof ServerLevel server) || server.getClass() != ServerLevel.class
            || !server.getServer().isSameThread()
            || server.getProfiler() != InactiveProfiler.INSTANCE
            || !validHopperQueryAxis(minX, maxX) || !validHopperQueryAxis(minY, maxY)
            || !validHopperQueryAxis(minZ, maxZ)) {
            return false;
        }
        if (!hasNoPartEntities(server)) {
            return false;
        }
        EntitySectionStorage<Entity> storage = getSectionStorage(level);
        if (storage == null) {
            return false;
        }

        // Exact padding of EntitySectionStorage.forEachAccessibleNonEmptySection (-2/-4/-2, +2/+0/+2).
        int minSx = SectionPos.posToSectionCoord(minX - 2.0D);
        int minSy = SectionPos.posToSectionCoord(minY - 4.0D);
        int minSz = SectionPos.posToSectionCoord(minZ - 2.0D);
        int maxSx = SectionPos.posToSectionCoord(maxX + 2.0D);
        int maxSy = SectionPos.posToSectionCoord(maxY);
        int maxSz = SectionPos.posToSectionCoord(maxZ + 2.0D);

        // Small direct probes only (standard 1x1.5x1 hopper box spans <= 2 sections per axis).
        if (maxSx - minSx > 1 || maxSy - minSy > 1 || maxSz - minSz > 1) {
            return false;
        }
        boolean canUseHopperCounter = !customVanillaEntityAutomationRegistered;
        if (storage instanceof TachyonEntitySectionStorageAccess access
            && access.tachyon$getRawSectionsMap() instanceof TachyonConcurrentLong2ObjectMap<?> sections) {
            for (int sx = minSx; sx <= maxSx; sx++) {
                for (int sz = minSz; sz <= maxSz; sz++) {
                    for (int sy = minSy; sy <= maxSy; sy++) {
                        Object raw = sections.get(SectionPos.asLong(sx, sy, sz));
                        if (raw != null) {
                            if (!(raw instanceof EntitySection<?> section)) {
                                return false;
                            }
                            if (!section.isEmpty()
                                && !(canUseHopperCounter
                                    && section instanceof TachyonEntitySectionAccess secAccess
                                    && section.getStatus().isAccessible()
                                    && secAccess.tachyon$getPotentialHopperSources() == 0)) {
                                return false;
                            }
                        }
                    }
                }
            }
            return true;
        }
        for (int sx = minSx; sx <= maxSx; sx++) {
            for (int sz = minSz; sz <= maxSz; sz++) {
                for (int sy = minSy; sy <= maxSy; sy++) {
                    EntitySection<Entity> section = storage.getSection(SectionPos.asLong(sx, sy, sz));
                    if (section != null && !section.isEmpty()
                        && !(canUseHopperCounter
                            && section instanceof TachyonEntitySectionAccess secAccess
                            && section.getStatus().isAccessible()
                            && secAccess.tachyon$getPotentialHopperSources() == 0)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Zero-ArrayList, exact-order {@code ItemEntity.mergeWithNeighbours()} execution backed by
     * {@link EntitySectionStorage#getEntities(EntityTypeTest, AABB, AbortableIterationConsumer)}.
     * Performs a strictly read-only section scan (preventing {@code ConcurrentModificationException}
     * when {@code discard()} removes an entity from {@code ClassInstanceMultiMap}), aborts section
     * traversal immediately once {@code self} is guaranteed to be discarded or reach maxStackSize,
     * and then invokes vanilla {@code tryToMerge} in exact encounter order.
     *
     * @return {@code true} if handled, {@code false} to fall back to vanilla {@code mergeWithNeighbours}
     */
    public static boolean fastMergeWithNeighbours(ItemEntity self, ItemMergeAccess selfAccess, ServerLevel level) {
        EntitySectionStorage<Entity> storage = getSectionStorage(level);
        if (storage == null) {
            return false;
        }
        ItemStack myStack = self.getItem();
        int myCount = myStack.getCount();
        int maxStackSize = myStack.getMaxStackSize();
        // Vanilla ItemEntity.merge caps transfers at 64 even if a custom MAX_STACK_SIZE > 64 is set.
        if (myCount <= 0 || maxStackSize > 64) {
            return false;
        }
        if (myCount >= maxStackSize) {
            return true;
        }

        UUID myTarget = selfAccess.tachyon$getTarget();
        AABB searchBox = self.getBoundingBox().inflate(0.5D, 0.0D, 0.5D);

        ItemMergeCollector pooled = ITEM_MERGE_COLLECTOR.get();
        ItemMergeCollector collector = pooled.inUse ? new ItemMergeCollector() : pooled;
        collector.begin(self, myStack, myTarget, maxStackSize, myCount);

        ItemEntity firstMatch;
        ArrayList<ItemEntity> extraMatches = null;
        int extraCount = 0;
        try {
            storage.getEntities(ITEM_ENTITY_TYPE_TEST, searchBox, collector);
            firstMatch = collector.first;
            if (collector.extra != null && !collector.extra.isEmpty()) {
                extraMatches = collector.extra;
                extraCount = extraMatches.size();
            }
        } finally {
            if (extraCount == 0) {
                collector.reset();
            }
        }

        if (firstMatch == null) {
            return true;
        }
        if (extraCount == 0) {
            if (((ItemMergeAccess) firstMatch).tachyon$isMergable()) {
                selfAccess.tachyon$tryToMerge(firstMatch);
            }
            return true;
        }

        try {
            if (((ItemMergeAccess) firstMatch).tachyon$isMergable()) {
                selfAccess.tachyon$tryToMerge(firstMatch);
            }
            if (!self.isRemoved() && selfAccess.tachyon$isMergable()) {
                for (int i = 0; i < extraCount; i++) {
                    ItemEntity other = extraMatches.get(i);
                    if (((ItemMergeAccess) other).tachyon$isMergable()) {
                        selfAccess.tachyon$tryToMerge(other);
                        if (self.isRemoved() || !selfAccess.tachyon$isMergable()) {
                            break;
                        }
                    }
                }
            }
        } finally {
            collector.reset();
        }
        return true;
    }

    /**
     * Interns {@code BlockBehaviour$BlockStateBase$Cache.faceSturdy} arrays by value equality.
     */
    public static boolean[] internFaceSturdy(boolean[] arr) {
        if (arr == null) {
            return null;
        }
        synchronized (FACE_STURDY_POOL) {
            return FACE_STURDY_POOL.addOrGet(arr);
        }
    }

    /**
     * Interns {@code BlockBehaviour$BlockStateBase$Cache.occlusionShapes} arrays by element-wise
     * reference identity ({@code System.identityHashCode} + {@code ==}).
     */
    public static VoxelShape[] internOcclusionShapes(VoxelShape[] arr) {
        if (arr == null) {
            return null;
        }
        synchronized (OCCLUSION_SHAPES_POOL) {
            return OCCLUSION_SHAPES_POOL.addOrGet(arr);
        }
    }

    private static final class ItemMergeCollector implements AbortableIterationConsumer<ItemEntity> {
        boolean inUse;
        ItemEntity self;
        ItemStack myStack;
        UUID myTarget;
        int maxStackSize;
        int simulatedCount;
        ItemEntity first;
        ArrayList<ItemEntity> extra;

        void begin(ItemEntity self, ItemStack myStack, UUID myTarget, int maxStackSize, int myCount) {
            this.inUse = true;
            this.self = self;
            this.myStack = myStack;
            this.myTarget = myTarget;
            this.maxStackSize = maxStackSize;
            this.simulatedCount = myCount;
            this.first = null;
            if (this.extra != null && !this.extra.isEmpty()) {
                this.extra.clear();
            }
        }

        void reset() {
            this.self = null;
            this.myStack = null;
            this.myTarget = null;
            this.first = null;
            if (this.extra != null) {
                this.extra.clear();
            }
            this.inUse = false;
        }

        @Override
        public Continuation accept(ItemEntity other) {
            if (other == this.self) {
                return Continuation.CONTINUE;
            }
            ItemMergeAccess otherAccess = (ItemMergeAccess) other;
            if (!otherAccess.tachyon$isMergable()) {
                return Continuation.CONTINUE;
            }
            if (!Objects.equals(this.myTarget, otherAccess.tachyon$getTarget())) {
                return Continuation.CONTINUE;
            }
            ItemStack otherStack = other.getItem();
            int otherCount = otherStack.getCount();
            if (otherCount + this.simulatedCount > otherStack.getMaxStackSize()) {
                return Continuation.CONTINUE;
            }
            if (!ItemStack.isSameItemSameComponents(this.myStack, otherStack)) {
                return Continuation.CONTINUE;
            }
            if (this.first == null) {
                this.first = other;
            } else {
                if (this.extra == null) {
                    this.extra = new ArrayList<>(4);
                }
                this.extra.add(other);
            }
            if (otherCount > 0 && other.getClass() == ItemEntity.class) {
                if (otherCount >= this.simulatedCount) {
                    return Continuation.ABORT;
                }
                this.simulatedCount += otherCount;
                if (this.simulatedCount >= this.maxStackSize) {
                    return Continuation.ABORT;
                }
            }
            return Continuation.CONTINUE;
        }
    }

    /**
     * Certifies only the ItemEntity class query, using the exact moved suction box already
     * computed by the caller. NeoForge's additional multipart entities are PartEntity instances,
     * not ItemEntity instances, and cannot contribute results to this typed query.
     */
    public static boolean areHopperItemQuerySectionsEmpty(Level level, AABB box) {
        if (!(level instanceof ServerLevel server) || server.getClass() != ServerLevel.class
            || !server.getServer().isSameThread() || box == null
            || !validHopperQueryAxis(box.minX, box.maxX) || !validHopperQueryAxis(box.minY, box.maxY)
            || !validHopperQueryAxis(box.minZ, box.maxZ)) {
            return false;
        }
        EntitySectionStorage<Entity> storage = getSectionStorage(level);
        if (!(storage instanceof TachyonEntitySectionStorageAccess access)
            || !(access.tachyon$getRawSectionsMap() instanceof TachyonConcurrentLong2ObjectMap<?> sections)) {
            return false;
        }

        // Match EntitySectionStorage.forEachAccessibleNonEmptySection, not the hopper center.
        int minX = SectionPos.posToSectionCoord(box.minX - 2.0D);
        int minY = SectionPos.posToSectionCoord(box.minY - 4.0D);
        int minZ = SectionPos.posToSectionCoord(box.minZ - 2.0D);
        int maxX = SectionPos.posToSectionCoord(box.maxX + 2.0D);
        int maxY = SectionPos.posToSectionCoord(box.maxY);
        int maxZ = SectionPos.posToSectionCoord(box.maxZ + 2.0D);

        // Small direct probes only. Fall back for unusually large/custom ranges.
        if (maxX - minX > 1 || maxY - minY > 1 || maxZ - minZ > 1) {
            return false;
        }
        for (int sx = minX; sx <= maxX; sx++) {
            for (int sz = minZ; sz <= maxZ; sz++) {
                for (int sy = minY; sy <= maxY; sy++) {
                    Object raw = sections.get(SectionPos.asLong(sx, sy, sz));
                    if (raw != null) {
                        if (!(raw instanceof EntitySection<?> section)) {
                            return false;
                        }
                        if (!section.isEmpty()
                            && !(section instanceof TachyonEntitySectionAccess secAccess
                                && section.getStatus().isAccessible()
                                && secAccess.tachyon$getItemEntityCount() == 0)) {
                            return false;
                        }
                    }
                }
            }
        }
        TickTelemetry.get().recordHopperEmptySectionSkip();
        return true;
    }

    private static boolean validHopperQueryAxis(double min, double max) {
        // Reject non-finite, inverted, and impossible coordinates before packing section keys.
        // This conservative bound also keeps both padded endpoints within SectionPos's y range.
        return min >= -8_000_000.0D && max <= 8_000_000.0D && min <= max;
    }

    /**
     * BL-14: Always probes the center section (bx>>4, by>>4, bz>>4) FIRST so dense item/XP piles
     * short-circuit on the very first lookup instead of probing up to 27 sections!
     */
    public static boolean hasAtMostOneEntityNearby(Level level, BlockPos pos) {
        EntitySectionStorage<Entity> storage = getSectionStorage(level);
        if (storage == null) {
            return false;
        }
        int bx = pos.getX();
        int by = pos.getY();
        int bz = pos.getZ();
        int cSx = bx >> 4;
        int cSy = by >> 4;
        int cSz = bz >> 4;

        int total = 0;
        EntitySection<Entity> center = storage.getSection(SectionPos.asLong(cSx, cSy, cSz));
        if (center != null) {
            total = center.size();
            if (total > 1) {
                return false;
            }
        }

        int minSx = (bx - 1) >> 4;
        int maxSx = (bx + 1) >> 4;
        int minSy = (by - 1) >> 4;
        int maxSy = (by + 1) >> 4;
        int minSz = (bz - 1) >> 4;
        int maxSz = (bz + 1) >> 4;
        if (minSx == maxSx && minSy == maxSy && minSz == maxSz) {
            return true;
        }

        for (int sx = minSx; sx <= maxSx; sx++) {
            for (int sy = minSy; sy <= maxSy; sy++) {
                for (int sz = minSz; sz <= maxSz; sz++) {
                    if (sx == cSx && sy == cSy && sz == cSz) {
                        continue;
                    }
                    EntitySection<Entity> section = storage.getSection(SectionPos.asLong(sx, sy, sz));
                    if (section != null) {
                        total += section.size();
                        if (total > 1) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }
}
