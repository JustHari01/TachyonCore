package dev.tachyoncore.engine.client;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lock-free 1-bit-per-block client section opacity cache (512 bytes per 16x16x16 chunk section).
 * Key encoding and hash mixing match {@code native-rust/src/client_fps.rs} bit-for-bit so Native
 * Rust AVX2 / 3D Amanatides-Woo DDA kernels read the flat arrays with zero copies or locks.
 */
public final class SectionOpacityBitCache {
    public static final long EMPTY_SECTION_KEY = Long.MAX_VALUE;
    private static final int DEFAULT_CAPACITY = 2048; // power-of-two; ~1 MiB total for 2048 sections
    private static final int MAX_PROBE = 24;

    private final int capacity;
    private final int tableMask;
    private final long[] keys;
    private final long[] bitWords;
    private final int[] secX;
    private final int[] secY;
    private final int[] secZ;
    private int populatedCount = 0;

    private volatile int anchorSx = 0;
    private volatile int anchorSy = 4;
    private volatile int anchorSz = 0;
    private final AtomicLong mutationGeneration = new AtomicLong(1L);

    public SectionOpacityBitCache() {
        this(DEFAULT_CAPACITY);
    }

    public SectionOpacityBitCache(int powerOfTwoCapacity) {
        int cap = Integer.highestOneBit(Math.max(64, powerOfTwoCapacity));
        if (cap < powerOfTwoCapacity) {
            cap <<= 1;
        }
        this.capacity = cap;
        this.tableMask = cap - 1;
        this.keys = new long[cap];
        this.bitWords = new long[cap * 64];
        this.secX = new int[cap];
        this.secY = new int[cap];
        this.secZ = new int[cap];
        Arrays.fill(this.keys, EMPTY_SECTION_KEY);
    }

    public static long packSectionKey(int sx, int sy, int sz) {
        return (((sx & 0x3F_FFFFL) << 42)
            | ((sz & 0x3F_FFFFL) << 20)
            | (sy & 0xF_FFFFL));
    }

    public static int mixSectionKey(long key) {
        long x = key * 0x9E37_79B9_7F4A_7C15L;
        x ^= (x >>> 32);
        return (int) x;
    }

    public void setCameraAnchorBlock(int bx, int by, int bz) {
        this.anchorSx = bx >> 4;
        this.anchorSy = by >> 4;
        this.anchorSz = bz >> 4;
    }

    public long getMutationGeneration() {
        return mutationGeneration.get();
    }

    public int getTableMask() {
        return tableMask;
    }

    public long[] getKeysArray() {
        return keys;
    }

    public long[] getBitWordsArray() {
        return bitWords;
    }

    public int getPopulatedCount() {
        return populatedCount;
    }

    public void clear() {
        Arrays.fill(keys, EMPTY_SECTION_KEY);
        Arrays.fill(bitWords, 0L);
        populatedCount = 0;
        mutationGeneration.incrementAndGet();
    }

    /**
     * Inserts or replaces the 64-word (4096-bit) full-opaque-cube bitmask for section (sx, sy, sz).
     * Must be invoked on the client render/main thread; readers observe monotonic word writes.
     */
    public boolean putSectionBits(int sx, int sy, int sz, long[] words64) {
        if (words64 == null || words64.length < 64) {
            return false;
        }
        long key = packSectionKey(sx, sy, sz);
        if (key == EMPTY_SECTION_KEY) {
            return false;
        }
        if (populatedCount >= (capacity * 5) / 8) {
            evictDistantSections();
        }
        int idx = mixSectionKey(key) & tableMask;
        for (int probe = 0; probe < MAX_PROBE; probe++) {
            long existing = keys[idx];
            if (existing == key || existing == EMPTY_SECTION_KEY) {
                int base = idx << 6;
                System.arraycopy(words64, 0, bitWords, base, 64);
                secX[idx] = sx;
                secY[idx] = sy;
                secZ[idx] = sz;
                if (existing == EMPTY_SECTION_KEY) {
                    keys[idx] = key;
                    populatedCount++;
                }
                mutationGeneration.incrementAndGet();
                return true;
            }
            idx = (idx + 1) & tableMask;
        }
        return false;
    }

