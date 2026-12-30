package dev.tachyoncore.engine.spatial;

import java.util.Arrays;
import java.util.function.IntConsumer;

/**
 * Lock-Free Double-Buffered SoA + 2D Spatial Hash Grid Player Index (64x64 block cells).
 *
 * Rebuilt once per ServerLevel tick on the Main Thread with zero heap allocations after warmup.
 * Eliminates three O(N * P) quadratic bottlenecks simultaneously:
 *  1. ChunkMap$TrackedEntity.updatePlayers(players) -> O(1) cell neighborhood query
 *  2. Level.getNearestPlayer / hasNearbyAlivePlayer -> O(1) expanding ring lookup
 *  3. Off-thread MobAiLodMixin distance checks -> lock-free primitive SoA snapshot read
 */
public final class PlayerSpatialIndex {
    public static final int CELL_SHIFT = 6; // 64-block (4-chunk) cells
    public static final int CELL_SIZE = 1 << CELL_SHIFT;
    private static final int GRID_THRESHOLD = 8;

    @FunctionalInterface
    public interface SlotVisitor<T> {
        void accept(T context, int slot);
    }

    public static final class Snapshot {
        private double[] px = new double[32];
        private double[] py = new double[32];
        private double[] pz = new double[32];
        private boolean[] aliveNotSpectator = new boolean[32];
        private boolean[] survivalTargetable = new boolean[32];
        private Object[] refs = new Object[32];
        private int count = 0;
        private int aliveNotSpectatorCount = 0;

        // Open-addressing 2D cell hash table with O(1) epoch reset
        private long[] cellKeys = new long[64];
        private int[] cellHead = new int[64];
        private int[] cellEpoch = new int[64];
        private int[] nextInCell = new int[32];
        private int cellMask = 63;
        private int epoch = 1;

        private int minCellX = Integer.MAX_VALUE;
        private int maxCellX = Integer.MIN_VALUE;
        private int minCellZ = Integer.MAX_VALUE;
        private int maxCellZ = Integer.MIN_VALUE;

        public void beginBuild(int expectedCount) {
            ensurePlayerCap(expectedCount);
            resetGrid(Math.max(64, expectedCount * 2));
            this.count = 0;
            this.aliveNotSpectatorCount = 0;
            this.minCellX = Integer.MAX_VALUE;
            this.maxCellX = Integer.MIN_VALUE;
            this.minCellZ = Integer.MAX_VALUE;
            this.maxCellZ = Integer.MIN_VALUE;
        }

        public void addPlayer(
            Object ref,
            double x,
            double y,
            double z,
            boolean isAliveNotSpectator,
            boolean isSurvivalTargetable
        ) {
            int idx = this.count++;
            if (idx >= px.length) {
                ensurePlayerCap(idx + 1);
            }
            px[idx] = x;
            py[idx] = y;
            pz[idx] = z;
            aliveNotSpectator[idx] = isAliveNotSpectator;
            if (isAliveNotSpectator) {
                aliveNotSpectatorCount++;
            }
            survivalTargetable[idx] = isSurvivalTargetable;
            refs[idx] = ref;

            int cx = floorDiv64(x);
            int cz = floorDiv64(z);
            if (cx < minCellX) minCellX = cx;
            if (cx > maxCellX) maxCellX = cx;
            if (cz < minCellZ) minCellZ = cz;
            if (cz > maxCellZ) maxCellZ = cz;

            long key = packCell(cx, cz);
            int slot = mix64(key) & cellMask;
            int ep = epoch;
            while (true) {
                if (cellEpoch[slot] != ep) {
                    cellEpoch[slot] = ep;
                    cellKeys[slot] = key;
                    cellHead[slot] = idx;
                    nextInCell[idx] = -1;
                    return;
                }
                if (cellKeys[slot] == key) {
                    nextInCell[idx] = cellHead[slot];
                    cellHead[slot] = idx;
                    return;
                }
                slot = (slot + 1) & cellMask;
            }
        }

        public void finishBuild(int previousCount) {
            for (int i = this.count; i < previousCount && i < refs.length; i++) {
                refs[i] = null;
            }
        }

