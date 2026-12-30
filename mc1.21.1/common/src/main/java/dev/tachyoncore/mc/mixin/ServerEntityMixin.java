package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.network.TrackerDeltaCoalescer;
import java.util.List;
import net.minecraft.network.protocol.game.VecDeltaCodec;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zero-Allocation Unwatched ServerEntity Tracker Fast-Path (MC 1.20.1 & 1.21.1):
 * Skips redundant delta/rotation/packet allocation inside {@code ServerEntity.sendChanges()} when
 * ZERO players are tracking the entity (preserving ServerPlayer self-packets, ItemFrame map ticks,
 * passenger mounting/dismounting, and exact {@code positionCodec.setBase()} sync when the first
 * viewer attaches in {@code addPairing}).
 */
@Mixin(value = ServerEntity.class, priority = 900)
public abstract class ServerEntityMixin {
    @Shadow
    @Final
    private Entity entity;

    @Shadow
    @Final
    private VecDeltaCodec positionCodec;

    @Shadow
    private int tickCount;

    @Shadow
    private List<Entity> lastPassengers;

    @Unique
    private int tachyon$viewerCount = 0;

    @Unique
    private long tachyon$lastQuantizedPose = Long.MIN_VALUE;

    @Unique
    private float tachyon$lastHeadRot = Float.NaN;

    @Unique
    private boolean tachyon$wasStationaryZeroVel = false;

    @Inject(method = "addPairing", at = @At("HEAD"))
    private void tachyon$onAddPairing(ServerPlayer player, CallbackInfo ci) {
        if (this.tachyon$viewerCount == 0) {
            this.positionCodec.setBase(this.entity.trackingPosition());
        }
        this.tachyon$viewerCount++;
    }

    @Inject(method = "removePairing", at = @At("RETURN"))
    private void tachyon$onRemovePairing(ServerPlayer player, CallbackInfo ci) {
        if (this.tachyon$viewerCount > 0) {
            this.tachyon$viewerCount--;
        }
    }

    @Inject(method = "sendChanges", at = @At("HEAD"), cancellable = true)
    private void tachyon$skipDeadUnwatchedPackets(CallbackInfo ci) {
        if (!TachyonConfig.get().entityTrackerFastPathEnabled) {
            return;
        }
        if (this.tachyon$viewerCount == 0
            && !(this.entity instanceof ServerPlayer)
            && !(this.entity instanceof ItemFrame)
            && !this.entity.isPassenger()
            && this.entity.getPassengers().isEmpty()
            && this.lastPassengers.isEmpty()) {
            this.entity.hasImpulse = false;
            this.tickCount++;
            ci.cancel();
            return;
        }
        // Live TrackerDeltaCoalescer fast-path for watched stationary non-player entities
        if (this.tachyon$viewerCount > 0
            && (this.tickCount & 31) != 0
            && !(this.entity instanceof ServerPlayer)
            && !(this.entity instanceof ItemFrame)
            && !this.entity.hasImpulse
            && !this.entity.isPassenger()
            && this.entity.getPassengers().isEmpty()
            && this.lastPassengers.isEmpty()
            && !this.entity.getEntityData().isDirty()
            && !(this.entity instanceof LivingEntity le && !le.getAttributes().getAttributesToSync().isEmpty())
            && this.entity.getDeltaMovement().lengthSqr() == 0.0D) {
            long pose = TrackerDeltaCoalescer.quantizePose(
                this.entity.getX(), this.entity.getY(), this.entity.getZ(),
                this.entity.getYRot(), this.entity.getXRot()
            );
            float headRot = this.entity.getYHeadRot();
            if (pose == this.tachyon$lastQuantizedPose
                && headRot == this.tachyon$lastHeadRot
                && this.tachyon$wasStationaryZeroVel) {
                this.tickCount++;
                ci.cancel();
                return;
            }
            this.tachyon$lastQuantizedPose = pose;
            this.tachyon$lastHeadRot = headRot;
            this.tachyon$wasStationaryZeroVel = true;
        } else {
            this.tachyon$wasStationaryZeroVel = false;
        }
    }
}
