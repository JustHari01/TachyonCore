package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonHopperHelper;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Behavior-identical, zero-ArrayList {@code ItemEntity.mergeWithNeighbours()} fast path backed by
 * {@code EntitySectionStorage.getEntities(EntityTypeTest, AABB, AbortableIterationConsumer)}.
 * Preserves 100% vanilla merge cadence and exact vanilla section/entity encounter order while
 * eliminating intermediate {@code ArrayList<ItemEntity>} and {@code EntityTypeTest} allocations
 * and aborting traversal immediately once this stack is guaranteed to merge away or reach max size.
 */
@Mixin(value = ItemEntity.class, priority = 1100)
public abstract class ItemEntityFastMergeMixin implements TachyonHopperHelper.ItemMergeAccess {
    @Shadow
    private UUID target;

    @Shadow
    private boolean isMergable() {
        throw new AssertionError();
    }

    @Shadow
    private void tryToMerge(ItemEntity other) {
        throw new AssertionError();
    }

    @Override
    public boolean tachyon$isMergable() {
        return this.isMergable();
    }

    @Override
    public void tachyon$tryToMerge(ItemEntity other) {
        this.tryToMerge(other);
    }

    @Override
    public UUID tachyon$getTarget() {
        return this.target;
    }

    @Inject(method = "mergeWithNeighbours", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastMergeWithNeighbours(CallbackInfo ci) {
        ItemEntity self = (ItemEntity) (Object) this;
        if (self.getClass() != ItemEntity.class) {
            return;
        }
        Level level = self.level();
        if (level == null || level.getClass() != ServerLevel.class
            || level.getProfiler() != InactiveProfiler.INSTANCE) {
            return;
        }
        if (!this.isMergable()) {
            ci.cancel();
            return;
        }
        if (TachyonHopperHelper.fastMergeWithNeighbours(self, this, (ServerLevel) level)) {
            ci.cancel();
        }
    }
}