        public int size() {
            return count;
        }

        public Object getPlayerRef(int slot) {
            return refs[slot];
        }

        public double getX(int slot) {
            return px[slot];
        }

        public double getY(int slot) {
            return py[slot];
        }

        public double getZ(int slot) {
            return pz[slot];
        }

        public boolean isAliveNotSpectator(int slot) {
            return aliveNotSpectator[slot];
        }

        public boolean isSurvivalTargetable(int slot) {
            return survivalTargetable[slot];
        }

        /**
         * Returns squared Euclidean distance to the nearest alive non-spectator player,
         * or Double.MAX_VALUE if none exist. Safe for concurrent worker-thread reads.
         */
        public double nearestAliveNonSpectatorDistSq(double x, double y, double z) {
            int n = this.count;
            if (n == 0) {
                return Double.MAX_VALUE;
            }
            double best = Double.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                if (!aliveNotSpectator[i]) {
                    continue;
                }
                double dx = px[i] - x;
                double dy = py[i] - y;
                double dz = pz[i] - z;
                double d2 = dx * dx + dy * dy + dz * dz;
                if (d2 < best) {
                    best = d2;
                }
            }
            return best;
        }

        /**
         * Equivalent to nearestAliveNonSpectatorDistSq(x, y, z) <= limitSq.
         * The despawn gate only needs a boolean; stop as soon as a player satisfies it.
         */
        public boolean nearestAliveNonSpectatorAtMostSq(double x, double y, double z, double limitSq) {
            if (limitSq >= Double.MAX_VALUE) {
                // The full scan returns Double.MAX_VALUE if no valid distance exists.
                return true;
            }
            if (aliveNotSpectatorCount == 0) {
                return false;
            }
            int n = this.count;
            for (int i = 0; i < n; i++) {
                if (!aliveNotSpectator[i]) {
                    continue;
                }
                double dx = px[i] - x;
                double dy = py[i] - y;
                double dz = pz[i] - z;
                if (dx * dx + dy * dy + dz * dz <= limitSq) {
                    return true;
                }
            }
            return false;
        }

