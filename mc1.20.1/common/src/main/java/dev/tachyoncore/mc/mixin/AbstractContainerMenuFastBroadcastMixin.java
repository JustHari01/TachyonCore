package dev.tachyoncore.mc.mixin;

import com.google.common.base.Suppliers;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.core.NonNullList;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates per-slot {@code Suppliers.memoize(itemstack::copy)} and lambda capture allocations
 * in {@link AbstractContainerMenu#broadcastChanges()} whenever a slot is unchanged relative to
 * both {@code lastSlots} and {@code remoteSlots}.
 *
 * <p>Preserves exact vanilla semantics: {@code Objects.requireNonNull(current)}, exact
 * {@link ItemStack#matches(ItemStack, ItemStack)} comparison, {@code suppressRemoteUpdates},
 * shared memoized copy across {@code triggerSlotListeners} and {@code synchronizeSlotToRemote}
 * on any change, {@code synchronizeCarriedToRemote}, and full {@code dataSlots} processing.
 */
@Mixin(AbstractContainerMenu.class)
public abstract class AbstractContainerMenuFastBroadcastMixin {
    @Shadow
    @Final
    public NonNullList<Slot> slots;

    @Shadow
    @Final
    private NonNullList<ItemStack> lastSlots;

    @Shadow
    @Final
    private NonNullList<ItemStack> remoteSlots;

    @Shadow
    @Final
    private List<DataSlot> dataSlots;

    @Shadow
    private boolean suppressRemoteUpdates;

    @Shadow
    private void triggerSlotListeners(int slotIndex, ItemStack stack, Supplier<ItemStack> supplier) {
        throw new AssertionError();
    }

    @Shadow
    private void synchronizeSlotToRemote(int slotIndex, ItemStack stack, Supplier<ItemStack> supplier) {
        throw new AssertionError();
    }

    @Shadow
    private void synchronizeCarriedToRemote() {
        throw new AssertionError();
    }

    @Shadow
    private void updateDataSlotListeners(int dataSlotIndex, int value) {
        throw new AssertionError();
    }

    @Shadow
    private void synchronizeDataSlotToRemote(int dataSlotIndex, int value) {
        throw new AssertionError();
    }

    @Inject(method = "broadcastChanges()V", at = @At("HEAD"), cancellable = true, require = 1)
    private void tachyon$zeroAllocBroadcastChanges(CallbackInfo ci) {
        NonNullList<Slot> slotList = this.slots;
        NonNullList<ItemStack> lastList = this.lastSlots;
        NonNullList<ItemStack> remoteList = this.remoteSlots;

        for (int i = 0; i < slotList.size(); i++) {
            ItemStack current = slotList.get(i).getItem();
            Objects.requireNonNull(current);
            ItemStack last = lastList.get(i);
            if (last == current || ItemStack.matches(last, current)) {
                if (this.suppressRemoteUpdates) {
                    continue;
                }
                ItemStack remote = remoteList.get(i);
                if (remote == current || remote == last || ItemStack.matches(remote, current)) {
                    continue;
                }
            }
            Supplier<ItemStack> supplier = Suppliers.memoize(current::copy);
            this.triggerSlotListeners(i, current, supplier);
            this.synchronizeSlotToRemote(i, current, supplier);
        }

        this.synchronizeCarriedToRemote();

        List<DataSlot> dataSlotList = this.dataSlots;
        for (int j = 0; j < dataSlotList.size(); j++) {
            DataSlot dataSlot = dataSlotList.get(j);
            int value = dataSlot.get();
            if (dataSlot.checkAndClearUpdateFlag()) {
                this.updateDataSlotListeners(j, value);
            }
            this.synchronizeDataSlotToRemote(j, value);
        }

        ci.cancel();
    }
}
