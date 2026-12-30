package dev.tachyoncore.engine.network;

import java.util.Arrays;

/**
 * Quantized Entity Position Delta Coalescer (VMP principle).
 * Tracks quantized 64-bit entity poses in an open-addressing primitive table to skip
 * redundant stationary movement broadcasts without boxing Integer entity IDs.
 */
public final class TrackerDeltaCoalescer {
    private int[] entityIds;
    private long[] poseHashes;
    private int mask;
    private int count;

    public TrackerDeltaCoalescer(int initialCapacity) {
        int cap = Integer.highestOneBit(Math.max(64, initialCapacity - 1)) << 1;
        this.entityIds = new int[cap];
        this.poseHashes = new long[cap];
        Arrays.fill(this.entityIds, Integer.MIN_VALUE);
        this.mask = cap - 1;
    }

    public static long quantizePose(double x, double y, double z, float yRot, float xRot) {
        long qx = Math.round(x * 4096.0) & 0xFFFFFL;
        long qy = Math.round(y * 4096.0) & 0xFFFFL;
        long qz = Math.round(z * 4096.0) & 0xFFFFFL;
        long rot = (((int) (yRot * 256.0f / 360.0f) & 0xFFL) << 4)
            | (((int) (xRot * 256.0f / 360.0f) & 0xFL));
        return (qx << 44) | (qz << 24) | (qy << 8) ^ rot;
    }

    /** Returns true if entity moved/rotated since last recorded pose (packet needed). */
    public boolean hasChangedAndUpdate(int entityId, long poseHash) {
        if (entityId == Integer.MIN_VALUE) {
            return true;
        }
        int slot = mix32(entityId) & mask;
        while (true) {
            int curId = entityIds[slot];
            if (curId == Integer.MIN_VALUE) {
                entityIds[slot] = entityId;
                poseHashes[slot] = poseHash;
                if (++count >= (entityIds.length * 2) / 3) {
                    rehash(entityIds.length << 1);
                }
                return true;
            }
            if (curId == entityId) {
                if (poseHashes[slot] == poseHash) {
                    return false;
                }
                poseHashes[slot] = poseHash;
                return true;
            }
            slot = (slot + 1) & mask;
        }
    }

    private void rehash(int newCap) {
        int[] oldIds = entityIds;
        long[] oldHashes = poseHashes;
        int[] nIds = new int[newCap];
        long[] nHashes = new long[newCap];
        Arrays.fill(nIds, Integer.MIN_VALUE);
        int nMask = newCap - 1;
        for (int i = 0; i < oldIds.length; i++) {
            int id = oldIds[i];
            if (id != Integer.MIN_VALUE) {
                int slot = mix32(id) & nMask;
                while (nIds[slot] != Integer.MIN_VALUE) {
                    slot = (slot + 1) & nMask;
                }
                nIds[slot] = id;
                nHashes[slot] = oldHashes[i];
            }
        }
        entityIds = nIds;
        poseHashes = nHashes;
        mask = nMask;
    }

    private static int mix32(int x) {
        x = ((x >>> 16) ^ x) * 0x45d9f3b;
        x = ((x >>> 16) ^ x) * 0x45d9f3b;
        return (x >>> 16) ^ x;
    }
}
