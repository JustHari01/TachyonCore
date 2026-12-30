package dev.tachyoncore.mc.mixin;

import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.CubeVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Scope the four native immutable CubePointRange delegates to VoxelShape.move's three offset-list
 * inputs (MC 1.20.1). Lazily populated from {@code this.getCoords(axis)} on first move (never
 * referencing {@code Shapes.*} inside {@code VoxelShape.<clinit>}, preventing {@code BL-51}).
 */
@Mixin(VoxelShape.class)
public abstract class MoveCoordsMixin {
    @Shadow @Final protected DiscreteVoxelShape shape;

    @Shadow
    protected abstract DoubleList getCoords(Direction.Axis axis);

    @Unique private static final boolean TACHYON_MOVE_COORDS = !"false".equalsIgnoreCase(System.getProperty("tachyon.moveCoords"));
    @Unique private static volatile DoubleList tachyon$cube1;
    @Unique private static volatile DoubleList tachyon$cube2;
    @Unique private static volatile DoubleList tachyon$cube4;
    @Unique private static volatile DoubleList tachyon$cube8;

    @Redirect(
        method = "move(DDD)Lnet/minecraft/world/phys/shapes/VoxelShape;",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/phys/shapes/VoxelShape;getCoords(Lnet/minecraft/core/Direction$Axis;)Lit/unimi/dsi/fastutil/doubles/DoubleList;"
        ),
        require = 3,
        allow = 3
    )
    private DoubleList tachyon$moveDelegate(VoxelShape owner, Direction.Axis axis) {
        if (TACHYON_MOVE_COORDS && owner == (Object) this && owner.getClass() == CubeVoxelShape.class) {
            return switch (this.shape.getSize(axis)) {
                case 1 -> {
                    DoubleList l = tachyon$cube1;
                    if (l == null) {
                        l = this.getCoords(axis);
                        tachyon$cube1 = l;
                    }
                    yield l;
                }
                case 2 -> {
                    DoubleList l = tachyon$cube2;
                    if (l == null) {
                        l = this.getCoords(axis);
                        tachyon$cube2 = l;
                    }
                    yield l;
                }
                case 4 -> {
                    DoubleList l = tachyon$cube4;
                    if (l == null) {
                        l = this.getCoords(axis);
                        tachyon$cube4 = l;
                    }
                    yield l;
                }
                case 8 -> {
                    DoubleList l = tachyon$cube8;
                    if (l == null) {
                        l = this.getCoords(axis);
                        tachyon$cube8 = l;
                    }
                    yield l;
                }
                default -> this.getCoords(axis);
            };
        }
        return ((MoveCoordsMixin) (Object) owner).getCoords(axis);
    }
}
