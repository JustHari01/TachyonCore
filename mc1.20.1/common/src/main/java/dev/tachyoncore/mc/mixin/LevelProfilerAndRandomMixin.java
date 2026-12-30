package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonWorkerRandomSource;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Provides lock-free worker RandomSource/InactiveProfiler isolation AND defers any off-thread
 * entity block mutations (`setBlock`, `destroyBlock` — e.g. Sheep eating grass, Enderman moving
 * blocks, Ravager breaking leaves, FrostWalker freezing water) into the deterministic Main-Thread
 * Commit Journal so LightEngine, PoiManager, LevelTicks, Redstone, and Client Chunk Render Packets
 * NEVER corrupt or desync!
 */
@Mixin(Level.class)
public abstract class LevelProfilerAndRandomMixin {
    @Shadow
    @Final
    protected List<TickingBlockEntity> blockEntityTickers;

    @Inject(method = "getProfiler", at = @At("HEAD"), cancellable = true)
    private void tachyon$workerSafeProfiler(CallbackInfoReturnable<ProfilerFiller> cir) {
        if (Thread.currentThread() instanceof TachyonWorkerThread) {
            cir.setReturnValue(InactiveProfiler.INSTANCE);
        }
    }

    @Inject(method = "getRandom", at = @At("HEAD"), cancellable = true)
    private void tachyon$workerLockFreeRandom(CallbackInfoReturnable<RandomSource> cir) {
        if (Thread.currentThread() instanceof TachyonWorkerThread worker) {
            cir.setReturnValue(TachyonWorkerRandomSource.forWorker(worker));
        }
    }

    @Inject(
        method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
        at = @At("HEAD"),
        cancellable = true
    )
    private void tachyon$deferOffThreadSetBlock(
        BlockPos pos,
        BlockState state,
        int flags,
        int recursionLeft,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (Thread.currentThread() instanceof TachyonWorkerThread worker && pos != null && state != null) {
            Level self = (Level) (Object) this;
            BlockPos immutablePos = pos.immutable();
            worker.getJournal().record(
                immutablePos.hashCode(),
                () -> self.setBlock(immutablePos, state, flags, recursionLeft)
            );
            cir.setReturnValue(true);
        }
    }

    @Inject(
        method = "destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z",
        at = @At("HEAD"),
        cancellable = true
    )
    private void tachyon$deferOffThreadDestroyBlock(
        BlockPos pos,
        boolean dropBlock,
        Entity breaker,
        int recursionLeft,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (Thread.currentThread() instanceof TachyonWorkerThread worker && pos != null) {
            Level self = (Level) (Object) this;
            BlockPos immutablePos = pos.immutable();
            int key = breaker != null ? breaker.getId() : immutablePos.hashCode();
            worker.getJournal().record(
                key,
                () -> self.destroyBlock(immutablePos, dropBlock, breaker, recursionLeft)
            );
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "tickBlockEntities", at = @At("HEAD"))
    private void tachyon$recordBlockEntities(CallbackInfo ci) {
        if (!this.blockEntityTickers.isEmpty()) {
            TickTelemetry.get().recordBlockEntityBatch(this.blockEntityTickers.size());
        }
    }
}
