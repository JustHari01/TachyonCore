package dev.tachyoncore.engine.spatial;

import java.util.Arrays;

/**
 * Conflict-Free Hybrid Spatial Island + 25-Color 5x5 Stride Graph Coloring Partitioner.
 *
 * MATHEMATICAL SAFETY INVARIANT (BL-31):
 * Within ANY single parallel execution wave emitted by this partitioner, EVERY pair of
 * chunks executed concurrently by different worker threads is guaranteed to have a
 * Chebyshev chunk distance >= 5 (>= 64-block / 4-chunk untouched corridor!).
 *
 * A minimum separation of 5 chunks ensures that even a Zombie (FOLLOW_RANGE = 35 + 2 padding = 37b)
 * in Chunk 0 scanning into Chunk 3 NEVER overlaps a mob stepping from Chunk 5 into Chunk 4
 * (Chunk 3 intersect Chunk 4 = empty set — 100% disjoint even when EntitySectionMixin yields to Lithium!):
 *   - Wave 0 (Disjoint Spatial Islands, Folia-style): Complete islands separated by >= 5 chunks
 *     run 100% simultaneously in a single barrier.
 *   - Waves 1..25 (Mega-Island 5x5 Stride Graph Coloring): Dense clusters are partitioned by
 *     `floorMod(cx, 5) * 5 + floorMod(cz, 5)` into up to 25 parallel waves where every chunk of
 *     the same color is >= 5 chunks apart!
 */
public final class SpatialIslandPartitioner {
    public static final int MIN_CHEBYSHEV_SEPARATION = 5;
    public static final int SHORT_RANGE_CHEBYSHEV_SEPARATION = 3;
    private static final int MAX_STRIDE_COLORS = MIN_CHEBYSHEV_SEPARATION * MIN_CHEBYSHEV_SEPARATION; // 25
    private static final int MEGA_ISLAND_ENTITY_THRESHOLD = 96;

    /** Represents a conflict-free parallel execution plan for a single tick. */
    public static final class ExecutionPlan {
        /** Flat entity indices sorted into contiguous task slices. */
        public final int[] entityIndices;
        /** Start offset in entityIndices for each task. */
        public final int[] taskStart;
        /** End (exclusive) offset in entityIndices for each task. */
        public final int[] taskEnd;
        /** Representative chunk coords of each task (for verification & telemetry). */
        public final int[] taskChunkX;
        public final int[] taskChunkZ;
        /** Start task index for each wave. */
        public final int[] waveTaskStart;
        /** End (exclusive) task index for each wave. */
        public final int[] waveTaskEnd;
        public final int waveCount;
        public final int islandCount;

        ExecutionPlan(
            int[] entityIndices,
            int[] taskStart,
            int[] taskEnd,
            int[] taskChunkX,
            int[] taskChunkZ,
            int[] waveTaskStart,
            int[] waveTaskEnd,
            int waveCount,
            int islandCount
        ) {
            this.entityIndices = entityIndices;
            this.taskStart = taskStart;
            this.taskEnd = taskEnd;
            this.taskChunkX = taskChunkX;
            this.taskChunkZ = taskChunkZ;
            this.waveTaskStart = waveTaskStart;
            this.waveTaskEnd = waveTaskEnd;
            this.waveCount = waveCount;
            this.islandCount = islandCount;
        }
    }

    // Reusable zero-allocation open-addressing epoch chunk lookup table (Main-Thread confined)
    private long[] tableKeys = new long[512];
    private int[] tableVals = new int[512];
    private int[] tableEpoch = new int[512];
    private int tableMask = 511;
    private int currentEpoch = 1;

    private int[] chunkXs = new int[256];
    private int[] chunkZs = new int[256];
    private int[] chunkHead = new int[256];
    private int[] chunkCount = new int[256];
    private int[] ufParent = new int[256];
    private int[] entityNext = new int[1024];
    private int calmTicksBelowShrinkThreshold = 0;

