package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.worldgen.VectorizedNoiseAccelerator;
import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Eliminates 1,536 {@code new long[7]} heap allocations + Mixin {@code CallbackInfoReturnable}
 * allocations per chunk during BIOMES generation by borrowing a ThreadLocal 7-long buffer for
 * {@code Climate$TargetPoint.toParameterArray()}. 100% bit-exact integer values.
 */
@Mixin(value = Climate.TargetPoint.class, priority = 900)
public abstract class ClimateTargetPointMixin {
    @Shadow
    @Final
    private long temperature;

    @Shadow
    @Final
    private long humidity;

    @Shadow
    @Final
    private long continentalness;

    @Shadow
    @Final
    private long erosion;

    @Shadow
    @Final
    private long depth;

    @Shadow
    @Final
    private long weirdness;

    /**
     * @author TachyonCore
     * @reason ThreadLocal 7-long buffer eliminating new long[7] &amp; CallbackInfoReturnable churn.
     */
    @Overwrite
    public long[] toParameterArray() {
        if (TachyonConfig.get().vectorizedNoiseEnabled) {
            return VectorizedNoiseAccelerator.borrowClimateParamBuffer(
                this.temperature,
                this.humidity,
                this.continentalness,
                this.erosion,
                this.depth,
                this.weirdness
            );
        }
        return new long[] {
            this.temperature,
            this.humidity,
            this.continentalness,
            this.erosion,
            this.depth,
            this.weirdness,
            0L
        };
    }
}
