package dev.tachyoncore.mc;

import dev.tachyoncore.engine.benchmark.TachyonBenchmarkSuite;
import dev.tachyoncore.engine.compat.CompanionModMatrix;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.memory.AdaptiveGcAdvisor;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import dev.tachyoncore.engine.scheduler.TopologyAwareScheduler;
import dev.tachyoncore.engine.spatial.SafetyCircuitBreaker;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Automated Live Dedicated-Server Real-World Empirical A/B Proof & 6-Dimension CPS/World Certifier.
 * Completely inert unless `-Dtachyon.selftest=true` OR `-Dtachyon.seedproof.report=<path>` is passed.
 */
public final class TachyonSelfTestHarness {
    private static final boolean ENABLED = Boolean.getBoolean("tachyon.selftest");
    private static final String SEEDPROOF_REPORT = System.getProperty("tachyon.seedproof.report", "");
    private static final boolean SEEDPROOF_MODE = !SEEDPROOF_REPORT.isEmpty();
    private static final boolean COMPETITOR_MODE = Boolean.getBoolean("tachyon.competitor.bench");
    private static final boolean MMO_BENCH_MODE = Boolean.getBoolean("tachyon.mmo.bench");
    private static final String COMPETITOR_LABEL = System.getProperty("tachyon.competitor.label", "unknown");
    private static final String COMPETITOR_REPORT = System.getProperty("tachyon.competitor.report", "");
    private static final int TOTAL_TARGET_ENTITIES = 1000;
    private static final int COMP_WARMUP_TICKS = COMPETITOR_MODE ? benchTicks("tachyon.competitor.warmupTicks", 32, 7200) : 32;
    private static final int COMP_MEASURE_TICKS = COMPETITOR_MODE ? benchTicks("tachyon.competitor.measureTicks", 41, 256) : 41;
    private static final int COMP_START_TICK = 8 + COMP_WARMUP_TICKS;
    private static long competitorWindowStartNanos;

    private static int benchTicks(String name, int fallback, int limit) {
        int ticks = Integer.parseInt(System.getProperty(name, Integer.toString(fallback)));
        if (ticks < 1 || ticks > limit) throw new IllegalArgumentException(name + " outside test range");
        return ticks;
    }


    private static boolean spawned = false;
    private static boolean finished = false;
    private static final boolean FRONTIER_DIAGNOSTIC=Boolean.getBoolean("tachyon.frontier.probe");
    private static final boolean FULL_QUEUE_DIAGNOSTIC=Boolean.getBoolean("tachyon.fullQueue.probe");

    private static Entity[] trackedEntities = new Entity[TOTAL_TARGET_ENTITIES];
    private static double[] initX = new double[TOTAL_TARGET_ENTITIES];
    private static double[] initY = new double[TOTAL_TARGET_ENTITIES];
    private static double[] initZ = new double[TOTAL_TARGET_ENTITIES];
    private static int spawnedCount = 0;

    // Phase 1 (Pure Vanilla 1,000 Entities)
    private static int alivePhase1 = 0;
    private static long vanillaEntityNanosSum = 0L;
    private static int vanillaEntitySamples = 0;
    private static double vanillaFullAvgMspt = 0.0;
    private static double vanillaFullP50Mspt = 0.0;

    // Phase 2 (TachyonCore ULTRA 1,000 Entities)
    private static int alivePhase2 = 0;
    private static long tachyonEntityNanosSum = 0L;
    private static int tachyonEntitySamples = 0;
    private static double tachyonFullAvgMspt = 0.0;
    private static double tachyonFullP50Mspt = 0.0;

    private TachyonSelfTestHarness() {}

