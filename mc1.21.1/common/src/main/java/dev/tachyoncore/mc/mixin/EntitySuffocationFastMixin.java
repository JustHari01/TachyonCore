package dev.tachyoncore.mc.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Eliminates per-tick {@code Vec3}, {@code AABB}, {@code Stream}, {@code Spliterator},
 * {@code AbstractIterator}, and lambda allocations inside {@code Entity.isInWall()} while
 * preserving exact vanilla eye-box bounds, {@code BlockPos.betweenClosed} traversal order,
 * and lazy {@code VoxelShape} intersection semantics.
 */
@Mixin(Entity.class)
public abstract class EntitySuffocationFastMixin {
    @Shadow public boolean noPhysics;
    @Shadow private EntityDimensions dimensions;

    @Unique
    private static final ThreadLocal<BlockPos.MutableBlockPos> TACHYON_SUFFOCATION_POS =
        ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

    @Inject(method = "isInWall", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastIsInWall(CallbackInfoReturnable<Boolean> cir) {
        if (this.noPhysics) {
            cir.setReturnValue(false);
            return;
        }
        Entity self = (Entity) (Object) this;
        float width = this.dimensions.width() * 0.8F;
        double halfWidth = (double) width / 2.0D;
        double halfHeight = 1.0E-6D / 2.0D;
        double eyeX = self.getX();
        double eyeY = self.getEyeY();
        double eyeZ = self.getZ();

        double x1 = eyeX - halfWidth;
        double x2 = eyeX + halfWidth;
        double y1 = eyeY - halfHeight;
        double y2 = eyeY + halfHeight;
        double z1 = eyeZ - halfWidth;
        double z2 = eyeZ + halfWidth;

        double minX = Math.min(x1, x2);
        double minY = Math.min(y1, y2);
        double minZ = Math.min(z1, z2);
        double maxX = Math.max(x1, x2);
        double maxY = Math.max(y1, y2);
        double maxZ = Math.max(z1, z2);

        int bx0 = Mth.floor(minX);
        int by0 = Mth.floor(minY);
        int bz0 = Mth.floor(minZ);
        int bx1 = Mth.floor(maxX);
        int by1 = Mth.floor(maxY);
        int bz1 = Mth.floor(maxZ);

        Level level = self.level();
        BlockPos.MutableBlockPos pos = TACHYON_SUFFOCATION_POS.get();
        VoxelShape eyeShape = null;

        for (int bz = bz0; bz <= bz1; bz++) {
            for (int by = by0; by <= by1; by++) {
                for (int bx = bx0; bx <= bx1; bx++) {
                    pos.set(bx, by, bz);
                    BlockState state = level.getBlockState(pos);
                    if (!state.isAir() && state.isSuffocating(level, pos)) {
                        pos.set(bx, by, bz);
                        VoxelShape blockShape = state.getCollisionShape(level, pos);
                        if (!blockShape.isEmpty()) {
                            if (eyeShape == null) {
                                eyeShape = Shapes.create(minX, minY, minZ, maxX, maxY, maxZ);
                            }
                            if (Shapes.joinIsNotEmpty(blockShape.move(bx, by, bz), eyeShape, BooleanOp.AND)) {
                                cir.setReturnValue(true);
                                return;
                            }
                        }
                    }
                }
            }
        }
        cir.setReturnValue(false);
    }
}
