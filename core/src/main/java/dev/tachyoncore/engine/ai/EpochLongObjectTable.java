package dev.tachyoncore.engine.ai;

import java.util.Arrays;

/**
 * Sparse-Set / Epoch-Stamped 64-bit Open-Addressing Primitive Pathfinding Node Cache.
 * Eliminates three vanilla NodeEvaluator bottlenecks simultaneously:
 *  1. 32-bit Node.createHash(x, y, z) coordinate collisions -> 64-bit packed key (26b X, 26b Z, 12b Y).
 *  2. Capturing lambda allocation on every computeIfAbsent() call -> zero-allocation lookup.
 *  3. O(capacity) Arrays.fill() on prepare() -> O(1) 1-cycle `currentEpoch++` clear!
 */
public final class EpochLongObjectTable<V> {
    @FunctionalInterface
    public interface NodeCreator<V> {
        V create(int x, int y, int z);
    }

    private long[] keys;
    private Object[] values;
    private int[] epochs;
    private int mask;
    private int size;
    private int resizeThreshold;
    private int currentEpoch = 1;

    public EpochLongObjectTable(int initialCapacity) {
        int cap = Integer.highestOneBit(Math.max(32, initialCapacity - 1)) << 1;
        this.keys = new long[cap];
        this.values = new Object[cap];
        this.epochs = new int[cap];
        this.mask = cap - 1;
        this.resizeThreshold = (cap * 2) / 3;
    }

    /** Collision-free 64-bit packing for Minecraft world coordinates (X/Z: +/-33M, Y: -2048..2047). */
    public static long packBlockPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
            | (((long) z & 0x3FFFFFFL) << 12)
            | ((long) y & 0xFFFL);
    }

    /** O(1) instant clear: simply advances epoch counter without zeroing arrays. */
    public void resetEpoch() {
        size = 0;
        currentEpoch++;
        if (currentEpoch == Integer.MAX_VALUE) {
            Arrays.fill(epochs, 0);
            Arrays.fill(values, null);
            currentEpoch = 1;
        }
    }

    @SuppressWarnings("unchecked")
    public V getOrCreate(int x, int y, int z, NodeCreator<V> creator) {
        long key = packBlockPos(x, y, z);
        int ep = currentEpoch;
        int m = mask;
        int slot = mix64(key) & m;

        while (true) {
            int slotEp = epochs[slot];
            if (slotEp != ep) {
                // Epoch miss -> allocate fresh node into slot without touching other entries
                V created = creator.create(x, y, z);
                epochs[slot] = ep;
                keys[slot] = key;
                values[slot] = created;
                if (++size >= resizeThreshold) {
                    rehash(keys.length << 1);
                }
                return created;
            }
            if (keys[slot] == key) {
                return (V) values[slot];
            }
            slot = (slot + 1) & m;
        }
    }

    @SuppressWarnings("unchecked")
    public V get(int x, int y, int z) {
        long key = packBlockPos(x, y, z);
        int ep = currentEpoch;
        int m = mask;
        int slot = mix64(key) & m;
        while (epochs[slot] == ep) {
            if (keys[slot] == key) {
                return (V) values[slot];
            }
            slot = (slot + 1) & m;
        }
        return null;
    }

    public int size() {
        return size;
    }

    private void rehash(int newCap) {
        long[] oldKeys = this.keys;
        Object[] oldVals = this.values;
        int[] oldEpochs = this.epochs;
        int ep = this.currentEpoch;

        long[] nKeys = new long[newCap];
        Object[] nVals = new Object[newCap];
        int[] nEpochs = new int[newCap];
        int nMask = newCap - 1;

        for (int i = 0; i < oldKeys.length; i++) {
            if (oldEpochs[i] == ep) {
                long k = oldKeys[i];
                int slot = mix64(k) & nMask;
                while (nEpochs[slot] == ep) {
                    slot = (slot + 1) & nMask;
                }
                nKeys[slot] = k;
                nVals[slot] = oldVals[i];
                nEpochs[slot] = ep;
            }
        }

        this.keys = nKeys;
        this.values = nVals;
        this.epochs = nEpochs;
        this.mask = nMask;
        this.resizeThreshold = (newCap * 2) / 3;
    }

    private static int mix64(long z) {
        z = (z ^ (z >>> 33)) * 0xFF51AFD7ED558CCDL;
        z = (z ^ (z >>> 33)) * 0xC4CEB9FE1A85EC53L;
        return (int) (z ^ (z >>> 33));
    }
}
