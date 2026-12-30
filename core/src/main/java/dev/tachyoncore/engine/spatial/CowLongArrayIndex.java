package dev.tachyoncore.engine.spatial;

import java.util.Arrays;

/**
 * Lock-Free Volatile Copy-On-Write Sorted {@code long[]} Index (Java 17, Zero Dependencies).
 *
 * <p>Solves {@code BL-13} &amp; {@code BL-29}:
 * <ul>
 *   <li><b>0 Locks &amp; 0 AVL Allocations on Reads</b>: Readers grab the single {@code volatile long[]}
 *       snapshot and binary-search strictly inside clamped {@code [lo, hi)} bounds.</li>
 *   <li><b>Overflow-Proof Bounds</b>: {@link #lowerBound} and {@link #upperBound} use unsigned midpoints
 *       {@code (l + r) >>> 1} and NEVER compute {@code key + 1} (eliminating {@code Long.MAX_VALUE} wrap!).</li>
 *   <li><b>Strict Contract Enforcement</b>: {@link #validateRange(long, long)} throws
 *       {@link IllegalArgumentException} when {@code from > to} (handling MC-245962 world-border wrap).</li>
 * </ul>
 */
public final class CowLongArrayIndex {
    public static final long[] EMPTY = new long[0];

    private final Object writeLock = new Object();
    private volatile long[] snapshot = EMPTY;

    public long[] snapshot() {
        return snapshot;
    }

    public int size() {
        return snapshot.length;
    }

    public boolean isEmpty() {
        return snapshot.length == 0;
    }

    public boolean contains(long key) {
        long[] snap = snapshot;
        return containsInRange(snap, 0, snap.length, key);
    }

    public static boolean containsInRange(long[] arr, int lo, int hi, long key) {
        int idx = lowerBound(arr, lo, hi, key);
        return idx < hi && arr[idx] == key;
    }

    /**
     * First index in {@code [lo, hi)} with {@code arr[idx] >= key}, or {@code hi} if none.
     */
    public static int lowerBound(long[] arr, int lo, int hi, long key) {
        int l = lo;
        int r = hi;
        while (l < r) {
            int mid = (l + r) >>> 1;
            if (arr[mid] < key) {
                l = mid + 1;
            } else {
                r = mid;
            }
        }
        return l;
    }

    /**
     * First index in {@code [lo, hi)} with {@code arr[idx] > key}, or {@code hi} if none.
     * Used by fastutil {@code LongSortedSet.iterator(fromElement)} without overflowing {@code Long.MAX_VALUE}.
     */
    public static int upperBound(long[] arr, int lo, int hi, long key) {
        int l = lo;
        int r = hi;
        while (l < r) {
            int mid = (l + r) >>> 1;
            if (arr[mid] <= key) {
                l = mid + 1;
            } else {
                r = mid;
            }
        }
        return l;
    }

    public static void validateRange(long fromElement, long toElement) {
        if (fromElement > toElement) {
            throw new IllegalArgumentException(
                "Start key (" + fromElement + ") is greater than end key (" + toElement + ")"
            );
        }
    }

    public boolean add(long key) {
        synchronized (writeLock) {
            long[] cur = snapshot;
            int idx = lowerBound(cur, 0, cur.length, key);
            if (idx < cur.length && cur[idx] == key) {
                return false;
            }
            long[] next = new long[cur.length + 1];
            System.arraycopy(cur, 0, next, 0, idx);
            next[idx] = key;
            System.arraycopy(cur, idx, next, idx + 1, cur.length - idx);
            snapshot = next;
            return true;
        }
    }

    public boolean remove(long key) {
        synchronized (writeLock) {
            long[] cur = snapshot;
            int idx = lowerBound(cur, 0, cur.length, key);
            if (idx >= cur.length || cur[idx] != key) {
                return false;
            }
            if (cur.length == 1) {
                snapshot = EMPTY;
                return true;
            }
            long[] next = new long[cur.length - 1];
            System.arraycopy(cur, 0, next, 0, idx);
            System.arraycopy(cur, idx + 1, next, idx, cur.length - idx - 1);
            snapshot = next;
            return true;
        }
    }

    public void clear() {
        synchronized (writeLock) {
            if (snapshot.length != 0) {
                snapshot = EMPTY;
            }
        }
    }

    public long[] toArrayCopy() {
        long[] cur = snapshot;
        return cur.length == 0 ? EMPTY : Arrays.copyOf(cur, cur.length);
    }
}
