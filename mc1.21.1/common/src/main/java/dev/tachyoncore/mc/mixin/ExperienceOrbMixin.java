package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonHopperHelper;
import dev.tachyoncore.mc.TachyonPlayerSpatialBridge;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips redundant ExperienceOrb AABB merge/player scans when no player is within 8.0-block magnet
 * range (O(1) PlayerSpatialIndex check, {@code BL-28}) AND no nearby entities occupy adjacent sections (MC 1.21.1).
 */
@Mixin(ExperienceOrb.class)
public abstract class ExperienceOrbMixin {
    @Shadow
    private Player followingPlayer;

    @Inject(method = "scanForEntities", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastSkipIsolatedXpOrbScan(CallbackInfo ci) {
        if (!TachyonConfig.get().itemXpMergeThrottleEnabled) {
            return;
        }
        ExperienceOrb self = (ExperienceOrb) (Object) this;
        if (!(self.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        if (this.followingPlayer == null
            && !TachyonPlayerSpatialBridge.hasNearbyAlivePlayerFast(serverLevel, self.getX(), self.getY(), self.getZ(), 8.0D)
            && TachyonHopperHelper.hasAtMostOneEntityNearby(serverLevel, self.blockPosition())) {
            TickTelemetry.get().recordItemXpMergeSkip();
            ci.cancel();
        }
    }
}
