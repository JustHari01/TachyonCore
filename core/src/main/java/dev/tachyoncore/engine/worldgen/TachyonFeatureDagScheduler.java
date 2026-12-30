package dev.tachyoncore.engine.worldgen;

import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Non-Blocking Dynamic 3x3 Spatial Lock Scheduler for Multi-Core Chunk Worldgen (TRIZ #3, {@code BL-17}).
 *
 * <p>Replaces static FIFO {@code CELL_TAILS} chaining (which falsely serialized disjoint corners
 * {@code (0,0)} and {@code (0,3)} inside a 4x4 chunk cluster through transitive neighbors) with a
 * zero-boxing primitive open-addressing {@code ACTIVE_CELLS} set + FIFO {@code PENDING} queue with
 * Chebyshev aging protection:
 * <ul>
 *   <li>All 4 disjoint corners {@code (0,0), (0,3), (3,0), (3,3)} of every 4x4 cluster launch
 *       simultaneously at {@code t = 0} (4.0x per-cluster parallelism vs ~1.3x under FIFO tails!).</li>
 *   <li>Mutual exclusion applies to overlapping declared neighborhoods ({@code Chebyshev <= 2}).
 *       This does not guarantee identical ordering of neighbor feature writes or vanilla terrain parity.</li>
 *   <li>Aging guard ({@code skippedCount >= 4}) reserves the head task's neighborhood so no task can
 *       ever starve under heavy chunk streaming.</li>
 *   <li>Single-future dispatch ({@code executor.execute}, eliminating {@code .thenCompose} overhead)
 *       and zero-hop inline execution for {@code < 2 us} {@link #scheduleSingleCell} ({@code INITIALIZE_LIGHT}).</li>
 *   <li>Guaranteed lock release on synchronous throws, failed futures, and {@code RejectedExecutionException}
 *       ({@code BL-17} non-poisoning), with ZERO callbacks or executors ever invoked while holding {@code DAG_LOCK}.</li>
 * </ul>
 */
public final class TachyonFeatureDagScheduler {
    private static final int AGING_SKIP_THRESHOLD = 4;
    private static final int MAX_INLINE_DEPTH = 4;

    private static final ThreadLocal<Boolean> IN_PARALLEL_STAGE =
        ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Integer> INLINE_DEPTH =
        ThreadLocal.withInitial(() -> 0);

    private static final Object DAG_LOCK = new Object();
    private static final PrimitiveLongSet ACTIVE_CELLS = new PrimitiveLongSet(256);
    private static final ArrayDeque<PendingTask<?>> PENDING = new ArrayDeque<>(128);

    private static final class PendingTask<T> {
        final int dimId;
        final int cx;
        final int cz;
        final byte radius; // 1 for 3x3 FEATURES, 0 for single-cell INITIALIZE_LIGHT
        final boolean isFeatureDag;
        final boolean inlineWhenReady;
        final Executor executor;
        final Supplier<CompletableFuture<T>> supplier;
        final CompletableFuture<T> resultFuture;
        int skippedCount;

        PendingTask(
            int dimId,
            int cx,
            int cz,
            byte radius,
            boolean isFeatureDag,
            boolean inlineWhenReady,
            Executor executor,
            Supplier<CompletableFuture<T>> supplier
        ) {
            this.dimId = dimId;
            this.cx = cx;
            this.cz = cz;
            this.radius = radius;
            this.isFeatureDag = isFeatureDag;
            this.inlineWhenReady = inlineWhenReady;
            this.executor = executor;
            this.supplier = supplier;
            this.resultFuture = new CompletableFuture<>();
        }
    }

    /**
     * Zero-boxing primitive open-addressing long set guarded by {@link #DAG_LOCK}.
     */
    private static final class PrimitiveLongSet {
        private static final long EMPTY = Long.MIN_VALUE;
        private static final long TOMBSTONE = Long.MIN_VALUE + 1L;

        private long[] keys;
        private int mask;
        private int size;
        private int used; // live + tombstones in keys[]
        private boolean hasEmptySentinel;
        private boolean hasTombstoneSentinel;

        PrimitiveLongSet(int initialCapacity) {
            int cap = Integer.highestOneBit(Math.max(16, initialCapacity - 1)) << 1;
            this.keys = new long[cap];
            Arrays.fill(this.keys, EMPTY);
            this.mask = cap - 1;
        }

        int size() {
            return size;
        }

        boolean contains(long key) {
            if (key == EMPTY) {
                return hasEmptySentinel;
            }
            if (key == TOMBSTONE) {
                return hasTombstoneSentinel;
            }
            long[] ks = this.keys;
            int m = this.mask;
            int slot = mix64(key) & m;
            while (true) {
                long k = ks[slot];
                if (k == key) {
                    return true;
                }
                if (k == EMPTY) {
                    return false;
                }
                slot = (slot + 1) & m;
            }
        }

        void add(long key) {
            if (key == EMPTY) {
                if (!hasEmptySentinel) {
                    hasEmptySentinel = true;
                    size++;
                }
                return;
            }
            if (key == TOMBSTONE) {
                if (!hasTombstoneSentinel) {
                    hasTombstoneSentinel = true;
                    size++;
                }
                return;
            }
            if (used + 1 >= (keys.length >>> 1)) {
                rehash();
            }
            long[] ks = this.keys;
            int m = this.mask;
            int slot = mix64(key) & m;
            int firstTomb = -1;
            while (true) {
                long k = ks[slot];
                if (k == key) {
                    return;
                }
                if (k == TOMBSTONE) {
                    if (firstTomb < 0) {
                        firstTomb = slot;
                    }
                } else if (k == EMPTY) {
                    if (firstTomb >= 0) {
                        ks[firstTomb] = key;
                    } else {
                        ks[slot] = key;
                        used++;
                    }
                    size++;
                    return;
                }
                slot = (slot + 1) & m;
            }
        }

        void remove(long key) {
            if (key == EMPTY) {
                if (hasEmptySentinel) {
                    hasEmptySentinel = false;
                    size--;
                }
                return;
            }
            if (key == TOMBSTONE) {
                if (hasTombstoneSentinel) {
                    hasTombstoneSentinel = false;
                    size--;
                }
                return;
            }
            long[] ks = this.keys;
            int m = this.mask;
            int slot = mix64(key) & m;
            while (true) {
                long k = ks[slot];
                if (k == key) {
                    ks[slot] = TOMBSTONE;
                    size--;
                    return;
                }
                if (k == EMPTY) {
                    return;
                }
                slot = (slot + 1) & m;
            }
        }

        private void rehash() {
            int liveNonSentinels = size - (hasEmptySentinel ? 1 : 0) - (hasTombstoneSentinel ? 1 : 0);
            int targetCap = Integer.highestOneBit(Math.max(64, (liveNonSentinels + 1) << 2) - 1) << 1;
            long[] oldKs = this.keys;
            long[] newKs = new long[targetCap];
            Arrays.fill(newKs, EMPTY);
            int newMask = targetCap - 1;
            int newUsed = 0;
            for (long k : oldKs) {
                if (k != EMPTY && k != TOMBSTONE) {
                    int s = mix64(k) & newMask;
                    while (newKs[s] != EMPTY) {
                        s = (s + 1) & newMask;
                    }
                    newKs[s] = k;
                    newUsed++;
                }
            }
            this.keys = newKs;
            this.mask = newMask;
            this.used = newUsed;
        }

        private static int mix64(long z) {
            z = (z ^ (z >>> 33)) * 0xFF51AFD7ED558CCDL;
            z = (z ^ (z >>> 33)) * 0xC4CEB9FE1A85EC53L;
            return (int) (z ^ (z >>> 33));
        }
    }

    private TachyonFeatureDagScheduler() {}

    public static boolean isInParallelStage() {
        return Boolean.TRUE.equals(IN_PARALLEL_STAGE.get());
    }

    public static void enterParallelStage() {
        IN_PARALLEL_STAGE.set(Boolean.TRUE);
    }

    public static void exitParallelStage() {
        IN_PARALLEL_STAGE.set(Boolean.FALSE);
    }

    public static long cellKey(int dimId, int cx, int cz) {
        long k = (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL);
        return k ^ (((long) dimId) * 0x9E3779B97F4A7C15L);
    }

    public static int activeCellCount() {
        synchronized (DAG_LOCK) {
            return ACTIVE_CELLS.size();
        }
    }

    public static int pendingTaskCount() {
        synchronized (DAG_LOCK) {
            return PENDING.size();
        }
    }

    /**
     * Offloads a center-chunk-only ({@code writeRadius == 0}) worldgen stage directly onto
     * {@code executor} using a single {@link CompletableFuture} (zero {@code thenCompose} wrapper).
     */
    public static <T> CompletableFuture<T> scheduleIndependent(
        Executor executor,
        Supplier<CompletableFuture<T>> stageSupplier
    ) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                enterParallelStage();
                CompletableFuture<T> inner;
                try {
                    CpsTelemetry.get().recordParallelStageOffload();
                    inner = stageSupplier.get();
                } catch (Throwable t) {
                    result.completeExceptionally(t);
                    return;
                } finally {
                    exitParallelStage();
                }
                bridgeFuture(inner, result);
            });
        } catch (Throwable t) {
            result.completeExceptionally(t);
        }
        return result;
    }

    /**
     * Schedules a {@code writeRadius == 1} stage ({@code FEATURES}) using non-blocking 3x3
     * spatial locking over {@code (cx-1..cx+1, cz-1..cz+1)}. Disjoint neighborhoods launch
     * immediately at {@code t = 0} with zero false transitive chaining.
     */
    public static <T> CompletableFuture<T> scheduleOrdered3x3(
        int dimId,
        int cx,
        int cz,
        Executor executor,
        Supplier<CompletableFuture<T>> stageSupplier
    ) {
        return submitSpatialTask(new PendingTask<>(dimId, cx, cz, (byte) 1, true, false, executor, stageSupplier));
    }

    /**
     * Schedules a center-chunk barrier stage ({@code INITIALIZE_LIGHT}) participating in cell
     * {@code (dimId, cx, cz)}. When cell {@code (cx, cz)} is free, runs the {@code < 2 us} light
     * enqueue inline on the calling thread (zero ForkJoinPool hop).
     */
    public static <T> CompletableFuture<T> scheduleSingleCell(
        int dimId,
        int cx,
        int cz,
        Executor executor,
        Supplier<CompletableFuture<T>> stageSupplier
    ) {
        return submitSpatialTask(new PendingTask<>(dimId, cx, cz, (byte) 0, false, true, executor, stageSupplier));
    }

    private static <T> CompletableFuture<T> submitSpatialTask(PendingTask<T> task) {
        boolean acquiredNow = false;
        synchronized (DAG_LOCK) {
            if (!isBlockedByAgedHeadLocked(task) && areCellsFreeLocked(task.dimId, task.cx, task.cz, task.radius)) {
                claimCellsLocked(task.dimId, task.cx, task.cz, task.radius);
                acquiredNow = true;
                PendingTask<?> head = PENDING.peekFirst();
                if (head != null) {
                    head.skippedCount++;
                }
            } else {
                PENDING.addLast(task);
            }
        }
        if (acquiredNow) {
            dispatchClaimedTask(task);
        }
        return task.resultFuture;
    }

    private static boolean isBlockedByAgedHeadLocked(PendingTask<?> candidate) {
        PendingTask<?> head = PENDING.peekFirst();
        if (head == null || head == candidate || head.skippedCount < AGING_SKIP_THRESHOLD) {
            return false;
        }
        return neighborhoodsOverlap(head, candidate);
    }

    private static boolean neighborhoodsOverlap(PendingTask<?> a, PendingTask<?> b) {
        if (a.dimId != b.dimId) {
            return false;
        }
        int maxDist = a.radius + b.radius;
        return Math.abs(a.cx - b.cx) <= maxDist && Math.abs(a.cz - b.cz) <= maxDist;
    }

    private static boolean areCellsFreeLocked(int dimId, int cx, int cz, byte radius) {
        if (ACTIVE_CELLS.size() == 0) {
            return true;
        }
        if (radius == 0) {
            return !ACTIVE_CELLS.contains(cellKey(dimId, cx, cz));
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (ACTIVE_CELLS.contains(cellKey(dimId, cx + dx, cz + dz))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void claimCellsLocked(int dimId, int cx, int cz, byte radius) {
        if (radius == 0) {
            ACTIVE_CELLS.add(cellKey(dimId, cx, cz));
            return;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                ACTIVE_CELLS.add(cellKey(dimId, cx + dx, cz + dz));
            }
        }
    }

    private static void releaseCellsLocked(int dimId, int cx, int cz, byte radius) {
        if (radius == 0) {
            ACTIVE_CELLS.remove(cellKey(dimId, cx, cz));
            return;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                ACTIVE_CELLS.remove(cellKey(dimId, cx + dx, cz + dz));
            }
        }
    }

    private static <T> void dispatchClaimedTask(PendingTask<T> task) {
        if (task.inlineWhenReady) {
            int depth = INLINE_DEPTH.get();
            if (depth < MAX_INLINE_DEPTH) {
                INLINE_DEPTH.set(depth + 1);
                try {
                    runClaimedTask(task);
                } finally {
                    INLINE_DEPTH.set(depth);
                }
                return;
            }
        }
        try {
            task.executor.execute(() -> runClaimedTask(task));
        } catch (Throwable rejected) {
            // BL-17: Never poison ACTIVE_CELLS if executor rejects the task!
            releaseAndDrain(task);
            task.resultFuture.completeExceptionally(rejected);
        }
    }

    private static <T> void runClaimedTask(PendingTask<T> task) {
        // BL-42: Save & restore IN_PARALLEL_STAGE so nested inline scheduleSingleCell never clobbers an active outer stage
        boolean prevInParallel = isInParallelStage();
        if (!prevInParallel) {
            enterParallelStage();
        }
        CompletableFuture<T> inner;
        try {
            if (task.isFeatureDag) {
                CpsTelemetry.get().recordParallelFeatureDagTask();
            } else {
                CpsTelemetry.get().recordParallelStageOffload();
            }
            inner = task.supplier.get();
        } catch (Throwable t) {
            releaseAndDrain(task);
            task.resultFuture.completeExceptionally(t);
            return;
        } finally {
            if (!prevInParallel) {
                exitParallelStage();
            }
        }

        if (inner == null) {
            releaseAndDrain(task);
            task.resultFuture.complete(null);
            return;
        }
        if (inner.isDone()) {
            releaseAndDrain(task);
            completeFromDoneFuture(inner, task.resultFuture);
            return;
        }
        inner.whenComplete((val, ex) -> {
            releaseAndDrain(task);
            if (ex != null) {
                task.resultFuture.completeExceptionally(ex);
            } else {
                task.resultFuture.complete(val);
            }
        });
    }

    private static void releaseAndDrain(PendingTask<?> finished) {
        PendingTask<?> singleReady = null;
        ArrayList<PendingTask<?>> multiReady = null;

        synchronized (DAG_LOCK) {
            releaseCellsLocked(finished.dimId, finished.cx, finished.cz, finished.radius);
            if (!PENDING.isEmpty()) {
                PendingTask<?> reservedHead = null;
                boolean headTried = false;
                boolean launchedAnyLater = false;
                Iterator<PendingTask<?>> it = PENDING.iterator();
                while (it.hasNext()) {
                    PendingTask<?> candidate = it.next();
                    if (reservedHead != null && neighborhoodsOverlap(reservedHead, candidate)) {
                        continue;
                    }
                    if (areCellsFreeLocked(candidate.dimId, candidate.cx, candidate.cz, candidate.radius)) {
                        claimCellsLocked(candidate.dimId, candidate.cx, candidate.cz, candidate.radius);
                        it.remove();
                        if (headTried) {
                            launchedAnyLater = true;
                        }
                        if (singleReady == null) {
                            singleReady = candidate;
                        } else {
                            if (multiReady == null) {
                                multiReady = new ArrayList<>(4);
                                multiReady.add(singleReady);
                            }
                            multiReady.add(candidate);
                        }
                    } else if (!headTried) {
                        headTried = true;
                        if (candidate.skippedCount >= AGING_SKIP_THRESHOLD) {
                            reservedHead = candidate;
                        }
                    }
                }
                if (launchedAnyLater) {
                    PendingTask<?> newHead = PENDING.peekFirst();
                    if (newHead != null) {
                        newHead.skippedCount++;
                    }
                }
            }
        }

        // Dispatch strictly OUTSIDE DAG_LOCK so callbacks/executors can never deadlock on re-entry!
        if (multiReady != null) {
            for (int i = 0; i < multiReady.size(); i++) {
                dispatchClaimedTask(multiReady.get(i));
            }
        } else if (singleReady != null) {
            dispatchClaimedTask(singleReady);
        }
    }

    private static <T> void bridgeFuture(CompletableFuture<T> inner, CompletableFuture<T> target) {
        if (inner == null) {
            target.complete(null);
            return;
        }
        if (inner.isDone()) {
            completeFromDoneFuture(inner, target);
            return;
        }
        inner.whenComplete((val, ex) -> {
            if (ex != null) {
                target.completeExceptionally(ex);
            } else {
                target.complete(val);
            }
        });
    }

    private static <T> void completeFromDoneFuture(CompletableFuture<T> done, CompletableFuture<T> target) {
        try {
            target.complete(done.join());
        } catch (CompletionException ce) {
            target.completeExceptionally(ce.getCause() != null ? ce.getCause() : ce);
        } catch (Throwable t) {
            target.completeExceptionally(t);
        }
    }
}
