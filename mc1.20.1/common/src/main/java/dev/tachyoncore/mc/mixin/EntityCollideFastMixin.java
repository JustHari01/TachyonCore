package dev.tachyoncore.mc.mixin;

import com.google.common.collect.ImmutableList;
import dev.tachyoncore.mc.TachyonCollisionSweeper;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Standalone-only zero-allocation {@link Entity#collideBoundingBox} fast path (MC 1.20.1).
 * Uses {@link Overwrite} (matching exact {@code public static} visibility per {@code BL-65}) to
 * avoid {@code CallbackInfoReturnable} allocation on every moving entity tick; yields cleanly to
 * Lithium/Harium, Valkyrien Skies 2, and Immersive Portals.
 */
@Mixin(value = Entity.class, priority = 900)
public abstract class EntityCollideFastMixin {
    @Shadow
    private static Vec3 collideWithShapes(Vec3 movement, AABB box, List<VoxelShape> shapes) {
        throw new AssertionError();
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 0.0-ULP direct chunk-section sweeper in Standalone mode (yields to Lithium/Harium/VS2/IP).
     */
    @Overwrite
    public static Vec3 collideBoundingBox(
        @Nullable Entity entity,
        Vec3 movement,
        AABB box,
        Level level,
        List<VoxelShape> entityShapes
    ) {
        Vec3 fast = TachyonCollisionSweeper.tryCollideBoundingBox(entity, movement, box, level, entityShapes);
        if (fast != null) {
            return fast;
        }
        ImmutableList.Builder<VoxelShape> builder = ImmutableList.builderWithExpectedSize(entityShapes.size() + 1);
        if (!entityShapes.isEmpty()) {
            builder.addAll(entityShapes);
        }
        WorldBorder border = level.getWorldBorder();
        boolean nearBorder = entity != null && border.isInsideCloseToBorder(entity, box.expandTowards(movement));
        if (nearBorder) {
            builder.add(border.getCollisionShape());
        }
        builder.addAll(level.getBlockCollisions(entity, box.expandTowards(movement)));
        return collideWithShapes(movement, box, builder.build());
    }
}
