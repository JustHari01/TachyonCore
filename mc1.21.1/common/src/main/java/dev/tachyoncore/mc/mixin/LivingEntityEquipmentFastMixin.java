package dev.tachyoncore.mc.mixin;

import java.util.Map;
import net.minecraft.core.NonNullList;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Skeleton;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Eliminates per-tick {@code EquipmentSlot.values()} array clones in {@code LivingEntity.collectEquipmentChanges}
 * for all living entities, and short-circuits all-empty equipment checks for known vanilla {@code Mob}
 * classes that do not override {@code Mob.getItemBySlot} or {@code LivingEntity.equipmentHasChanged}.
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityEquipmentFastMixin {
    @Shadow @Final private NonNullList<ItemStack> lastHandItemStacks;
    @Shadow @Final private NonNullList<ItemStack> lastArmorItemStacks;
    @Shadow private ItemStack lastBodyItemStack;

    @Unique private static final EquipmentSlot[] TACHYON_EQUIPMENT_SLOTS = EquipmentSlot.values();
    @Unique private static final boolean TACHYON_SEVEN_SLOTS = TACHYON_EQUIPMENT_SLOTS.length == 7;

    @Redirect(
        method = "collectEquipmentChanges",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/entity/EquipmentSlot;values()[Lnet/minecraft/world/entity/EquipmentSlot;"
        )
    )
    private EquipmentSlot[] tachyon$cachedEquipmentSlots() {
        return TACHYON_EQUIPMENT_SLOTS;
    }

    @Inject(method = "collectEquipmentChanges", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastEmptyMobEquipment(CallbackInfoReturnable<Map<EquipmentSlot, ItemStack>> cir) {
        if (!TACHYON_SEVEN_SLOTS) {
            return;
        }
        LivingEntity self = (LivingEntity) (Object) this;
        if (!tachyon$isStandardVanillaMob(self.getClass())) {
            return;
        }
        Mob mob = (Mob) self;
        ItemStack empty = ItemStack.EMPTY;
        if (this.lastBodyItemStack != empty || mob.getBodyArmorItem() != empty) {
            return;
        }
        NonNullList<ItemStack> lastHands = this.lastHandItemStacks;
        if (lastHands.get(0) != empty || lastHands.get(1) != empty) {
            return;
        }
        if (!(mob.getHandSlots() instanceof NonNullList<?> handList)
            || handList.size() != 2
            || handList.get(0) != empty
            || handList.get(1) != empty) {
            return;
        }
        NonNullList<ItemStack> lastArmor = this.lastArmorItemStacks;
        if (lastArmor.get(0) != empty
            || lastArmor.get(1) != empty
            || lastArmor.get(2) != empty
            || lastArmor.get(3) != empty) {
            return;
        }
        if (!(mob.getArmorSlots() instanceof NonNullList<?> armorList)
            || armorList.size() != 4
            || armorList.get(0) != empty
            || armorList.get(1) != empty
            || armorList.get(2) != empty
            || armorList.get(3) != empty) {
            return;
        }
        cir.setReturnValue(null);
    }

    @Inject(method = "onClimbable", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastAirOnClimbable(CallbackInfoReturnable<Boolean> cir) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self.isSpectator()) {
            cir.setReturnValue(Boolean.FALSE);
            return;
        }
        BlockState state = self.getInBlockState();
        if (state == Blocks.AIR.defaultBlockState()
            || state == Blocks.CAVE_AIR.defaultBlockState()
            || state == Blocks.VOID_AIR.defaultBlockState()) {
            cir.setReturnValue(Boolean.FALSE);
        }
    }

    @Unique
    private static boolean tachyon$isStandardVanillaMob(Class<?> cls) {
        return cls == Villager.class
            || cls == Cow.class
            || cls == Pig.class
            || cls == Sheep.class
            || cls == Chicken.class
            || cls == Zombie.class
            || cls == Skeleton.class
            || cls == Creeper.class
            || cls == Spider.class;
    }
}
