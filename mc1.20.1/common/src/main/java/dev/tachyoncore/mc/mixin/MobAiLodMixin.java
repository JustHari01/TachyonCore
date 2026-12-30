package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.ai.TemporalAiLodController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonPlayerSpatialBridge;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lock-Free Distance-Stratified Temporal AI LOD for far ambient mobs (>36 blocks from players).
 * Uses TachyonPlayerSpatialBridge's double-buffered primitive SoA snapshot instead of iterating
 * mutable level.players() on worker threads — O(1) cache-friendly & 100% CME-immune!
 */
@Mixin(Mob.class)
public abstract class MobAiLodMixin {
    @Inject(method = "serverAiStep", at = @At("HEAD"), cancellable = true)
    private void tachyon$temporalAmbientAiLod(CallbackInfo ci) {
        if (!TachyonConfig.get().temporalAiLodEnabled) {
            return;
        }
        Mob self = (Mob) (Object) this;
        Level level = self.level();
        if (level.isClientSide()) {
            return;
        }
        boolean hasTarget = self.getTarget() != null;
        boolean recentlyHurt = self.hurtTime > 0 || self.getLastHurtByMob() != null;
        boolean ridingOrLeashed = self.isPassenger() || self.isVehicle() || self.isLeashed();
        boolean persistentSpecial = self.hasCustomName() || self.isPersistenceRequired();
        if (hasTarget || recentlyHurt || ridingOrLeashed || persistentSpecial) {
            return;
        }

        double nearestSq = TachyonPlayerSpatialBridge.nearestAliveNonSpectatorDistSq(
            level, self.getX(), self.getY(), self.getZ()
        );
        if (nearestSq == Double.MAX_VALUE) {
            return; // No players in dimension (selftests / empty worlds)
        }
        if (TemporalAiLodController.shouldSkipAmbientAiStep(
            self.getId(), level.getGameTime(), nearestSq, false, false, false, false
        )) {
            TickTelemetry.get().recordAiLodSkip();
            ci.cancel();
        }
    }
}
