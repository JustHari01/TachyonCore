package dev.tachyoncore.mc;

import dev.tachyoncore.engine.spatial.CowLongArrayIndex;
import it.unimi.dsi.fastutil.longs.AbstractLongSortedSet;
import it.unimi.dsi.fastutil.longs.LongBidirectionalIterator;
import it.unimi.dsi.fastutil.longs.LongComparator;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import java.util.NoSuchElementException;

/**
 * Lock-Free Copy-On-Write {@link LongSortedSet} Adapter over {@link CowLongArrayIndex} ({@code BL-13}, {@code BL-29}, {@code BL-36}).
 *
 * <p>Eliminates {@code ReentrantReadWriteLock} acquisition and {@code new LongAVLTreeSet()} heap churn
 * on every {@code EntitySectionStorage.forEachAccessibleNonEmptySection} query:
 * <ul>
 *   <li>Overrides BOTH {@link #remove(long)} AND {@link #rem(long)} ({@code BL-36}: FastUtil
 *       {@code AbstractLongSet.remove(long)} uses {@code invokespecial AbstractLongCollection.rem(long)},
 *       bypassing virtual dispatch to {@code rem(long)} unless {@code remove(long)} is overridden!).</li>
 *   <li>Supports {@code Iterator.remove()} on top-level iterators so {@code removeIf} / {@code removeAll}
 *       / {@code retainAll} never throw {@link UnsupportedOperationException}.</li>
 *   <li>Empty ranges return stateless singletons {@link #EMPTY_SLICE} / {@link #EMPTY_ITERATOR} (0 B allocated).</li>
 *   <li>{@code iterator(long fromElement)} uses explicit {@link CowLongArrayIndex#upperBound} (strictly {@code > fromElement},
 *       zero {@code Long.MAX_VALUE + 1} overflow).</li>
 *   <li>{@code subSet(from, to)} throws {@link IllegalArgumentException} when {@code from > to} (MC-245962 safe).</li>
 *   <li>{@code tailSet(from)} preserves {@code Long.MAX_VALUE}; nested {@link SliceView} calls stay clamped to {@code [lo, hi)}.</li>
 * </ul>
 */
public final class TachyonConcurrentLongSortedSet extends AbstractLongSortedSet {
    private static final LongBidirectionalIterator EMPTY_ITERATOR = new LongBidirectionalIterator() {
        @Override public boolean hasNext() { return false; }
        @Override public long nextLong() { throw new NoSuchElementException(); }
        @Override public boolean hasPrevious() { return false; }
        @Override public long previousLong() { throw new NoSuchElementException(); }
    };

    private static final LongSortedSet EMPTY_SLICE = new SliceView(CowLongArrayIndex.EMPTY, 0, 0);

    private final CowLongArrayIndex index = new CowLongArrayIndex();

    @Override
    public boolean add(long k) {
        return index.add(k);
    }

    @Override
    public boolean remove(long k) {
        return index.remove(k);
    }

    @Override
    public boolean rem(long k) {
        return index.remove(k);
    }

    @Override
    public boolean contains(long k) {
        return index.contains(k);
    }

    @Override
    public int size() {
        return index.size();
    }

    @Override
    public boolean isEmpty() {
        return index.isEmpty();
    }

    @Override
    public void clear() {
        index.clear();
    }

    public long[] rawSnapshot() {
        return index.snapshot();
    }

    @Override
    public long[] toLongArray() {
        long[] snap = index.snapshot();
        return snap.length == 0 ? CowLongArrayIndex.EMPTY : snap.clone();
    }

    @Override
    public LongBidirectionalIterator iterator() {
        long[] snap = index.snapshot();
        return snap.length == 0 ? EMPTY_ITERATOR : new ArraySliceIterator(snap, 0, snap.length, 0, index);
    }

    @Override
    public LongBidirectionalIterator iterator(long fromElement) {
        long[] snap = index.snapshot();
        if (snap.length == 0) {
            return EMPTY_ITERATOR;
        }
        int start = CowLongArrayIndex.upperBound(snap, 0, snap.length, fromElement);
        return new ArraySliceIterator(snap, 0, snap.length, start, index);
    }

    @Override
    public LongSortedSet subSet(long fromElement, long toElement) {
        CowLongArrayIndex.validateRange(fromElement, toElement);
        long[] snap = index.snapshot();
        if (snap.length == 0 || fromElement == toElement) {
            return EMPTY_SLICE;
        }
        int lo = CowLongArrayIndex.lowerBound(snap, 0, snap.length, fromElement);
        if (lo >= snap.length) {
            return EMPTY_SLICE;
        }
        int hi = CowLongArrayIndex.lowerBound(snap, lo, snap.length, toElement);
        return lo >= hi ? EMPTY_SLICE : new SliceView(snap, lo, hi);
    }

    @Override
    public LongSortedSet headSet(long toElement) {
        long[] snap = index.snapshot();
        if (snap.length == 0) {
            return EMPTY_SLICE;
        }
        int hi = CowLongArrayIndex.lowerBound(snap, 0, snap.length, toElement);
        return hi <= 0 ? EMPTY_SLICE : new SliceView(snap, 0, hi);
    }

