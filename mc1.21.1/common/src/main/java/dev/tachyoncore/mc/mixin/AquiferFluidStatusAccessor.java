package dev.tachyoncore.mc.mixin;

import net.minecraft.world.level.levelgen.Aquifer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Zero-reflection Mixin accessor for package-private {@code Aquifer$FluidStatus.fluidLevel}.
 */
@Mixin(Aquifer.FluidStatus.class)
public interface AquiferFluidStatusAccessor {
    @Accessor("fluidLevel")
    int tachyon$getFluidLevel();
}