    // Optional, main-thread-only, one-entry memo. Never retain an exceptional population spike.
    private static final int MAX_MEMO_ENTITIES = 4096;
    private int[] memoX;
    private int[] memoZ;
    private int memoSeparation = -1;
    private ExecutionPlan memoPristine;
    private ExecutionPlan memoWorking;
    private long memoHits;
    private long memoMisses;

    /**
     * Returns a borrowed plan valid until the next call on this partitioner (default 5-chunk separation).
     */
    public ExecutionPlan partitionMemoized(int[] entityChunkX, int[] entityChunkZ, int count) {
        return partitionMemoized(entityChunkX, entityChunkZ, count, MIN_CHEBYSHEV_SEPARATION);
    }

    /**
     * Returns a borrowed plan valid until the next call on this partitioner for the requested
     * Chebyshev chunk separation ({@code 3} for verified short-range vanilla passives, {@code 5} default).
     * Only use after the preceding wave has joined. The complete ordered pair of coordinate prefixes
     * and {@code minChebyshevSeparation} determine the raw partition.
     */
    public ExecutionPlan partitionMemoized(
        int[] entityChunkX,
        int[] entityChunkZ,
        int count,
        int minChebyshevSeparation
    ) {
        int sep = clampSeparation(minChebyshevSeparation);
        if (count <= 0 || count > MAX_MEMO_ENTITIES) {
            memoX = memoZ = null;
            memoSeparation = -1;
            memoWorking = memoPristine = null;
            if (count > 0) memoMisses++;
            return partition(entityChunkX, entityChunkZ, count, sep);
        }
        if (memoPristine != null && memoSeparation == sep
                && memoPristine.entityIndices.length == count
                && Arrays.equals(memoX, 0, count, entityChunkX, 0, count)
                && Arrays.equals(memoZ, 0, count, entityChunkZ, 0, count)) {
            memoHits++;
            // Hits count as calm ticks too, otherwise a single huge spike can pin scratch forever.
            maybeAutoShrinkScratchBuffers(count);
        } else {
            memoMisses++;
            ExecutionPlan fresh = partition(entityChunkX, entityChunkZ, count, sep);
            if (memoX == null || memoX.length < count) {
                memoX = new int[count];
                memoZ = new int[count];
            }
            System.arraycopy(entityChunkX, 0, memoX, 0, count);
            System.arraycopy(entityChunkZ, 0, memoZ, 0, count);
            memoSeparation = sep;
            memoPristine = fresh;
            if (memoWorking == null || memoWorking.entityIndices.length != count
                    || memoWorking.taskStart.length != fresh.taskStart.length
                    || memoWorking.waveCount != fresh.waveCount || memoWorking.islandCount != fresh.islandCount) {
                int chunks = fresh.taskStart.length;
                memoWorking = new ExecutionPlan(
                    new int[count], new int[chunks], new int[chunks], new int[chunks], new int[chunks],
                    new int[fresh.waveTaskStart.length], new int[fresh.waveTaskEnd.length],
                    fresh.waveCount, fresh.islandCount
                );
            }
        }
        // Never expose the pristine arrays. In particular, retaining last tick's sorted indices
        // would silently change dispatch order for equal Morton keys and in-chunk movement.
        copy(memoPristine.entityIndices, memoWorking.entityIndices);
        copy(memoPristine.taskStart, memoWorking.taskStart);
        copy(memoPristine.taskEnd, memoWorking.taskEnd);
        copy(memoPristine.taskChunkX, memoWorking.taskChunkX);
        copy(memoPristine.taskChunkZ, memoWorking.taskChunkZ);
        copy(memoPristine.waveTaskStart, memoWorking.waveTaskStart);
        copy(memoPristine.waveTaskEnd, memoWorking.waveTaskEnd);
        return memoWorking;
    }

    private static void copy(int[] from, int[] to) {
        System.arraycopy(from, 0, to, 0, from.length);
    }

    public long getPartitionMemoHits() { return memoHits; }
    public long getPartitionMemoMisses() { return memoMisses; }

