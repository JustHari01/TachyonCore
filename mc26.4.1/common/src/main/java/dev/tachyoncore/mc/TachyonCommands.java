package dev.tachyoncore.mc;

import com.mojang.brigadier.CommandDispatcher;
import dev.tachyoncore.engine.benchmark.TachyonBenchmarkSuite;
import dev.tachyoncore.engine.chunk.AsyncRegionIoCache;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.memory.AdaptiveGcAdvisor;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import dev.tachyoncore.engine.scheduler.TopologyAwareScheduler;
import dev.tachyoncore.engine.spatial.SafetyCircuitBreaker;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import java.util.List;
import java.util.Locale;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

public final class TachyonCommands {
    private TachyonCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("tachyon")
            .requires(Commands.hasPermission(new net.minecraft.server.permissions.PermissionCheck.Require(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)))
            .then(Commands.literal("status").executes(ctx -> {
                CommandSourceStack src = ctx.getSource();
                TickTelemetry.Snapshot s = TickTelemetry.get().snapshot();
                String msg = String.format(
                    Locale.ROOT,
                    "[TachyonCore v%s | MC %s %s | Profile=%s]\n"
                    + "TPS: %.2f | MSPT Avg=%.2fms P50=%.2fms P95=%.2fms P99=%.2fms Max=%.2fms\n"
                    + "SIMD: %s\n"
                    + "Hybrid GPU/CPU: %s\n"
                    + "Scheduler: %s\n"
                    + "Parallel: Waves=%d, ParallelEntities=%d, SyncEntities=%d, Islands=%d, Avx2PushFast=%d, CircuitTrips=%d\n"
                    + "Caches: WorkerChunkHit=%.1f%%, PathNodeHit=%.1f%%, SlabHit=%.1f%%, AiLodSkips=%d\n"
                    + "%s\n"
                    + "Memory: %s",
                    TachyonCoreMod.VERSION,
                    TachyonCoreMod.MC_VERSION,
                    TachyonCoreMod.getActiveLoader(),
                    TachyonConfig.get().profile.name(),
                    s.estimatedTps(), s.avgMspt(), s.p50Mspt(), s.p95Mspt(), s.p99Mspt(), s.maxMspt(),
                    SimdKernel.describeTier(),
                    dev.tachyoncore.engine.hybrid.HybridComputeRouter.get().describeHybridEngine(),
                    TopologyAwareScheduler.get().describeTopology(),
                    s.parallelWavesExecuted(), s.parallelEntitiesTicked(), s.sequentialEntitiesTicked(),
                    s.spatialIslandsProcessed(), TickTelemetry.get().getAvx2CollisionFastPaths(), s.circuitBreakerTrips(),
                    s.chunkCacheHitRate(), s.pathNodeHitRate(), s.slabHitRate(), s.aiLodSkips(),
                    CpsTelemetry.get().formatSummary(),
                    AdaptiveGcAdvisor.get().formatMemorySummary()
                );
                src.sendSuccess(() -> Component.literal(msg), false);
                return 1;
            }))
            .then(Commands.literal("cps")
                .executes(ctx -> {
                    ctx.getSource().sendSuccess(
                        () -> Component.literal("[TachyonCore] " + CpsTelemetry.get().formatSummary()), false
                    );
                    return 1;
                })
                .then(Commands.literal("verify").executes(ctx -> {
                    CommandSourceStack src = ctx.getSource();
                    TachyonCpsAndWorldCertifier.ExactSeedParityResult parity =
                        TachyonCpsAndWorldCertifier.verifySameSeedSameCoordParity(src.getServer());
                    src.sendSuccess(() -> Component.literal("[TachyonCore] " + parity.describe()), false);
                    return parity.passed() ? 1 : 0;
                }))
            )
            .then(Commands.literal("diag").executes(ctx -> {
                CommandSourceStack src = ctx.getSource();
                String compat = EcosystemCompatController.get().buildDiagnosticReport(
                    TopologyAwareScheduler.get().getLogicalCores()
                );
                String trips = SafetyCircuitBreaker.get().getTripReport().toString();
                String msg = "[TachyonCore Diagnostics]\n" + compat + "\nCircuitBreakerTrips=" + trips;
                src.sendSuccess(() -> Component.literal(msg), false);
                return 1;
            }))
            .then(Commands.literal("verify-world").executes(ctx -> {
                CommandSourceStack src = ctx.getSource();
                TachyonWorldAuditor.WorldAuditSummary audit =
                    TachyonWorldAuditor.auditSpawnAndIslands(src.getLevel());
                src.sendSuccess(() -> Component.literal("[TachyonCore] " + audit.summaryText()), false);
                return audit.passed() ? 1 : 0;
            }))
            .then(Commands.literal("benchmark").executes(ctx -> {
                CommandSourceStack src = ctx.getSource();
                src.sendSuccess(() -> Component.literal("[TachyonCore] Running live hardware benchmark suite asynchronously..."), false);
                TopologyAwareScheduler.get().submitBackground(() -> {
                    List<TachyonBenchmarkSuite.BenchResult> results = TachyonBenchmarkSuite.runSuite(true);
                    String table = TachyonBenchmarkSuite.formatTable(results);
                    src.getServer().execute(() -> src.sendSuccess(() -> Component.literal(table), false));
                });
                return 1;
            }))
            .then(Commands.literal("mode")
                .then(Commands.literal("ultra").executes(ctx -> applyProfile(ctx.getSource(), TachyonConfig.Profile.ULTRA)))
                .then(Commands.literal("balanced").executes(ctx -> applyProfile(ctx.getSource(), TachyonConfig.Profile.BALANCED)))
                .then(Commands.literal("vanilla_strict").executes(ctx -> applyProfile(ctx.getSource(), TachyonConfig.Profile.VANILLA_STRICT)))
            )
            .then(Commands.literal("gc-trim").executes(ctx -> {
                AdaptiveGcAdvisor.get().forceTrimInternalCaches(AsyncRegionIoCache.get());
                ctx.getSource().sendSuccess(() -> Component.literal(
                    "[TachyonCore] Trimmed internal slab & region caches cleanly (no System.gc called). "
                    + AdaptiveGcAdvisor.get().formatMemorySummary()), false);
                return 1;
            }))
        );
    }

    private static int applyProfile(CommandSourceStack src, TachyonConfig.Profile profile) {
        TachyonConfig.get().applyProfile(profile);
        src.sendSuccess(() -> Component.literal("[TachyonCore] Switched profile to " + profile.name()), true);
        return 1;
    }
}