        /**
         * O(1) spatial grid check whether any alive non-spectator player is within {@code range}
         * (inclusive: {@code distSq <= range * range}), matching {@code TargetingConditions.test}.
         */
        public boolean hasAliveNonSpectatorAtMost(double x, double y, double z, double range) {
            if (aliveNotSpectatorCount == 0 || !(range >= 0.0)) {
                return false;
            }
            int n = this.count;
            double r2 = range * range;
            if (n < GRID_THRESHOLD) {
                for (int i = 0; i < n; i++) {
                    if (!aliveNotSpectator[i]) continue;
                    double dx = px[i] - x;
                    double dy = py[i] - y;
                    double dz = pz[i] - z;
                    if (dx * dx + dy * dy + dz * dz <= r2) {
                        return true;
                    }
                }
                return false;
            }
            int cMinX = Math.max(minCellX, floorDiv64(x - range));
            int cMaxX = Math.min(maxCellX, floorDiv64(x + range));
            int cMinZ = Math.max(minCellZ, floorDiv64(z - range));
            int cMaxZ = Math.min(maxCellZ, floorDiv64(z + range));
            if (cMinX > cMaxX || cMinZ > cMaxZ) {
                return false;
            }
            for (int cx = cMinX; cx <= cMaxX; cx++) {
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    int idx = lookupCellHead(packCell(cx, cz));
                    while (idx != -1) {
                        if (aliveNotSpectator[idx]) {
                            double dx = px[idx] - x;
                            double dy = py[idx] - y;
                            double dz = pz[idx] - z;
                            if (dx * dx + dy * dy + dz * dz <= r2) {
                                return true;
                            }
                        }
                        idx = nextInCell[idx];
                    }
                }
            }
            return false;
        }

        /**
         * O(1) spatial grid check whether any alive non-spectator player is within {@code range}.
         */
        public boolean hasAliveNonSpectatorWithin(double x, double y, double z, double range) {
            int n = this.count;
            if (n == 0 || range < 0.0) {
                return false;
            }
            double r2 = range * range;
            if (n < GRID_THRESHOLD) {
                for (int i = 0; i < n; i++) {
                    if (!aliveNotSpectator[i]) continue;
                    double dx = px[i] - x;
                    double dy = py[i] - y;
                    double dz = pz[i] - z;
                    if (dx * dx + dy * dy + dz * dz < r2) {
                        return true;
                    }
                }
                return false;
            }
            int cMinX = Math.max(minCellX, floorDiv64(x - range));
            int cMaxX = Math.min(maxCellX, floorDiv64(x + range));
            int cMinZ = Math.max(minCellZ, floorDiv64(z - range));
            int cMaxZ = Math.min(maxCellZ, floorDiv64(z + range));
            if (cMinX > cMaxX || cMinZ > cMaxZ) {
                return false;
            }
            for (int cx = cMinX; cx <= cMaxX; cx++) {
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    int idx = lookupCellHead(packCell(cx, cz));
                    while (idx != -1) {
                        if (aliveNotSpectator[idx]) {
                            double dx = px[idx] - x;
                            double dy = py[idx] - y;
                            double dz = pz[idx] - z;
                            if (dx * dx + dy * dy + dz * dz < r2) {
                                return true;
                            }
                        }
                        idx = nextInCell[idx];
                    }
                }
            }
            return false;
        }

        /**
         * Finds the slot of the nearest matching player within {@code maxDist} (strictly {@code < maxDist^2}),
         * or {@code -1} if none matches. Preserves exact Vanilla tie-breaking (lowest player index wins ties).
         */
        public int findNearestSlot(
            double x,
            double y,
            double z,
            double maxDist,
            boolean requireAliveNotSpectator,
            boolean requireSurvivalTargetable
        ) {
            int n = this.count;
            if (n == 0) {
                return -1;
            }
            boolean bounded = maxDist >= 0.0;
            double maxDistSq = bounded ? maxDist * maxDist : Double.POSITIVE_INFINITY;
            if (!bounded || n < GRID_THRESHOLD) {
                int bestSlot = -1;
                double bestSq = maxDistSq;
                for (int i = 0; i < n; i++) {
                    if (requireAliveNotSpectator && !aliveNotSpectator[i]) continue;
                    if (requireSurvivalTargetable && !survivalTargetable[i]) continue;
                    double dx = px[i] - x;
                    double dy = py[i] - y;
                    double dz = pz[i] - z;
                    double d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 < bestSq) {
                        bestSq = d2;
                        bestSlot = i;
                    }
                }
                return bestSlot;
            }

            int cMinX = Math.max(minCellX, floorDiv64(x - maxDist));
            int cMaxX = Math.min(maxCellX, floorDiv64(x + maxDist));
            int cMinZ = Math.max(minCellZ, floorDiv64(z - maxDist));
            int cMaxZ = Math.min(maxCellZ, floorDiv64(z + maxDist));
            if (cMinX > cMaxX || cMinZ > cMaxZ) {
                return -1;
            }
            int bestSlot = -1;
            double bestSq = maxDistSq;
            for (int cx = cMinX; cx <= cMaxX; cx++) {
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    int idx = lookupCellHead(packCell(cx, cz));
                    while (idx != -1) {
                        boolean ok = (!requireAliveNotSpectator || aliveNotSpectator[idx])
                            && (!requireSurvivalTargetable || survivalTargetable[idx]);
                        if (ok) {
                            double dx = px[idx] - x;
                            double dy = py[idx] - y;
                            double dz = pz[idx] - z;
                            double d2 = dx * dx + dy * dy + dz * dz;
                            if (d2 < bestSq || (d2 == bestSq && bestSlot >= 0 && idx < bestSlot)) {
                                bestSq = d2;
                                bestSlot = idx;
                            }
                        }
                        idx = nextInCell[idx];
                    }
                }
            }
            return bestSlot;
        }

        /**
         * Zero-allocation horizontal range visitor avoiding capturing lambdas on hot tracker paths.
         */
        public <T> void forEachWithinHorizontalRange(
            double x,
            double z,
            double rangeBlocks,
            T context,
            SlotVisitor<T> visitor
        ) {
            int n = this.count;
            if (n == 0 || rangeBlocks < 0.0) {
                return;
            }
            if (n < GRID_THRESHOLD) {
                for (int i = 0; i < n; i++) {
                    visitor.accept(context, i);
                }
                return;
            }
            int cMinX = Math.max(minCellX, floorDiv64(x - rangeBlocks));
            int cMaxX = Math.min(maxCellX, floorDiv64(x + rangeBlocks));
            int cMinZ = Math.max(minCellZ, floorDiv64(z - rangeBlocks));
            int cMaxZ = Math.min(maxCellZ, floorDiv64(z + rangeBlocks));
            if (cMinX > cMaxX || cMinZ > cMaxZ) {
                return;
            }
            for (int cx = cMinX; cx <= cMaxX; cx++) {
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    int idx = lookupCellHead(packCell(cx, cz));
                    while (idx != -1) {
                        visitor.accept(context, idx);
                        idx = nextInCell[idx];
                    }
                }
            }
        }

        /**
         * Visits all player slots in cells overlapping [x - rangeBlocks, x + rangeBlocks] x [z - rangeBlocks, z + rangeBlocks].
         */
        public void forEachWithinHorizontalRange(
            double x,
            double z,
            double rangeBlocks,
            IntConsumer slotConsumer
        ) {
            forEachWithinHorizontalRange(x, z, rangeBlocks, slotConsumer, IntConsumer::accept);
        }

        private int lookupCellHead(long key) {
            int slot = mix64(key) & cellMask;
            int ep = epoch;
            while (cellEpoch[slot] == ep) {
                if (cellKeys[slot] == key) {
                    return cellHead[slot];
                }
                slot = (slot + 1) & cellMask;
            }
            return -1;
        }

        private void ensurePlayerCap(int needed) {
            if (needed <= px.length) {
                return;
            }
            int cap = Math.max(needed, px.length << 1);
            px = Arrays.copyOf(px, cap);
            py = Arrays.copyOf(py, cap);
            pz = Arrays.copyOf(pz, cap);
            aliveNotSpectator = Arrays.copyOf(aliveNotSpectator, cap);
            survivalTargetable = Arrays.copyOf(survivalTargetable, cap);
            refs = Arrays.copyOf(refs, cap);
            nextInCell = Arrays.copyOf(nextInCell, cap);
        }

        private void resetGrid(int minSlots) {
            int cap = Integer.highestOneBit(Math.max(64, minSlots - 1)) << 1;
            if (cellKeys.length < cap) {
                cellKeys = new long[cap];
                cellHead = new int[cap];
                cellEpoch = new int[cap];
                cellMask = cap - 1;
                epoch = 1;
            } else if (++epoch == Integer.MAX_VALUE) {
                Arrays.fill(cellEpoch, 0);
                epoch = 1;
            }
        }
    }

    private final Snapshot bufA = new Snapshot();
    private final Snapshot bufB = new Snapshot();
    private volatile Snapshot published = bufA;
    private int lastCountA = 0;
    private int lastCountB = 0;

    public Snapshot current() {
        return published;
    }

    /**
     * Begins building the inactive back-buffer snapshot on the Main Thread.
     */
    public Snapshot acquireBackBuffer(int expectedCount) {
        Snapshot back = (published == bufA) ? bufB : bufA;
        back.beginBuild(expectedCount);
        return back;
    }

    /**
     * Publishes the freshly populated back-buffer atomically for Main-Thread and Worker reads.
     */
    public Snapshot publish(Snapshot back) {
        if (back == bufA) {
            back.finishBuild(lastCountA);
            lastCountA = back.size();
        } else {
            back.finishBuild(lastCountB);
            lastCountB = back.size();
        }
        published = back;
        return back;
    }

    private static int floorDiv64(double coord) {
        return ((int) Math.floor(coord)) >> CELL_SHIFT;
    }

    private static long packCell(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    private static int mix64(long z) {
        z = (z ^ (z >>> 33)) * 0xFF51AFD7ED558CCDL;
        z = (z ^ (z >>> 33)) * 0xC4CEB9FE1A85EC53L;
        return (int) (z ^ (z >>> 33));
    }
}
