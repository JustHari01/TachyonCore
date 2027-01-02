package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.client.TachyonClientRenderHooks;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
public abstract class ClientLevelOpacityMixin {
    @Inject(method = "setBlocksDirty", at = @At("HEAD"))
    private void tachyon$onBlockOpacityChanged(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
        TachyonClientRenderHooks.onBlockStateChanged((ClientLevel) (Object) this, pos, newState);
    }
}
