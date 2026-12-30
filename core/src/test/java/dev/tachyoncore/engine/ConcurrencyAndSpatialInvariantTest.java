package dev.tachyoncore.engine;

import static org.junit.jupiter.api.Assertions.*;

import dev.tachyoncore.engine.ai.EpochLongObjectTable;
import dev.tachyoncore.engine.ai.TemporalAiLodController;
import dev.tachyoncore.engine.chunk.AsyncRegionIoCache;
import dev.tachyoncore.engine.chunk.PredictiveChunkPrioritizer;
import dev.tachyoncore.engine.memory.SlabBufferPool;
import dev.tachyoncore.engine.network.FastVarInt;
import dev.tachyoncore.engine.scheduler.ParallelWaveBarrier;
import dev.tachyoncore.engine.scheduler.PidGovernor;
import dev.tachyoncore.engine.spatial.DeferredMutationJournal;
import dev.tachyoncore.engine.spatial.Morton3D;
import dev.tachyoncore.engine.spatial.SpatialIslandPartitioner;
import dev.tachyoncore.engine.worldgen.TachyonFeatureDagScheduler;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class ConcurrencyAndSpatialInvariantTest {
    @Test
    void spatialPartitionerGuaranteesMinChebyshevDistance4AcrossAllWaves() {
        int n = 5000;
        Random rng = new Random(2026L);
        int[] cx = new int[n];
        int[] cz = new int[n];

        // Mix: 2500 entities in a giant dense 20x20 spawn cluster + 2500 across 25 sparse islands
        for (int i = 0; i < 2500; i++) {
            cx[i] = rng.nextInt(20) - 10;
            cz[i] = rng.nextInt(20) - 10;
        }
        for (int i = 2500; i < n; i++) {
            int island = i % 25;
            cx[i] = 100 + (island % 5) * 12 + rng.nextInt(2);
            cz[i] = 100 + (island / 5) * 12 + rng.nextInt(2);
        }

        SpatialIslandPartitioner partitioner = new SpatialIslandPartitioner();
        SpatialIslandPartitioner.ExecutionPlan plan = partitioner.partition(cx, cz, n);

        assertTrue(plan.waveCount >= 2, "Expected Wave 0 disjoint islands + mega-island 4x4 stride waves");
        assertTrue(plan.islandCount >= 26, "Expected >=26 distinct islands, got " + plan.islandCount);

        boolean[] visited = new boolean[n];
        int totalVisited = 0;

        for (int w = 0; w < plan.waveCount; w++) {
            int ws = plan.waveTaskStart[w];
            int we = plan.waveTaskEnd[w];

            // Gather all chunks owned by each task in this wave
            List<Set<Long>> taskChunks = new ArrayList<>();
            for (int t = ws; t < we; t++) {
                Set<Long> owned = new HashSet<>();
                for (int k = plan.taskStart[t]; k < plan.taskEnd[t]; k++) {
                    int e = plan.entityIndices[k];
                    assertFalse(visited[e], "Entity visited twice: " + e);
                    visited[e] = true;
                    totalVisited++;
                    owned.add(SpatialIslandPartitioner.packChunkKey(cx[e], cz[e]));
                }
                taskChunks.add(owned);
            }

            // Mathematical proof check: NO two distinct concurrent tasks in the same wave may own chunks within Chebyshev <= 3
            for (int a = 0; a < taskChunks.size(); a++) {
                for (int b = a + 1; b < taskChunks.size(); b++) {
                    for (long ka : taskChunks.get(a)) {
                        int ax = (int) (ka >> 32);
                        int az = (int) ka;
                        for (long kb : taskChunks.get(b)) {
                            int bx = (int) (kb >> 32);
                            int bz = (int) kb;
                            int chebyshev = Math.max(Math.abs(ax - bx), Math.abs(az - bz));
                            assertTrue(chebyshev >= SpatialIslandPartitioner.MIN_CHEBYSHEV_SEPARATION,
                                "Spatial race violation in wave " + w + ": (" + ax + "," + az + ") vs ("
                                + bx + "," + bz + ") dist=" + chebyshev);
                        }
                    }
                }
            }
        }
        assertEquals(n, totalVisited, "Every entity must be executed exactly once");
    }

    @Test
    void parallelWaveBarrierDeadlockFreeWithQueueOnlyMainThreadPump() {
        ParallelWaveBarrier barrier = new ParallelWaveBarrier(12, "Tachyon-TestWorker-");
        try {
            ConcurrentLinkedQueue<Runnable> mainThreadQueue = new ConcurrentLinkedQueue<>();
            AtomicInteger totalWork = new AtomicInteger(0);
            AtomicInteger pumpedChunks = new AtomicInteger(0);

            for (int wave = 0; wave < 200; wave++) {
                final int waveId = wave;
                int tasks = 128;
                barrier.executeWave(tasks, idx -> {
                    // Every 16th task simulates an off-thread chunk miss requesting main-thread resolution
                    if ((idx & 15) == 0 && Thread.currentThread().getName().startsWith("Tachyon-TestWorker-")) {
                        CompletableFuture<Integer> fut = new CompletableFuture<>();
                        mainThreadQueue.add(() -> {
                            pumpedChunks.incrementAndGet();
                            fut.complete(waveId + idx);
                        });
                        assertEquals(waveId + idx, fut.join());
                    }
                    totalWork.incrementAndGet();
                }, () -> {
                    Runnable r = mainThreadQueue.poll();
                    if (r != null) {
                        r.run();
                        return true;
                    }
                    return false;
                });
            }
            assertEquals(200 * 128, totalWork.get());
            assertTrue(pumpedChunks.get() > 0, "Expected main-thread queue-only pump to resolve worker requests");
        } finally {
            barrier.shutdown();
        }
    }

    @Test
    void parallelWaveBarrierRapidMicroWavesNoGenerationSkewHang() {
        ParallelWaveBarrier barrier = new ParallelWaveBarrier(16, "Tachyon-SkewTest-");
        try {
            AtomicInteger executed = new AtomicInteger(0);
            int expected = 0;
            // 25,000 rapid count=2..6 micro-waves reproduce 4-island wave transitions under OS wakeup jitter
            for (int wave = 0; wave < 25_000; wave++) {
                int count = 2 + (wave % 5);
                expected += count;
                barrier.executeWave(count, idx -> executed.incrementAndGet(), null);
            }
            assertEquals(expected, executed.get(), "Every micro-wave slice must execute exactly once without hang");
        } finally {
            barrier.shutdown();
        }
    }

    @Test
    void deferredMutationJournalReplaysInCanonicalEntityIdOrder() {
        DeferredMutationJournal j1 = new DeferredMutationJournal();
        DeferredMutationJournal j2 = new DeferredMutationJournal();
        List<String> order = new ArrayList<>();

        j1.record(42, () -> order.add("42-a"));
        j1.record(5, () -> order.add("5-a"));
        j2.record(10, () -> order.add("10-a"));
        j2.record(5, () -> order.add("5-b"));
        j1.record(42, () -> order.add("42-b"));

        DeferredMutationJournal.replayDeterministically(new DeferredMutationJournal[]{j1, j2});
        assertEquals(List.of("5-a", "5-b", "10-a", "42-a", "42-b"), order);
        assertEquals(0, j1.size());
        assertEquals(0, j2.size());
    }

    @Test
    void fastVarIntExhaustiveBoundariesAndRoundTrip() {
        int[] edges = {
            0, 1, 2, 127, 128, 129, 16383, 16384, 16385,
            2097151, 2097152, 268435455, 268435456,
            Integer.MAX_VALUE, Integer.MIN_VALUE, -1, -128, -16384
        };
        byte[] buf = new byte[16];
        for (int v : edges) {
            int end = FastVarInt.writeToArray(buf, 0, v);
            assertEquals(FastVarInt.getByteSize(v), end, "Byte length mismatch for " + v);
            assertEquals(v, FastVarInt.readFromArray(buf, 0), "Decode mismatch for " + v);
        }
    }

    @Test
    void epochLongObjectTableO1ClearAndCollisionFreeHighCoords() {
        EpochLongObjectTable<String> table = new EpochLongObjectTable<>(64);
        String a = table.getOrCreate(1_000_000, 64, -1_000_000, (x, y, z) -> x + ":" + y + ":" + z);
        String b = table.getOrCreate(1_000_000, 64, -1_000_000, (x, y, z) -> "SHOULD_NOT_CREATE");
        assertSame(a, b);
        assertEquals("1000000:64:-1000000", a);

        table.resetEpoch();
        assertEquals(0, table.size());
        assertNull(table.get(1_000_000, 64, -1_000_000));
        String c = table.getOrCreate(1_000_000, 64, -1_000_000, (x, y, z) -> "FRESH");
        assertEquals("FRESH", c);
    }

    @Test
    void regionCacheSkipsUnchangedWritesAndSlabPoolReusesBuffers() {
        AsyncRegionIoCache cache = new AsyncRegionIoCache(2 * 1024 * 1024L);
        byte[] payload = new byte[4096];
        payload[0] = 77;
        assertTrue(cache.putAndCheckChanged(1, 100L, payload));
        assertFalse(cache.putAndCheckChanged(1, 100L, payload.clone()), "Identical chunk payload must skip disk write");
        assertEquals(1, cache.getSkippedUnchangedWrites());
        assertNotNull(cache.get(1, 100L));

        // Crash-consistent matchesExactCached / storeCommitted / invalidateRegion verification
        byte[] sector = new byte[512];
        for (int i = 0; i < sector.length; i++) sector[i] = (byte) (i * 13 + 3);
        assertFalse(cache.matchesExactCached(77, 200L, sector, 0, sector.length));
        cache.storeCommitted(77, 200L, sector, 0, sector.length);
        assertTrue(cache.matchesExactCached(77, 200L, sector.clone(), 0, sector.length));
        byte[] mutated = sector.clone();
        mutated[255] ^= 1;
        assertFalse(cache.matchesExactCached(77, 200L, mutated, 0, mutated.length), "Single-bit diff must NEVER be skipped");
        cache.invalidateRegion(77);
        assertFalse(cache.matchesExactCached(77, 200L, sector, 0, sector.length));

        dev.tachyoncore.engine.telemetry.CpsTelemetry cps = dev.tachyoncore.engine.telemetry.CpsTelemetry.get();
        cps.recordBurstPreGen(120.0, 180.0, 22.0, 35.0, 15.0, 24.0);
        assertEquals(1.5, cps.getBurstPreGenSpeedup(), 1e-6);

        SlabBufferPool pool = SlabBufferPool.get();
        byte[] b1 = pool.acquire(SlabBufferPool.CLASS_64K);
        pool.release(b1);
        byte[] b2 = pool.acquire(SlabBufferPool.CLASS_64K);
        assertSame(b1, b2, "Thread-local slab pool must return identical recycled buffer");
        pool.release(b2);
    }

    @Test
    void predictiveChunkPrioritizerAndPidGovernorAndAiLod() {
        PredictiveChunkPrioritizer pred = PredictiveChunkPrioritizer.get();
        UUID id = UUID.randomUUID();
        pred.updatePlayerPosition(id, 0.0, 0.0);
        // Simulate time step directly by forcing state via second call after short pause
        try { Thread.sleep(8); } catch (InterruptedException ignored) {}
        pred.updatePlayerPosition(id, 4.0, 0.0); // Moving strongly in +X

        double frontScore = pred.computePriorityScore(id, 6, 0);
        double rearScore = pred.computePriorityScore(id, -6, 0);
        assertTrue(frontScore < rearScore, "Chunks ahead of player velocity cone must have strictly better priority");

        // VS2 shipyard chunk must NEVER be deprioritized
        assertEquals(0.0, pred.computePriorityScore(id, -1_000_000, 0));
        pred.removePlayer(id);

        // BL-81a: Single-chunk orbiting/strafing must NEVER accumulate sustained chunk crossings,
        // while sustained forward travel across >= 2 chunk boundaries must set consecutiveChunkCrossings >= 2.
        UUID orbitId = UUID.randomUUID();
        pred.updatePlayerPosition(orbitId, 8.0, 8.0);
        for (int i = 1; i <= 20; i++) {
            try { Thread.sleep(6); } catch (InterruptedException ignored) {}
            double ang = i * 0.4;
            pred.updatePlayerPosition(orbitId, 8.0 + Math.cos(ang) * 3.0, 8.0 + Math.sin(ang) * 3.0);
            PredictiveChunkPrioritizer.PlayerMotionState st = pred.getState(orbitId);
            assertNotNull(st);
            assertEquals(0, st.consecutiveChunkCrossings, "Orbiting within chunk (0,0) must keep consecutiveChunkCrossings == 0");
            assertFalse(st.justCrossedChunk, "Orbiting within chunk (0,0) must keep justCrossedChunk == false");
        }
        pred.removePlayer(orbitId);

        UUID travelId = UUID.randomUUID();
        pred.updatePlayerPosition(travelId, 15.0, 8.0);
        try { Thread.sleep(15); } catch (InterruptedException ignored) {}
        pred.updatePlayerPosition(travelId, 17.0, 8.0); // (0,0) -> (1,0) at realistic Elytra/sprint speed
        PredictiveChunkPrioritizer.PlayerMotionState st1 = pred.getState(travelId);
        assertNotNull(st1);
        assertEquals(1, st1.consecutiveChunkCrossings);
        assertTrue(st1.justCrossedChunk);
        // Step cleanly across chunk 1 into chunk 2 (never exceeding teleport clamp 25 blocks/tick)
        for (double xPos = 21.0; xPos <= 33.0; xPos += 4.0) {
            try { Thread.sleep(15); } catch (InterruptedException ignored) {}
            pred.updatePlayerPosition(travelId, xPos, 8.0);
        }
        PredictiveChunkPrioritizer.PlayerMotionState st2 = pred.getState(travelId);
        assertNotNull(st2);
        assertTrue(st2.consecutiveChunkCrossings >= 2, "Sustained forward chunk crossings must reach >= 2");
        assertTrue(st2.justCrossedChunk);

        // BL-82a: Entering a VS2 shipyard must immediately clear stale Overworld crossing state
        pred.updatePlayerViewAndPosition(travelId, 0, -1_000_000 * 16.0, 0.0, 0.0f);
        assertEquals(0, st2.consecutiveChunkCrossings, "VS2 shipyard entry must clear consecutiveChunkCrossings");
        assertFalse(st2.justCrossedChunk, "VS2 shipyard entry must clear justCrossedChunk");

        // BL-82a: Changing dimensionId near origin must reset velocity & crossing streaks cleanly
        try { Thread.sleep(15); } catch (InterruptedException ignored) {}
        pred.updatePlayerViewAndPosition(travelId, 1, 15.0, 8.0, 0.0f);
        try { Thread.sleep(15); } catch (InterruptedException ignored) {}
        pred.updatePlayerViewAndPosition(travelId, 1, 17.0, 8.0, 0.0f);
        assertEquals(1, st2.consecutiveChunkCrossings);
        pred.updatePlayerViewAndPosition(travelId, 2, 17.0, 8.0, 0.0f);
        assertEquals(0, st2.consecutiveChunkCrossings, "Dimension change must reset consecutiveChunkCrossings");
        assertFalse(st2.justCrossedChunk, "Dimension change must reset justCrossedChunk");
        pred.removePlayer(travelId);

        // PID governor must scale down permits when MSPT spikes near 50ms
        PidGovernor pid = new PidGovernor(1, 8, 32.0);
        int permitsUnderLoad = pid.update(49.0);
        assertTrue(permitsUnderLoad < 8);

        // AI LOD must NEVER skip when mob is in combat or near player
        assertFalse(TemporalAiLodController.shouldSkipAmbientAiStep(101, 5, 100.0, false, false, false, false));
        assertFalse(TemporalAiLodController.shouldSkipAmbientAiStep(101, 5, 10000.0, true, false, false, false));

        // Morton ordering sort check
        long[] keys = {30L, 10L, 20L, 5L};
        int[] indices = {0, 1, 2, 3};
        Morton3D.sortIndicesByKey(indices, keys, 4);
        assertArrayEquals(new int[]{3, 1, 2, 0}, indices);
    }

    @Test
    void featureDagSchedulerSerializesOverlapping3x3ParallelizesDisjointAndNeverLeaks() {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            // 1. Overlapping 3x3 chunks (Chebyshev <= 2) + single-cell INITIALIZE_LIGHT must NEVER race and must preserve FIFO order
            int dimId = 9001;
            int[][] overlappingCoords = {{0, 0}, {1, 0}, {2, 0}, {1, 1}};
            ConcurrentHashMap<Long, AtomicInteger> activeCellOwners = new ConcurrentHashMap<>();
            AtomicInteger overlapViolations = new AtomicInteger(0);
            List<Integer> cell10Order = java.util.Collections.synchronizedList(new ArrayList<>());
            List<CompletableFuture<Integer>> chainFutures = new ArrayList<>();

            for (int seq = 0; seq < 120; seq++) {
                final int taskSeq = seq;
                if (seq % 5 == 4) {
                    // Single-cell INITIALIZE_LIGHT on (1, 0) shares cell (1, 0) with ALL four overlappingCoords!
                    chainFutures.add(TachyonFeatureDagScheduler.scheduleSingleCell(dimId, 1, 0, pool, () -> {
                        assertTrue(TachyonFeatureDagScheduler.isInParallelStage());
                        long k = TachyonFeatureDagScheduler.cellKey(dimId, 1, 0);
                        AtomicInteger c = activeCellOwners.computeIfAbsent(k, ignored -> new AtomicInteger(0));
                        if (c.incrementAndGet() > 1) {
                            overlapViolations.incrementAndGet();
                        }
                        cell10Order.add(taskSeq);
                        try { Thread.sleep(1); } catch (InterruptedException ignored) {}
                        c.decrementAndGet();
                        return CompletableFuture.completedFuture(taskSeq);
                    }));
                } else {
                    int[] pos = overlappingCoords[seq % overlappingCoords.length];
                    int cx = pos[0];
                    int cz = pos[1];
                    chainFutures.add(TachyonFeatureDagScheduler.scheduleOrdered3x3(dimId, cx, cz, pool, () -> {
                        assertTrue(TachyonFeatureDagScheduler.isInParallelStage());
                        for (int dx = -1; dx <= 1; dx++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                long k = TachyonFeatureDagScheduler.cellKey(dimId, cx + dx, cz + dz);
                                AtomicInteger c = activeCellOwners.computeIfAbsent(k, ignored -> new AtomicInteger(0));
                                if (c.incrementAndGet() > 1) {
                                    overlapViolations.incrementAndGet();
                                }
                            }
                        }
                        if (Math.max(Math.abs(cx - 1), Math.abs(cz - 0)) <= 1) {
                            cell10Order.add(taskSeq);
                        }
                        try { Thread.sleep(1); } catch (InterruptedException ignored) {}
                        for (int dx = -1; dx <= 1; dx++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                long k = TachyonFeatureDagScheduler.cellKey(dimId, cx + dx, cz + dz);
                                activeCellOwners.get(k).decrementAndGet();
                            }
                        }
                        return CompletableFuture.completedFuture(taskSeq);
                    }));
                }
            }
            CompletableFuture.allOf(chainFutures.toArray(new CompletableFuture[0])).join();
            assertEquals(0, overlapViolations.get(), "Zero concurrent cell ownership violations allowed across 3x3 + single-cell DAG");
            for (int i = 1; i < cell10Order.size(); i++) {
                assertTrue(cell10Order.get(i) > cell10Order.get(i - 1),
                    "Shared cell (1,0) must execute in strict FIFO submission order: " + cell10Order);
            }

            // 2. Disjoint clusters (Chebyshev >= 4) MUST run concurrently across worker threads
            int[][] disjointCoords = {{0, 0}, {4, 0}, {8, 0}, {12, 0}, {0, 4}, {4, 4}, {8, 4}, {12, 4}};
            AtomicInteger currentConcurrent = new AtomicInteger(0);
            AtomicInteger peakConcurrent = new AtomicInteger(0);
            List<CompletableFuture<Void>> disjointFutures = new ArrayList<>();
            for (int[] pos : disjointCoords) {
                disjointFutures.add(TachyonFeatureDagScheduler.scheduleOrdered3x3(dimId + 1, pos[0], pos[1], pool, () -> {
                    int now = currentConcurrent.incrementAndGet();
                    peakConcurrent.accumulateAndGet(now, Math::max);
                    try { Thread.sleep(25); } catch (InterruptedException ignored) {}
                    currentConcurrent.decrementAndGet();
                    return CompletableFuture.completedFuture(null);
                }));
            }
            CompletableFuture.allOf(disjointFutures.toArray(new CompletableFuture[0])).join();
            assertTrue(peakConcurrent.get() >= 4, "Disjoint Chebyshev>=4 clusters must run in parallel, peak=" + peakConcurrent.get());

            // 3. Exception safety + zero memory leak: failed task must release all 9 cells so follow-up completes cleanly
            CompletableFuture<String> failed = TachyonFeatureDagScheduler.scheduleOrdered3x3(dimId + 2, 10, 10, pool, () -> {
                throw new IllegalStateException("Simulated modded feature error");
            });
            CompletableFuture<String> followUp = TachyonFeatureDagScheduler.scheduleOrdered3x3(dimId + 2, 11, 10, pool, () ->
                CompletableFuture.completedFuture("RECOVERED")
            );
            assertThrows(Exception.class, failed::join);
            assertEquals("RECOVERED", followUp.join());
            assertEquals(0, TachyonFeatureDagScheduler.activeCellCount(), "All completed DAG cells must be cleaned up (zero memory leak)");
        } finally {
            pool.shutdownNow();
        }
    }
}
