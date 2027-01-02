package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.client.TachyonClientRenderHooks;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockEntityRenderDispatcher.class)
public abstract class ClientBlockEntityRenderMixin {
    @Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true, require = 0)
    private <E extends BlockEntity, S extends BlockEntityRenderState> void tachyon$cullOccludedBlockEntity(
        E blockEntity,
        float partialTick,
        ModelFeatureRenderer.CrumblingOverlay overlay,
        boolean skipVisibilityCheck,
        CallbackInfoReturnable<S> cir
    ) {
        if (!TachyonClientRenderHooks.isBlockEntityVisible(blockEntity)) {
            cir.setReturnValue(null);
        }
    }
}
