package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.client.ClientFpsEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Block.class)
public abstract class ClientBlockFaceCullMixin {
    @Inject(method = "shouldRenderFace", at = @At("HEAD"), cancellable = true, require = 0)
    private static void tachyon$fastFullOpaqueFaceCull(
        BlockState state,
        BlockGetter level,
        BlockPos pos,
        Direction side,
        BlockPos neighborPos,
        CallbackInfoReturnable<Boolean> cir
    ) {
        BlockState neighbor = level.getBlockState(neighborPos);
        if (state.skipRendering(neighbor, side)) {
            cir.setReturnValue(false);
            return;
        }
        if (neighbor.canOcclude() && !neighbor.useShapeForLightOcclusion()
            && state.canOcclude() && !state.useShapeForLightOcclusion()
            && neighbor.isSolidRender(level, neighborPos)
            && state.isSolidRender(level, pos)) {
            ClientFpsEngine.get().recordFaceFastPassed();
            cir.setReturnValue(false);
        }
    }
}
