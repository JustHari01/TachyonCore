package dev.tachyoncore.mc;

import dev.tachyoncore.engine.collections.WaitFreeLongObjectTable;
import it.unimi.dsi.fastutil.longs.AbstractLong2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.AbstractObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.function.LongFunction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

/**
 * Wait-Free Fastutil {@link Long2ObjectMap} Adapter over {@link WaitFreeLongObjectTable} ({@code BL-30}),
 * with optional 64-bit per-chunk-column loaded/present section bitmask tracking for Standalone
 * {@code SectionStorage} / {@code PoiManager} O(1) empty-column skips ({@code BL-74b}).
 */
public final class TachyonConcurrentLong2ObjectMap<V> extends AbstractLong2ObjectMap<V> {
    public static final class SectionColumnState {
        public volatile long loadedMask;
        public volatile long presentMask;
        public volatile boolean outOfBitRange;
    }

    private static final LongFunction<SectionColumnState> COLUMN_STATE_FACTORY = new LongFunction<>() {
        @Override
        public SectionColumnState apply(long k) {
            return new SectionColumnState();
        }
    };

    private final WaitFreeLongObjectTable<V> table;
    private final ObjectSet<Long2ObjectMap.Entry<V>> entrySetView = new SnapshotEntrySet();
    private final boolean trackSectionColumns;
    private final Object columnLock;
    private final WaitFreeLongObjectTable<SectionColumnState> columnStates;

    public TachyonConcurrentLong2ObjectMap() {
        this(32, false);
    }

    public TachyonConcurrentLong2ObjectMap(int initialCapacity) {
        this(initialCapacity, false);
    }

    public TachyonConcurrentLong2ObjectMap(int initialCapacity, boolean trackSectionColumns) {
        this.table = new WaitFreeLongObjectTable<>(initialCapacity);
        this.trackSectionColumns = trackSectionColumns;
        if (trackSectionColumns) {
            this.columnLock = new Object();
            this.columnStates = new WaitFreeLongObjectTable<>(64);
        } else {
            this.columnLock = null;
            this.columnStates = null;
        }
    }

    public long getPutVersion() {
        return table.getPutVersion();
    }

    public WaitFreeLongObjectTable<V> rawTable() {
        return table;
    }

    public SectionColumnState getSectionColumnState(long chunkPosLong) {
        return this.columnStates != null ? this.columnStates.get(chunkPosLong) : null;
    }

    private void recordSectionPutLocked(long sectionKey, V value) {
        int cx = SectionPos.x(sectionKey);
        int sy = SectionPos.y(sectionKey);
        int cz = SectionPos.z(sectionKey);
        long colKey = ChunkPos.asLong(cx, cz);
        SectionColumnState col = this.columnStates.computeIfAbsent(colKey, COLUMN_STATE_FACTORY);
        if (sy < -32 || sy > 31) {
            col.outOfBitRange = true;
            return;
        }
        long bit = 1L << (sy + 32);
        if (value instanceof Optional<?> opt && opt.isPresent()) {
            col.presentMask |= bit;
        } else {
            col.presentMask &= ~bit;
        }
        col.loadedMask |= bit;
    }

    private void recordSectionRemoveLocked(long sectionKey) {
        int cx = SectionPos.x(sectionKey);
        int sy = SectionPos.y(sectionKey);
        int cz = SectionPos.z(sectionKey);
        SectionColumnState col = this.columnStates.get(ChunkPos.asLong(cx, cz));
        if (col != null && sy >= -32 && sy <= 31) {
            long bit = 1L << (sy + 32);
            col.loadedMask &= ~bit;
            col.presentMask &= ~bit;
        }
    }

    @Override
    public V get(long key) {
        V def = this.defRetValue;
        return def == null ? table.get(key) : table.getOrDefault(key, def);
    }

    @Override
    public boolean containsKey(long key) {
        return table.containsKey(key);
    }

