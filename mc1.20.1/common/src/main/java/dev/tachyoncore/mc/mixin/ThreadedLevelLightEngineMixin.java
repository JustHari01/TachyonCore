package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.scheduler.LosslessWakeupCoalescer;
import dev.tachyoncore.mc.TachyonParallelLightAccess;
import it.unimi.dsi.fastutil.objects.ObjectList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import net.minecraft.server.level.ChunkTaskPriorityQueue;
import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.thread.ProcessorHandle;
import net.minecraft.util.thread.ProcessorMailbox;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Zero-Latency Lossless Coalescing + Dedicated-Thread Light Scheduler (MC 1.20.1, {@code BL-15}, {@code BL-17}, {@code BL-32}, {@code BL-61}, TRIZ #4):
 *  1. 3-state CAS-loop {@link LosslessWakeupCoalescer} eliminates both lost wakeups and preemption deadlocks.
 *  2. Lowest-priority wakeup tier ({@code ChunkTaskPriorityQueue.PRIORITY_LEVEL_COUNT - 1}) eliminates priority-queue inversion.
 *  3. Dedicated 1-thread daemon {@code Tachyon-Light-Worker-N} executor on {@code taskMailbox} eliminates ForkJoinPool
 *     head-of-line stalls and L2 cache thrashing against parallel worldgen, cleanly shut down in {@code close()}.
 */
@Mixin(value = ThreadedLevelLightEngine.class, priority = 900)
public abstract class ThreadedLevelLightEngineMixin implements TachyonParallelLightAccess {
    @Unique
    private static final AtomicInteger TACHYON_LIGHT_WORKER_SEQ = new AtomicInteger(1);

    @Unique
    private static final IntSupplier TACHYON_LOWEST_PRIORITY = () -> ChunkTaskPriorityQueue.PRIORITY_LEVEL_COUNT - 1;

    @Shadow
    @Final
    @Mutable
    private int taskPerBatch;

    @Shadow
    @Final
    private ProcessorHandle<ChunkTaskPriorityQueueSorter.Message<Runnable>> sorterMailbox;

    @Shadow
    @Final
    private ProcessorMailbox<Runnable> taskMailbox;

    @Shadow
    @Final
    private ObjectList<?> lightTasks;

    @Shadow
    public abstract void tryScheduleUpdate();

    @Shadow
    private void runUpdate() {
        throw new AssertionError();
    }

    @Unique
    private final LosslessWakeupCoalescer tachyon$wakeupCoalescer = new LosslessWakeupCoalescer();

    @Unique
    private final Runnable tachyon$tailSweep = () -> {
        if (!this.tachyon$closed && !this.lightTasks.isEmpty()) {
            this.tryScheduleUpdate();
        }
    };

    @Unique
    private final Runnable tachyon$coalescedWakeupTask = () -> {
        if (!this.tachyon$closed) {
            this.tachyon$wakeupCoalescer.onConsume(this::tryScheduleUpdate, this::tachyon$enqueueLowestPriorityWakeup);
        }
    };

    @Unique
    private volatile ExecutorService tachyon$lightExecutor;

    @Unique
    private volatile ExecutorService tachyon$blockLightExecutor;

    @Unique
    private volatile boolean tachyon$closed;

    @Unique
    private boolean tachyon$drainingOverflow;

    @Override
    public ExecutorService tachyon$getBlockLightExecutor() {
        return this.tachyon$blockLightExecutor;
    }

    @Override
    public boolean tachyon$isLightClosed() {
        return this.tachyon$closed;
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$bindDedicatedLightWorker(CallbackInfo ci) {
        if (this.taskPerBatch < 4096) {
            this.taskPerBatch = 4096;
        }
        if (this.taskMailbox == null) {
            return;
        }
        boolean vsPresent = EcosystemCompatController.get().getMatrix().isValkyrienSkiesPresent();
        int workerId = TACHYON_LIGHT_WORKER_SEQ.getAndIncrement();
        int prio = vsPresent ? Thread.NORM_PRIORITY : Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1);
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Tachyon-Light-Worker-" + workerId);
            t.setDaemon(true);
            t.setPriority(prio);
            return t;
        });
        ExecutorService blockExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Tachyon-BlockLight-Worker-" + workerId);
            t.setDaemon(true);
            t.setPriority(prio);
            return t;
        });
        this.tachyon$lightExecutor = exec;
        this.tachyon$blockLightExecutor = blockExec;
        ((ProcessorMailboxAccessor) (Object) this.taskMailbox).tachyon$setDispatcher(exec);
    }

    @Inject(method = "close", at = @At("RETURN"))
    private void tachyon$shutdownDedicatedLightWorker(CallbackInfo ci) {
        this.tachyon$closed = true;
        ExecutorService exec = this.tachyon$lightExecutor;
        ExecutorService blockExec = this.tachyon$blockLightExecutor;
        this.tachyon$lightExecutor = null;
        this.tachyon$blockLightExecutor = null;
        Runnable shutdownAll = () -> {
            if (blockExec != null) {
                blockExec.shutdown();
            }
            if (exec != null) {
                exec.shutdown();
            }
        };
        if (exec != null || blockExec != null) {
            try {
                this.taskMailbox.tell(shutdownAll);
            } catch (RejectedExecutionException ignored) {
                shutdownAll.run();
            }
        }
    }

    @Unique
    private void tachyon$enqueueLowestPriorityWakeup() {
        if (this.tachyon$closed) {
            return;
        }
        try {
            this.sorterMailbox.tell(ChunkTaskPriorityQueueSorter.message(
                this.tachyon$coalescedWakeupTask,
                ChunkPos.INVALID_CHUNK_POS,
                TACHYON_LOWEST_PRIORITY
            ));
        } catch (RejectedExecutionException ignored) {
            // Shutting down cleanly
        }
    }

    @Inject(method = {"initializeLight", "lightChunk"}, at = @At("RETURN"))
    private void tachyon$scheduleCoalescedLightFlush(
        ChunkAccess chunk,
        boolean lightCorrect,
        CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir
    ) {
        if (this.tachyon$closed) {
            return;
        }
        TachyonConfig cfg = TachyonConfig.get();
        if ((cfg.chunkStageBoosterEnabled || cfg.parallelWorldgenStagesEnabled)
            && this.tachyon$wakeupCoalescer.onProduce()) {
            this.tachyon$enqueueLowestPriorityWakeup();
        }
    }

    @Inject(method = "runUpdate", at = @At("RETURN"))
    private void tachyon$drainOverflowLightBatch(CallbackInfo ci) {
        if (this.tachyon$drainingOverflow || this.tachyon$closed) {
            return;
        }
        TachyonConfig cfg = TachyonConfig.get();
        if (!cfg.chunkStageBoosterEnabled && !cfg.parallelWorldgenStagesEnabled) {
            return;
        }
        if (!this.lightTasks.isEmpty()) {
            this.tachyon$drainingOverflow = true;
            try {
                while (!this.tachyon$closed && !this.lightTasks.isEmpty()) {
                    this.runUpdate();
                }
            } finally {
                this.tachyon$drainingOverflow = false;
            }
        }
        if (!this.tachyon$closed) {
            try {
                this.taskMailbox.tell(this.tachyon$tailSweep);
            } catch (RejectedExecutionException ignored) {
                // Shutting down cleanly
            }
        }
    }
}