    @Override
    public LongSortedSet tailSet(long fromElement) {
        long[] snap = index.snapshot();
        if (snap.length == 0) {
            return EMPTY_SLICE;
        }
        int lo = CowLongArrayIndex.lowerBound(snap, 0, snap.length, fromElement);
        return lo >= snap.length ? EMPTY_SLICE : new SliceView(snap, lo, snap.length);
    }

    @Override
    public LongComparator comparator() {
        return null;
    }

    @Override
    public long firstLong() {
        long[] snap = index.snapshot();
        if (snap.length == 0) {
            throw new NoSuchElementException();
        }
        return snap[0];
    }

    @Override
    public long lastLong() {
        long[] snap = index.snapshot();
        if (snap.length == 0) {
            throw new NoSuchElementException();
        }
        return snap[snap.length - 1];
    }

    private static final class SliceView extends AbstractLongSortedSet {
        private final long[] arr;
        private final int lo;
        private final int hi;

        SliceView(long[] arr, int lo, int hi) {
            this.arr = arr;
            this.lo = lo;
            this.hi = hi;
        }

        @Override
        public int size() {
            return hi - lo;
        }

        @Override
        public boolean isEmpty() {
            return lo >= hi;
        }

        @Override
        public boolean contains(long k) {
            return lo < hi && CowLongArrayIndex.containsInRange(arr, lo, hi, k);
        }

        @Override
        public LongBidirectionalIterator iterator() {
            return lo >= hi ? EMPTY_ITERATOR : new ArraySliceIterator(arr, lo, hi, lo, null);
        }

        @Override
        public LongBidirectionalIterator iterator(long fromElement) {
            if (lo >= hi) {
                return EMPTY_ITERATOR;
            }
            int start = CowLongArrayIndex.upperBound(arr, lo, hi, fromElement);
            return new ArraySliceIterator(arr, lo, hi, start, null);
        }

        @Override
        public LongSortedSet subSet(long fromElement, long toElement) {
            CowLongArrayIndex.validateRange(fromElement, toElement);
            if (lo >= hi || fromElement == toElement) {
                return EMPTY_SLICE;
            }
            int subLo = CowLongArrayIndex.lowerBound(arr, lo, hi, fromElement);
            if (subLo >= hi) {
                return EMPTY_SLICE;
            }
            int subHi = CowLongArrayIndex.lowerBound(arr, subLo, hi, toElement);
            return subLo >= subHi ? EMPTY_SLICE : new SliceView(arr, subLo, subHi);
        }

        @Override
        public LongSortedSet headSet(long toElement) {
            if (lo >= hi) {
                return EMPTY_SLICE;
            }
            int subHi = CowLongArrayIndex.lowerBound(arr, lo, hi, toElement);
            return subHi <= lo ? EMPTY_SLICE : new SliceView(arr, lo, subHi);
        }

        @Override
        public LongSortedSet tailSet(long fromElement) {
            if (lo >= hi) {
                return EMPTY_SLICE;
            }
            int subLo = CowLongArrayIndex.lowerBound(arr, lo, hi, fromElement);
            return subLo >= hi ? EMPTY_SLICE : new SliceView(arr, subLo, hi);
        }

        @Override
        public LongComparator comparator() {
            return null;
        }

        @Override
        public long firstLong() {
            if (lo >= hi) {
                throw new NoSuchElementException();
            }
            return arr[lo];
        }

        @Override
        public long lastLong() {
            if (lo >= hi) {
                throw new NoSuchElementException();
            }
            return arr[hi - 1];
        }
    }

    private static final class ArraySliceIterator implements LongBidirectionalIterator {
        private final long[] arr;
        private final int lo;
        private final int hi;
        private final CowLongArrayIndex ownerIndex;
        private int cursor;
        private int lastReturned = -1;

        ArraySliceIterator(long[] arr, int lo, int hi, int start, CowLongArrayIndex ownerIndex) {
            this.arr = arr;
            this.lo = lo;
            this.hi = hi;
            this.cursor = start;
            this.ownerIndex = ownerIndex;
        }

        @Override
        public boolean hasNext() {
            return cursor < hi;
        }

        @Override
        public long nextLong() {
            if (cursor >= hi) {
                throw new NoSuchElementException();
            }
            lastReturned = cursor;
            return arr[cursor++];
        }

        @Override
        public boolean hasPrevious() {
            return cursor > lo;
        }

        @Override
        public long previousLong() {
            if (cursor <= lo) {
                throw new NoSuchElementException();
            }
            lastReturned = --cursor;
            return arr[lastReturned];
        }

        @Override
        public void remove() {
            if (ownerIndex == null) {
                throw new UnsupportedOperationException("Snapshot slice view is read-only");
            }
            if (lastReturned < 0) {
                throw new IllegalStateException();
            }
            ownerIndex.remove(arr[lastReturned]);
            lastReturned = -1;
        }
    }
}
