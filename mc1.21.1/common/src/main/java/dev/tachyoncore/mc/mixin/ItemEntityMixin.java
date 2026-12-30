package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonHopperHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates redundant O(N^2) AABB merge scans on full stacks, stationary resting ItemEntities,
 * and isolated single-entity sections (checks stationary cooldown BEFORE section lookup!).
 */
@Mixin(ItemEntity.class)
public abstract class ItemEntityMixin {
    @Shadow
    public abstract ItemStack getItem();

    @Unique
    private int tachyon$nextMergeCheckTick = 0;

    @Inject(method = "mergeWithNeighbours", at = @At("HEAD"), cancellable = true)
    private void tachyon$throttleRedundantItemMergeScan(CallbackInfo ci) {
        if (!TachyonConfig.get().itemXpMergeThrottleEnabled) {
            return;
        }
        ItemEntity self = (ItemEntity) (Object) this;
        if (self.level().isClientSide()) {
            return;
        }
        ItemStack stack = this.getItem();
        if (stack.isEmpty() || stack.getCount() >= stack.getMaxStackSize()) {
            TickTelemetry.get().recordItemXpMergeSkip();
            ci.cancel();
            return;
        }
        int nowTick = self.tickCount;
        boolean stationary = self.getDeltaMovement().lengthSqr() < 1.0e-5D;
        if (stationary && nowTick < this.tachyon$nextMergeCheckTick) {
            TickTelemetry.get().recordItemXpMergeSkip();
            ci.cancel();
            return;
        }
        if (TachyonHopperHelper.hasAtMostOneEntityNearby(self.level(), self.blockPosition())) {
            TickTelemetry.get().recordItemXpMergeSkip();
            ci.cancel();
            return;
        }
        this.tachyon$nextMergeCheckTick = nowTick + (stationary ? 16 : 4);
    }
}
