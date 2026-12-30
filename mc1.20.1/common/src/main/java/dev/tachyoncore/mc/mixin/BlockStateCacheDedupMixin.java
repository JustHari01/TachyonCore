package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonHopperHelper;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Deduplicates immutable {@code faceSturdy} ({@code boolean[]}) and {@code occlusionShapes}
 * ({@code VoxelShape[]}) arrays across all {@code BlockBehaviour$BlockStateBase$Cache} instances
 * at startup via {@link TachyonHopperHelper}'s synchronized fastutil interning pools.
 */
@Mixin(targets = "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase$Cache")
public abstract class BlockStateCacheDedupMixin {
    @Shadow
    @Final
    @Mutable
    private boolean[] faceSturdy;

    @Shadow
    @Final
    @Mutable
    VoxelShape[] occlusionShapes;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$deduplicateCacheArrays(BlockState state, CallbackInfo ci) {
        if (this.faceSturdy != null) {
            this.faceSturdy = TachyonHopperHelper.internFaceSturdy(this.faceSturdy);
        }
        if (this.occlusionShapes != null) {
            this.occlusionShapes = TachyonHopperHelper.internOcclusionShapes(this.occlusionShapes);
        }
    }
}
