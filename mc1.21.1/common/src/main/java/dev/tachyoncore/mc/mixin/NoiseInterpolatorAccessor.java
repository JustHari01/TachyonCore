package dev.tachyoncore.mc.mixin;

import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Direct invoker interface for package-private {@link NoiseChunk.NoiseInterpolator} trilinear
 * interpolation steps, avoiding 129,024 capturing lambda allocations per chunk in {@link NoiseChunk}.
 */
@Mixin(NoiseChunk.NoiseInterpolator.class)
public interface NoiseInterpolatorAccessor {
    @Invoker("updateForY")
    void tachyon$updateForY(double deltaY);

    @Invoker("updateForX")
    void tachyon$updateForX(double deltaX);

    @Invoker("updateForZ")
    void tachyon$updateForZ(double deltaZ);

    @Invoker("swapSlices")
    void tachyon$swapSlices();

    @Invoker("selectCellYZ")
    void tachyon$selectCellYZ(int y, int z);
}
