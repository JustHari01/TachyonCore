package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonCollisionSweeper;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Standalone-only 0.0-ULP direct chunk-section collision sweeper for {@link Entity#collideBoundingBox} (MC 26.4.1).
 * Yields cleanly to Lithium/Harium, Valkyrien Skies 2, and Immersive Portals.
 */
@Mixin(value = Entity.class, priority = 900)
public abstract class EntityCollideFastMixin {
    @Inject(
        method = "collideBoundingBox(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void tachyon$fastCollideBoundingBox(
        @Nullable Entity entity,
        Vec3 movement,
        AABB box,
        Level level,
        List<VoxelShape> entityShapes,
        CallbackInfoReturnable<Vec3> cir
    ) {
        Vec3 fast = TachyonCollisionSweeper.tryCollideBoundingBox(entity, movement, box, level, entityShapes);
        if (fast != null) {
            cir.setReturnValue(fast);
        }
    }
}
