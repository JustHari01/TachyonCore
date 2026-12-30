package dev.tachyoncore.mc.mixin;

import com.google.common.collect.ImmutableList;
import dev.tachyoncore.mc.InventoryCanary;
import java.util.List;
import net.minecraft.core.NonNullList;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Default-on direct 36/4/1 slot read fast-path. Never memoizes ItemStacks or compartment sizes.
 * Caches structural layout check once at {@code <init>} and checks live sizes dynamically; defers
 * to native for subclasses, alternate list implementations, resized custom layouts or out-of-range inputs.
 */
@Mixin(Inventory.class)
public abstract class OrderedInventoryReadMixin {
    @Shadow @Final private List<NonNullList<ItemStack>> compartments;
    @Shadow @Final public NonNullList<ItemStack> items;
    @Shadow @Final public NonNullList<ItemStack> armor;
    @Shadow @Final public NonNullList<ItemStack> offhand;
    @Unique private static final Class<?> TACHYON_NATIVE_TRIPLE=ImmutableList.of(1,2,3).getClass();
    @Unique private static final boolean TACHYON_SLOT_WITNESS=Boolean.getBoolean("tachyon.mmo.bench")
        && Boolean.getBoolean("tachyon.mmo.interactions");
    @Unique private boolean tachyon$standardLayout;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$cacheStandardLayout(CallbackInfo ci) {
        this.tachyon$standardLayout = ((Object) this).getClass() == Inventory.class
            && this.compartments != null
            && this.compartments.getClass() == TACHYON_NATIVE_TRIPLE
            && this.compartments.size() == 3
            && this.compartments.get(0) == this.items
            && this.compartments.get(1) == this.armor
            && this.compartments.get(2) == this.offhand
            && this.items.getClass() == NonNullList.class
            && this.armor.getClass() == NonNullList.class
            && this.offhand.getClass() == NonNullList.class;
    }

    @Inject(method="getItem(I)Lnet/minecraft/world/item/ItemStack;",at=@At("HEAD"),cancellable=true,require=1)
    private void tachyon$exactLiveSlot(int index,CallbackInfoReturnable<ItemStack> result) {
        if (!this.tachyon$standardLayout || index < 0 || index >= 41
                || items.size() != 36 || armor.size() != 4 || offhand.size() != 1) return;
        ItemStack stack = index<36 ? items.get(index) : index<40 ? armor.get(index-36) : offhand.get(index-40);
        if (TACHYON_SLOT_WITNESS) InventoryCanary.observed(this,index);
        result.setReturnValue(stack);
    }
}
