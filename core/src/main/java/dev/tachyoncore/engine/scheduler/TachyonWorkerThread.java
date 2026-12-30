package dev.tachyoncore.engine.scheduler;

import dev.tachyoncore.engine.spatial.DeferredMutationJournal;

/**
 * Specialized worker thread carrying direct-field scratchpads (0ns direct field reads
 * instead of ThreadLocalMap hashing):
 * 1. 4-way tick-stamped loaded chunk reference cache (dimension + chunkPos -> LevelChunk).
 * 2. Contention-free Xoroshiro128++ PRNG (eliminates LegacyRandomSource AtomicLong contention).
 * 3. Per-worker DeferredMutationJournal for deterministic main-thread wave replay.
 */
public final class TachyonWorkerThread extends Thread {
    private static final int CHUNK_CACHE_SLOTS = 4;
    private static final int CHUNK_CACHE_MASK = CHUNK_CACHE_SLOTS - 1;

    private final int workerIndex;
    private final long[] chunkKeys = new long[CHUNK_CACHE_SLOTS];
    private final int[] chunkDims = new int[CHUNK_CACHE_SLOTS];
    private final long[] chunkEpochs = new long[CHUNK_CACHE_SLOTS];
    private final Object[] chunkRefs = new Object[CHUNK_CACHE_SLOTS];

    private long rngS0;
    private long rngS1;

    private final DeferredMutationJournal journal = new DeferredMutationJournal();

    public TachyonWorkerThread(Runnable target, String name, int workerIndex) {
        super(target, name);
        this.workerIndex = workerIndex;
        setDaemon(true);
        long seed = splitMix64(System.nanoTime() ^ ((long) workerIndex * 0x9E3779B97F4A7C15L));
        this.rngS0 = seed;
        this.rngS1 = splitMix64(seed + 0xBF58476D1CE4E5B9L);
    }

    public int getWorkerIndex() {
        return workerIndex;
    }

    public DeferredMutationJournal getJournal() {
        return journal;
    }

    public Object lookupChunk(int dimHash, long chunkPosLong, long currentEpoch) {
        int slot = ((int) (chunkPosLong ^ (chunkPosLong >>> 32) ^ dimHash)) & CHUNK_CACHE_MASK;
        if (chunkEpochs[slot] == currentEpoch
            && chunkKeys[slot] == chunkPosLong
            && chunkDims[slot] == dimHash) {
            return chunkRefs[slot];
        }
        return null;
    }

    public void storeChunk(int dimHash, long chunkPosLong, long currentEpoch, Object chunk) {
        int slot = ((int) (chunkPosLong ^ (chunkPosLong >>> 32) ^ dimHash)) & CHUNK_CACHE_MASK;
        chunkKeys[slot] = chunkPosLong;
        chunkDims[slot] = dimHash;
        chunkEpochs[slot] = currentEpoch;
        chunkRefs[slot] = chunk;
    }

    public void clearChunkCache() {
        for (int i = 0; i < CHUNK_CACHE_SLOTS; i++) {
            chunkEpochs[i] = 0L;
            chunkRefs[i] = null;
        }
    }

    /** Xoroshiro128++ ultra-fast contention-free worker PRNG. */
    public long nextRandomLong() {
        long s0 = rngS0;
        long s1 = rngS1;
        long result = Long.rotateLeft(s0 + s1, 17) + s0;
        s1 ^= s0;
        rngS0 = Long.rotateLeft(s0, 49) ^ s1 ^ (s1 << 21);
        rngS1 = Long.rotateLeft(s1, 28);
        return result;
    }

    public int nextRandomBits(int bits) {
        return (int) (nextRandomLong() >>> (64 - bits));
    }

    private static long splitMix64(long x) {
        long z = x + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
