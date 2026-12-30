package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPathHelper;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

/**
 * Tag-epoch O(1) {@link NodeEvaluator#isBurningBlock(BlockState)} fast path ({@code BL-73}, MC 1.21.1).
 * Active in BOTH Standalone and {@code +Lithium} (Lithium has zero mixins on {@code NodeEvaluator}),
 * eliminating {@code BlockTags.FIRE} {@code ImmutableCollections$SetN.probe} churn on AIR/STONE blocks.
 */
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
