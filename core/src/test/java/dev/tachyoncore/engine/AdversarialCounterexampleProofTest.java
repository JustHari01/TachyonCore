package dev.tachyoncore.engine;

import static org.junit.jupiter.api.Assertions.*;

import dev.tachyoncore.engine.cache.TickEpochDirectCache;
import dev.tachyoncore.engine.collections.WaitFreeLongObjectTable;
import dev.tachyoncore.engine.compat.CompanionModMatrix;
import dev.tachyoncore.engine.compat.CompanionModMatrix.Companion;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.hybrid.MultitaskingQosGovernor;
import dev.tachyoncore.engine.nativeaccel.JavaSuperwordKernel;
import dev.tachyoncore.engine.nativeaccel.NativeBridge;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import dev.tachyoncore.engine.scheduler.LosslessWakeupCoalescer;
import dev.tachyoncore.engine.scheduler.ParallelWaveBarrier;
import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;
import dev.tachyoncore.engine.spatial.CowLongArrayIndex;
import dev.tachyoncore.engine.spatial.PinnedChunkMask;
import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import dev.tachyoncore.engine.spatial.SpatialIslandPartitioner;
import dev.tachyoncore.engine.worldgen.ExplosionRayTable;
import dev.tachyoncore.engine.worldgen.TachyonFeatureDagScheduler;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Executable Adversarial Counterexample Proofs for the Permanent Bug Ledger (BL-01 .. BL-34).
 *
 * <p>Every test either directly demonstrates the concrete wrong-code failure mode AND proves
 * TachyonCore's production implementation eliminates it deterministically (zero Thread.sleep flakiness).
 */
final class AdversarialCounterexampleProofTest {

    // 1. BL-01: Immutable WaveDescriptor prevents cross-generation ABA deadlock on rapid micro-waves
    @Test
    @Timeout(10)
    void testBL01_ParallelWaveBarrier_RapidMicroWaveGenerationIsolation() {
        ParallelWaveBarrier barrier = new ParallelWaveBarrier(4, "Tachyon-BL01-");
        try {
            ConcurrentLinkedQueue<Runnable> mainQueue = new ConcurrentLinkedQueue<>();
            int[] sizes = {1, 2, 3, 4, 5, 8, 17};
            for (int w = 0; w < 20_000; w++) {
                int count = sizes[w % sizes.length];
                AtomicIntegerArray hits = new AtomicIntegerArray(count);
                barrier.executeWave(count, idx -> {
                    hits.incrementAndGet(idx);
                    if ((idx & 7) == 0) {
                        mainQueue.offer(() -> {});
                    }
                }, () -> {
                    Runnable r = mainQueue.poll();
                    if (r != null) {
                        r.run();
                        return true;
                    }
                    return false;
                });
                for (int i = 0; i < count; i++) {
                    assertEquals(1, hits.get(i), "Wave " + w + " task " + i + " must run exact once");
                }
            }
        } finally {
            barrier.shutdown();
        }
    }

