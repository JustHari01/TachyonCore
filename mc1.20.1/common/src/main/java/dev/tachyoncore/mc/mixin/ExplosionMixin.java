package dev.tachyoncore.mc.mixin;

import com.google.common.collect.Sets;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.spatial.ExplosionRayTable;
import dev.tachyoncore.mc.TachyonFastExplosion;
import java.util.HashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 100% Behavior-Equivalent Explosion Raycast Accelerator (MC 1.21.1).
 *
 * <p>Pre-populates vanilla {@link Explosion#explode()}'s {@code HashSet<BlockPos>} at the
 * {@code Sets.newHashSet()} call site using {@link TachyonFastExplosion#populateExactVanillaSet}
 * (preserving exact RNG consumption, voxel set contents including air, and {@code HashSet}
 * insertion/iteration order), then returns {@code -2.0F} for the 1,352 perimeter
 * {@code RandomSource.nextFloat()} calls so vanilla's inner raycast executes 0 iterations and
 * runs the entire entity damage / knockback / NeoForge {@code EventHooks.onExplosionDetonate} /
 * {@code EventHooks.getExplosionKnockback} / {@code hitPlayers} phase 100% untouched.
 */
@Mixin(value = Explosion.class, priority = 450)
public abstract class ExplosionMixin {
    @Shadow @Final private Level level;
    @Shadow @Final private double x;
    @Shadow @Final private double y;
    @Shadow @Final private double z;
    @Shadow @Final private Entity source;
    @Shadow @Final private float radius;
    @Shadow @Final private ExplosionDamageCalculator damageCalculator;

    @Unique private boolean tachyon$raycastPrecomputed;
    @Unique private int tachyon$raysRemaining;

    @Redirect(
        method = "explode",
        at = @At(
            value = "INVOKE",
            target = "Lcom/google/common/collect/Sets;newHashSet()Ljava/util/HashSet;",
            remap = false
        ),
        require = 1,
        allow = 1
    )
    private HashSet<BlockPos> tachyon$precomputeBlastSet() {
        this.tachyon$raycastPrecomputed = false;
        this.tachyon$raysRemaining = 0;

        if (!TachyonConfig.get().fastExplosionCacheEnabled) {
            return Sets.newHashSet();
        }
        Explosion self = (Explosion) (Object) this;
        if (self.getClass() == Explosion.class
            && this.level instanceof ServerLevel serverLevel
            && serverLevel.getClass() == ServerLevel.class
            && !serverLevel.isClientSide()
            && !serverLevel.isDebug()
            && this.radius > 0.0F
            && Float.isFinite(this.radius)
            && TachyonFastExplosion.canAccelerate(this.source, this.damageCalculator, serverLevel)) {
            HashSet<BlockPos> set = TachyonFastExplosion.populateExactVanillaSet(
                self,
                serverLevel,
                this.x,
                this.y,
                this.z,
                this.radius,
                this.damageCalculator
            );
            this.tachyon$raycastPrecomputed = true;
            this.tachyon$raysRemaining = ExplosionRayTable.RAY_COUNT;
            return set;
        }
        return Sets.newHashSet();
    }

    @Redirect(
        method = "explode",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/util/RandomSource;nextFloat()F"
        ),
        require = 1,
        allow = 1
    )
    private float tachyon$skipPrecomputedRayLoop(RandomSource random) {
        if (this.tachyon$raycastPrecomputed) {
            if (--this.tachyon$raysRemaining <= 0) {
                this.tachyon$raycastPrecomputed = false;
            }
            return -2.0F;
        }
        return random.nextFloat();
    }

    @Inject(method = "explode", at = @At("RETURN"))
    private void tachyon$resetPrecomputedState(CallbackInfo ci) {
        this.tachyon$raycastPrecomputed = false;
        this.tachyon$raysRemaining = 0;
    }
}
