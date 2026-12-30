package dev.tachyoncore.mc.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(WalkNodeEvaluator.class)
public interface WalkNodeEvaluatorInvoker {
    @Invoker("getBlockPathTypeRaw")
    static BlockPathTypes tachyon$invokeGetBlockPathTypeRaw(BlockGetter level, BlockPos pos) {
        throw new AssertionError();
    }
}
