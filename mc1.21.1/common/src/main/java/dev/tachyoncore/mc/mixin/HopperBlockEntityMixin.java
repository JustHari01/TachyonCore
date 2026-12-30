package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonHopperHelper;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

@Mixin(HopperBlockEntity.class)
public abstract class HopperBlockEntityMixin extends RandomizableContainerBlockEntity {
    @Shadow
    private NonNullList<ItemStack> items;

    protected HopperBlockEntityMixin(BlockEntityType<?> type, BlockPos pos, BlockState blockState) {
        super(type, pos, blockState);
    }

    /**
     * Zero-allocation indexed {@code isEmpty()} override on {@link HopperBlockEntity} (inherited from
     * {@link RandomizableContainerBlockEntity}), avoiding {@code NonNullList.iterator()} allocation
     * on every hopper tick while preserving loot-table unpacking and subclass semantics.
     */
    @Override
    public boolean isEmpty() {
        if (((Object) this).getClass() != HopperBlockEntity.class || this.getLootTable() != null) {
            return super.isEmpty();
        }
        NonNullList<ItemStack> list = this.items;
        for (int i = 0, n = list.size(); i < n; i++) {
            if (!list.get(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Zero-allocation indexed {@code inventoryFull()} replacing {@code NonNullList.iterator()}.
     */
    @Inject(method = "inventoryFull", at = @At("HEAD"), cancellable = true)
    private void tachyon$zeroAllocInventoryFull(CallbackInfoReturnable<Boolean> cir) {
        if (((Object) this).getClass() != HopperBlockEntity.class) {
            return;
        }
        NonNullList<ItemStack> list = this.items;
        for (int i = 0, n = list.size(); i < n; i++) {
            ItemStack stack = list.get(i);
            if (stack.isEmpty() || stack.getCount() != stack.getMaxStackSize()) {
                cir.setReturnValue(Boolean.FALSE);
                return;
            }
        }
        cir.setReturnValue(Boolean.TRUE);
    }

    /**
     * Zero-allocation AIR + empty-section fast path for {@code suckInItems(Level, Hopper)}:
     * when the block directly above a standard {@link HopperBlockEntity} is vanilla {@link Blocks#AIR}
     * (never carries an {@code IItemHandler} block capability; non-air blocks such as STONE in
     * {@code HopperCapabilityCanary} fall straight through to NeoForge's {@code extractHook}) AND all
     * overlapping entity sections plus multipart {@code dragonParts} are empty across the union of the
     * container-entity box and {@link Hopper#SUCK_AABB}, return {@code false} immediately with zero
     * {@code BlockPos}, {@code AABB}, {@code ArrayList}, or triple section scan overhead.
     */
    @Inject(method = "suckInItems", at = @At("HEAD"), cancellable = true)
    private static void tachyon$fastAirEmptySectionSuckIn(
        Level level, Hopper hopper, CallbackInfoReturnable<Boolean> cir
    ) {
        if (!TachyonConfig.get().fastHopperEnabled
            || level == null
            || level.getClass() != ServerLevel.class
            || hopper == null
            || hopper.getClass() != HopperBlockEntity.class) {
            return;
        }
        BlockPos pos = ((HopperBlockEntity) hopper).getBlockPos();
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        BlockState stateAbove = TachyonHopperHelper.getBlockStateDirect(level, x, y + 1, z);
        if (stateAbove.is(Blocks.AIR)
            && TachyonHopperHelper.areAllOverlappingEntitySectionsEmpty(
                level, x, y + 0.5D, z, x + 1.0D, y + 2.0D, z + 1.0D)) {
            TickTelemetry.get().recordHopperEmptySectionSkip();
            cir.setReturnValue(Boolean.FALSE);
        }
    }

    /**
     * Fallback for non-empty-above hoppers: skip the final loose-item query when its actual,
     * possibly custom suction box is empty.
     */
    @Inject(method = "getItemsAtAndAbove", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/world/level/Level;getEntitiesOfClass(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"),
        cancellable = true, locals = LocalCapture.CAPTURE_FAILSOFT, require = 0)
    private static void tachyon$skipOnlyEmptyItemQuery(
        Level level, Hopper hopper, CallbackInfoReturnable<List<ItemEntity>> cir, AABB box
    ) {
        if (TachyonConfig.get().fastHopperEnabled && TachyonHopperHelper.areHopperItemQuerySectionsEmpty(level, box)) {
            // Same mutability as vanilla Level.getEntitiesOfClass, including for external callers.
            cir.setReturnValue(new ArrayList<>());
        }
    }
}
