package dev.tachyoncore.engine.chunk;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Memory-Budgeted Striped Region Chunk I/O Cache with Rust SSE4.2 CRC32C Fingerprinting +
 * Byte-for-Byte Equality Verification (`Arrays.equals`).
 *
 * Crash-consistent protocol for RegionFileMixin:
 *  - At RegionFile.write HEAD: check `matchesExactCached(...)` ONLY when `RegionFile.hasChunk(pos)` is true.
 *  - At RegionFile.write RETURN (after FileChannel.write succeeded without IOException): call `storeCommitted(...)`.
 *  - On RegionFile.clear / close: call `invalidate(...)` / `invalidateRegion(...)`.
 */
public final class AsyncRegionIoCache {
    private static final int STRIPES = 16;
    private static final int STRIPE_MASK = STRIPES - 1;
    private static final long HASH_SEED = 0x517CC1B727220A95L;

    private static volatile AsyncRegionIoCache GLOBAL;

    private static final class CacheEntry {
        final int regionId;
        final Object token;
        final byte[] payload;
        final long contentHash;

        CacheEntry(int regionId, Object token, byte[] payload, long contentHash) {
            this.regionId = regionId;
            this.token = token;
            this.payload = payload;
            this.contentHash = contentHash;
        }
    }

    private final long maxBytesPerStripe;
    private final ReentrantReadWriteLock[] locks = new ReentrantReadWriteLock[STRIPES];
    @SuppressWarnings("unchecked")
    private final LinkedHashMap<Long, CacheEntry>[] maps = new LinkedHashMap[STRIPES];
    private final long[] stripeBytes = new long[STRIPES];

    private final AtomicLong totalBytes = new AtomicLong(0);
    private final AtomicLong hits = new AtomicLong(0);
    private final AtomicLong misses = new AtomicLong(0);
    private final AtomicLong skippedUnchangedWrites = new AtomicLong(0);

    public AsyncRegionIoCache(long maxTotalBytes) {
        this.maxBytesPerStripe = Math.max(64 * 1024L, maxTotalBytes / STRIPES);
        for (int i = 0; i < STRIPES; i++) {
            locks[i] = new ReentrantReadWriteLock();
            maps[i] = new LinkedHashMap<>(64, 0.75f, true);
        }
    }

    public static AsyncRegionIoCache get() {
        AsyncRegionIoCache inst = GLOBAL;
        if (inst == null) {
            synchronized (AsyncRegionIoCache.class) {
                inst = GLOBAL;
                if (inst == null) {
                    long budgetBytes = Math.max(8L, TachyonConfig.get().regionCacheBudgetMb) * 1024L * 1024L;
                    inst = new AsyncRegionIoCache(budgetBytes);
                    GLOBAL = inst;
                }
            }
        }
        return inst;
    }

    private static long keyOf(int dimHash, long chunkPosLong) {
        return chunkPosLong ^ (((long) dimHash) * 0x9E3779B97F4A7C15L);
    }

    public byte[] get(int dimHash, long chunkPosLong) {
        long key = keyOf(dimHash, chunkPosLong);
        int stripe = ((int) (key ^ (key >>> 32))) & STRIPE_MASK;
        // Access-order LinkedHashMap.get mutates the LRU chain.
        ReentrantReadWriteLock.WriteLock rl = locks[stripe].writeLock();
        rl.lock();
        try {
            CacheEntry e = maps[stripe].get(key);
            if (e != null && e.regionId == dimHash && e.token == null) {
                hits.incrementAndGet();
                return e.payload.clone();
            }
            misses.incrementAndGet();
            return null;
        } finally {
            rl.unlock();
        }
    }

    /**
     * Returns true ONLY if an identical committed payload (matching regionId, hardware CRC32C,
     * exact length, AND byte-for-byte Arrays.equals) is already on disk for this chunk.
     */
    public boolean matchesExactCached(int regionId, long chunkPosLong, byte[] buf, int offset, int len) {
        return matchesExactCached(regionId, null, chunkPosLong, buf, offset, len);
    }

    /** File instances supply a unique, fieldless token. A hash collision may evict, never deduplicate. */
    public boolean matchesExactCached(int regionId, Object token, long chunkPosLong, byte[] buf, int offset, int len) {
        if (buf == null || len <= 0 || offset < 0 || offset > buf.length - len) {
            return false;
        }
        long hash = SimdKernel.fastHash64(buf, offset, len, HASH_SEED);
        long key = keyOf(regionId, chunkPosLong);
        int stripe = ((int) (key ^ (key >>> 32))) & STRIPE_MASK;
        // Access-order LinkedHashMap.get mutates the LRU chain.
        ReentrantReadWriteLock.WriteLock rl = locks[stripe].writeLock();
        rl.lock();
        try {
            CacheEntry prev = maps[stripe].get(key);
            if (prev != null
                && prev.regionId == regionId
                && prev.token == token
                && prev.contentHash == hash
                && prev.payload.length == len
                && Arrays.equals(prev.payload, 0, len, buf, offset, offset + len)) {
                hits.incrementAndGet();
                skippedUnchangedWrites.incrementAndGet();
                return true;
            }
            misses.incrementAndGet();
            return false;
        } finally {
            rl.unlock();
        }
    }

    /**
     * Crash-consistent commit hook: stores a clean copy ONLY after RegionFile.write succeeds on disk.
     */
    public void storeCommitted(int regionId, long chunkPosLong, byte[] buf, int offset, int len) {
        storeCommitted(regionId, null, chunkPosLong, buf, offset, len);
    }

