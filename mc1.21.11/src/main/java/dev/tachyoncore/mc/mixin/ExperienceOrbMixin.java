package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonHopperHelper;
import net.minecraft.world.entity.ExperienceOrb;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * O(1) Empty-Section Guard for ExperienceOrb.scanForMerges (MC 1.21.11).
 */
@Mixin(ExperienceOrb.class)
public abstract class ExperienceOrbMixin {
    @Inject(method = "scanForMerges", at = @At("HEAD"), cancellable = true)
    private void tachyon$skipIsolatedXpScan(CallbackInfo ci) {
        if (!TachyonConfig.get().itemXpMergeThrottleEnabled) {
            return;
        }
        ExperienceOrb self = (ExperienceOrb) (Object) this;
        if (!self.level().isClientSide()
            && TachyonHopperHelper.hasAtMostOneEntityNearby(self.level(), self.blockPosition())) {
            TickTelemetry.get().recordItemXpMergeSkip();
            ci.cancel();
        }
    }
}
