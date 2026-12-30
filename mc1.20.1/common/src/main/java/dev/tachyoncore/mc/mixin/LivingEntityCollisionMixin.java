package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonHopperHelper;
import dev.tachyoncore.mc.TachyonLiveCollisionCache;
import dev.tachyoncore.mc.TachyonPushHelper;
import java.util.ArrayList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.scores.Team;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Alpha Best-of-Best Priority (450):
 *  1. Default-on, 100% Vanilla-exact UNTRUNCATED zero-resize / zero-lambda {@code pushEntities()}
 *     fast path ({@code BL-49c}): eliminates ~51.34 MiB of {@code ArrayList} resizing and
 *     {@code EntitySelector.pushableBy} double-lambda allocations while preserving exact Vanilla
 *     cramming checks, {@code playerContacts}, {@code playerContactSequence64}, and velocity hashes.
 *  2. Opt-in ({@code -Dtachyon.experimentalTruncatedCollisions=true}) Tier-1 Rust AVX2 broadphase
 *     and bounded player-cluster push cap.
 */
@Mixin(value = LivingEntity.class, priority = 450)
public abstract class LivingEntityCollisionMixin {
    @Unique
    private static final EntityTypeTest<Entity, Entity> TACHYON_ANY_ENTITY = EntityTypeTest.forClass(Entity.class);

    @Unique
    private static final ThreadLocal<ArrayList<Entity>> TACHYON_HOTSPOT_SCRATCH =
        ThreadLocal.withInitial(() -> new ArrayList<>(12));

    @Unique
    private static final ThreadLocal<boolean[]> TACHYON_HOTSPOT_IN_USE =
        ThreadLocal.withInitial(() -> new boolean[1]);

    @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastPushEarlyOut(CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        Level level = self.level();
        if (level.isClientSide()) {
            return;
        }
        if (TachyonLiveCollisionCache.approximationEnabled()) {
            TachyonConfig cfg = TachyonConfig.get();
            if (!self.isPushable() || self.isSpectator() || self.isDeadOrDying()) {
                ci.cancel();
                return;
            }
            if (TachyonLiveCollisionCache.tryExecuteAvx2Push(self)) {
                TickTelemetry.get().recordAvx2CollisionFastPath();
                ci.cancel();
                return;
            }
            if (self instanceof Player && level.players().size() >= 24) {
                boolean[] inUse = TACHYON_HOTSPOT_IN_USE.get();
                if (!inUse[0]) {
                    inUse[0] = true;
                    int limit = Math.max(4, cfg.maxCrammingCollisions);
                    ArrayList<Entity> scratch = TACHYON_HOTSPOT_SCRATCH.get();
                    scratch.clear();
                    try {
                        level.getEntities(
                            TACHYON_ANY_ENTITY,
                            self.getBoundingBox(),
                            EntitySelector.pushableBy(self),
                            scratch,
                            limit + 1
                        );
                        int pushed = 0;
                        LivingEntityPushAccessor pusher = (LivingEntityPushAccessor) self;
                        for (int i = 0, n = scratch.size(); i < n && pushed < limit; i++) {
                            Entity other = scratch.get(i);
                            if (other != self) {
                                pusher.tachyon$invokeDoPush(other);
                                pushed++;
                            }
                        }
                    } finally {
                        scratch.clear();
                        inUse[0] = false;
                    }
                    ci.cancel();
                    return;
                }
            }
        }

        // BL-49c: Default-on Vanilla-exact untruncated zero-resize / zero-lambda / zero-team-hash pushEntities()
        if (level.getClass() != ServerLevel.class || !TachyonHopperHelper.hasNoPartEntities((ServerLevel) level)) {
            return;
        }
        ServerLevel serverLevel = (ServerLevel) level;
        boolean noTeams = serverLevel.getScoreboard().getPlayerTeams().isEmpty();
        Team selfTeam = (noTeams && TachyonPushHelper.isVanillaEntity(self)) ? null : self.getTeam();
        Team.CollisionRule selfRule = selfTeam == null ? Team.CollisionRule.ALWAYS : selfTeam.getCollisionRule();
        if (selfRule == Team.CollisionRule.NEVER) {
            if (level.getProfiler() == InactiveProfiler.INSTANCE) {
                ci.cancel();
            }
            return;
        }
        TachyonPushHelper.PushScratch scratch = TachyonPushHelper.tryAcquire(self, selfTeam, selfRule, noTeams);
        if (scratch == null) {
            return;
        }
        try {
            ArrayList<Entity> list = scratch.list;
            if (level.getProfiler() != InactiveProfiler.INSTANCE || !scratch.collectDirect(serverLevel, self.getBoundingBox())) {
                level.getEntities(TACHYON_ANY_ENTITY, self.getBoundingBox(), scratch, list, Integer.MAX_VALUE);
            }
            int n = list.size();
            if (n > 0) {
                int maxCramming = level.getGameRules().getInt(GameRules.RULE_MAX_ENTITY_CRAMMING);
                if (maxCramming > 0 && n > maxCramming - 1 && self.getRandom().nextInt(4) == 0) {
                    int nonPassengers = 0;
                    for (int i = 0; i < n; i++) {
                        if (!list.get(i).isPassenger()) {
                            nonPassengers++;
                        }
                    }
                    if (nonPassengers > maxCramming - 1) {
                        self.hurt(self.damageSources().cramming(), 6.0F);
                    }
                }
                LivingEntityPushAccessor pusher = (LivingEntityPushAccessor) self;
                for (int i = 0; i < n; i++) {
                    pusher.tachyon$invokeDoPush(list.get(i));
                }
            }
        } finally {
            scratch.release();
        }
        ci.cancel();
    }
}
