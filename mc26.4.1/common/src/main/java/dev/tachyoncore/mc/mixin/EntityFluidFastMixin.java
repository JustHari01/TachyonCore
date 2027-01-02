package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonFluidHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityFluidInteraction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Entity.class, priority = 450)
public abstract class EntityFluidFastMixin {
    @Shadow
    protected boolean firstTick;

    @Shadow
    @Final
    protected EntityFluidInteraction fluidInteraction;

    @Inject(method = "updateFluidInteraction", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastSkipDrySections(CallbackInfoReturnable<Boolean> cir) {
        if (!this.firstTick && !this.fluidInteraction.isInFluid()) {
            Entity self = (Entity) (Object) this;
            if (TachyonFluidHelper.isDryVanillaEntityInFluidEmptySections(self)) {
                cir.setReturnValue(Boolean.FALSE);
            }
        }
    }
}
