package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPathHelper;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2BooleanMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Zero-lambda {@code getCachedPathType} &amp; {@code hasCollisions}, plus tag-epoch intrinsic
 * {@code getPathTypeFromState} and O(1) {@code hasOnlyAir()} {@code checkNeighbourBlocks} fast path
 * ({@code BL-73}, MC 1.21.1; uses {@code @Inject(HEAD)} for zero conflict across Standalone &amp; Lithium).
 */
@Mixin(value = WalkNodeEvaluator.class, priority = 900)
public abstract class WalkNodeEvaluatorFastMixin extends NodeEvaluator {
    @Shadow @Final private Long2ObjectMap<PathType> pathTypesByPosCacheByMob;
    @Shadow @Final private Object2BooleanMap<AABB> collisionCache;

    @Shadow
    public abstract PathType getPathTypeOfMob(PathfindingContext context, int x, int y, int z, Mob mob);

    @Inject(method = "getCachedPathType", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastGetCachedPathType(int x, int y, int z, CallbackInfoReturnable<PathType> cir) {
        long key = BlockPos.asLong(x, y, z);
        PathType cached = this.pathTypesByPosCacheByMob.get(key);
        if (cached != null || this.pathTypesByPosCacheByMob.containsKey(key)) {
            cir.setReturnValue(cached);
            return;
        }
        PathType computed = this.getPathTypeOfMob(this.currentContext, x, y, z, this.mob);
        this.pathTypesByPosCacheByMob.put(key, computed);
        cir.setReturnValue(computed);
    }

    @Inject(method = "hasCollisions", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastHasCollisions(AABB box, CallbackInfoReturnable<Boolean> cir) {
        if (this.collisionCache.containsKey(box)) {
            cir.setReturnValue(this.collisionCache.getBoolean(box));
            return;
        }
        Boolean fast = TachyonPathHelper.tryHasCollisions(this.currentContext.level(), this.mob, box);
        if (fast != null) {
            boolean result = fast.booleanValue();
            this.collisionCache.put(box, result);
            cir.setReturnValue(result);
            return;
        }
        boolean result = !this.currentContext.level().noCollision(this.mob, box);
        this.collisionCache.put(box, result);
        cir.setReturnValue(result);
    }

    @Inject(method = "getPathTypeFromState", at = @At("HEAD"), cancellable = true)
    private static void tachyon$fastGetPathTypeFromState(
        BlockGetter level,
        BlockPos pos,
        CallbackInfoReturnable<PathType> cir
    ) {
        if (TachyonPathHelper.isLithiumAiPathingEnabled()) {
            return;
        }
        PathType cached = TachyonPathHelper.tryGetPathTypeFromState(level, pos);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "checkNeighbourBlocks", at = @At("HEAD"), cancellable = true)
    private static void tachyon$fastCheckNeighbourBlocks(
        PathfindingContext ctx,
        int x,
        int y,
        int z,
        PathType pathType,
        CallbackInfoReturnable<PathType> cir
    ) {
        if (TachyonPathHelper.isLithiumAiPathingEnabled()) {
            return;
        }
        PathType fast = TachyonPathHelper.tryCheckNeighbourBlocks(ctx, x, y, z, pathType);
        if (fast != null) {
            cir.setReturnValue(fast);
        }
    }
}
