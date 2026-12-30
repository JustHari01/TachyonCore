package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonOreHelper;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 0.0-ULP Bit-Exact {@link OreFeature#doPlace} Fast Path (MC 1.21.11; {@code BL-81d}; flat mixin, zero lambdas).
 */
@Mixin(value = OreFeature.class, priority = 900)
public abstract class OreFeatureFastMixin {
    @Inject(method = "doPlace", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastDoPlace(
        WorldGenLevel level,
        RandomSource random,
        OreConfiguration config,
        double minX,
        double maxX,
        double minZ,
        double maxZ,
        double minY,
        double maxY,
        int x,
        int y,
        int z,
        int width,
        int height,
        CallbackInfoReturnable<Boolean> cir
    ) {
        int placed = TachyonOreHelper.tryDoPlace(
            level, random, config, minX, maxX, minZ, maxZ, minY, maxY, x, y, z, width, height
        );
        if (placed >= 0) {
            cir.setReturnValue(placed > 0);
        }
    }
}
