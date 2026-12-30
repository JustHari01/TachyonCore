package dev.tachyoncore.mc.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntity.class)
public interface LivingEntityPushAccessor {
    @Invoker("doPush")
    void tachyon$invokeDoPush(Entity other);
}
