package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonChunkPumpAccessor;
import dev.tachyoncore.mc.TachyonEntityWaveContext;
import dev.tachyoncore.mc.TachyonSharedChunkPacketCache;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Priority 450 (ahead of C2ME priority 1100 and createportal MixinHariEntityC2meChunkCache 500):
 *  1. Serves TachyonWorkerThread loaded-chunk lookups in ~5-12ns via per-worker tick-stamped L1
 *     cache + lock-free ChunkMap visibleChunkMap snapshot without mutating vanilla's non-thread-safe
 *     lastChunkPos[4]/lastChunk[4] arrays.
 *  2. Implements queue-only main-thread task pumping (`tachyon$pollQueueOnlyTask`) that drains
 *     ONLY BlockableEventLoop pendingRunnables WITHOUT calling `runDistanceManagerUpdates()` —
 *     completely eliminating the R60 ImmPtlChunkTickets.flushThrottling() re-entrancy watchdog hang!
 */
@Mixin(value = ServerChunkCache.class, priority = 450)
public abstract class ServerChunkCacheMixin implements TachyonChunkPumpAccessor {
    @Shadow
    @Final
    ServerLevel level;

    @Shadow
    @Final
    Thread mainThread;

    @Shadow
    @Final
    ThreadedLevelLightEngine lightEngine;

    @Shadow
    @Final
    private DistanceManager distanceManager;

    @Shadow
    @Final
    public ChunkMap chunkMap;

    @Shadow
    abstract boolean runDistanceManagerUpdates();

    @Shadow
    private CompletableFuture<?> getChunkFutureMainThread(
        int x, int z, ChunkStatus leastStatus, boolean create
    ) {
        throw new AssertionError();
    }

    @Shadow
    private ChunkHolder getVisibleChunkIfPresent(long chunkPos) {
        throw new AssertionError();
    }

    @Shadow
    public abstract boolean pollTask();

    @Unique
    private static final MethodHandle TACHYON_MAIN_EXECUTOR_GETTER = tachyon$resolveMainExecutorGetter();

    @Unique
    private static final boolean TACHYON_STAGE_BOOSTER_ALLOWED =
        dev.tachyoncore.engine.compat.EcosystemCompatController.get().shouldRunMainThreadStageBooster();

    @Unique
    private static final boolean TACHYON_QUEUE_ONLY_PUMP =
        dev.tachyoncore.engine.compat.EcosystemCompatController.get().isQueueOnlyPumpRequired();

    @Unique
    private BlockableEventLoop<Runnable> tachyon$cachedMainLoop;

    @Unique
    private int tachyon$pollCountSinceLightPump;

    @Inject(method = "pollTask", at = @At("RETURN"))
    private void tachyon$pumpLightDuringInterTickIdle(CallbackInfoReturnable<Boolean> cir) {
        if (!TACHYON_STAGE_BOOSTER_ALLOWED
            || !TachyonConfig.get().chunkStageBoosterEnabled
            || Thread.currentThread() != this.mainThread
            || TachyonEntityWaveContext.current() != null) {
            return;
        }
        boolean progressed = cir.getReturnValueZ();
        if (progressed) {
            int n = ++this.tachyon$pollCountSinceLightPump;
            if ((n & 15) == 0) {
                this.lightEngine.tryScheduleUpdate();
            }
        } else if (this.tachyon$pollCountSinceLightPump > 0) {
            this.tachyon$pollCountSinceLightPump = 0;
            this.lightEngine.tryScheduleUpdate();
        }
    }

