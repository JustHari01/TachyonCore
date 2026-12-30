package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPathHelper;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(value = NodeEvaluator.class, priority = 900)
public abstract class NodeEvaluatorBurningMixin {
    /**
     * @author TachyonCore
     * @reason O(1) tag-epoch-validated burning block check eliminating BlockTags.FIRE SetN.probe on AIR/STONE.
     */
    @Overwrite
    public static boolean isBurningBlock(BlockState state) {
        return TachyonPathHelper.isBurningFast(state);
    }
}
