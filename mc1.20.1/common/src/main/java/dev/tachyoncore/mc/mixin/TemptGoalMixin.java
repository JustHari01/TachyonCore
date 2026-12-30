package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;
import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import dev.tachyoncore.mc.TachyonLevelSpatialAccess;
import dev.tachyoncore.mc.TachyonTargetingHelper;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.TemptGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Eliminates the #1 JFR CPU hotspot ({@code BL-46}, 11.2% of total tick CPU in 100-player hubs)
 * where Vanilla {@code TargetingConditions.test} invokes {@code shouldFollow} (2 {@code ItemStack}
 * checks) on all 100 players BEFORE checking {@code range = 10.0}.
 *
 * <p>On {@link TachyonWorkerThread}, uses the frozen {@link PlayerSpatialIndex.Snapshot} in ~5 ns
 * without touching any live {@code ServerPlayer} field. On the Main Server Thread, performs an
 * exact live distance-first index scan preserving visibility multipliers, tie-breaking, and
 * {@code shouldFollow} semantics bit-for-bit.
 */
@Mixin(TemptGoal.class)
public abstract class TemptGoalMixin {
    @Shadow @Final private TargetingConditions targetingConditions;
    @Shadow @Final protected PathfinderMob mob;
    @Shadow @Nullable protected Player player;
    @Shadow private int calmDown;

    @Shadow
    private boolean shouldFollow(LivingEntity entity) {
        throw new AssertionError();
    }

    @Inject(method = "canUse", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastDistanceFirstCanUse(CallbackInfoReturnable<Boolean> cir) {
        if (this.calmDown > 0) {
            this.calmDown--;
            cir.setReturnValue(false);
            return;
        }
        if (!(this.mob.level() instanceof ServerLevel sl) || sl.getClass() != ServerLevel.class) {
            return;
        }
        TargetingConditionsAccessor acc = (TargetingConditionsAccessor) (Object) this.targetingConditions;
        double range = acc.tachyon$getRange();
        boolean testInv = acc.tachyon$getTestInvisible();
        if (!(range > 0.0D)
            || acc.tachyon$isCombat()
            || acc.tachyon$getCheckLineOfSight()
            || (testInv && !TachyonTargetingHelper.isVisibilityBoundedToOne())) {
            return;
        }

        double maxR = Math.max(range, 2.0D);
        double maxRSq = maxR * maxR;
        double mx = this.mob.getX();
        double my = this.mob.getY();
        double mz = this.mob.getZ();

        if (Thread.currentThread() instanceof TachyonWorkerThread) {
            if (sl instanceof TachyonLevelSpatialAccess access) {
                PlayerSpatialIndex.Snapshot snap = access.tachyon$getPlayerSpatialSnapshot();
                if (snap == null || !snap.hasAliveNonSpectatorAtMost(mx, my, mz, maxR)) {
                    this.player = null;
                    cir.setReturnValue(false);
                    return;
                }
            }
            return;
        }

        List<ServerPlayer> players = sl.players();
        int n = players.size();
        if (n == 0) {
            this.player = null;
            cir.setReturnValue(false);
            return;
        }
        ServerPlayer best = null;
        double bestSq = -1.0D;
        for (int i = 0; i < n; i++) {
            ServerPlayer p = players.get(i);
            if (p == (Object) this.mob || !p.canBeSeenByAnyone()) {
                continue;
            }
            double dx = p.getX() - mx;
            double dy = p.getY() - my;
            double dz = p.getZ() - mz;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 > maxRSq || (bestSq != -1.0D && d2 >= bestSq)) {
                continue;
            }
            if (!this.shouldFollow(p)) {
                continue;
            }
            if (testInv) {
                double vis = p.getVisibilityPercent(this.mob);
                double eff = Math.max(range * vis, 2.0D);
                if (d2 > eff * eff) {
                    continue;
                }
            }
            bestSq = d2;
            best = p;
        }
        this.player = best;
        cir.setReturnValue(best != null);
    }
}
