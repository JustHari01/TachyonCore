package dev.tachyoncore.mc.mixin;

import net.minecraft.world.entity.animal.sheep.Sheep;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accessor for {@link Sheep#eatAnimationTick} (MC 1.21.11 package: {@code animal.sheep.Sheep}).
 */
@Mixin(Sheep.class)
public interface SheepAccessor {
    @Accessor("eatAnimationTick")
    int tachyon$getEatAnimationTick();
}