    public boolean hasSection(int sx, int sy, int sz) {
        return findSlot(packSectionKey(sx, sy, sz)) >= 0;
    }

    /**
     * Updates a single block's opacity bit in O(1) when a block breaks, places, or a door toggles.
     */
    public void updateBlockOpacity(int bx, int by, int bz, boolean fullOpaque) {
        int slot = findSlot(packSectionKey(bx >> 4, by >> 4, bz >> 4));
        if (slot < 0) {
            return;
        }
        int bitIdx = ((by & 15) << 8) | ((bz & 15) << 4) | (bx & 15);
        int wordIdx = (slot << 6) + (bitIdx >>> 6);
        long mask = 1L << (bitIdx & 63);
        long prev = bitWords[wordIdx];
        long next = fullOpaque ? (prev | mask) : (prev & ~mask);
        if (next != prev) {
            bitWords[wordIdx] = next;
            mutationGeneration.incrementAndGet();
        }
    }

    /**
     * O(1) block opacity lookup usable for both occlusion verification and fast particle collision.
     */
    public boolean isBlockOpaque(int bx, int by, int bz) {
        int slot = findSlot(packSectionKey(bx >> 4, by >> 4, bz >> 4));
        if (slot < 0) {
            return false;
        }
        int bitIdx = ((by & 15) << 8) | ((bz & 15) << 4) | (bx & 15);
        return ((bitWords[(slot << 6) + (bitIdx >>> 6)] >>> (bitIdx & 63)) & 1L) != 0L;
    }

    private int findSlot(long key) {
        int idx = mixSectionKey(key) & tableMask;
        for (int probe = 0; probe < MAX_PROBE; probe++) {
            long k = keys[idx];
            if (k == key) {
                return idx;
            }
            if (k == EMPTY_SECTION_KEY) {
                return -1;
            }
            idx = (idx + 1) & tableMask;
        }
        return -1;
    }

    private void evictDistantSections() {
        int ax = this.anchorSx;
        int ay = this.anchorSy;
        int az = this.anchorSz;
        long[] keepKeys = new long[capacity];
        long[] keepBits = new long[capacity * 64];
        int[] keepSx = new int[capacity];
        int[] keepSy = new int[capacity];
        int[] keepSz = new int[capacity];
        Arrays.fill(keepKeys, EMPTY_SECTION_KEY);
        int kept = 0;

        for (int i = 0; i < capacity; i++) {
            long k = keys[i];
            if (k == EMPTY_SECTION_KEY) {
                continue;
            }
            int dx = Math.abs(secX[i] - ax);
            int dy = Math.abs(secY[i] - ay);
            int dz = Math.abs(secZ[i] - az);
            if (dx <= 8 && dz <= 8 && dy <= 6) {
                int dst = mixSectionKey(k) & tableMask;
                for (int probe = 0; probe < MAX_PROBE; probe++) {
                    if (keepKeys[dst] == EMPTY_SECTION_KEY) {
                        keepKeys[dst] = k;
                        keepSx[dst] = secX[i];
                        keepSy[dst] = secY[i];
                        keepSz[dst] = secZ[i];
                        System.arraycopy(bitWords, i << 6, keepBits, dst << 6, 64);
                        kept++;
                        break;
                    }
                    dst = (dst + 1) & tableMask;
                }
            }
        }
        System.arraycopy(keepKeys, 0, keys, 0, capacity);
        System.arraycopy(keepBits, 0, bitWords, 0, capacity * 64);
        System.arraycopy(keepSx, 0, secX, 0, capacity);
        System.arraycopy(keepSy, 0, secY, 0, capacity);
        System.arraycopy(keepSz, 0, secZ, 0, capacity);
        populatedCount = kept;
        mutationGeneration.incrementAndGet();
    }
}
