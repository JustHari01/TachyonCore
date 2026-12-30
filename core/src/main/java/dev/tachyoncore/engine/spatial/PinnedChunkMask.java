package dev.tachyoncore.engine.spatial;

import java.util.Arrays;

/**
 * Zero-Allocation Open-Addressing Chunk Mask marking 3x3 chunk halos around main-thread-pinned
 * pushable entities ({@code BL-14}, {@code BL-31}).
 */
public final class PinnedChunkMask {
    private long[] keys = new long[128];
    private int[] stamps = new int[128];
    private int mask = 127;
    private int size = 0;
    private int epoch = 1;

    public void reset() {
        size = 0;
        if (++epoch == 0) {
            Arrays.fill(stamps, 0);
            epoch = 1;
        }
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public int size() {
        return size;
    }

    public void mark3x3(int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                add(SpatialIslandPartitioner.packChunkKey(cx + dx, cz + dz));
            }
        }
    }

    private void add(long key) {
        if ((size + 1) * 2 >= keys.length) {
            rehash(keys.length << 1);
        }
        int idx = mix(key) & mask;
        while (stamps[idx] == epoch) {
            if (keys[idx] == key) {
                return;
            }
            idx = (idx + 1) & mask;
        }
        keys[idx] = key;
        stamps[idx] = epoch;
        size++;
    }

    public boolean contains(int cx, int cz) {
        if (size == 0) {
            return false;
        }
        long key = SpatialIslandPartitioner.packChunkKey(cx, cz);
        int idx = mix(key) & mask;
        while (stamps[idx] == epoch) {
            if (keys[idx] == key) {
                return true;
            }
            idx = (idx + 1) & mask;
        }
        return false;
    }

    private void rehash(int newCap) {
        long[] oldKeys = this.keys;
        int[] oldStamps = this.stamps;
        int oldEpoch = this.epoch;
        this.keys = new long[newCap];
        this.stamps = new int[newCap];
        this.mask = newCap - 1;
        this.epoch = 1;
        this.size = 0;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldStamps[i] == oldEpoch) {
                add(oldKeys[i]);
            }
        }
    }

    private static int mix(long z) {
        z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
        return (int) (z ^ (z >>> 33));
    }
}
