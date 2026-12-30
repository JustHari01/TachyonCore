package dev.tachyoncore.mc;

import java.util.Arrays;
import java.util.List;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * 64-Cell ({@code 8x8}, {@code 2x2}-block) Incremental Ascending-Bitset Entity Spatial Broadphase
 * ({@code BL-73}, Main-Thread Only, active in BOTH Standalone AND {@code +Lithium}).
 *
 * <p>Guarantees:
 * <ul>
 *   <li><b>100% Exact Encounter Order</b>: iterates bitset words {@code w = 0..wordCount-1} and
 *       bits via {@link Long#numberOfTrailingZeros(long)}, visiting indices strictly ascending
 *       {@code 0, 1, ..., N-1} identically to Vanilla {@code allInstances} iteration.</li>
 *   <li><b>0% False Negatives</b>: clamped monotone cell mapping {@code clamp((floor(x)-origin)>>1, 0, 7)}
 *       ensures any two intersecting AABBs in {@code R^2} always share at least one cell in {@code [0..7]x[0..7]}.</li>
 *   <li><b>O(1) Incremental Updates</b>: {@code Entity.setBoundingBox} updates the flat L1-cached
 *       {@code double[6]} coords and 64-bit cell mask in place without rebuilding the section.</li>
 * </ul>
 */
public final class TachyonSectionPushGrid {
    private static final int CELL_COUNT = 64;
    private static final Entity[] EMPTY_ENTITIES = new Entity[0];
    private static final double[] EMPTY_COORDS = new double[0];
    private static final long[] EMPTY_LONGS = new long[0];

    private boolean valid;
    private boolean querying;
    private int originX;
    private int originZ;
    private int count;
    private int wordCount;
    private Entity[] entities = EMPTY_ENTITIES;
    private double[] coords = EMPTY_COORDS;
    private long[] entityCellMasks = EMPTY_LONGS;
    private long[] cellWords = EMPTY_LONGS;

    public void invalidate() {
        this.valid = false;
    }

    public static long computeCellMask64(AABB bb, int originX, int originZ) {
        double minX = bb.minX;
        double maxX = bb.maxX;
        double minZ = bb.minZ;
        double maxZ = bb.maxZ;
        if (!Double.isFinite(minX + maxX + minZ + maxZ)) {
            return -1L;
        }
        int x0 = Mth.clamp((Mth.floor(minX) - originX) >> 1, 0, 7);
        int x1 = Mth.clamp((Mth.floor(maxX) - originX) >> 1, 0, 7);
        int z0 = Mth.clamp((Mth.floor(minZ) - originZ) >> 1, 0, 7);
        int z1 = Mth.clamp((Mth.floor(maxZ) - originZ) >> 1, 0, 7);
        long rowMask = ((2L << (x1 - x0)) - 1L) << x0;
        long mask = 0L;
        for (int z = z0; z <= z1; z++) {
            mask |= (rowMask << (z << 3));
        }
        return mask;
    }

    public void onEntityBoundingBoxChanged(Entity entity, int slot, AABB newBb) {
        if (!this.valid || TachyonEntityWaveContext.isWaveActive()) {
            this.valid = false;
            return;
        }
        if (slot < 0 || slot >= this.count || this.entities[slot] != entity || newBb == null) {
            this.valid = false;
            return;
        }
        int base = slot * 6;
        double[] c = this.coords;
        c[base] = newBb.minX;
        c[base + 1] = newBb.minY;
        c[base + 2] = newBb.minZ;
        c[base + 3] = newBb.maxX;
        c[base + 4] = newBb.maxY;
        c[base + 5] = newBb.maxZ;

        long prev = this.entityCellMasks[slot];
        long next = computeCellMask64(newBb, this.originX, this.originZ);
        if (prev == next) {
            return;
        }
        this.entityCellMasks[slot] = next;
        int wIdx = slot >>> 6;
        long bit = 1L << (slot & 63);
        int wc = this.wordCount;
        long[] cw = this.cellWords;

        long rem = prev & ~next;
        while (rem != 0L) {
            int cell = Long.numberOfTrailingZeros(rem);
            rem &= rem - 1L;
            cw[cell * wc + wIdx] &= ~bit;
        }
        long add = next & ~prev;
        while (add != 0L) {
            int cell = Long.numberOfTrailingZeros(add);
            add &= add - 1L;
            cw[cell * wc + wIdx] |= bit;
        }
    }

    private void rebuild(List<Entity> allInstances) {
        int n = allInstances.size();
        int oldCount = this.count;
        Entity[] oldEnts = this.entities;
        if (oldCount > 0) {
            Arrays.fill(oldEnts, 0, Math.min(oldCount, oldEnts.length), null);
        }
        if (n == 0) {
            this.count = 0;
            this.wordCount = 0;
            this.valid = true;
            return;
        }

        Entity first = allInstances.get(0);
        int ox = Mth.floor(first.getX()) & ~15;
        int oz = Mth.floor(first.getZ()) & ~15;
        this.originX = ox;
        this.originZ = oz;

        int wc = (n + 63) >>> 6;
        if (this.entities.length < n) {
            int cap = Math.max(n, Math.max(32, this.entities.length << 1));
            this.entities = new Entity[cap];
            this.coords = new double[cap * 6];
            this.entityCellMasks = new long[cap];
        }
        int neededCellWords = CELL_COUNT * wc;
        if (this.cellWords.length < neededCellWords) {
            this.cellWords = new long[neededCellWords];
        } else {
            Arrays.fill(this.cellWords, 0, neededCellWords, 0L);
        }

        Entity[] ents = this.entities;
        double[] c = this.coords;
        long[] masks = this.entityCellMasks;
        long[] cw = this.cellWords;

        for (int i = 0; i < n; i++) {
            Entity e = allInstances.get(i);
            ents[i] = e;
            AABB bb = e.getBoundingBox();
            int base = i * 6;
            c[base] = bb.minX;
            c[base + 1] = bb.minY;
            c[base + 2] = bb.minZ;
            c[base + 3] = bb.maxX;
            c[base + 4] = bb.maxY;
            c[base + 5] = bb.maxZ;

            long m = computeCellMask64(bb, ox, oz);
            masks[i] = m;
            int wIdx = i >>> 6;
            long bit = 1L << (i & 63);
            long rem = m;
            while (rem != 0L) {
                int cell = Long.numberOfTrailingZeros(rem);
                rem &= rem - 1L;
                cw[cell * wc + wIdx] |= bit;
            }
            if (e instanceof TachyonPushGridEntityAccess acc) {
                acc.tachyon$setPushGrid(this, i);
            }
        }
        this.count = n;
        this.wordCount = wc;
        this.valid = true;
    }

    public AbortableIterationConsumer.Continuation query(
        List<Entity> allInstances,
        AABB box,
        AbortableIterationConsumer<Entity> consumer
    ) {
        if (this.querying) {
            for (int i = 0, sz = allInstances.size(); i < sz; i++) {
                Entity e = allInstances.get(i);
                if (e.getBoundingBox().intersects(box) && consumer.accept(e).shouldAbort()) {
                    return AbortableIterationConsumer.Continuation.ABORT;
                }
            }
            return AbortableIterationConsumer.Continuation.CONTINUE;
        }
        if (!this.valid || this.count != allInstances.size()) {
            rebuild(allInstances);
        }
        int n = this.count;
        if (n == 0) {
            return AbortableIterationConsumer.Continuation.CONTINUE;
        }
        long qCells = computeCellMask64(box, this.originX, this.originZ);
        if (qCells == 0L) {
            return AbortableIterationConsumer.Continuation.CONTINUE;
        }

        double qMinX = box.minX;
        double qMinY = box.minY;
        double qMinZ = box.minZ;
        double qMaxX = box.maxX;
        double qMaxY = box.maxY;
        double qMaxZ = box.maxZ;

        Entity[] ents = this.entities;
        double[] c = this.coords;
        long[] cw = this.cellWords;
        int wc = this.wordCount;

        this.querying = true;
        try {
            // Fast single-cell path (hits ~70% of 0.6-wide mob queries with zero OR loop)
            if ((qCells & (qCells - 1L)) == 0L) {
                int cellBase = Long.numberOfTrailingZeros(qCells) * wc;
                for (int w = 0; w < wc; w++) {
                    long word = cw[cellBase + w];
                    int idxBase = w << 6;
                    while (word != 0L) {
                        int bit = Long.numberOfTrailingZeros(word);
                        word &= word - 1L;
                        int idx = idxBase + bit;
                        int b = idx * 6;
                        if (c[b] < qMaxX && c[b + 3] > qMinX
                            && c[b + 1] < qMaxY && c[b + 4] > qMinY
                            && c[b + 2] < qMaxZ && c[b + 5] > qMinZ) {
                            if (consumer.accept(ents[idx]).shouldAbort()) {
                                return AbortableIterationConsumer.Continuation.ABORT;
                            }
                        }
                    }
                }
                return AbortableIterationConsumer.Continuation.CONTINUE;
            }

            for (int w = 0; w < wc; w++) {
                long word = 0L;
                long rem = qCells;
                while (rem != 0L) {
                    int cell = Long.numberOfTrailingZeros(rem);
                    rem &= rem - 1L;
                    word |= cw[cell * wc + w];
                }
                int idxBase = w << 6;
                while (word != 0L) {
                    int bit = Long.numberOfTrailingZeros(word);
                    word &= word - 1L;
                    int idx = idxBase + bit;
                    int b = idx * 6;
                    if (c[b] < qMaxX && c[b + 3] > qMinX
                        && c[b + 1] < qMaxY && c[b + 4] > qMinY
                        && c[b + 2] < qMaxZ && c[b + 5] > qMinZ) {
                        if (consumer.accept(ents[idx]).shouldAbort()) {
                            return AbortableIterationConsumer.Continuation.ABORT;
                        }
                    }
                }
            }
            return AbortableIterationConsumer.Continuation.CONTINUE;
        } finally {
            this.querying = false;
        }
    }
}