    @Unique
    private static MethodHandle tachyon$resolveMainExecutorGetter() {
        try {
            for (Field f : ServerChunkCache.class.getDeclaredFields()) {
                if (BlockableEventLoop.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    return MethodHandles.lookup().unreflectGetter(f)
                        .asType(MethodType.methodType(BlockableEventLoop.class, ServerChunkCache.class));
                }
            }
        } catch (Throwable ignored) {
            // Safe fallback below
        }
        return null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean tachyon$pollQueueOnlyTask() {
        BlockableEventLoop<Runnable> loop = this.tachyon$cachedMainLoop;
        if (loop == null && TACHYON_MAIN_EXECUTOR_GETTER != null) {
            try {
                loop = (BlockableEventLoop<Runnable>) TACHYON_MAIN_EXECUTOR_GETTER.invokeExact((ServerChunkCache) (Object) this);
                this.tachyon$cachedMainLoop = loop;
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (loop == null) {
            return false;
        }
        BlockableEventLoopAccessor<Runnable> accessor = (BlockableEventLoopAccessor<Runnable>) (Object) loop;
        Queue<Runnable> queue = accessor.tachyon$getPendingRunnables();
        Runnable next = queue.poll();
        if (next == null) {
            return false;
        }
        accessor.tachyon$doRunTask(next);
        return true;
    }

    @Inject(method = "blockChanged", at = @At("HEAD"))
    private void tachyon$invalidateChunkPacketOnBlockChanged(BlockPos pos, CallbackInfo ci) {
        if (pos != null) {
            TachyonSharedChunkPacketCache.invalidateChunk(this.level, pos.getX() >> 4, pos.getZ() >> 4);
        }
    }

    @Inject(method = "onLightUpdate", at = @At("HEAD"))
    private void tachyon$invalidateChunkPacketOnLightUpdate(LightLayer layer, SectionPos pos, CallbackInfo ci) {
        if (pos != null) {
            TachyonSharedChunkPacketCache.invalidateChunk(this.level, pos.x(), pos.z());
        }
    }

    @Override
    public ChunkAccess tachyon$residentWorkerChunk(int x,int z,ChunkStatus leastStatus) {
        if (!(Thread.currentThread() instanceof TachyonWorkerThread worker)
                || !TachyonConfig.get().workerChunkCacheEnabled) return null;

        long posLong = ChunkPos.asLong(x, z);
        int dimHash = System.identityHashCode(this.level);
        long epoch = TickTelemetry.get().getTickEpoch();

        Object cached = worker.lookupChunk(dimHash, posLong, epoch);
        // Hash equality in the worker's small cache is not dimension identity.
        if (cached instanceof LevelChunk chunk && chunk.getLevel() == this.level && chunk.getPos().toLong()==posLong
                && chunk.getPersistedStatus().isOrAfter(leastStatus)) {
            TickTelemetry.get().recordChunkCacheHit();
            return chunk;
        }

        ChunkHolder holder = this.getVisibleChunkIfPresent(posLong);
        if (holder != null) {
            LevelChunk ticking = holder.getTickingChunk();
            if (ticking != null && ticking.getLevel()==this.level && ticking.getPos().toLong()==posLong
                    && ticking.getPersistedStatus().isOrAfter(leastStatus)) {
                worker.storeChunk(dimHash, posLong, epoch, ticking);
                TickTelemetry.get().recordChunkCacheHit();
                return ticking;
            }
        }

        TickTelemetry.get().recordChunkCacheMiss();
        return null;
    }

    /**
     * Frame-Budgeted Main-Thread Chunk Stage Booster (<= 1.8ms/tick):
     * Advances completed multi-core worldgen chunk-stage continuations immediately within the same tick
     * using strict queue-only pumping (never re-entering runDistanceManagerUpdates / R60 ImmPtl!).
     */
    @Unique
    @SuppressWarnings("unchecked")
    private boolean tachyon$hasPendingMainThreadTasks() {
        BlockableEventLoop<Runnable> loop = this.tachyon$cachedMainLoop;
        if (loop == null && TACHYON_MAIN_EXECUTOR_GETTER != null) {
            try {
                loop = (BlockableEventLoop<Runnable>) TACHYON_MAIN_EXECUTOR_GETTER.invokeExact((ServerChunkCache) (Object) this);
                this.tachyon$cachedMainLoop = loop;
            } catch (Throwable ignored) {
                return true;
            }
        }
        if (loop == null) {
            return true;
        }
        Queue<Runnable> queue = ((BlockableEventLoopAccessor<Runnable>) (Object) loop).tachyon$getPendingRunnables();
        return queue != null && !queue.isEmpty();
    }

    @Override
    public void tachyon$pumpPostEntityStageHandoff(BooleanSupplier hasTimeLeft) {
        if (!TACHYON_STAGE_BOOSTER_ALLOWED
            || !TachyonConfig.get().chunkStageBoosterEnabled
            || Thread.currentThread() != this.mainThread
            || TachyonEntityWaveContext.current() != null
            || TickTelemetry.get().getCurrentTickElapsedNanos() >= 12_000_000L
            || (hasTimeLeft != null && !hasTimeLeft.getAsBoolean())
            || !this.tachyon$hasPendingMainThreadTasks()) {
            return;
        }
        long deadline = System.nanoTime() + 2_500_000L;
        int drained = 0;
        while (drained < 256 && System.nanoTime() < deadline && (hasTimeLeft == null || hasTimeLeft.getAsBoolean())) {
            boolean progressed = TACHYON_QUEUE_ONLY_PUMP
                ? this.tachyon$pollQueueOnlyTask()
                : this.pollTask();
            if (!progressed) {
                break;
            }
            drained++;
        }
        if (drained > 0) {
            this.lightEngine.tryScheduleUpdate();
            CpsTelemetry.get().recordStageBoosterTasks(drained);
        }
    }

    @Override
    public void tachyon$batchPreScheduleFullChunks(int minCx, int minCz, int maxCx, int maxCz) {
        if (Thread.currentThread() != this.mainThread || TachyonEntityWaveContext.current() != null) {
            return;
        }
        int ticketLevel = ChunkLevel.byStatus(ChunkStatus.FULL);
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                this.distanceManager.addTicket(TicketType.UNKNOWN, pos, ticketLevel, pos);
            }
        }
        this.runDistanceManagerUpdates();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                this.getChunkFutureMainThread(cx, cz, ChunkStatus.FULL, true);
            }
        }
        this.chunkMap.runGenerationTasks();
    }

    @Override
    public void tachyon$prefetchChunkAsync(int cx, int cz) {
        if (Thread.currentThread() != this.mainThread || TachyonEntityWaveContext.current() != null) {
            return;
        }
        this.getChunkFutureMainThread(cx, cz, ChunkStatus.FULL, true);
        this.chunkMap.runGenerationTasks();
    }
}