    /** File instances supply a unique, fieldless token. A hash collision may evict, never deduplicate. */
    public void storeCommitted(int regionId, Object token, long chunkPosLong, byte[] buf, int offset, int len) {
        if (buf == null || len <= 0 || offset < 0 || offset > buf.length - len) {
            return;
        }
        byte[] copy = Arrays.copyOfRange(buf, offset, offset + len);
        long hash = SimdKernel.fastHash64(copy, 0, len, HASH_SEED);
        long key = keyOf(regionId, chunkPosLong);
        int stripe = ((int) (key ^ (key >>> 32))) & STRIPE_MASK;

        ReentrantReadWriteLock.WriteLock wl = locks[stripe].writeLock();
        wl.lock();
        try {
            LinkedHashMap<Long, CacheEntry> map = maps[stripe];
            CacheEntry prev = map.put(key, new CacheEntry(regionId, token, copy, hash));
            if (prev != null) {
                stripeBytes[stripe] -= prev.payload.length;
                totalBytes.addAndGet(-prev.payload.length);
            }
            stripeBytes[stripe] += len;
            totalBytes.addAndGet(len);
            evictIfOverBudget(stripe, map);
        } finally {
            wl.unlock();
        }
    }

    /**
     * Legacy convenience API: stores chunk payload and returns false if byte-identical payload
     * was already cached.
     */
    public boolean putAndCheckChanged(int dimHash, long chunkPosLong, byte[] payload) {
        if (payload == null) {
            return true;
        }
        long hash = SimdKernel.fastHash64(payload, 0, payload.length, HASH_SEED);
        long key = keyOf(dimHash, chunkPosLong);
        int stripe = ((int) (key ^ (key >>> 32))) & STRIPE_MASK;

        ReentrantReadWriteLock.WriteLock wl = locks[stripe].writeLock();
        wl.lock();
        try {
            LinkedHashMap<Long, CacheEntry> map = maps[stripe];
            CacheEntry prev = map.get(key);
            if (prev != null
                && prev.regionId == dimHash
                && prev.token == null
                && prev.contentHash == hash
                && prev.payload.length == payload.length
                && Arrays.equals(prev.payload, payload)) {
                skippedUnchangedWrites.incrementAndGet();
                return false;
            }
            if (prev != null) {
                stripeBytes[stripe] -= prev.payload.length;
                totalBytes.addAndGet(-prev.payload.length);
            }
            map.put(key, new CacheEntry(dimHash, null, payload.clone(), hash));
            stripeBytes[stripe] += payload.length;
            totalBytes.addAndGet(payload.length);
            evictIfOverBudget(stripe, map);
            return true;
        } finally {
            wl.unlock();
        }
    }

    private void evictIfOverBudget(int stripe, LinkedHashMap<Long, CacheEntry> map) {
        if (stripeBytes[stripe] > maxBytesPerStripe) {
            Iterator<Map.Entry<Long, CacheEntry>> it = map.entrySet().iterator();
            while (it.hasNext() && stripeBytes[stripe] > maxBytesPerStripe) {
                Map.Entry<Long, CacheEntry> oldest = it.next();
                long len = oldest.getValue().payload.length;
                stripeBytes[stripe] -= len;
                totalBytes.addAndGet(-len);
                it.remove();
            }
        }
    }

    public void invalidate(int regionId, long chunkPosLong) {
        long key = keyOf(regionId, chunkPosLong);
        int stripe = ((int) (key ^ (key >>> 32))) & STRIPE_MASK;
        ReentrantReadWriteLock.WriteLock wl = locks[stripe].writeLock();
        wl.lock();
        try {
            CacheEntry prev = maps[stripe].remove(key);
            if (prev != null) {
                stripeBytes[stripe] -= prev.payload.length;
                totalBytes.addAndGet(-prev.payload.length);
            }
        } finally {
            wl.unlock();
        }
    }

    public void invalidateRegion(int regionId) {
        for (int s = 0; s < STRIPES; s++) {
            ReentrantReadWriteLock.WriteLock wl = locks[s].writeLock();
            wl.lock();
            try {
                Iterator<Map.Entry<Long, CacheEntry>> it = maps[s].entrySet().iterator();
                while (it.hasNext()) {
                    CacheEntry e = it.next().getValue();
                    if (e.regionId == regionId) {
                        stripeBytes[s] -= e.payload.length;
                        totalBytes.addAndGet(-e.payload.length);
                        it.remove();
                    }
                }
            } finally {
                wl.unlock();
            }
        }
    }

    public void trimHalf() {
        for (int s = 0; s < STRIPES; s++) {
            ReentrantReadWriteLock.WriteLock wl = locks[s].writeLock();
            wl.lock();
            try {
                long target = stripeBytes[s] / 2;
                Iterator<Map.Entry<Long, CacheEntry>> it = maps[s].entrySet().iterator();
                while (it.hasNext() && stripeBytes[s] > target) {
                    long len = it.next().getValue().payload.length;
                    stripeBytes[s] -= len;
                    totalBytes.addAndGet(-len);
                    it.remove();
                }
            } finally {
                wl.unlock();
            }
        }
    }

    public long getTotalBytes() {
        return totalBytes.get();
    }

    public long getHits() {
        return hits.get();
    }

    public long getMisses() {
        return misses.get();
    }

    public long getSkippedUnchangedWrites() {
        return skippedUnchangedWrites.get();
    }
}