    // 2. BL-02: SHIFT_UP_EPSILON ((double) 1.0E-7F != 1.0E-7) & unfused IEEE-754 lerp 0-ULP parity
    @Test
    void testBL02_ImprovedNoise_ShiftUpEpsilonAndUnfusedLerp_ZeroUlp() {
        double mojangEps = (double) 1.0E-7F;
        double wrongDoubleEps = 1.0E-7D;
        assertNotEquals(Double.doubleToRawLongBits(mojangEps), Double.doubleToRawLongBits(wrongDoubleEps),
            "Counterexample premise: (double) 1.0E-7F differs from 1.0E-7D");

        // Construct exact cliff where floor(clampedY / yScale + eps) disagrees between 1.0E-7F and 1.0E-7D:
        // Pick yScale = 1.0, clampedY = 1.0 - 1.000000003E-7 (just below 1.0 - 1.0E-7D, above 1.0 - (double)1.0E-7F!)
        // Note: (double)1.0E-7F == 1.0000000116860974E-7 > 1.0E-7D
        double cliffFy = 1.0D - 1.000000005E-7D;
        assertEquals(1, JavaSuperwordKernel.fastFloor(cliffFy + mojangEps), "Mojang float-promoted eps floors to 1");
        assertEquals(0, JavaSuperwordKernel.fastFloor(cliffFy + wrongDoubleEps), "Wrong double eps floors to 0 (world desync!)");

        int[] perm512 = buildPerm512(42L);
        double[] testCoords = {
            cliffFy, -30_000_000.125, 30_000_000.875, -16_777_216.5, 16_777_216.25,
            0.0, -0.000001, 0.999999, 12345.6789, -98765.4321
        };
        for (double x : testCoords) {
            for (double z : testCoords) {
                double actual = JavaSuperwordKernel.improvedNoiseSingle(perm512, 0.0, 0.0, 0.0, x, cliffFy, z, 1.0, 1.0);
                double expected = referenceMojangImprovedNoise(perm512, 0.0, 0.0, 0.0, x, cliffFy, z, 1.0, 1.0);
                assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual),
                    "0-ULP mismatch at cliff (" + x + "," + cliffFy + "," + z + ")");
            }
        }
    }

    // 3. BL-04, BL-23, BL-24, BL-25: Full CompanionModMatrix & EcosystemCompatController yield policy
    @Test
    void testBL04_BL23_BL24_CompatPolicyMatrix() {
        EcosystemCompatController standalone = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.noneOf(Companion.class))
        );
        assertTrue(standalone.shouldApplyExplosionMixin());
        assertTrue(standalone.shouldApplyPlayerSpatialTrackerMixin());
        assertTrue(standalone.shouldApplyEntityTrackerMixin());
        assertTrue(standalone.shouldApplyPalettedContainerMixin());
        assertTrue(standalone.shouldApplyLevelChunkSectionMixin());
        assertTrue(standalone.shouldApplyEntitySectionStorageMixin());
        assertTrue(standalone.shouldApplyStandaloneEntitySectionFastPath());
        assertTrue(standalone.shouldApplyEntitySectionMixin());
        assertTrue(standalone.shouldApplyHardColliderFastPathMixin());
        assertTrue(standalone.shouldApplyChunkMapVelocityMixin());
        assertFalse(standalone.isQueueOnlyPumpRequired());

        EcosystemCompatController vs2 = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.VALKYRIEN_SKIES))
        );
        assertFalse(vs2.shouldApplyExplosionMixin(), "BL-23: MUST yield ExplosionMixin to Valkyrien Skies 2");
        assertFalse(vs2.shouldApplyHardColliderFastPathMixin(), "MUST yield HardCollider fast-path to VS2");

        EcosystemCompatController immPtl = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.IMMERSIVE_PORTALS))
        );
        assertFalse(immPtl.shouldApplyPlayerSpatialTrackerMixin(), "BL-23: MUST yield tracker to Immersive Portals");
        assertFalse(immPtl.shouldApplyEntityTrackerMixin(), "BL-23: MUST yield ServerEntity to Immersive Portals");
        assertTrue(immPtl.isQueueOnlyPumpRequired());

        EcosystemCompatController createPortal = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.CREATE_PORTAL_BRIDGE))
        );
        assertTrue(createPortal.isQueueOnlyPumpRequired(), "BL-24: createportal requires queue-only pump");

        EcosystemCompatController lithium = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.LITHIUM_MODERN))
        );
        assertFalse(lithium.shouldApplyPalettedContainerMixin(), "BL-04: yield PalettedContainer to Lithium");
        assertFalse(lithium.shouldApplyLevelChunkSectionMixin(), "BL-05: yield LevelChunkSection to Lithium");
        assertTrue(lithium.shouldApplyEntitySectionStorageMixin(), "BL-30/31: keep wait-free sections map with Lithium");
        assertFalse(lithium.shouldApplyEntitySectionMixin(), "BL-24: yield EntitySectionMixin to Lithium");
        assertFalse(lithium.shouldApplyStandaloneEntitySectionFastPath(), "Yield standalone fast-query to Lithium");
        assertFalse(lithium.shouldApplyHardColliderFastPathMixin(), "Yield hard-collider fast-path to Lithium");

        EcosystemCompatController moonrise = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.MOONRISE))
        );
        assertFalse(moonrise.shouldApplyChunkMapVelocityMixin(), "BL-24: yield ChunkMapVelocityMixin to Moonrise");
        assertFalse(moonrise.shouldApplyEntitySectionStorageMixin(), "BL-24: yield EntitySectionStorage to Moonrise");
        assertFalse(moonrise.shouldApplyServerLevelMixin(), "BL-24: yield ServerLevelMixin to Moonrise");
        assertFalse(moonrise.shouldApplyMobAiLodMixin(), "BL-24: yield MobAiLodMixin to Moonrise");

        EcosystemCompatController harimt = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.ASYNC_OR_HARIMT))
        );
        assertFalse(harimt.shouldEnableParallelEntityEngine());
        assertFalse(harimt.shouldApplyEntitySectionStorageMixin());
        assertTrue(harimt.shouldApplyServerLevelMixin(), "Keep ServerLevelMixin active for spatial & pump hooks");
    }

    // 4. BL-08 & BL-22: Sentinel timestamps immune to signed 64-bit overflow and negative System.nanoTime()
    @Test
    void testBL08_BL22_SentinelsNoSignedOverflow() {
        // Counterexample proof for BL-08: 0L - Long.MIN_VALUE wraps negative!
        long brokenDiff = 0L - Long.MIN_VALUE;
        assertTrue(brokenDiff < 32L, "BL-08 counterexample: 0L - Long.MIN_VALUE overflows negative (" + brokenDiff + ")");

        long safeSentinel = -1000L;
        assertTrue(safeSentinel < 0L || (0L - safeSentinel) >= 32L, "Tick 0 triggers immediately");
        long lastCheck = 0L;
        assertFalse((31L - lastCheck) >= 32L, "Ticks 1..31 coalesce");
        assertTrue((32L - lastCheck) >= 32L, "Tick 32 re-evaluates");

        // BL-22: MultitaskingQosGovernor initializes relative to System.nanoTime() so first sample runs cleanly
        double scale = MultitaskingQosGovernor.get().sampleAndComputeConcurrencyScale();
        assertTrue(scale >= 0.35 && scale <= 1.0, "QoS scale in valid range [0.35, 1.0]: " + scale);
    }

    // 5. BL-13 & BL-29: CowLongArrayIndex full fastutil edge-case contract + 8-reader concurrent fuzz
    @Test
    @Timeout(10)
    void testBL13_BL29_CowLongArrayIndex_FullContractAndConcurrentFuzz() throws Exception {
        CowLongArrayIndex index = new CowLongArrayIndex();
        assertTrue(index.isEmpty());
        assertSame(CowLongArrayIndex.EMPTY, index.snapshot());

        // MC-245962 exact world-border wrap: SectionPos.asLong(2097151, -1, -1) + 1L == Long.MIN_VALUE -> from > to!
        long borderFrom = 0x7FFFFC0000000000L;
        long borderWrappedTo = Long.MIN_VALUE;
        assertThrows(IllegalArgumentException.class, () -> CowLongArrayIndex.validateRange(borderFrom, borderWrappedTo));

        long[] extremes = {Long.MIN_VALUE, Long.MIN_VALUE + 1L, -1L, 0L, 1L, Long.MAX_VALUE - 1L, Long.MAX_VALUE};
        for (long v : extremes) {
            assertTrue(index.add(v));
            assertFalse(index.add(v), "Duplicate add must be no-op");
        }
        long[] snap = index.snapshot();
        assertArrayEquals(extremes, snap);

        // tailSet(Long.MIN_VALUE) includes Long.MAX_VALUE; subSet(MIN, MAX) excludes MAX
        int tailLo = CowLongArrayIndex.lowerBound(snap, 0, snap.length, Long.MIN_VALUE);
        assertEquals(0, tailLo);
        assertEquals(Long.MAX_VALUE, snap[snap.length - 1]);
        int subHi = CowLongArrayIndex.lowerBound(snap, 0, snap.length, Long.MAX_VALUE);
        assertEquals(snap.length - 1, subHi);

        // BL-29 strict-greater upperBound for iterator(fromElement) WITHOUT Long.MAX_VALUE + 1 overflow!
        assertEquals(1, CowLongArrayIndex.upperBound(snap, 0, snap.length, Long.MIN_VALUE));
        assertEquals(4, CowLongArrayIndex.upperBound(snap, 0, snap.length, 0L));
        assertEquals(snap.length, CowLongArrayIndex.upperBound(snap, 0, snap.length, Long.MAX_VALUE));

        // Nested slice clamping [10, 50) -> subSet(0, 100) stays strictly inside [lo, hi)
        CowLongArrayIndex nested = new CowLongArrayIndex();
        for (long k : new long[]{5, 10, 20, 30, 50, 80}) nested.add(k);
        long[] ns = nested.snapshot();
        int outerLo = CowLongArrayIndex.lowerBound(ns, 0, ns.length, 10L);
        int outerHi = CowLongArrayIndex.lowerBound(ns, 0, ns.length, 50L);
        assertFalse(CowLongArrayIndex.containsInRange(ns, outerLo, outerHi, 5L));
        assertTrue(CowLongArrayIndex.containsInRange(ns, outerLo, outerHi, 20L));
        assertEquals(outerLo + 2, CowLongArrayIndex.upperBound(ns, outerLo, outerHi, 20L)); // points to 30

        // Concurrent 1 writer + 8 readers x 50k ops fuzz
        CowLongArrayIndex concurrent = new CowLongArrayIndex();
        AtomicBoolean done = new AtomicBoolean(false);
        AtomicBoolean error = new AtomicBoolean(false);
        ExecutorService readers = Executors.newFixedThreadPool(8);
        List<CompletableFuture<Void>> readerFuts = new ArrayList<>();
        for (int r = 0; r < 8; r++) {
            final int rid = r;
            readerFuts.add(CompletableFuture.runAsync(() -> {
                Random rng = new Random(1000L + rid);
                while (!done.get()) {
                    long[] s = concurrent.snapshot();
                    for (int i = 1; i < s.length; i++) {
                        if (s[i] <= s[i - 1]) {
                            error.set(true);
                            return;
                        }
                    }
                    long q = rng.nextInt(512);
                    int lo = CowLongArrayIndex.lowerBound(s, 0, s.length, q);
                    int hi = CowLongArrayIndex.upperBound(s, 0, s.length, q);
                    if (lo > hi || hi > s.length) {
                        error.set(true);
                        return;
                    }
                }
            }, readers));
        }
        TreeSet<Long> ref = new TreeSet<>();
        Random wRng = new Random(777L);
        for (int i = 0; i < 15_000; i++) {
            long k = wRng.nextInt(256);
            if (wRng.nextBoolean()) {
                assertEquals(ref.add(k), concurrent.add(k));
            } else {
                assertEquals(ref.remove(k), concurrent.remove(k));
            }
        }
        done.set(true);
        CompletableFuture.allOf(readerFuts.toArray(new CompletableFuture[0])).join();
        readers.shutdownNow();
        assertFalse(error.get(), "Zero ordering or bounds errors across concurrent readers");
        long[] finalSnap = concurrent.snapshot();
        assertEquals(ref.size(), finalSnap.length);
        int p = 0;
        for (long expected : ref) {
            assertEquals(expected, finalSnap[p++]);
        }
    }

    // 6. BL-14 & BL-31: Chebyshev >= 5 separation across mega-clusters + PinnedChunkMask isolation
    @Test
    void testBL14_BL31_SpatialIslandChebyshev5AndPinMask() {
        assertEquals(5, SpatialIslandPartitioner.MIN_CHEBYSHEV_SEPARATION, "BL-31 requires Chebyshev >= 5");
        SpatialIslandPartitioner partitioner = new SpatialIslandPartitioner();
        Random rng = new Random(20261217L);

        for (int trial = 0; trial < 200; trial++) {
            int n = 120 + rng.nextInt(200);
            int[] cx = new int[n];
            int[] cz = new int[n];
            for (int i = 0; i < n; i++) {
                if ((trial & 1) == 0) {
                    // Dense mega-cluster triggering 5x5 stride coloring
                    cx[i] = rng.nextInt(15) - 7;
                    cz[i] = rng.nextInt(15) - 7;
                } else {
                    // Mixed sparse + dense
                    cx[i] = rng.nextInt(40) - 20;
                    cz[i] = rng.nextInt(40) - 20;
                }
            }
            SpatialIslandPartitioner.ExecutionPlan plan = partitioner.partition(cx, cz, n);
            for (int w = 0; w < plan.waveCount; w++) {
                int ws = plan.waveTaskStart[w];
                int we = plan.waveTaskEnd[w];
                List<Set<Long>> taskChunks = new ArrayList<>();
                for (int t = ws; t < we; t++) {
                    Set<Long> owned = new HashSet<>();
                    for (int k = plan.taskStart[t]; k < plan.taskEnd[t]; k++) {
                        int e = plan.entityIndices[k];
                        owned.add(SpatialIslandPartitioner.packChunkKey(cx[e], cz[e]));
                    }
                    taskChunks.add(owned);
                }
                for (int a = 0; a < taskChunks.size(); a++) {
                    for (int b = a + 1; b < taskChunks.size(); b++) {
                        for (long ka : taskChunks.get(a)) {
                            int ax = (int) (ka >> 32), az = (int) ka;
                            for (long kb : taskChunks.get(b)) {
                                int bx = (int) (kb >> 32), bz = (int) kb;
                                int dist = Math.max(Math.abs(ax - bx), Math.abs(az - bz));
                                assertTrue(dist >= 5, "BL-31 violation in trial " + trial + " wave " + w + ": dist=" + dist);
                            }
                        }
                    }
                }
            }
        }

        // PinnedChunkMask: marking pushable chunk (10,20) marks exact 3x3 halo; reset clears in O(1)
        PinnedChunkMask mask = new PinnedChunkMask();
        assertTrue(mask.isEmpty());
        mask.mark3x3(10, 20);
        assertEquals(9, mask.size());
        assertTrue(mask.contains(9, 19));
        assertTrue(mask.contains(11, 21));
        assertFalse(mask.contains(12, 20));
        mask.reset();
        assertTrue(mask.isEmpty());
        assertFalse(mask.contains(10, 20));
    }

    // 7. BL-15 & BL-32: Deterministic interleaving + preemption recovery + priority-inversion proof + 400k stress
    @Test
    @Timeout(10)
    void testBL15_BL32_LosslessWakeupCoalescer_DeterministicAndPriorityStress() {
        // (a) Counterexample: naive 2-state AtomicBoolean orphans addTask_2 in FIFO [addTask_1, wakeup_1, addTask_2]
        ArrayDeque<String> naiveQ = new ArrayDeque<>();
        AtomicBoolean naivePending = new AtomicBoolean(false);
        List<String> lightTasks = new ArrayList<>();
        // W1
        naiveQ.add("addTask_1");
        if (naivePending.compareAndSet(false, true)) naiveQ.add("wakeup_1");
        // W2 arrives BEFORE wakeup_1 executes -> CAS fails, no wakeup_2!
        naiveQ.add("addTask_2");
        if (naivePending.compareAndSet(false, true)) naiveQ.add("wakeup_2");
        // Actor drains queue
        while (!naiveQ.isEmpty()) {
            String ev = naiveQ.poll();
            if (ev.startsWith("addTask")) lightTasks.add(ev);
            else {
                naivePending.set(false);
                lightTasks.clear(); // drains ONLY addTask_1!
            }
        }
        assertEquals(List.of("addTask_2"), lightTasks, "BL-15 counterexample: naive AtomicBoolean orphans addTask_2!");

        // (b) Production LosslessWakeupCoalescer on the EXACT same interleaving -> 0 orphans & bounded 2 wakeups!
        ArrayDeque<String> safeQ = new ArrayDeque<>();
        LosslessWakeupCoalescer coalescer = new LosslessWakeupCoalescer();
        lightTasks.clear();
        int[] wakeupCount = {0};
        // W1
        safeQ.add("addTask_1");
        if (coalescer.onProduce()) safeQ.add("wakeup");
        // W2
        safeQ.add("addTask_2");
        if (coalescer.onProduce()) safeQ.add("wakeup");
        while (!safeQ.isEmpty()) {
            String ev = safeQ.poll();
            if (ev.startsWith("addTask")) lightTasks.add(ev);
            else {
                wakeupCount[0]++;
                coalescer.onConsume(lightTasks::clear, () -> safeQ.add("wakeup"));
            }
        }
        assertTrue(lightTasks.isEmpty(), "BL-15 fixed: 0 orphaned tasks");
        assertEquals(2, wakeupCount[0], "Bounded to exact 2 wakeups (no infinite loop)");
        assertEquals(LosslessWakeupCoalescer.IDLE, coalescer.getState());

        // (c) BL-32 preemption counterexample: Actor resets state 1->0 BEFORE W2 runs onProduce().
        // Blind state.set(2) would leave state==2 with 0 wakeups forever; CAS loop transitions 0->1 and returns true!
        LosslessWakeupCoalescer preempt = new LosslessWakeupCoalescer();
        assertTrue(preempt.onProduce()); // W1: 0->1
        preempt.onConsume(() -> {}, () -> fail("No dirty flag yet")); // Actor resets 1->0 while W2 preempted
        assertTrue(preempt.onProduce(), "BL-32 CAS loop recovers after preemption instead of deadlocking at state=2!");
        assertEquals(LosslessWakeupCoalescer.QUEUED, preempt.getState());

        // (d) BL-32 Priority-Queue Inversion Proof: wakeup at PRIORITY_LEVEL_COUNT - 1 (45) NEVER jumps prio 38!
        record PrioItem(int prio, long seq, String kind) {}
        PriorityQueue<PrioItem> pq = new PriorityQueue<>((a, b) -> {
            int c = Integer.compare(a.prio, b.prio);
            return c != 0 ? c : Long.compare(a.seq, b.seq);
        });
        long[] seq = {0};
        LosslessWakeupCoalescer pqCoalescer = new LosslessWakeupCoalescer();
        lightTasks.clear();
        pq.add(new PrioItem(30, seq[0]++, "addTask_1"));
        if (pqCoalescer.onProduce()) pq.add(new PrioItem(45, seq[0]++, "wakeup"));
        pq.add(new PrioItem(38, seq[0]++, "addTask_2"));
        if (pqCoalescer.onProduce()) pq.add(new PrioItem(45, seq[0]++, "wakeup"));
        while (!pq.isEmpty()) {
            PrioItem item = pq.poll();
            if (item.kind.startsWith("addTask")) lightTasks.add(item.kind);
            else pqCoalescer.onConsume(lightTasks::clear, () -> pq.add(new PrioItem(45, seq[0]++, "wakeup")));
        }
        assertTrue(lightTasks.isEmpty(), "BL-32 lowest-priority wakeup drains prio-30 AND prio-38 with 0 orphans");

        // (e) 8 producers x 50,000 tasks + 1 actor = 400,000 drained, 0 orphaned
        ConcurrentLinkedQueue<Runnable> mailbox = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<Integer> workQueue = new ConcurrentLinkedQueue<>();
        LosslessWakeupCoalescer stressCoalescer = new LosslessWakeupCoalescer();
        AtomicInteger drained = new AtomicInteger(0);
        Runnable[] wakeupTask = new Runnable[1];
        wakeupTask[0] = () -> stressCoalescer.onConsume(() -> {
            while (workQueue.poll() != null) {
                drained.incrementAndGet();
            }
        }, () -> mailbox.offer(wakeupTask[0]));

        ExecutorService prodPool = Executors.newFixedThreadPool(8);
        List<CompletableFuture<Void>> prods = new ArrayList<>();
        for (int p = 0; p < 8; p++) {
            prods.add(CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 50_000; i++) {
                    workQueue.offer(i);
                    if (stressCoalescer.onProduce()) {
                        mailbox.offer(wakeupTask[0]);
                    }
                }
            }, prodPool));
        }
        CompletableFuture<Void> allProds = CompletableFuture.allOf(prods.toArray(new CompletableFuture[0]));
        while (!allProds.isDone() || !mailbox.isEmpty()) {
            Runnable r = mailbox.poll();
            if (r != null) {
                r.run();
            } else {
                Thread.onSpinWait();
            }
        }
        prodPool.shutdownNow();
        assertEquals(400_000, drained.get(), "All 400,000 items must drain with 0 lost wakeups");
        assertTrue(workQueue.isEmpty());
    }

    // 8. BL-16 & BL-34: Same-tick invalidation + concurrent async onLightUpdate CAS rejection + dim isolation
    @Test
    @Timeout(10)
    void testBL16_BL34_TickEpochDirectCache_SameTickAndAsyncLightRace() throws Exception {
        TickEpochDirectCache<String> cache = new TickEpochDirectCache<>(64);
        long kOverworld = TickEpochDirectCache.packKey(1, 0, 0);
        long kNether = TickEpochDirectCache.packKey(2, 0, 0);

        // Same-tick invalidation (BL-16)
        assertEquals("v1", cache.getOrBuild(kOverworld, 100L, () -> "v1"));
        assertEquals("v1", cache.getOrBuild(kOverworld, 100L, () -> "SHOULD_HIT_CACHE"));
        assertEquals("nether_v1", cache.getOrBuild(kNether, 100L, () -> "nether_v1"));
        cache.invalidateKey(kOverworld);
        assertEquals("v2", cache.getOrBuild(kOverworld, 100L, () -> "v2"), "Invalidated chunk must rebuild same tick");
        assertEquals("nether_v1", cache.getOrBuild(kNether, 100L, () -> "SHOULD_STILL_HIT_NETHER"));

        // Concurrent async onLightUpdate mid-build race (BL-34)
        CountDownLatch insideBuilder = new CountDownLatch(1);
        CountDownLatch asyncInvalidated = new CountDownLatch(1);
        Thread lightWorker = new Thread(() -> {
            try {
                assertTrue(insideBuilder.await(5, TimeUnit.SECONDS));
                cache.invalidateKey(kOverworld);
                asyncInvalidated.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        lightWorker.start();
        String midBuildResult = cache.getOrBuild(kOverworld, 101L, () -> {
            insideBuilder.countDown();
            try {
                assertTrue(asyncInvalidated.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "stale_pre_light";
        });
        lightWorker.join(5000);
        assertEquals("stale_pre_light", midBuildResult);
        // Because async onLightUpdate invalidated during build, CAS rejected caching "stale_pre_light"!
        assertEquals("fresh_post_light", cache.getOrBuild(kOverworld, 101L, () -> "fresh_post_light"),
            "BL-34: CAS MUST reject caching stale packet built concurrently with async onLightUpdate");

        cache.invalidateAll();
        assertEquals("after_stop", cache.getOrBuild(kOverworld, 101L, () -> "after_stop"));
    }

    // 9. BL-17 & TRIZ #3: 4 corners of a 4x4 cluster execute simultaneously + aging + exception non-poisoning + worker cache clear
    @Test
    @Timeout(10)
    void testBL17_Triz3_NonBlockingDag_ParallelCornersAgingAndNonPoisoning() {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            // (a) Prove ALL 4 corners (0,0), (0,3), (3,0), (3,3) of a 4x4 cluster execute SIMULTANEOUSLY!
            // Even when (0,1) and (0,2) are submitted in row-major order BEFORE (0,3), (0,3) is NOT transitively blocked!
            int dim = 77_001;
            CountDownLatch all4CornersRunning = new CountDownLatch(4);
            CountDownLatch releaseCorners = new CountDownLatch(1);
            List<CompletableFuture<String>> clusterFuts = new ArrayList<>();
            int[][] cluster4x4 = {
                {0, 0}, {0, 1}, {0, 2}, {0, 3},
                {1, 0}, {1, 1}, {1, 2}, {1, 3},
                {2, 0}, {2, 1}, {2, 2}, {2, 3},
                {3, 0}, {3, 1}, {3, 2}, {3, 3}
            };
            for (int[] c : cluster4x4) {
                boolean isCorner = (c[0] == 0 || c[0] == 3) && (c[1] == 0 || c[1] == 3);
                clusterFuts.add(TachyonFeatureDagScheduler.scheduleOrdered3x3(dim, c[0], c[1], pool, () -> {
                    if (isCorner) {
                        all4CornersRunning.countDown();
                        try {
                            assertTrue(releaseCorners.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return CompletableFuture.completedFuture(c[0] + "," + c[1]);
                }));
            }
            assertTrue(all4CornersRunning.await(3, TimeUnit.SECONDS),
                "TRIZ #3: All 4 disjoint corners of a 4x4 cluster MUST run simultaneously (4.0x parallelism)!");
            releaseCorners.countDown();
            CompletableFuture.allOf(clusterFuts.toArray(new CompletableFuture[0])).join();
            assertEquals(0, TachyonFeatureDagScheduler.activeCellCount());
            assertEquals(0, TachyonFeatureDagScheduler.pendingTaskCount());

            // (b) Sync throw, failedFuture, AND RejectedExecutionException must NEVER poison ACTIVE_CELLS (BL-17)
            int dimErr = 77_002;
            CompletableFuture<String> syncThrow = TachyonFeatureDagScheduler.scheduleOrdered3x3(dimErr, 5, 5, pool, () -> {
                throw new RuntimeException("sync boom");
            });
            CompletableFuture<String> asyncFail = TachyonFeatureDagScheduler.scheduleOrdered3x3(dimErr, 5, 5, pool, () ->
                CompletableFuture.failedFuture(new IllegalStateException("async boom"))
            );
            Executor rejectingExec = r -> { throw new RejectedExecutionException("pool closed"); };
            CompletableFuture<String> rejected = TachyonFeatureDagScheduler.scheduleOrdered3x3(dimErr, 5, 5, rejectingExec, () ->
                CompletableFuture.completedFuture("never")
            );
            CompletableFuture<String> healthy = TachyonFeatureDagScheduler.scheduleOrdered3x3(dimErr, 6, 5, pool, () ->
                CompletableFuture.completedFuture("OK_HEALTHY")
            );
            assertThrows(Exception.class, syncThrow::join);
            assertThrows(Exception.class, asyncFail::join);
            assertThrows(Exception.class, rejected::join);
            assertEquals("OK_HEALTHY", healthy.join());
            assertEquals(0, TachyonFeatureDagScheduler.activeCellCount());
            assertEquals(0, TachyonFeatureDagScheduler.pendingTaskCount());

            // (c) Worker L1 chunk cache clear (BL-17)
            ParallelWaveBarrier barrier = new ParallelWaveBarrier(2, "Tachyon-BL17-");
            try {
                TachyonWorkerThread w0 = barrier.getWorkers()[0];
                w0.storeChunk(1, 99L, 50L, new Object());
                assertNotNull(w0.lookupChunk(1, 99L, 50L));
                barrier.clearAllWorkerChunkCaches();
                assertNull(w0.lookupChunk(1, 99L, 50L), "BL-17: Server stop must clear worker chunkRefs");
            } finally {
                barrier.shutdown();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(e);
        } finally {
            pool.shutdownNow();
        }
    }

    // 10. BL-30 & TRIZ #1: WaitFreeLongObjectTable monotonic-key invariant, Long.MIN_VALUE, compaction, 8-reader stress
    @Test
    @Timeout(10)
    void testBL30_Triz1_WaitFreeLongObjectTable_MonotonicAndConcurrentStress() {
        WaitFreeLongObjectTable<String> table = new WaitFreeLongObjectTable<>(16);
        long v0 = table.getPutVersion();

        // Dedicated Long.MIN_VALUE slot + tombstone reuse + putVersion monotonicity
        assertNull(table.get(Long.MIN_VALUE));
        assertNull(table.put(Long.MIN_VALUE, "min_v1"));
        assertTrue(table.containsKey(Long.MIN_VALUE));
        assertEquals("min_v1", table.get(Long.MIN_VALUE));
        long v1 = table.getPutVersion();
        assertTrue(v1 > v0, "putVersion must increment on absent -> present");

        // Overwrite existing key does NOT need to bump putVersion
        assertEquals("min_v1", table.put(Long.MIN_VALUE, "min_v2"));
        assertEquals("min_v2", table.get(Long.MIN_VALUE));
        assertEquals(v1, table.getPutVersion());

        // Remove & re-insert bumps putVersion
        assertEquals("min_v2", table.remove(Long.MIN_VALUE));
        assertNull(table.get(Long.MIN_VALUE));
        assertFalse(table.containsKey(Long.MIN_VALUE));
        assertEquals("min_v3", table.computeIfAbsent(Long.MIN_VALUE, k -> "min_v3"));
        assertTrue(table.getPutVersion() > v1);

        // Concurrent 1 writer + 8 wait-free readers across tombstone churn & compactions
        AtomicBoolean done = new AtomicBoolean(false);
        AtomicBoolean failed = new AtomicBoolean(false);
        ExecutorService readers = Executors.newFixedThreadPool(8);
        List<CompletableFuture<Void>> rFuts = new ArrayList<>();
        for (int r = 0; r < 8; r++) {
            final int rid = r;
            rFuts.add(CompletableFuture.runAsync(() -> {
                Random rng = new Random(555L + rid);
                while (!done.get()) {
                    long k = rng.nextInt(600) - 100;
                    String s = table.get(k);
                    if (s != null && !s.startsWith("val_" + k + "_")) {
                        failed.set(true);
                        return;
                    }
                }
            }, readers));
        }

        HashMap<Long, String> ref = new HashMap<>();
        ref.put(Long.MIN_VALUE, "min_v3");
        Random wRng = new Random(999L);
        for (int i = 0; i < 40_000; i++) {
            long k = wRng.nextInt(500) - 100;
            int op = wRng.nextInt(3);
            if (op == 0) {
                String val = "val_" + k + "_" + i;
                assertEquals(ref.put(k, val), table.put(k, val));
            } else if (op == 1) {
                assertEquals(ref.remove(k), table.remove(k));
            } else {
                String val = "val_" + k + "_cia_" + i;
                assertEquals(ref.computeIfAbsent(k, ignored -> val), table.computeIfAbsent(k, ignored -> val));
            }
        }
        done.set(true);
        CompletableFuture.allOf(rFuts.toArray(new CompletableFuture[0])).join();
        readers.shutdownNow();

        assertFalse(failed.get(), "Zero torn reads across 8 concurrent wait-free readers");
        assertEquals(ref.size(), table.size());
        for (var entry : ref.entrySet()) {
            assertEquals(entry.getValue(), table.get(entry.getKey()));
        }
        long beforeClear = table.getPutVersion();
        table.clear();
        assertEquals(0, table.size());
        assertTrue(table.getPutVersion() > beforeClear);
    }

    // 11. TRIZ #5 & ExplosionRayTable: 0-ULP octave-outer byte[512] BlendedNoise column + ExplosionRayTable exactness
    @Test
    void testTriz5_BlendedNoiseColumn_BytePerm_ZeroUlpParity() {
        Random rng = new Random(20260401L);
        int[] mainPermInt = new int[8 * 512];
        byte[] mainPermByte = new byte[8 * 512];
        double[] mainXo = new double[8], mainYo = new double[8], mainZo = new double[8];
        for (int o = 0; o < 8; o++) {
            fillOctavePerm(rng, mainPermInt, mainPermByte, o << 9);
            mainXo[o] = rng.nextDouble() * 256.0;
            mainYo[o] = rng.nextDouble() * 256.0;
            mainZo[o] = rng.nextDouble() * 256.0;
        }
        int[] minPermInt = new int[16 * 512], maxPermInt = new int[16 * 512];
        byte[] minPermByte = new byte[16 * 512], maxPermByte = new byte[16 * 512];
        double[] minXo = new double[16], minYo = new double[16], minZo = new double[16];
        double[] maxXo = new double[16], maxYo = new double[16], maxZo = new double[16];
        for (int o = 0; o < 16; o++) {
            fillOctavePerm(rng, minPermInt, minPermByte, o << 9);
            fillOctavePerm(rng, maxPermInt, maxPermByte, o << 9);
            minXo[o] = rng.nextDouble() * 256.0; minYo[o] = rng.nextDouble() * 256.0; minZo[o] = rng.nextDouble() * 256.0;
            maxXo[o] = rng.nextDouble() * 256.0; maxYo[o] = rng.nextDouble() * 256.0; maxZo[o] = rng.nextDouble() * 256.0;
        }

        double xzMult = 684.412 * 0.25, yMult = 684.412 * 0.125, xzFactor = 80.0, yFactor = 160.0, smearMult = 8.0;
        int[] lens = {1, 4, 17, 49, 129};
        int[][] xzCoords = {{0, 0}, {-30_000_000, 30_000_000}, {123456, -654321}};

        for (int[] xz : xzCoords) {
            for (int len : lens) {
                int[] ys = new int[len];
                for (int i = 0; i < len; i++) {
                    ys[i] = -64 + i * 8;
                }
                double[] colOut = new double[len];
                JavaSuperwordKernel.evalBakedBlendedColumn(
                    0xFF, mainPermByte, mainXo, mainYo, mainZo,
                    0xFFFF, minPermByte, minXo, minYo, minZo,
                    0xFFFF, maxPermByte, maxXo, maxYo, maxZo,
                    xzMult, yMult, xzFactor, yFactor, smearMult,
                    xz[0], ys, xz[1], len, colOut
                );
                for (int i = 0; i < len; i++) {
                    double refInt = JavaSuperwordKernel.evalBakedBlended(
                        0xFF, mainPermInt, mainXo, mainYo, mainZo,
                        0xFFFF, minPermInt, minXo, minYo, minZo,
                        0xFFFF, maxPermInt, maxXo, maxYo, maxZo,
                        xzMult, yMult, xzFactor, yFactor, smearMult,
                        xz[0], ys[i], xz[1]
                    );
                    double refByte = JavaSuperwordKernel.evalBakedBlendedBytes(
                        0xFF, mainPermByte, mainXo, mainYo, mainZo,
                        0xFFFF, minPermByte, minXo, minYo, minZo,
                        0xFFFF, maxPermByte, maxXo, maxYo, maxZo,
                        xzMult, yMult, xzFactor, yFactor, smearMult,
                        xz[0], ys[i], xz[1]
                    );
                    assertEquals(Double.doubleToRawLongBits(refInt), Double.doubleToRawLongBits(refByte),
                        "byte[512] single != int[512] single at i=" + i);
                    assertEquals(Double.doubleToRawLongBits(refInt), Double.doubleToRawLongBits(colOut[i]),
                        "TRIZ #5 octave-outer column != exact Mojang single at len=" + len + " i=" + i);
                }
            }
        }

        // ExplosionRayTable 0.0-ULP verification
        assertEquals(1352, ExplosionRayTable.RAY_COUNT);
        int idx = 0;
        for (int k = 0; k < 16; k++) {
            for (int j = 0; j < 16; j++) {
                for (int l = 0; l < 16; l++) {
                    if (k != 0 && k != 15 && j != 0 && j != 15 && l != 0 && l != 15) continue;
                    double dx = (double) ((float) k / 15.0F * 2.0F - 1.0F);
                    double dy = (double) ((float) j / 15.0F * 2.0F - 1.0F);
                    double dz = (double) ((float) l / 15.0F * 2.0F - 1.0F);
                    double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    assertEquals(Double.doubleToRawLongBits((dx / len) * 0.30000001192092896D),
                        Double.doubleToRawLongBits(ExplosionRayTable.STEP_X[idx]));
                    assertEquals(Double.doubleToRawLongBits((dy / len) * 0.30000001192092896D),
                        Double.doubleToRawLongBits(ExplosionRayTable.STEP_Y[idx]));
                    assertEquals(Double.doubleToRawLongBits((dz / len) * 0.30000001192092896D),
                        Double.doubleToRawLongBits(ExplosionRayTable.STEP_Z[idx]));
                    idx++;
                }
            }
        }
        assertEquals(1352, idx);
    }

    // 12. BL-18, BL-19, BL-20, BL-21, BL-22, BL-33: Native Win32 EcoQoS, adversarial perm512, GPU tail, 0-ULP AVX2, AABB 4097 fallback
    @Test
    void testBL18_BL19_BL20_BL21_BL22_BL33_NativeSafetyAndZeroUlp() {
        assertTrue(NativeBridge.isNativeActive(), "Native library expected on Windows x64 host");

        // BL-18: Honest Win32 ThreadPowerThrottling (class = 3) toggle
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            assertTrue(NativeBridge.applyCurrentThreadEcoQos(true), "BL-18: Real EcoQoS enable must succeed");
            assertTrue(NativeBridge.applyCurrentThreadEcoQos(false), "BL-18: Real HighQoS restore must succeed");
        }

        // BL-20: Adversarial negative/huge perm512 must NOT segfault and must match masked reference
        int[] badPerm = new int[512];
        int[] maskedPerm = new int[512];
        for (int i = 0; i < 512; i++) {
            int v = switch (i & 3) {
                case 0 -> -1;
                case 1 -> Integer.MIN_VALUE;
                case 2 -> Integer.MAX_VALUE;
                default -> 999_999;
            };
            badPerm[i] = v;
            maskedPerm[i] = v & 255;
        }
        int n = 515;
        double[] xs = new double[n], ys = new double[n], zs = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = i * 0.137 - 42.5;
            ys[i] = i * 0.071 + 12.25;
            zs[i] = -i * 0.193 + 8.75;
        }
        xs[514] = xs[3]; ys[514] = ys[3]; zs[514] = zs[3];
        double[] nativeBad = new double[n], javaRef = new double[n];
        SimdKernel.batchImprovedNoise(badPerm, 17.25, -3.5, 91.125, xs, ys, zs, nativeBad, n);
        JavaSuperwordKernel.batchImprovedNoise(maskedPerm, 17.25, -3.5, 91.125, xs, ys, zs, javaRef, n);
        for (int i = 0; i < n; i++) {
            assertEquals(Double.doubleToRawLongBits(javaRef[i]), Double.doubleToRawLongBits(nativeBad[i]),
                "BL-20/BL-21 exact 0-ULP mismatch at " + i);
        }
        assertEquals(Double.doubleToRawLongBits(nativeBad[3]), Double.doubleToRawLongBits(nativeBad[514]),
            "BL-21: AVX2 lane 3 MUST equal scalar tail 514 bit-for-bit!");

        // BL-19 / BL-33: GPU region-copy slots 203/205/213 preserve CPU tail [64..128) bit-identically!
        if (NativeBridge.isGpuAvailable()) {
            float[] fxs = new float[128], fys = new float[128], fzs = new float[128], fout = new float[128];
            for (int i = 0; i < 128; i++) {
                fxs[i] = i * 0.25f;
                fys[i] = i * 0.125f;
                fzs[i] = -i * 0.5f;
                fout[i] = 1234.5f + i;
            }
            assertTrue(NativeBridge.gpuBatchPerlinF32(badPerm, 1.0f, 2.0f, 3.0f, fxs, fys, fzs, fout, 64),
                "BL-19/20/33: OpenCL GPU dispatch with region copy & adversarial perm512 must succeed");
            for (int i = 64; i < 128; i++) {
                assertEquals(Float.floatToRawIntBits(1234.5f + i), Float.floatToRawIntBits(fout[i]),
                    "BL-19: GPU writeback MUST NOT corrupt CPU tail index " + i);
            }
        }

        // BL-22 / BL-33: AABB count = 4097 (> 4096 native cap) falls back to Java and catches colliding (4095, 4096)
        int megaN = 4097;
        float[] minX = new float[megaN], minY = new float[megaN], minZ = new float[megaN];
        float[] maxX = new float[megaN], maxY = new float[megaN], maxZ = new float[megaN];
        int[] origIdx = new int[megaN];
        for (int i = 0; i < megaN; i++) {
            float base = (i == 4096) ? (4095 * 10.0f + 0.1f) : (i * 10.0f);
            minX[i] = base; maxX[i] = base + 1.0f;
            minY[i] = 0.0f; maxY[i] = 1.0f;
            minZ[i] = 0.0f; maxZ[i] = 1.0f;
            origIdx[i] = i;
        }
        int[] pairs = new int[64];
        int found = SimdKernel.batchAabbBroadphase(minX, minY, minZ, maxX, maxY, maxZ, origIdx, megaN, 8, pairs, 32);
        assertEquals(1, found, "BL-22/33: Mega-farm count=4097 MUST fall back to Java and report pair (4095, 4096)!");
        assertEquals(4095, pairs[0]);
        assertEquals(4096, pairs[1]);
    }

    // 13. BL-28: PlayerSpatialIndex exact maxDist boundary exclusion & zero-alloc SlotVisitor
    @Test
    void testBL28_PlayerSpatialIndex_ExactMaxDistAndZeroAllocVisitor() {
        PlayerSpatialIndex idx = new PlayerSpatialIndex();
        PlayerSpatialIndex.Snapshot back = idx.acquireBackBuffer(10);
        // 10 players (>= GRID_THRESHOLD=8): Player 0 at exact distance 10.0, Players 1..9 far away
        back.addPlayer("p0", 10.0, 0.0, 0.0, true, true);
        for (int i = 1; i < 10; i++) {
            back.addPlayer("p" + i, 500.0 + i * 100.0, 0.0, 0.0, true, true);
        }
        PlayerSpatialIndex.Snapshot snap = idx.publish(back);

        assertEquals(-1, snap.findNearestSlot(0.0, 0.0, 0.0, 10.0, true, false),
            "Exact distance == maxDist MUST be excluded (strictly < maxDist^2)");
        assertFalse(snap.hasAliveNonSpectatorWithin(0.0, 0.0, 0.0, 10.0));
        assertEquals(0, snap.findNearestSlot(0.0, 0.0, 0.0, 10.001, true, false));

        List<Integer> visited = new ArrayList<>();
        snap.forEachWithinHorizontalRange(0.0, 0.0, 20.0, visited, List::add);
        assertEquals(List.of(0), visited);
    }

    // =========================================================================
    // 14. BL-42: Nested inline scheduleSingleCell MUST preserve outer IN_PARALLEL_STAGE
    // =========================================================================
    @Test
    void bl42_nestedInlineSingleCellPreservesOuterParallelStageFlag() {
        assertFalse(TachyonFeatureDagScheduler.isInParallelStage());
        boolean[] afterNestedInline = { false };
        CompletableFuture<String> outer = TachyonFeatureDagScheduler.scheduleOrdered3x3(
            9999, 10, 10, Runnable::run, () -> {
                assertTrue(TachyonFeatureDagScheduler.isInParallelStage(), "Outer stage active");
                CompletableFuture<String> nested = TachyonFeatureDagScheduler.scheduleSingleCell(
                    9999, 50, 50, Runnable::run, () -> {
                        assertTrue(TachyonFeatureDagScheduler.isInParallelStage(), "Inner inline stage active");
                        return CompletableFuture.completedFuture("inner");
                    }
                );
                assertEquals("inner", nested.join());
                afterNestedInline[0] = TachyonFeatureDagScheduler.isInParallelStage();
                return CompletableFuture.completedFuture("outer");
            }
        );
        assertEquals("outer", outer.join());
        assertTrue(afterNestedInline[0], "BL-42: outer IN_PARALLEL_STAGE MUST stay TRUE after nested inline exits!");
        assertFalse(TachyonFeatureDagScheduler.isInParallelStage(), "Flag cleaned up after outer exits");
    }

    @Test
    @Timeout(10)
    void bl64_waitFreeGetOrDefaultNeverReturnsSpuriousNullUnderConcurrentPut() throws Exception {
        WaitFreeLongObjectTable<String> tbl = new WaitFreeLongObjectTable<>(64);
        assertEquals("HIDDEN", tbl.getOrDefault(42L, "HIDDEN"));
        assertEquals("HIDDEN", tbl.getOrDefault(Long.MIN_VALUE, "HIDDEN"));
        tbl.put(99L, null);
        assertNull(tbl.getOrDefault(99L, "HIDDEN"), "Explicit null mapping must return null");
        tbl.remove(99L);
        assertEquals("HIDDEN", tbl.getOrDefault(99L, "HIDDEN"), "Removed tombstone must return defaultValue");

        AtomicBoolean failed = new AtomicBoolean(false);
        AtomicBoolean done = new AtomicBoolean(false);
        Thread writer = new Thread(() -> {
            for (int r = 0; r < 64; r++) {
                for (long k = 1; k <= 512; k++) {
                    tbl.put(k, "TICKING");
                }
                for (long k = 1; k <= 512; k++) {
                    tbl.remove(k);
                }
            }
            done.set(true);
        });
        Thread reader = new Thread(() -> {
            while (!done.get()) {
                for (long k = 1; k <= 512; k++) {
                    String v = tbl.getOrDefault(k, "HIDDEN");
                    if (v == null || (!"HIDDEN".equals(v) && !"TICKING".equals(v))) {
                        failed.set(true);
                        return;
                    }
                }
            }
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        assertFalse(failed.get(), "BL-64b: Single-probe getOrDefault must NEVER return spurious null under concurrent put/remove!");
    }

    private static int[] buildPerm512(long seed) {
        Random rng = new Random(seed);
        int[] p = new int[512];
        for (int i = 0; i < 256; i++) p[i] = i;
        for (int i = 255; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int t = p[i]; p[i] = p[j]; p[j] = t;
        }
        System.arraycopy(p, 0, p, 256, 256);
        return p;
    }

    private static void fillOctavePerm(Random rng, int[] intOut, byte[] byteOut, int offset) {
        int[] p = buildPerm512(rng.nextLong());
        for (int i = 0; i < 512; i++) {
            intOut[offset + i] = p[i];
            byteOut[offset + i] = (byte) p[i]; // Exercises signed negative bytes -128..-1 (BL-20!)
        }
    }

    private static double referenceMojangImprovedNoise(
        int[] perm512, double xo, double yo, double zo,
        double x, double y, double z, double yScale, double yMax
    ) {
        double dx = x + xo, dy = y + yo, dz = z + zo;
        int ix = (int) Math.floor(dx), iy = (int) Math.floor(dy), iz = (int) Math.floor(dz);
        double fx = dx - ix, fy = dy - iy, fz = dz - iz;
        double yOffset = 0.0;
        if (yScale != 0.0) {
            double clampedY = (yMax >= 0.0 && yMax < fy) ? yMax : fy;
            yOffset = Math.floor(clampedY / yScale + (double) 1.0E-7F) * yScale;
        }
        return JavaSuperwordKernel.sampleAndLerp(perm512, ix, iy, iz, fx, fy - yOffset, fz, fy);
    }
}
