package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonFluidHelper;
import it.unimi.dsi.fastutil.objects.Object2DoubleMap;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Exact O(1) Dry-Section Fluid Short-Circuit for {@link Entity#updateInWaterStateAndDoFluidPushing()}
 * (MC 1.21.1, priority 450, active in BOTH Standalone AND +Lithium, yielded cleanly to Valkyrien Skies 2).
 */
@Mixin(value = Entity.class, priority = 450)
public abstract class EntityFluidFastMixin {
    @Shadow
    protected boolean wasTouchingWater;

    @Shadow
    protected boolean firstTick;

    @Shadow
    protected Object2DoubleMap<TagKey<Fluid>> fluidHeight;

    @Inject(method = "updateInWaterStateAndDoFluidPushing", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastSkipDrySections(CallbackInfoReturnable<Boolean> cir) {
        if (!this.wasTouchingWater && !this.firstTick && this.fluidHeight.isEmpty()) {
            Entity self = (Entity) (Object) this;
            if (TachyonFluidHelper.isDryVanillaEntityInFluidEmptySections(self)) {
                cir.setReturnValue(Boolean.FALSE);
            }
        }
    }
}