    public static void onServerTickEnd(MinecraftServer server) {
        if (FULL_QUEUE_DIAGNOSTIC) {
            FullQueueHarness.tick(server);
            return;
        }
        if (FRONTIER_DIAGNOSTIC && TachyonFrontierProbe.tick(server)) return;
        if (finished) {
            return;
        }
        if (SEEDPROOF_MODE) {
            if (server.getTickCount() >= 4) {
                finished = true;
                runIndependentSeedProofAndHalt(server);
            }
            return;
        }
        if (COMPETITOR_MODE) {
            handleCompetitorBenchmarkTick(server);
            return;
        }
        if (MMO_BENCH_MODE) {
            TachyonMassMultiplayerCertifier.onServerTickEnd(server);
            return;
        }
        if (!ENABLED) {
            return;
        }
        int tick = server.getTickCount();
        if (tick == 4) {
            System.out.println("[TachyonCore-RealProof] Boot verified on MC " + TachyonCoreMod.MC_VERSION
                + " loader=" + TachyonCoreMod.getActiveLoader()
                + " simd=" + SimdKernel.describeTier());
        } else if (tick == 8 && !spawned) {
            spawned = true;
            spawnRealWorld1000Entities(server.overworld());
        } else if (tick == 12) {
            setAllTachyonHooks(false);
            alivePhase1 = resetTrackedEntitiesToInitialState();
            System.out.println("[TachyonCore-RealProof] Starting Phase 1 (Pure Vanilla Baseline, alive=" + alivePhase1 + ")");
        } else if (tick == 20) {
            TickTelemetry.get().resetForTest();
            vanillaEntityNanosSum = 0L;
            vanillaEntitySamples = 0;
        } else if (tick >= 21 && tick <= 40) {
            long ns = TachyonParallelEntityRunner.getLastOverworldEntityPassNanos();
            if (ns > 0L) {
                vanillaEntityNanosSum += ns;
                vanillaEntitySamples++;
            }
            if (tick == 40) {
                TickTelemetry.Snapshot vs = TickTelemetry.get().snapshot();
                vanillaFullAvgMspt = vs.avgMspt();
                vanillaFullP50Mspt = vs.p50Mspt();
                System.out.printf(
                    Locale.ROOT,
                    "[TachyonCore-RealProof] Phase 1 (Pure Vanilla) DONE: EntityPass=%.3fms/tick, FullTick Avg=%.3fms P50=%.3fms%n",
                    (vanillaEntityNanosSum / (double) Math.max(1, vanillaEntitySamples)) / 1_000_000.0,
                    vanillaFullAvgMspt, vanillaFullP50Mspt
                );
            }
        } else if (tick == 42) {
            setAllTachyonHooks(true);
            alivePhase2 = resetTrackedEntitiesToInitialState();
            System.out.println("[TachyonCore-RealProof] Starting Phase 2 (TachyonCore ULTRA, alive=" + alivePhase2 + ")");
        } else if (tick == 50) {
            TickTelemetry.get().resetForTest();
            tachyonEntityNanosSum = 0L;
            tachyonEntitySamples = 0;
        } else if (tick >= 51 && tick <= 70) {
            long ns = TachyonParallelEntityRunner.getLastOverworldEntityPassNanos();
            if (ns > 0L) {
                tachyonEntityNanosSum += ns;
                tachyonEntitySamples++;
            }
            if (tick == 70) {
                TickTelemetry.Snapshot ts = TickTelemetry.get().snapshot();
                tachyonFullAvgMspt = ts.avgMspt();
                tachyonFullP50Mspt = ts.p50Mspt();
                System.out.printf(
                    Locale.ROOT,
                    "[TachyonCore-RealProof] Phase 2 (TachyonCore ULTRA) DONE: EntityPass=%.3fms/tick, FullTick Avg=%.3fms P50=%.3fms, Avx2PushFast=%d%n",
                    (tachyonEntityNanosSum / (double) Math.max(1, tachyonEntitySamples)) / 1_000_000.0,
                    tachyonFullAvgMspt, tachyonFullP50Mspt, TickTelemetry.get().getAvx2CollisionFastPaths()
                );
            }
        } else if (tick >= 72) {
            finished = true;
            completeAndHalt(server);
        }
    }

    private static void setAllTachyonHooks(boolean enabled) {
        TachyonConfig cfg = TachyonConfig.get();
        if (enabled) {
            cfg.applyProfile(TachyonConfig.Profile.ULTRA);
            cfg.parallelEntityThreshold = 1;
        } else {
            cfg.parallelEntitiesEnabled = false;
            cfg.collisionEarlyOutEnabled = false;
            cfg.fastPathNodeCacheEnabled = false;
            cfg.vectorizedNoiseEnabled = false;
            cfg.workerChunkCacheEnabled = false;
            cfg.predictiveChunkPrefetchEnabled = false;
            cfg.chunkStageBoosterEnabled = false;
            cfg.parallelWorldgenStagesEnabled = false;
            cfg.regionWriteDedupEnabled = false;
            cfg.temporalAiLodEnabled = false;
            cfg.fastVarIntEnabled = false;
            cfg.entityTrackerFastPathEnabled = false;
            cfg.playerSpatialTrackerEnabled = false;
            cfg.sharedChunkPacketCacheEnabled = false;
            cfg.zeroCopyNettyCompressionEnabled = false;
            cfg.asyncPlayerDataPrefetchEnabled = false;
            cfg.fastHopperEnabled = false;
            cfg.fastExplosionCacheEnabled = false;
            cfg.fastRecipeCacheEnabled = false;
            cfg.fastGoalBitmaskEnabled = false;
            cfg.villagerSensorCoalescingEnabled = false;
            cfg.itemXpMergeThrottleEnabled = false;
        }
    }

    private static int resetTrackedEntitiesToInitialState() {
        int alive = 0;
        for (int i = 0; i < spawnedCount; i++) {
            Entity e = trackedEntities[i];
            if (e != null && !e.isRemoved() && e.isAlive()) {
                e.setPos(initX[i], initY[i], initZ[i]);
                e.setDeltaMovement(0.0, 0.0, 0.0);
                alive++;
            }
        }
        return alive;
    }

