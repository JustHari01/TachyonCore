package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPaletteResizeHelper;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.Palette;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * O(1) Zero-Bit &amp; Direct Word-Pack {@code PalettedContainer$Data.copyFrom} Accelerator (MC 1.21.11).
 * Flat mixin (zero inner classes/lambdas per {@code BL-07}/{@code BL-35}). Active in both Standalone and +Lithium.
 */
@Mixin(targets = "net.minecraft.world.level.chunk.PalettedContainer$Data", priority = 900)
public abstract class PalettedContainerDataFastMixin<T> {
    @Shadow
    public abstract BitStorage storage();

    @Shadow
    public abstract Palette<T> palette();

    @Inject(method = "copyFrom", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastCopyFrom(Palette<T> oldPalette, BitStorage oldStorage, CallbackInfo ci) {
        if (TachyonPaletteResizeHelper.tryFastCopyFrom(this.palette(), this.storage(), oldPalette, oldStorage)) {
            ci.cancel();
        }
    }
}
