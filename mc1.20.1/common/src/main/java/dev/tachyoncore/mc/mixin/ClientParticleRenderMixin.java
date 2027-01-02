package dev.tachyoncore.mc.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.tachyoncore.mc.client.TachyonClientRenderHooks;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SingleQuadParticle.class)
public abstract class ClientParticleRenderMixin extends Particle {
    @Shadow
    protected float quadSize;

    protected ClientParticleRenderMixin(ClientLevel level, double x, double y, double z) {
        super(level, x, y, z);
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
    private void tachyon$cullOffscreenOrSubpixelParticle(
        VertexConsumer buffer,
        Camera camera,
        float partialTicks,
        CallbackInfo ci
    ) {
        if (TachyonClientRenderHooks.shouldCullParticle(this.x, this.y, this.z, this.quadSize, camera)) {
            ci.cancel();
        }
    }
}