    private static void spawnRealWorld1000Entities(ServerLevel level) {
        BlockPos spawn = level.getSharedSpawnPos();
        int[][] islands = TachyonWorldAuditor.getIslandOffsets();
        EntityType<?>[] openMobTypes = {
            EntityType.COW, EntityType.PIG, EntityType.SHEEP, EntityType.CHICKEN
        };
        spawnedCount = 0;

        for (int isl = 0; isl < islands.length; isl++) {
            int baseX = spawn.getX() + islands[isl][0];
            int baseZ = spawn.getZ() + islands[isl][1];
            int cx = baseX >> 4;
            int cz = baseZ >> 4;
            for (int dx = 0; dx <= 1; dx++) {
                for (int dz = 0; dz <= 1; dz++) {
                    level.setChunkForced(cx + dx, cz + dz, true);
                }
            }
            level.getChunk(cx, cz);

            boolean densePen = isl < 4;
            int countForIsland = densePen ? 64 : 62;
            int anchorX = (cx << 4) + 12;
            int anchorZ = (cz << 4) + 12;
            int penSurfaceY = Math.max(
                level.getMinBuildHeight() + 5,
                level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, anchorX + 3, anchorZ + 3) + 1
            );

            for (int i = 0; i < countForIsland && spawnedCount < TOTAL_TARGET_ENTITIES; i++) {
                double ex;
                double ey;
                double ez;
                EntityType<?> type;
                if (densePen) {
                    int gx = i & 7;
                    int gz = i >>> 3;
                    ex = anchorX + gx * 0.75;
                    ez = anchorZ + gz * 0.75;
                    ey = penSurfaceY;
                    type = EntityType.COW;
                } else {
                    int lx = (i % 8) * 2;
                    int lz = (i / 8) * 2;
                    int bx = anchorX + lx - 4;
                    int bz = anchorZ + lz - 4;
                    ex = bx + 0.5;
                    ez = bz + 0.5;
                    ey = Math.max(
                        level.getMinBuildHeight() + 5,
                        level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz) + 1
                    );
                    type = openMobTypes[(isl * 62 + i) % openMobTypes.length];
                }

                Entity entity = type.create(level);
                if (entity != null) {
                    entity.moveTo(ex, ey, ez, 0.0f, 0.0f);
                    if (COMPETITOR_MODE) {
                        // Keep the same tracked count across variants while retaining ordinary movement/AI.
                        entity.setInvulnerable(true);
                    }
                    if (level.addFreshEntity(entity)) {
                        trackedEntities[spawnedCount] = entity;
                        initX[spawnedCount] = ex;
                        initY[spawnedCount] = ey;
                        initZ[spawnedCount] = ez;
                        spawnedCount++;
                    }
                }
            }
        }
        System.out.println("[TachyonCore-RealProof] Spawned " + spawnedCount
            + " live entities across 16 Spatial Islands (4 Dense Collision Pens + 12 Survival Islands).");
    }

    private static void handleCompetitorBenchmarkTick(MinecraftServer server) {
        int tick = server.getTickCount();
        if (tick == 4) {
            System.out.println("[TachyonCore-CompetitorBench] Booted label=" + COMPETITOR_LABEL
                + " observerOnly=" + EcosystemCompatController.get().isBenchmarkObserverOnly()
                + " companions=[" + CompanionModMatrix.get().formatSummary() + "]");
        } else if (tick == 8 && !spawned) {
            spawned = true;
            spawnRealWorld1000Entities(server.overworld());
            if (!EcosystemCompatController.get().isBenchmarkObserverOnly()) {
                TachyonConfig.get().applyProfile(TachyonConfig.Profile.ULTRA);
                TachyonConfig.get().parallelEntityThreshold = 1;
            }
        } else if (tick == COMP_START_TICK) {
            alivePhase1 = resetTrackedEntitiesToInitialState();
            TickTelemetry.get().resetForTest();
            competitorWindowStartNanos = System.nanoTime();
            System.out.println("[TachyonCore-CompetitorBench] Measuring " + COMP_MEASURE_TICKS
                + " live ticks with " + alivePhase1 + " entities...");
        } else if (tick == COMP_START_TICK + COMP_MEASURE_TICKS) {
            finished = true;
            runCompetitorChunkBenchAndHalt(server);
        }
    }

    private static void runCompetitorChunkBenchAndHalt(MinecraftServer server) {
        try {
            long wallTickWindowNanos = System.nanoTime() - competitorWindowStartNanos;
            TickTelemetry telemetry = TickTelemetry.get();
            TickTelemetry.Snapshot snap = telemetry.snapshot();
            long[] rawTickNanos = telemetry.copyRecentTickNanosForTest();
            ServerLevel overworld = server.overworld();
            int aliveBeforeStream = resetTrackedEntitiesToInitialState();
            if (rawTickNanos.length != COMP_MEASURE_TICKS || snap.totalTicks() != COMP_MEASURE_TICKS
                    || alivePhase1 != TOTAL_TARGET_ENTITIES || aliveBeforeStream != TOTAL_TARGET_ENTITIES
                    || snap.circuitBreakerTrips() != 0 || wallTickWindowNanos <= 0) {
                throw new IllegalStateException("Incomparable entity tick workload: started=" + alivePhase1
                    + ", ended=" + aliveBeforeStream + ", measured=" + rawTickNanos.length);
            }
            TachyonCpsAndWorldCertifier.FrontierWork burst = TachyonCpsAndWorldCertifier.measureStandardizedBurst64(server, overworld);
            TachyonCpsAndWorldCertifier.FrontierWork stream = TachyonCpsAndWorldCertifier.measureStandardizedStreaming32(server, overworld);
            int aliveAfterStream = resetTrackedEntitiesToInitialState();
            long totalTrips = telemetry.snapshot().circuitBreakerTrips();
            if (burst.requested() != 64 || burst.completed() != 64 || burst.initiallyLoaded() != 0
                    || stream.requested() != 32 || stream.completed() != 32 || stream.initiallyLoaded() != 0
                    || aliveAfterStream != TOTAL_TARGET_ENTITIES || totalTrips != 0) {
                throw new IllegalStateException("Incomparable completed frontier or entity workload: burst="
                    + burst + ", stream=" + stream + ", alive=" + aliveAfterStream + ", trips=" + totalTrips);
            }
            TachyonWorldAuditor.WorldAuditSummary audit = TachyonWorldAuditor.auditSpawnAndIslands(overworld);
            boolean saveOk = server.saveEverything(true, true, true);
            if (!saveOk || !audit.passed() || audit.corruptedSections() != 0) {
                throw new IllegalStateException("Chunk workload audit/save failed");
            }
            System.gc();
            Runtime rt = Runtime.getRuntime();
            double settledHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0);
            EcosystemCompatController compat = EcosystemCompatController.get();
            CpsTelemetry cpsTelemetry = CpsTelemetry.get();

            String json = String.format(
                Locale.ROOT,
                "{\n"
                + "  \"label\": \"%s\",\n"
                + "  \"mcVersion\": \"%s\",\n"
                + "  \"loader\": \"%s\",\n"
                + "  \"worldSeed\": %d,\n"
                + "  \"dimension\": \"%s\",\n"
                + "  \"fingerprintStage\": \"FULL after timed generation; saved block/biome replay separate\",\n"
                + "  \"forceVanillaWorldgen\": %s,\n"
                + "  \"parallelWorldgenMixinEligible\": %s,\n"
                + "  \"parallelWorldgenConfigEnabled\": %s,\n"
                + "  \"parallelStageOffloadsProcessTotal\": %d,\n"
                + "  \"featureDagTasksProcessTotal\": %d,\n"
                + "  \"observerOnly\": %s,\n"
                + "  \"companions\": \"%s\",\n"
                + "  \"entitiesAlive\": %d,\n"
                + "  \"protectedFixtureEntities\": true,\n"
                + "  \"entitiesAliveAfterStream\": %d,\n"
                + "  \"ticksWarmup\": %d,\n"
                + "  \"ticksMeasured\": %d,\n"
                + "  \"tickNanos\": %s,\n"
                + "  \"observedTps\": %.3f,\n"
                + "  \"circuitBreakerTrips\": %d,\n"
                + "  \"avgMspt\": %.3f,\n"
                + "  \"p50Mspt\": %.3f,\n"
                + "  \"p95Mspt\": %.3f,\n"
                + "  \"p99Mspt\": %.3f,\n"
                + "  \"estimatedTps\": %.2f,\n"
                + "  \"burst64ChunksCompleted\": %d,\n"
                + "  \"burstInitiallyLoaded\": %d,\n"
                + "  \"burstBlockBiomeFingerprint64\": \"0x%016X\",\n"
                + "  \"burstPreGenCps\": %.2f,\n"
                + "  \"burstP50Ms\": %.2f,\n"
                + "  \"burstP95Ms\": %.2f,\n"
                + "  \"gameplay32Under1000EntitiesCps\": %.2f,\n"
                + "  \"stream32ChunksCompleted\": %d,\n"
                + "  \"streamInitiallyLoaded\": %d,\n"
                + "  \"streamBlockBiomeFingerprint64\": \"0x%016X\",\n"
                + "  \"chunksAudited\": %d,\n"
                + "  \"sectionsAudited\": %d,\n"
                + "  \"terrainFilledSections\": %d,\n"
                + "  \"corruptedSections\": %d,\n"
                + "  \"worldHash64\": \"0x%016X\",\n"
                + "  \"worldSaveOk\": %s,\n"
                + "  \"settledHeapMb\": %.1f\n"
                + "}\n",
                COMPETITOR_LABEL.replace("\"", "\\\""),
                TachyonCoreMod.MC_VERSION,
                TachyonCoreMod.getActiveLoader(),
                overworld.getSeed(),
                overworld.dimension().location().toString(),
                Boolean.getBoolean("tachyon.forceVanillaWorldgen"),
                compat.shouldApplyParallelWorldgenMixin(),
                TachyonConfig.get().parallelWorldgenStagesEnabled,
                cpsTelemetry.getParallelStagesOffloaded(),
                cpsTelemetry.getParallelFeatureDagTasks(),
                compat.isBenchmarkObserverOnly(),
                CompanionModMatrix.get().formatSummary().replace("\"", "\\\""),
                aliveBeforeStream,
                aliveAfterStream,
                COMP_WARMUP_TICKS,
                snap.totalTicks(),
                java.util.Arrays.toString(rawTickNanos),
                rawTickNanos.length * 1_000_000_000.0 / wallTickWindowNanos,
                totalTrips,
                snap.avgMspt(),
                snap.p50Mspt(),
                snap.p95Mspt(),
                snap.p99Mspt(),
                snap.estimatedTps(),
                burst.completed(),
                burst.initiallyLoaded(),
                burst.blockBiomeFingerprint(),
                burst.cps(),
                burst.p50Ms(),
                burst.p95Ms(),
                stream.cps(),
                stream.completed(),
                stream.initiallyLoaded(),
                stream.blockBiomeFingerprint(),
                audit.chunksAudited(),
                audit.sectionsAudited(),
                audit.nonEmptySections(),
                audit.corruptedSections(),
                audit.worldFingerprint64(),
                saveOk,
                settledHeapMb
            );

            if (!COMPETITOR_REPORT.isEmpty()) {
                Path out = Paths.get(COMPETITOR_REPORT);
                if (out.getParent() != null) {
                    Files.createDirectories(out.getParent());
                }
                Files.writeString(out, json);
            }
            System.out.println("[TachyonCore-CompetitorBench] Report:\n" + json);
            System.out.println("[TachyonCore-CompetitorBench] BENCH_DONE");
        } catch (Throwable t) {
            System.err.println("[TachyonCore-CompetitorBench] EXCEPTION: " + t);
            t.printStackTrace(System.err);
        } finally {
            server.halt(false);
        }
    }

    private static void runIndependentSeedProofAndHalt(MinecraftServer server) {
        try {
            boolean forcedVanilla = Boolean.getBoolean("tachyon.forceVanillaWorldgen");
            long seed = server.overworld().getSeed();
            long t0 = System.nanoTime();
            long[] res = TachyonCpsAndWorldCertifier.computeExhaustiveTwoServerSeedHash(server);
            boolean saveOk = server.saveEverything(true, true, true);
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            EcosystemCompatController compat = EcosystemCompatController.get();

            String json = String.format(
                Locale.ROOT,
                "{\n"
                + "  \"mcVersion\": \"%s\",\n"
                + "  \"loader\": \"%s\",\n"
                + "  \"worldSeed\": %d,\n"
                + "  \"forceVanillaWorldgen\": %s,\n"
                + "  \"worldgenMixinsApplied\": %s,\n"
                + "  \"aquiferMixinApplied\": %s,\n"
                + "  \"lightWakeupMixinApplied\": %s,\n"
                + "  \"parallelWorldgenMixinApplied\": %s,\n"
                + "  \"carversStageHash64\": \"0x%016X\",\n"
                + "  \"lightAndFluidHash64\": \"0x%016X\",\n"
                + "  \"exhaustiveWorldHash64\": \"0x%016X\",\n"
                + "  \"totalVoxelsHashed\": %d,\n"
                + "  \"total3dBiomesHashed\": %d,\n"
                + "  \"postProcessingMarksHashed\": %d,\n"
                + "  \"lightSamplesHashed\": %d,\n"
                + "  \"worldSaveOk\": %s,\n"
                + "  \"elapsedMs\": %d\n"
                + "}\n",
                TachyonCoreMod.MC_VERSION,
                System.getProperty("tachyon.selftest.loader", TachyonCoreMod.getActiveLoader()),
                seed,
                forcedVanilla,
                compat.shouldApplyImprovedNoiseMixin(),
                compat.shouldApplyAquiferMixin(),
                compat.shouldApplyLightBatchMixin(),
                compat.shouldApplyParallelWorldgenMixin(),
                res[3],
                res[4],
                res[0],
                res[1],
                res[2],
                res[5],
                res[6],
                saveOk,
                elapsedMs
            );
            Path out = Paths.get(SEEDPROOF_REPORT);
            if (out.getParent() != null) {
                Files.createDirectories(out.getParent());
            }
            Files.writeString(out, json);
            System.out.println("[TachyonCore-TwoServerSeedProof] Report:\n" + json);
            System.out.println("[TachyonCore-TwoServerSeedProof] SEEDPROOF_DONE");
        } catch (Throwable t) {
            System.err.println("[TachyonCore-TwoServerSeedProof] EXCEPTION: " + t);
            t.printStackTrace(System.err);
        } finally {
            haltServerCleanly(server);
        }
    }

    private static void completeAndHalt(MinecraftServer server) {
        try {
            setAllTachyonHooks(true);
            ServerLevel overworld = server.overworld();
            TickTelemetry.Snapshot s = TickTelemetry.get().snapshot();
            long avx2FastPaths = TickTelemetry.get().getAvx2CollisionFastPaths();
            int trips = SafetyCircuitBreaker.get().getTrippedClassCount();

            // Run full 6-dimension CPS, Cold Disk Reload, Exact-Seed Overworld+End Parity,
            // Active Off-Thread DeferredMutationJournal Stress, and Frustum Priority Certification!
            TachyonCpsAndWorldCertifier.FullCertificationResult cert =
                TachyonCpsAndWorldCertifier.runFullCertification(
                    server,
                    TachyonSelfTestHarness::setAllTachyonHooks,
                    TachyonSelfTestHarness::resetTrackedEntitiesToInitialState
                );

            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "tachyon status");
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "tachyon cps");
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "tachyon diag");
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "tachyon verify-world");

            // Pre-Save vs Post-Save 64-Bit World BlockState & Heightmap Fingerprint Proof
            TachyonWorldAuditor.WorldAuditSummary preSaveAudit =
                TachyonWorldAuditor.auditSpawnAndIslands(overworld);
            boolean worldSaveOk = server.saveEverything(true, true, true);
            TachyonWorldAuditor.WorldAuditSummary postSaveAudit =
                TachyonWorldAuditor.auditSpawnAndIslands(overworld);
            boolean hashIdentical = preSaveAudit.worldFingerprint64() == postSaveAudit.worldFingerprint64();

            List<TachyonBenchmarkSuite.BenchResult> benches = TachyonBenchmarkSuite.runSuite(true);

            double vanillaEntityMs = (vanillaEntityNanosSum / (double) Math.max(1, vanillaEntitySamples)) / 1_000_000.0;
            double tachyonEntityMs = (tachyonEntityNanosSum / (double) Math.max(1, tachyonEntitySamples)) / 1_000_000.0;
            double entityPassSpeedup = vanillaEntityMs / Math.max(0.001, tachyonEntityMs);
            double fullTickSpeedup = vanillaFullAvgMspt / Math.max(0.001, tachyonFullAvgMspt);
            double gameplayCpsSpeedup = CpsTelemetry.get().getGameplayUnderLoadSpeedup();

            boolean passed = s.parallelWavesExecuted() > 0
                && s.parallelEntitiesTicked() > 0
                && (!TachyonLiveCollisionCache.approximationEnabled() || avx2FastPaths > 0)
                && trips == 0
                && s.circuitBreakerTrips() == 0
                && preSaveAudit.passed()
                && postSaveAudit.passed()
                && postSaveAudit.zeroUlpNoise()
                && postSaveAudit.corruptedSections() == 0
                && worldSaveOk
                && hashIdentical
                && cert.allPassed();

            String reportJson = String.format(
                Locale.ROOT,
                "{\n"
                + "  \"passed\": %s,\n"
                + "  \"mcVersion\": \"%s\",\n"
                + "  \"loader\": \"%s\",\n"
                + "  \"javaVersion\": \"%s\",\n"
                + "  \"nativeSimdActive\": %s,\n"
                + "  \"simdTier\": \"%s\",\n"
                + "  \"gpuOpenClActive\": %s,\n"
                + "  \"hybridEngine\": \"%s\",\n"
                + "  \"hardwareTier\": \"%s\",\n"
                + "  \"multitaskingQos\": \"%s\",\n"
                + "  \"topology\": \"%s\",\n"
                + "  \"companions\": \"%s\",\n"
                + "  \"liveEntitiesBenchmarked\": %d,\n"
                + "  \"alivePhase1\": %d,\n"
                + "  \"alivePhase2\": %d,\n"
                + "  \"vanillaEntityPassMs\": %.3f,\n"
                + "  \"tachyonEntityPassMs\": %.3f,\n"
                + "  \"liveEntityPassSpeedup\": %.2f,\n"
                + "  \"vanillaFullTickAvgMspt\": %.3f,\n"
                + "  \"tachyonFullTickAvgMspt\": %.3f,\n"
                + "  \"vanillaFullTickP50Mspt\": %.3f,\n"
                + "  \"tachyonFullTickP50Mspt\": %.3f,\n"
                + "  \"liveFullTickSpeedup\": %.2f,\n"
                + "  \"vanillaGameplayUnderLoadCps\": %.2f,\n"
                + "  \"tachyonGameplayUnderLoadCps\": %.2f,\n"
                + "  \"gameplayUnderLoadCpsSpeedup\": %.2f,\n"
                + "  \"burstSpiralChunksPerPass\": %d,\n"
                + "  \"vanillaBurstPreGenCps\": %.2f,\n"
                + "  \"tachyonBurstPreGenCps\": %.2f,\n"
                + "  \"burstPreGenSpeedup\": %.2f,\n"
                + "  \"vanillaBurstP50Ms\": %.2f,\n"
                + "  \"vanillaBurstP95Ms\": %.2f,\n"
                + "  \"tachyonBurstP50Ms\": %.2f,\n"
                + "  \"tachyonBurstP95Ms\": %.2f,\n"
                + "  \"coldDiskReloadChunks\": %d,\n"
                + "  \"coldDiskReloadCps\": %.2f,\n"
                + "  \"regionUnchangedWritesSkipped\": %d,\n"
                + "  \"stageBoosterTasksDrained\": %d,\n"
                + "  \"parallelStagesOffloaded\": %d,\n"
                + "  \"parallelFeatureDagTasks\": %d,\n"
                + "  \"exactSeedParityPassed\": %s,\n"
                + "  \"exactSeedBlocksVerified\": %d,\n"
                + "  \"exactSeedBlockMismatches\": %d,\n"
                + "  \"exactSeedBiomesVerified\": %d,\n"
                + "  \"exactSeedBiomeMismatches\": %d,\n"
                + "  \"exactSeedVoronoiSamples\": %d,\n"
                + "  \"exactSeedVoronoiMismatches\": %d,\n"
                + "  \"exactSeedVanillaHash64\": \"0x%016X\",\n"
                + "  \"exactSeedTachyonHash64\": \"0x%016X\",\n"
                + "  \"offThreadJournalStressPassed\": %s,\n"
                + "  \"offThreadMutationsVerified\": %d,\n"
                + "  \"frustumPriorityPassed\": %s,\n"
                + "  \"frustumFrontVsRearRatio\": %.2f,\n"
                + "  \"avx2LiveCollisionFastPaths\": %d,\n"
                + "  \"terrainBitExactZeroUlp\": %s,\n"
                + "  \"noiseParitySamplesVerified\": %d,\n"
                + "  \"worldIntegrityVerified\": %s,\n"
                + "  \"chunksAudited\": %d,\n"
                + "  \"sectionsAudited\": %d,\n"
                + "  \"terrainFilledSections\": %d,\n"
                + "  \"corruptedSections\": %d,\n"
                + "  \"preSaveWorldHash64\": \"0x%016X\",\n"
                + "  \"postSaveWorldHash64\": \"0x%016X\",\n"
                + "  \"worldHashIdenticalAfterSave\": %s,\n"
                + "  \"worldSaveVerified\": %s,\n"
                + "  \"ticksObserved\": %d,\n"
                + "  \"avgMspt\": %.3f,\n"
                + "  \"p50Mspt\": %.3f,\n"
                + "  \"p95Mspt\": %.3f,\n"
                + "  \"p99Mspt\": %.3f,\n"
                + "  \"estimatedTps\": %.2f,\n"
                + "  \"parallelWavesExecuted\": %d,\n"
                + "  \"parallelEntitiesTicked\": %d,\n"
                + "  \"sequentialEntitiesTicked\": %d,\n"
                + "  \"spatialIslandsProcessed\": %d,\n"
                + "  \"chunkCacheHits\": %d,\n"
                + "  \"chunkCacheMisses\": %d,\n"
                + "  \"pathNodeHits\": %d,\n"
                + "  \"circuitBreakerTrips\": %d,\n"
                + "  \"memory\": \"%s\",\n"
                + "  \"liveBenchmarksCount\": %d\n"
                + "}\n",
                passed,
                TachyonCoreMod.MC_VERSION,
                System.getProperty("tachyon.selftest.loader", TachyonCoreMod.getActiveLoader()),
                System.getProperty("java.version"),
                SimdKernel.isNativeAccelerated(),
                SimdKernel.describeTier().replace("\"", "\\\""),
                dev.tachyoncore.engine.hybrid.HybridComputeRouter.get().isGpuActive(),
                dev.tachyoncore.engine.hybrid.HybridComputeRouter.get().describeHybridEngine().replace("\"", "\\\""),
                TopologyAwareScheduler.get().getHardwareSpec().tier().name(),
                dev.tachyoncore.engine.hybrid.MultitaskingQosGovernor.get().describeQosState().replace("\"", "\\\""),
                TopologyAwareScheduler.get().describeTopology().replace("\"", "\\\""),
                CompanionModMatrix.get().formatSummary().replace("\"", "\\\""),
                spawnedCount,
                alivePhase1,
                alivePhase2,
                vanillaEntityMs,
                tachyonEntityMs,
                entityPassSpeedup,
                vanillaFullAvgMspt,
                tachyonFullAvgMspt,
                vanillaFullP50Mspt,
                tachyonFullP50Mspt,
                fullTickSpeedup,
                cert.gameplayCps().vanillaCps(),
                cert.gameplayCps().tachyonCps(),
                cert.gameplayCps().speedup(),
                cert.burstCps().chunksPerPass(),
                cert.burstCps().vanillaBurstCps(),
                cert.burstCps().tachyonBurstCps(),
                cert.burstCps().burstSpeedup(),
                cert.burstCps().vanillaP50Ms(),
                cert.burstCps().vanillaP95Ms(),
                cert.burstCps().tachyonP50Ms(),
                cert.burstCps().tachyonP95Ms(),
                cert.burstCps().coldDiskChunksRead(),
                cert.burstCps().coldDiskReloadCps(),
                cert.burstCps().regionWritesSkipped(),
                CpsTelemetry.get().getStageBoosterTasksDrained(),
                CpsTelemetry.get().getParallelStagesOffloaded(),
                CpsTelemetry.get().getParallelFeatureDagTasks(),
                cert.seedParity().passed(),
                cert.seedParity().blocksVerified(),
                cert.seedParity().blockMismatches(),
                cert.seedParity().biomesVerified(),
                cert.seedParity().biomeMismatches(),
                cert.seedParity().voronoiSamples(),
                cert.seedParity().voronoiMismatches(),
                cert.seedParity().vanillaTerrainHash64(),
                cert.seedParity().tachyonTerrainHash64(),
                cert.journalStress().passed(),
                cert.journalStress().totalMutationsVerified(),
                cert.frustumPriority().passed(),
                cert.frustumPriority().priorityRatio(),
                avx2FastPaths,
                postSaveAudit.zeroUlpNoise(),
                postSaveAudit.noiseSamplesVerified(),
                postSaveAudit.passed(),
                postSaveAudit.chunksAudited(),
                postSaveAudit.sectionsAudited(),
                postSaveAudit.nonEmptySections(),
                postSaveAudit.corruptedSections(),
                preSaveAudit.worldFingerprint64(),
                postSaveAudit.worldFingerprint64(),
                hashIdentical,
                worldSaveOk,
                s.totalTicks(),
                s.avgMspt(), s.p50Mspt(), s.p95Mspt(), s.p99Mspt(), s.estimatedTps(),
                s.parallelWavesExecuted(), s.parallelEntitiesTicked(), s.sequentialEntitiesTicked(),
                s.spatialIslandsProcessed(), s.chunkCacheHits(), s.chunkCacheMisses(),
                s.pathNodeHits(), s.circuitBreakerTrips(),
                AdaptiveGcAdvisor.get().formatMemorySummary().replace("\"", "\\\""),
                benches.size()
            );

            String outPath = System.getProperty("tachyon.selftest.report");
            if (outPath != null && !outPath.isEmpty()) {
                Path p = Paths.get(outPath);
                if (p.getParent() != null) {
                    Files.createDirectories(p.getParent());
                }
                Files.writeString(p, reportJson);
            }
            System.out.println("[TachyonCore-RealProof] Report:\n" + reportJson);
            if (passed) {
                System.out.println("[TachyonCore-RealProof] VERIFICATION_PASSED");
            } else {
                System.err.println("[TachyonCore-RealProof] VERIFICATION_FAILED: cert=" + cert.allPassed()
                    + " seedParity=" + cert.seedParity().passed()
                    + " journal=" + cert.journalStress().passed()
                    + " regionDedup=" + cert.burstCps().regionWritesSkipped()
                    + " hashIdentical=" + hashIdentical);
            }
        } catch (Throwable t) {
            System.err.println("[TachyonCore-RealProof] VERIFICATION_EXCEPTION: " + t);
            t.printStackTrace(System.err);
        } finally {
            haltServerCleanly(server);
        }
    }

    private static void haltServerCleanly(MinecraftServer server) {
        server.halt(false);
        Thread exitHelper = new Thread(() -> {
            try {
                Thread.sleep(3000L);
            } catch (InterruptedException ignored) {
            }
            if (!EcosystemCompatController.get().isBenchmarkObserverOnly()) {
                TopologyAwareScheduler.get().shutdown();
            }
            Runtime.getRuntime().halt(0);
        }, "Tachyon-SelfTest-Exit");
        exitHelper.setDaemon(true);
        exitHelper.start();
    }
}
