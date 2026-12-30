package dev.tachyoncore.mc;

import dev.tachyoncore.engine.spatial.CowLongArrayIndex;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongBidirectionalIterator;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import net.minecraft.core.SectionPos;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.phys.AABB;

/**
 * Wait-free {@code <= 128}-section direct probe + zero-allocation {@link CowLongArrayIndex}
 * snapshot binary-search engine for {@code EntitySectionStorage.forEachAccessibleNonEmptySection}
 * ({@code BL-76b}; preserves exact unsigned two's-complement zero-crossing order).
 */
public final class TachyonEntitySectionQueryHelper {
    private TachyonEntitySectionQueryHelper() {}

    private static <T extends EntityAccess> boolean probeSySpan(
        TachyonConcurrentLong2ObjectMap<EntitySection<T>> fastMap,
        int sx,
        int sz,
        int fromSy,
        int toSy,
        AbortableIterationConsumer<EntitySection<T>> consumer
    ) {
        for (int sy = fromSy; sy <= toSy; sy++) {
            EntitySection<T> section = fastMap.get(SectionPos.asLong(sx, sy, sz));
            if (section != null && !section.isEmpty() && section.getStatus().isAccessible()) {
                if (consumer.accept(section).shouldAbort()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static <T extends EntityAccess> boolean probeSyRange(
        TachyonConcurrentLong2ObjectMap<EntitySection<T>> fastMap,
        int sx,
        int sz,
        int minSy,
        int maxSy,
        AbortableIterationConsumer<EntitySection<T>> consumer
    ) {
        if (minSy < 0 && maxSy >= 0) {
            if (probeSySpan(fastMap, sx, sz, 0, maxSy, consumer)) {
                return true;
            }
            return probeSySpan(fastMap, sx, sz, minSy, -1, consumer);
        }
        return probeSySpan(fastMap, sx, sz, minSy, maxSy, consumer);
    }

    public static <T extends EntityAccess> void forEachAccessibleNonEmptySection(
        AABB box,
        AbortableIterationConsumer<EntitySection<T>> consumer,
        Long2ObjectMap<EntitySection<T>> sections,
        LongSortedSet sectionIds
    ) {
        int minSx = SectionPos.posToSectionCoord(box.minX - 2.0D);
        int minSy = SectionPos.posToSectionCoord(box.minY - 4.0D);
        int minSz = SectionPos.posToSectionCoord(box.minZ - 2.0D);
        int maxSx = SectionPos.posToSectionCoord(box.maxX + 2.0D);
        int maxSy = SectionPos.posToSectionCoord(box.maxY + 0.0D);
        int maxSz = SectionPos.posToSectionCoord(box.maxZ + 2.0D);

        if (sections instanceof TachyonConcurrentLong2ObjectMap<EntitySection<T>> fastMap) {
            long dx = (long) maxSx - (long) minSx + 1L;
            long dy = (long) maxSy - (long) minSy + 1L;
            long dz = (long) maxSz - (long) minSz + 1L;
            if (dx > 0L && dx <= 12L && dy > 0L && dy <= 8L && dz > 0L && dz <= 12L && (dx * dy * dz) <= 128L) {
                boolean zCrosses = minSz < 0 && maxSz >= 0;
                for (int sx = minSx; sx <= maxSx; sx++) {
                    if (zCrosses) {
                        for (int sz = 0; sz <= maxSz; sz++) {
                            if (probeSyRange(fastMap, sx, sz, minSy, maxSy, consumer)) {
                                return;
                            }
                        }
                        for (int sz = minSz; sz <= -1; sz++) {
                            if (probeSyRange(fastMap, sx, sz, minSy, maxSy, consumer)) {
                                return;
                            }
                        }
                    } else {
                        for (int sz = minSz; sz <= maxSz; sz++) {
                            if (probeSyRange(fastMap, sx, sz, minSy, maxSy, consumer)) {
                                return;
                            }
                        }
                    }
                }
                return;
            }
            if (sectionIds instanceof TachyonConcurrentLongSortedSet fastSet) {
                long[] snap = fastSet.rawSnapshot();
                int len = snap.length;
                if (len == 0) {
                    return;
                }
                for (int sx = minSx; sx <= maxSx; sx++) {
                    long lo = SectionPos.asLong(sx, 0, 0);
                    int idx = CowLongArrayIndex.lowerBound(snap, 0, len, lo);
                    while (idx < len) {
                        long key = snap[idx++];
                        if (SectionPos.x(key) != sx) {
                            break;
                        }
                        int sy = SectionPos.y(key);
                        int sz = SectionPos.z(key);
                        if (sy >= minSy && sy <= maxSy && sz >= minSz && sz <= maxSz) {
                            EntitySection<T> section = fastMap.get(key);
                            if (section != null && !section.isEmpty() && section.getStatus().isAccessible()) {
                                if (consumer.accept(section).shouldAbort()) {
                                    return;
                                }
                            }
                        }
                    }
                }
                return;
            }
        }

        for (int sx = minSx; sx <= maxSx; sx++) {
            long lo = SectionPos.asLong(sx, 0, 0);
            long hi = SectionPos.asLong(sx, -1, -1);
            LongBidirectionalIterator it = sectionIds.subSet(lo, hi + 1L).iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                int sy = SectionPos.y(key);
                int sz = SectionPos.z(key);
                if (sy >= minSy && sy <= maxSy && sz >= minSz && sz <= maxSz) {
                    EntitySection<T> section = sections.get(key);
                    if (section != null && !section.isEmpty() && section.getStatus().isAccessible()) {
                        if (consumer.accept(section).shouldAbort()) {
                            return;
                        }
                    }
                }
            }
        }
    }
}
