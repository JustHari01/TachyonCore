package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.client.TachyonClientRenderHooks;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ClientMinecraftFrameMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void tachyon$onClientFrameBegin(boolean renderLevel, CallbackInfo ci) {
        if (renderLevel) {
            TachyonClientRenderHooks.onClientFrameBegin((Minecraft) (Object) this);
        }
    }
}