    /** Reset the measurement window, retaining any warmed plan. Call on the server thread. */
    public void resetPartitionMemoStats() {
        memoHits = 0;
        memoMisses = 0;
    }

    public static long packChunkKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    public static int strideColor4x4(int cx, int cz) {
        return ((cx & 3) << 2) | (cz & 3);
    }

    public static int strideColor5x5(int cx, int cz) {
        return Math.floorMod(cx, MIN_CHEBYSHEV_SEPARATION) * MIN_CHEBYSHEV_SEPARATION
            + Math.floorMod(cz, MIN_CHEBYSHEV_SEPARATION);
    }

    public static int strideColor(int cx, int cz, int separation) {
        return Math.floorMod(cx, separation) * separation + Math.floorMod(cz, separation);
    }

    private static int clampSeparation(int minChebyshevSeparation) {
        return minChebyshevSeparation <= SHORT_RANGE_CHEBYSHEV_SEPARATION
            ? SHORT_RANGE_CHEBYSHEV_SEPARATION
            : MIN_CHEBYSHEV_SEPARATION;
    }

    /**
     * Partitions `count` entities (given their chunk coordinates) into conflict-free parallel waves
     * using default Chebyshev separation 5.
     */
    public ExecutionPlan partition(int[] entityChunkX, int[] entityChunkZ, int count) {
        return partition(entityChunkX, entityChunkZ, count, MIN_CHEBYSHEV_SEPARATION);
    }

