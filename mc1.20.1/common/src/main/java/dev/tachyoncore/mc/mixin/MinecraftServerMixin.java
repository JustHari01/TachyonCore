package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.chunk.AsyncRegionIoCache;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.memory.AdaptiveGcAdvisor;
import dev.tachyoncore.engine.scheduler.TopologyAwareScheduler;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonAsyncPlayerDataCache;
import dev.tachyoncore.mc.TachyonDeflateCache;
import dev.tachyoncore.mc.TachyonRecipeIndex;
import dev.tachyoncore.mc.TachyonSelfTestHarness;
import dev.tachyoncore.mc.TachyonSharedChunkPacketCache;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {
    @Unique
    private long tachyon$tickStartNanos;

    @Inject(method = "tickServer", at = @At("HEAD"))
    private void tachyon$onTickStart(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        this.tachyon$tickStartNanos = System.nanoTime();
        long epoch = TickTelemetry.get().advanceTickEpoch();
        if (TachyonDeflateCache.ENABLED) {
            TachyonDeflateCache.get().sweep(epoch);
        }
    }

    @Inject(method = "tickServer", at = @At("RETURN"))
    private void tachyon$onTickEnd(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        long elapsed = System.nanoTime() - this.tachyon$tickStartNanos;
        TickTelemetry.get().recordTickNanos(elapsed);

        MinecraftServer self = (MinecraftServer) (Object) this;
        if (!EcosystemCompatController.get().isBenchmarkObserverOnly()) {
            double mspt = elapsed / 1_000_000.0;
            TopologyAwareScheduler.get().updatePidGovernor(mspt);
            if ((self.getTickCount() & 127) == 0) {
                AdaptiveGcAdvisor.get().checkAndTrimIfUnderPressure(AsyncRegionIoCache.get());
            }
        }
        TachyonSelfTestHarness.onServerTickEnd(self);
    }

    @Inject(method = "stopServer", at = @At("RETURN"))
    private void tachyon$clearCachesOnServerStop(CallbackInfo ci) {
        // BL-17 / BL-82a: Drop cached chunk packets, prefetch motion states, and worker L1 refs so unloaded worlds GC cleanly!
        TachyonAsyncPlayerDataCache.clearForServerStop();
        dev.tachyoncore.mc.TachyonFrustumPrefetcher.clearForServerStop();
        TachyonSharedChunkPacketCache.invalidateAll();
        TachyonDeflateCache.onServerStop();
        TachyonRecipeIndex.invalidateGlobal();
        if (!EcosystemCompatController.get().isBenchmarkObserverOnly()) {
            TopologyAwareScheduler.get().clearAllWorkerCaches();
        }
    }
}
