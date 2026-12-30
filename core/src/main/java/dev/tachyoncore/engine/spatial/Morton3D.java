package dev.tachyoncore.engine.spatial;

import dev.tachyoncore.engine.nativeaccel.JavaSuperwordKernel;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;

/**
 * 64-bit 3D Morton (Z-Order) Space-Filling Curve Encoder & Cache-Locality Sorter.
 * Delegates batch encoding to Tier-1 Rust BMI2 `_pdep_u64` when available.
 */
public final class Morton3D {
    private Morton3D() {}

    public static long encode(int x, int y, int z) {
        return JavaSuperwordKernel.morton3D(x, y, z);
    }

    public static void encodeBatch(int[] xs, int[] ys, int[] zs, long[] outKeys, int count) {
        SimdKernel.batchMorton3D(xs, ys, zs, outKeys, count);
    }

    /**
     * Sorts `indices[0..count-1]` in-place by ascending `keys[indices[k]]` using a
     * zero-allocation dual-pivot / insertion hybrid sort for optimal spatial L1 cache locality.
     */
    public static void sortIndicesByKey(int[] indices, long[] keys, int count) {
        if (count <= 1) {
            return;
        }
        quicksort(indices, keys, 0, count - 1);
    }

    public static void sortSubRangeByKey(int[] indices, long[] keys, int startInclusive, int endExclusive) {
        if (endExclusive - startInclusive > 1) {
            quicksort(indices, keys, startInclusive, endExclusive - 1);
        }
    }

    private static void quicksort(int[] idx, long[] keys, int low, int high) {
        while (low < high) {
            if (high - low < 24) {
                insertionSort(idx, keys, low, high);
                return;
            }
            int mid = (low + high) >>> 1;
            long kLow = keys[idx[low]];
            long kMid = keys[idx[mid]];
            long kHigh = keys[idx[high]];
            // Median-of-three pivot
            int pivotIdx = (kLow < kMid)
                ? (kMid < kHigh ? mid : (kLow < kHigh ? high : low))
                : (kLow < kHigh ? low : (kMid < kHigh ? high : mid));
            long pivot = keys[idx[pivotIdx]];
            swap(idx, pivotIdx, high);

            int i = low;
            for (int j = low; j < high; j++) {
                if (keys[idx[j]] < pivot) {
                    swap(idx, i, j);
                    i++;
                }
            }
            swap(idx, i, high);

            // Tail-call optimize smaller partition to cap stack depth at O(log N)
            if (i - low < high - i) {
                quicksort(idx, keys, low, i - 1);
                low = i + 1;
            } else {
                quicksort(idx, keys, i + 1, high);
                high = i - 1;
            }
        }
    }

    private static void insertionSort(int[] idx, long[] keys, int low, int high) {
        for (int i = low + 1; i <= high; i++) {
            int cur = idx[i];
            long curKey = keys[cur];
            int j = i - 1;
            while (j >= low && keys[idx[j]] > curKey) {
                idx[j + 1] = idx[j];
                j--;
            }
            idx[j + 1] = cur;
        }
    }

    private static void swap(int[] arr, int a, int b) {
        int tmp = arr[a];
        arr[a] = arr[b];
        arr[b] = tmp;
    }
}
