package dev.tachyoncore.mc.mixin;

import java.util.function.Predicate;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TargetingConditions.class)
public interface TargetingConditionsAccessor {
    @Accessor("range")
    double tachyon$getRange();

    @Accessor("testInvisible")
    boolean tachyon$getTestInvisible();

    @Accessor("isCombat")
    boolean tachyon$isCombat();

    @Accessor("checkLineOfSight")
    boolean tachyon$getCheckLineOfSight();

    @Accessor("selector")
    @Nullable Predicate<LivingEntity> tachyon$getSelector();
}
