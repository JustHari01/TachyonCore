package dev.tachyoncore.engine.spatial;

import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import java.util.Arrays;

/**
 * Structure-of-Arrays (SoA) Contiguous Cache-Aligned SIMD AABB Sweep-and-Prune Broadphase Engine.
 * Eliminates O(N^2) object pointer-chasing in mob farms, cow crushers, and villager halls by
 * packing bounding boxes into contiguous float arrays, sorting by minX, and dispatching to
 * Tier-1 Rust AVX2 8-wide `_mm256_cmp_ps` (or Tier-2/3 JVM Superword).
 */
public final class SoaAabbCollisionEngine {
    private float[] minX;
    private float[] minY;
    private float[] minZ;
    private float[] maxX;
    private float[] maxY;
    private float[] maxZ;
    private int[] origIndex;
    private int[] sortOrder;

    // Sorted contiguous output buffers for zero-gather AVX2 vector loads
    private float[] sMinX;
    private float[] sMinY;
    private float[] sMinZ;
    private float[] sMaxX;
    private float[] sMaxY;
    private float[] sMaxZ;
    private int[] sOrigIndex;

    private int[] outPairs;
    private int count = 0;

    public SoaAabbCollisionEngine(int initialCapacity) {
        int cap = Math.max(64, initialCapacity);
        allocate(cap);
        this.outPairs = new int[cap * 16];
    }

    private void allocate(int cap) {
        this.minX = new float[cap];
        this.minY = new float[cap];
        this.minZ = new float[cap];
        this.maxX = new float[cap];
        this.maxY = new float[cap];
        this.maxZ = new float[cap];
        this.origIndex = new int[cap];
        this.sortOrder = new int[cap];

        this.sMinX = new float[cap];
        this.sMinY = new float[cap];
        this.sMinZ = new float[cap];
        this.sMaxX = new float[cap];
        this.sMaxY = new float[cap];
        this.sMaxZ = new float[cap];
        this.sOrigIndex = new int[cap];
    }

    private void ensureCapacity(int needed) {
        if (needed <= minX.length) {
            return;
        }
        int cap = Math.max(needed, minX.length << 1);
        minX = Arrays.copyOf(minX, cap);
        minY = Arrays.copyOf(minY, cap);
        minZ = Arrays.copyOf(minZ, cap);
        maxX = Arrays.copyOf(maxX, cap);
        maxY = Arrays.copyOf(maxY, cap);
        maxZ = Arrays.copyOf(maxZ, cap);
        origIndex = Arrays.copyOf(origIndex, cap);
        sortOrder = Arrays.copyOf(sortOrder, cap);

        sMinX = new float[cap];
        sMinY = new float[cap];
        sMinZ = new float[cap];
        sMaxX = new float[cap];
        sMaxY = new float[cap];
        sMaxZ = new float[cap];
        sOrigIndex = new int[cap];
    }

    public void clear() {
        count = 0;
    }

    public void addBox(int entityIdx, float x0, float y0, float z0, float x1, float y1, float z1) {
        int i = count;
        ensureCapacity(i + 1);
        minX[i] = x0;
        minY[i] = y0;
        minZ[i] = z0;
        maxX[i] = x1;
        maxY[i] = y1;
        maxZ[i] = z1;
        origIndex[i] = entityIdx;
        sortOrder[i] = i;
        count = i + 1;
    }

    public int count() {
        return count;
    }

    public int[] getPairBuffer() {
        return outPairs;
    }

    /**
     * Executes Sweep-and-Prune SIMD broadphase, returning number of colliding pairs written
     * into `getPairBuffer()` as `(outPairs[2*k], outPairs[2*k+1])`.
     */
    public int computeCollisionPairs(int maxPairsPerEntity) {
        int n = count;
        if (n <= 1) {
            return 0;
        }
        int maxTotalPairs = Math.max(n * Math.min(maxPairsPerEntity, 32), 256);
        if (outPairs.length < maxTotalPairs * 2) {
            outPairs = new int[maxTotalPairs * 2];
        }

        // Sort index permutation by ascending minX
        sortByMinX(sortOrder, minX, 0, n - 1);

        // Permute into linear contiguous SoA arrays for aligned sequential AVX2 loads
        for (int i = 0; i < n; i++) {
            int src = sortOrder[i];
            sMinX[i] = minX[src];
            sMinY[i] = minY[src];
            sMinZ[i] = minZ[src];
            sMaxX[i] = maxX[src];
            sMaxY[i] = maxY[src];
            sMaxZ[i] = maxZ[src];
            sOrigIndex[i] = origIndex[src];
        }

        return SimdKernel.batchAabbBroadphase(
            sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ, sOrigIndex,
            n, maxPairsPerEntity, outPairs, maxTotalPairs
        );
    }

    private static void sortByMinX(int[] idx, float[] keys, int low, int high) {
        while (low < high) {
            if (high - low < 24) {
                for (int i = low + 1; i <= high; i++) {
                    int cur = idx[i];
                    float curKey = keys[cur];
                    int j = i - 1;
                    while (j >= low && keys[idx[j]] > curKey) {
                        idx[j + 1] = idx[j];
                        j--;
                    }
                    idx[j + 1] = cur;
                }
                return;
            }
            int mid = (low + high) >>> 1;
            float pivot = keys[idx[mid]];
            int t = idx[mid]; idx[mid] = idx[high]; idx[high] = t;
            int i = low;
            for (int j = low; j < high; j++) {
                if (keys[idx[j]] < pivot) {
                    int s = idx[i]; idx[i] = idx[j]; idx[j] = s;
                    i++;
                }
            }
            int s = idx[i]; idx[i] = idx[high]; idx[high] = s;
            if (i - low < high - i) {
                sortByMinX(idx, keys, low, i - 1);
                low = i + 1;
            } else {
                sortByMinX(idx, keys, i + 1, high);
                high = i - 1;
            }
        }
    }
}