    /**
     * Partitions `count` entities (given their chunk coordinates) into conflict-free parallel waves
     * with guaranteed minimum Chebyshev chunk separation ({@code 3} or {@code 5}).
     * Note: Intended for single-threaded invocation on the server main thread right before wave dispatch.
     */
    public ExecutionPlan partition(
        int[] entityChunkX,
        int[] entityChunkZ,
        int count,
        int minChebyshevSeparation
    ) {
        if (count <= 0) {
            return new ExecutionPlan(
                new int[0], new int[0], new int[0], new int[0], new int[0],
                new int[0], new int[0], 0, 0
            );
        }
        final int sep = clampSeparation(minChebyshevSeparation);
        final int haloRadius = sep - 1;
        final int strideColors = sep * sep;

        if (entityNext.length < count) {
            entityNext = new int[Math.max(count, entityNext.length << 1)];
            calmTicksBelowShrinkThreshold = 0;
        } else {
            maybeAutoShrinkScratchBuffers(count);
        }
        resetChunkTable(Math.max(256, count * 2));

        // Step 1: Bucket entities by occupied chunk in O(N) with zero boxing
        int numChunks = 0;
        for (int i = 0; i < count; i++) {
            int cx = entityChunkX[i];
            int cz = entityChunkZ[i];
            long key = packChunkKey(cx, cz);
            int cIdx = lookupOrInsertChunk(key, numChunks);
            if (cIdx == numChunks) {
                ensureChunkCapacity(numChunks + 1);
                chunkXs[numChunks] = cx;
                chunkZs[numChunks] = cz;
                chunkHead[numChunks] = -1;
                chunkCount[numChunks] = 0;
                ufParent[numChunks] = numChunks;
                numChunks++;
            }
            entityNext[i] = chunkHead[cIdx];
            chunkHead[cIdx] = i;
            chunkCount[cIdx]++;
        }

        // Step 2: Union-Find across (2*haloRadius+1)^2 halo to isolate disjoint Spatial Islands
        for (int c = 0; c < numChunks; c++) {
            int cx = chunkXs[c];
            int cz = chunkZs[c];
            for (int dx = -haloRadius; dx <= haloRadius; dx++) {
                for (int dz = -haloRadius; dz <= haloRadius; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    int neighbor = lookupChunk(packChunkKey(cx + dx, cz + dz));
                    if (neighbor >= 0) {
                        ufUnion(c, neighbor);
                    }
                }
            }
        }

        // Step 3: Aggregate per-island chunk counts & entity counts
        int[] islandEntityTotals = new int[numChunks];
        int[] islandChunkTotals = new int[numChunks];
        int[] islandHeadChunk = new int[numChunks];
        int[] nextChunkInIsland = new int[numChunks];
        Arrays.fill(islandHeadChunk, -1);

        int distinctIslands = 0;
        for (int c = 0; c < numChunks; c++) {
            int root = ufFind(c);
            if (islandChunkTotals[root] == 0) {
                distinctIslands++;
            }
            islandChunkTotals[root]++;
            islandEntityTotals[root] += chunkCount[c];
            nextChunkInIsland[c] = islandHeadChunk[root];
            islandHeadChunk[root] = c;
        }

        // Step 4: Build Wave 0 (Disjoint non-mega islands) + Waves 1..strideColors (Mega-island Stride Colors)
        int[] flatEntities = new int[count];
        int[] taskStart = new int[numChunks];
        int[] taskEnd = new int[numChunks];
        int[] taskCx = new int[numChunks];
        int[] taskCz = new int[numChunks];
        int[] waveStart = new int[MAX_STRIDE_COLORS + 1];
        int[] waveEnd = new int[MAX_STRIDE_COLORS + 1];

        int flatCursor = 0;
        int taskCursor = 0;
        int waveCursor = 0;

        int w0Start = taskCursor;
        int[] colorHead = new int[strideColors];
        int[] colorNext = new int[numChunks];
        Arrays.fill(colorHead, -1);

        int dominantThreshold = Math.max(MEGA_ISLAND_ENTITY_THRESHOLD, (count * 35) / 100);

        for (int root = 0; root < numChunks; root++) {
            if (islandChunkTotals[root] == 0) {
                continue;
            }
            boolean isDominantMegaIsland = islandChunkTotals[root] > 1
                && (islandEntityTotals[root] >= dominantThreshold
                    || (distinctIslands < 4 && islandEntityTotals[root] >= MEGA_ISLAND_ENTITY_THRESHOLD));

            if (!isDominantMegaIsland) {
                // Entire disjoint island executes as 1 independent parallel task in Wave 0!
                int tStart = flatCursor;
                int c = islandHeadChunk[root];
                int repCx = chunkXs[c];
                int repCz = chunkZs[c];
                while (c != -1) {
                    int e = chunkHead[c];
                    while (e != -1) {
                        flatEntities[flatCursor++] = e;
                        e = entityNext[e];
                    }
                    c = nextChunkInIsland[c];
                }
                taskStart[taskCursor] = tStart;
                taskEnd[taskCursor] = flatCursor;
                taskCx[taskCursor] = repCx;
                taskCz[taskCursor] = repCz;
                taskCursor++;
            } else {
                // Subdivide mega-island chunks across strideColors (min separation >= sep)
                int c = islandHeadChunk[root];
                while (c != -1) {
                    int color = strideColor(chunkXs[c], chunkZs[c], sep);
                    colorNext[c] = colorHead[color];
                    colorHead[color] = c;
                    c = nextChunkInIsland[c];
                }
            }
        }

        if (taskCursor > w0Start) {
            waveStart[waveCursor] = w0Start;
            waveEnd[waveCursor] = taskCursor;
            waveCursor++;
        }

        // Emit non-empty stride color waves
        for (int color = 0; color < strideColors; color++) {
            int c = colorHead[color];
            if (c == -1) {
                continue;
            }
            int wStart = taskCursor;
            while (c != -1) {
                int tStart = flatCursor;
                int e = chunkHead[c];
                while (e != -1) {
                    flatEntities[flatCursor++] = e;
                    e = entityNext[e];
                }
                taskStart[taskCursor] = tStart;
                taskEnd[taskCursor] = flatCursor;
                taskCx[taskCursor] = chunkXs[c];
                taskCz[taskCursor] = chunkZs[c];
                taskCursor++;
                c = colorNext[c];
            }
            waveStart[waveCursor] = wStart;
            waveEnd[waveCursor] = taskCursor;
            waveCursor++;
        }

        return new ExecutionPlan(
            flatEntities,
            taskStart,
            taskEnd,
            taskCx,
            taskCz,
            waveStart,
            waveEnd,
            waveCursor,
            distinctIslands
        );
    }

