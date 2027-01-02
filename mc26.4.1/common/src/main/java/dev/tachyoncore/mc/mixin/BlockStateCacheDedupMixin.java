package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonHopperHelper;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Deduplicates immutable {@code faceSturdy} ({@code boolean[]}) arrays across all
 * {@code BlockBehaviour$BlockStateBase$Cache} instances at startup (MC 1.21.11).
 */
@Mixin(targets = "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase$Cache")
public abstract class BlockStateCacheDedupMixin {
    @Shadow
    @Final
    @Mutable
    private boolean[] faceSturdy;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$deduplicateCacheArrays(BlockState state, CallbackInfo ci) {
        if (this.faceSturdy != null) {
            this.faceSturdy = TachyonHopperHelper.internFaceSturdy(this.faceSturdy);
        }
    }
}
