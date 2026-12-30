package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPathHelper;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2BooleanMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = WalkNodeEvaluator.class, priority = 900)
public abstract class WalkNodeEvaluatorFastMixin extends NodeEvaluator {
    @Shadow @Final private Long2ObjectMap<BlockPathTypes> pathTypesByPosCache;
    @Shadow @Final private Object2BooleanMap<AABB> collisionCache;

    @Inject(method = "isBurningBlock", at = @At("HEAD"), cancellable = true)
    private static void tachyon$fastIsBurningBlock(BlockState state, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(TachyonPathHelper.isBurningFast(state));
    }

    @Inject(method = "getCachedBlockType", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastGetCachedBlockType(Mob mob, int x, int y, int z, CallbackInfoReturnable<BlockPathTypes> cir) {
        long key = BlockPos.asLong(x, y, z);
        BlockPathTypes cached = this.pathTypesByPosCache.get(key);
        if (cached != null || this.pathTypesByPosCache.containsKey(key)) {
            cir.setReturnValue(cached);
            return;
        }
        BlockPathTypes computed = this.getBlockPathType(this.level, x, y, z, mob);
        this.pathTypesByPosCache.put(key, computed);
        cir.setReturnValue(computed);
    }

    @Inject(method = "hasCollisions", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastHasCollisions(AABB box, CallbackInfoReturnable<Boolean> cir) {
        if (this.collisionCache.containsKey(box)) {
            cir.setReturnValue(this.collisionCache.getBoolean(box));
            return;
        }
        Boolean fast = TachyonPathHelper.tryHasCollisions(this.level, this.mob, box);
        if (fast != null) {
            boolean result = fast.booleanValue();
            this.collisionCache.put(box, result);
            cir.setReturnValue(result);
            return;
        }
        boolean result = !this.level.noCollision(this.mob, box);
        this.collisionCache.put(box, result);
        cir.setReturnValue(result);
    }

    @Inject(method = "getBlockPathTypeRaw", at = @At("HEAD"), cancellable = true)
    private static void tachyon$fastGetBlockPathTypeRaw(
        BlockGetter level,
        BlockPos pos,
        CallbackInfoReturnable<BlockPathTypes> cir
    ) {
        if (TachyonPathHelper.isLithiumAiPathingEnabled()) {
            return;
        }
        BlockPathTypes cached = TachyonPathHelper.tryGetBlockPathTypeRaw(level, pos);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "checkNeighbourBlocks", at = @At("HEAD"), cancellable = true)
    private static void tachyon$fastCheckNeighbourBlocks(
        BlockGetter level,
        BlockPos.MutableBlockPos pos,
        BlockPathTypes pathType,
        CallbackInfoReturnable<BlockPathTypes> cir
    ) {
        if (TachyonPathHelper.isLithiumAiPathingEnabled()) {
            return;
        }
        BlockPathTypes fast = TachyonPathHelper.tryCheckNeighbourBlocks(level, pos, pathType);
        if (fast != null) {
            cir.setReturnValue(fast);
        }
    }
}