    private void resetChunkTable(int minCap) {
        int cap = Integer.highestOneBit(Math.max(64, minCap - 1)) << 1;
        if (tableKeys.length < cap) {
            tableKeys = new long[cap];
            tableVals = new int[cap];
            tableEpoch = new int[cap];
            tableMask = cap - 1;
            currentEpoch = 1;
        } else {
            currentEpoch++;
            if (currentEpoch == Integer.MAX_VALUE) {
                Arrays.fill(tableEpoch, 0);
                currentEpoch = 1;
            }
        }
    }

    private int lookupOrInsertChunk(long key, int nextId) {
        int slot = mix64(key) & tableMask;
        int ep = currentEpoch;
        while (true) {
            if (tableEpoch[slot] != ep) {
                tableEpoch[slot] = ep;
                tableKeys[slot] = key;
                tableVals[slot] = nextId;
                return nextId;
            }
            if (tableKeys[slot] == key) {
                return tableVals[slot];
            }
            slot = (slot + 1) & tableMask;
        }
    }

    private int lookupChunk(long key) {
        int slot = mix64(key) & tableMask;
        int ep = currentEpoch;
        while (tableEpoch[slot] == ep) {
            if (tableKeys[slot] == key) {
                return tableVals[slot];
            }
            slot = (slot + 1) & tableMask;
        }
        return -1;
    }

    private void ensureChunkCapacity(int needed) {
        if (needed <= chunkXs.length) {
            return;
        }
        int newCap = Math.max(needed, chunkXs.length << 1);
        chunkXs = Arrays.copyOf(chunkXs, newCap);
        chunkZs = Arrays.copyOf(chunkZs, newCap);
        chunkHead = Arrays.copyOf(chunkHead, newCap);
        chunkCount = Arrays.copyOf(chunkCount, newCap);
        ufParent = Arrays.copyOf(ufParent, newCap);
    }

    /**
     * Automatically reclaims oversized scratch arrays after 512 calm ticks following temporary entity spikes.
     */
    private void maybeAutoShrinkScratchBuffers(int activeCount) {
        if (entityNext.length > 4096 && activeCount < (entityNext.length >>> 3)) {
            if (++calmTicksBelowShrinkThreshold >= 512) {
                int targetEntities = Math.max(1024, Integer.highestOneBit(Math.max(64, activeCount)) << 2);
                entityNext = new int[targetEntities];
                int targetTable = Math.max(512, targetEntities << 1);
                if (tableKeys.length > targetTable) {
                    tableKeys = new long[targetTable];
                    tableVals = new int[targetTable];
                    tableEpoch = new int[targetTable];
                    tableMask = targetTable - 1;
                    currentEpoch = 1;
                }
                if (chunkXs.length > 1024) {
                    chunkXs = new int[512];
                    chunkZs = new int[512];
                    chunkHead = new int[512];
                    chunkCount = new int[512];
                    ufParent = new int[512];
                }
                calmTicksBelowShrinkThreshold = 0;
            }
        } else {
            calmTicksBelowShrinkThreshold = 0;
        }
    }

    public int getEntityScratchCapacity() {
        return entityNext.length;
    }

    private int ufFind(int x) {
        int root = x;
        while (ufParent[root] != root) {
            root = ufParent[root];
        }
        while (ufParent[x] != root) {
            int next = ufParent[x];
            ufParent[x] = root;
            x = next;
        }
        return root;
    }

    private void ufUnion(int a, int b) {
        int ra = ufFind(a);
        int rb = ufFind(b);
        if (ra != rb) {
            ufParent[rb] = ra;
        }
    }

    private static int mix64(long z) {
        z = (z ^ (z >>> 33)) * 0xFF51AFD7ED558CCDL;
        z = (z ^ (z >>> 33)) * 0xC4CEB9FE1A85EC53L;
        return (int) (z ^ (z >>> 33));
    }
}
