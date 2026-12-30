package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.worldgen.TachyonFlatRTree;
import dev.tachyoncore.mc.TachyonClimateTreeCompiler;
import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = Climate.ParameterList.class, priority = 900)
public abstract class ClimateParameterListMixin<T> {
    @Shadow
    public abstract T findValueIndex(Climate.TargetPoint target);

    @Unique
    private volatile TachyonFlatRTree tachyon$flatTree;

    @Unique
    private volatile boolean tachyon$compileAttempted;

    /**
     * @author TachyonCore
     * @reason Flat primitive 7D R-Tree biome lookup eliminating CallbackInfoReturnable allocations,
     *         with exact R-Tree findValueIndex fallback (never linear findValueBruteForce, BL-66).
     */
    @Overwrite
    @SuppressWarnings("unchecked")
    public T findValue(Climate.TargetPoint target) {
        if (TachyonConfig.get().vectorizedNoiseEnabled && target != null) {
            TachyonFlatRTree flat = this.tachyon$flatTree;
            if (flat == null && !this.tachyon$compileAttempted) {
                this.tachyon$compileAttempted = true;
                flat = TachyonClimateTreeCompiler.compile((Climate.ParameterList<?>) (Object) this);
                if (flat != null) {
                    this.tachyon$flatTree = flat;
                }
            }
            if (flat != null) {
                Object result = flat.search(
                    target.temperature(),
                    target.humidity(),
                    target.continentalness(),
                    target.erosion(),
                    target.depth(),
                    target.weirdness(),
                    0L
                );
                if (result != null) {
                    return (T) result;
                }
            }
        }
        return this.findValueIndex(target);
    }
}
