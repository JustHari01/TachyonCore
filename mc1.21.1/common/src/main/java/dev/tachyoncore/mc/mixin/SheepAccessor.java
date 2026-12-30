package dev.tachyoncore.mc.mixin;

import net.minecraft.world.entity.animal.Sheep;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accessor for {@link Sheep#eatAnimationTick} so eating sheep are pinned to Main Thread before
 * {@code EatBlockGoal} mutates grass/tall-grass blocks.
 */
@Mixin(Sheep.class)
public interface SheepAccessor {
    @Accessor("eatAnimationTick")
    int tachyon$getEatAnimationTick();
}
