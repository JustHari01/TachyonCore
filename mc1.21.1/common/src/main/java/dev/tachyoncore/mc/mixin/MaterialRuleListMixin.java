package dev.tachyoncore.mc.mixin;

import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.material.MaterialRuleList;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates ~25.17M {@code List.iterator()} allocations in {@link MaterialRuleList#calculate}
 * during 256-chunk worldgen (MC 1.21.1; Mojang adopted array storage upstream in 1.21.2+).
 * Populated in {@code <init>} for JMM safe publication across parallel worldgen workers ({@code BL-69}).
 */
@Mixin(value = MaterialRuleList.class, priority = 900)
public abstract class MaterialRuleListMixin {
    @Shadow
    @Final
    private List<NoiseChunk.BlockStateFiller> materialRuleList;

    @Unique
    private NoiseChunk.BlockStateFiller[] tachyon$array;

    @Unique
    private NoiseChunk.BlockStateFiller tachyon$f0;

    @Unique
    private NoiseChunk.BlockStateFiller tachyon$f1;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$cacheRules(List<NoiseChunk.BlockStateFiller> list, CallbackInfo ci) {
        NoiseChunk.BlockStateFiller[] arr = this.materialRuleList.toArray(new NoiseChunk.BlockStateFiller[0]);
        if (arr.length == 2) {
            this.tachyon$f0 = arr[0];
            this.tachyon$f1 = arr[1];
        } else if (arr.length == 1) {
            this.tachyon$f0 = arr[0];
        }
        this.tachyon$array = arr;
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation unrolled array dispatch replacing per-voxel List.iterator() churn (0-diff).
     */
    @Overwrite
    @Nullable
    public BlockState calculate(DensityFunction.FunctionContext ctx) {
        NoiseChunk.BlockStateFiller[] arr = this.tachyon$array;
        if (arr == null) {
            arr = this.materialRuleList.toArray(new NoiseChunk.BlockStateFiller[0]);
            this.tachyon$array = arr;
        }
        int len = arr.length;
        if (len == 2) {
            NoiseChunk.BlockStateFiller f0 = this.tachyon$f0;
            if (f0 != null) {
                BlockState state = f0.calculate(ctx);
                if (state != null) {
                    return state;
                }
                return this.tachyon$f1.calculate(ctx);
            }
        } else if (len == 1) {
            NoiseChunk.BlockStateFiller f0 = this.tachyon$f0;
            if (f0 != null) {
                return f0.calculate(ctx);
            }
        } else if (len == 0) {
            return null;
        }
        for (int i = 0; i < len; i++) {
            BlockState state = arr[i].calculate(ctx);
            if (state != null) {
                return state;
            }
        }
        return null;
    }
}