    @Override
    public V put(long key, V value) {
        if (!this.trackSectionColumns) {
            if (this.defRetValue == null) {
                return table.put(key, value);
            }
            boolean had = table.containsKey(key);
            V old = table.put(key, value);
            return had ? old : this.defRetValue;
        }
        synchronized (this.columnLock) {
            V res;
            if (this.defRetValue == null) {
                res = table.put(key, value);
            } else {
                boolean had = table.containsKey(key);
                V old = table.put(key, value);
                res = had ? old : this.defRetValue;
            }
            recordSectionPutLocked(key, value);
            return res;
        }
    }

    @Override
    public V remove(long key) {
        if (!this.trackSectionColumns) {
            if (this.defRetValue == null) {
                return table.remove(key);
            }
            boolean had = table.containsKey(key);
            V old = table.remove(key);
            return had ? old : this.defRetValue;
        }
        synchronized (this.columnLock) {
            recordSectionRemoveLocked(key);
            if (this.defRetValue == null) {
                return table.remove(key);
            }
            boolean had = table.containsKey(key);
            V old = table.remove(key);
            return had ? old : this.defRetValue;
        }
    }

    @Override
    public V computeIfAbsent(long key, LongFunction<? extends V> mappingFunction) {
        V existing = table.get(key);
        if (existing != null) {
            return existing;
        }
        if (table.containsKey(key)) {
            return null;
        }
        if (!this.trackSectionColumns) {
            return table.computeIfAbsent(key, mappingFunction);
        }
        synchronized (this.columnLock) {
            if (table.containsKey(key)) {
                return table.get(key);
            }
            V computed = mappingFunction.apply(key);
            if (computed != null) {
                table.put(key, computed);
                recordSectionPutLocked(key, computed);
            }
            return computed;
        }
    }

    @Override
    public V computeIfAbsent(long key, Long2ObjectFunction<? extends V> mappingFunction) {
        V existing = table.get(key);
        if (existing != null) {
            return existing;
        }
        if (table.containsKey(key)) {
            return null;
        }
        if (!mappingFunction.containsKey(key)) {
            return this.defRetValue;
        }
        if (!this.trackSectionColumns) {
            return table.computeIfAbsent(key, mappingFunction::get);
        }
        synchronized (this.columnLock) {
            if (table.containsKey(key)) {
                return table.get(key);
            }
            if (!mappingFunction.containsKey(key)) {
                return this.defRetValue;
            }
            V computed = mappingFunction.get(key);
            if (computed != null) {
                table.put(key, computed);
                recordSectionPutLocked(key, computed);
            }
            return computed;
        }
    }

    @Override
    public int size() {
        return table.size();
    }

    @Override
    public boolean isEmpty() {
        return table.isEmpty();
    }

    @Override
    public void clear() {
        if (!this.trackSectionColumns) {
            table.clear();
            return;
        }
        synchronized (this.columnLock) {
            this.columnStates.clear();
            table.clear();
        }
    }

    @Override
    public ObjectSet<Long2ObjectMap.Entry<V>> long2ObjectEntrySet() {
        return entrySetView;
    }

    private final class SnapshotEntrySet extends AbstractObjectSet<Long2ObjectMap.Entry<V>> {
        @Override
        public int size() {
            return table.size();
        }

        @Override
        public ObjectIterator<Long2ObjectMap.Entry<V>> iterator() {
            ObjectArrayList<Long2ObjectMap.Entry<V>> snap = new ObjectArrayList<>(Math.max(4, table.size()));
            table.forEachPresent((k, v) -> snap.add(new BasicEntry<>(k, v)));
            return new ObjectIterator<>() {
                private int pos = 0;
                private int last = -1;

                @Override
                public boolean hasNext() {
                    return pos < snap.size();
                }

                @Override
                public Long2ObjectMap.Entry<V> next() {
                    if (pos >= snap.size()) {
                        throw new NoSuchElementException();
                    }
                    last = pos++;
                    return snap.get(last);
                }

                @Override
                public void remove() {
                    if (last < 0) {
                        throw new IllegalStateException();
                    }
                    TachyonConcurrentLong2ObjectMap.this.remove(snap.get(last).getLongKey());
                    last = -1;
                }
            };
        }
    }
}
