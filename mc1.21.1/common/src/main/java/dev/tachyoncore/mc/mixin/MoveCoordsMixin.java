package dev.tachyoncore.mc.mixin;

import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.CubePointRange;
import net.minecraft.world.phys.shapes.CubeVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Scope the four native immutable delegates to VoxelShape.move's three offset-list inputs. */
@Mixin(VoxelShape.class)
public abstract class MoveCoordsMixin {
    @Shadow @Final protected DiscreteVoxelShape shape;
    @Unique private static final boolean TACHYON_MOVE_COORDS = !"false".equalsIgnoreCase(System.getProperty("tachyon.moveCoords"));
    @Unique private static final CubePointRange TACHYON_CUBE_1 = new CubePointRange(1);
    @Unique private static final CubePointRange TACHYON_CUBE_2 = new CubePointRange(2);
    @Unique private static final CubePointRange TACHYON_CUBE_4 = new CubePointRange(4);
    @Unique private static final CubePointRange TACHYON_CUBE_8 = new CubePointRange(8);

    @Redirect(method = "move(DDD)Lnet/minecraft/world/phys/shapes/VoxelShape;", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/phys/shapes/VoxelShape;getCoords(Lnet/minecraft/core/Direction$Axis;)Lit/unimi/dsi/fastutil/doubles/DoubleList;"),
        require = 3, allow = 3)
    private DoubleList tachyon$moveDelegate(VoxelShape owner,Direction.Axis axis) {
        if (TACHYON_MOVE_COORDS && owner==(Object)this && owner.getClass()==CubeVoxelShape.class) {
            return switch (this.shape.getSize(axis)) {
                case 1 -> TACHYON_CUBE_1;
                case 2 -> TACHYON_CUBE_2;
                case 4 -> TACHYON_CUBE_4;
                case 8 -> TACHYON_CUBE_8;
                default -> owner.getCoords(axis);
            };
        }
        return owner.getCoords(axis);
    }
}
