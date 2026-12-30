package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPushHelper;
import java.util.List;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Player.class, priority = 450)
public abstract class PlayerTouchFastMixin {
    @Redirect(
        method = "aiStep",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;"
        ),
        require = 0
    )
    private List<Entity> tachyon$collectTouchEntitiesFast(Level level, Entity except, AABB box) {
        Player self = (Player) (Object) this;
        if (except != self) {
            return level.getEntities(except, box);
        }
        return TachyonPushHelper.collectPlayerTouchEntities(
            level, self, box, Profiler.get() == InactiveProfiler.INSTANCE
        );
    }

    @Inject(method = "aiStep", at = @At("RETURN"))
    private void tachyon$releaseTouchScratch(CallbackInfo ci) {
        TachyonPushHelper.releasePlayerTouchEntities((Player) (Object) this);
    }
}
