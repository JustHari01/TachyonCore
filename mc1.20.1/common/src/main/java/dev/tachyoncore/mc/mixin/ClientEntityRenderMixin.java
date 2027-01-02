package dev.tachyoncore.mc.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.tachyoncore.mc.client.TachyonClientRenderHooks;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelReader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
public abstract class ClientEntityRenderMixin {
    @Inject(method = "shouldRender", at = @At("RETURN"), cancellable = true)
    private <E extends Entity> void tachyon$cullOccludedEntity(
        E entity,
        Frustum frustum,
        double camX,
        double camY,
        double camZ,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (cir.getReturnValueZ()
            && !TachyonClientRenderHooks.isEntityVisible(entity, camX, camY, camZ)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "renderShadow", at = @At("HEAD"), cancellable = true, require = 0)
    private static void tachyon$cullDistantShadow(
        PoseStack poseStack,
        MultiBufferSource buffer,
        Entity entity,
        float weight,
        float partialTicks,
        LevelReader level,
        float size,
        CallbackInfo ci
    ) {
        if (TachyonClientRenderHooks.shouldSkipEntityShadow(entity)) {
            ci.cancel();
        }
    }
}
