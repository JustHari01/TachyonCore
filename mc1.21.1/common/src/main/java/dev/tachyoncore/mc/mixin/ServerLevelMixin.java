package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;
import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import dev.tachyoncore.mc.TachyonEntityWaveContext;
import dev.tachyoncore.mc.TachyonLevelSpatialAccess;
import dev.tachyoncore.mc.TachyonPlayerSpatialBridge;
import dev.tachyoncore.mc.TachyonTargetingHelper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Enters TachyonCore's conflict-free Spatial Island wave scope strictly around real
 * ServerLevel entity ticking (explicitly excluding Create PlacementSimulationServerLevel
 * and Ponder/virtual fake levels via exact class check `this.getClass() == ServerLevel.class`),
 * and defers off-thread `addFreshEntity` spawns into the worker's deterministic Main-Thread
 * Commit Journal to prevent PersistentEntitySectionManager / ChunkMap.entityMap corruption!
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin extends Level implements TachyonLevelSpatialAccess {
    @Shadow
    @Final
    @Mutable
    Set<Mob> navigatingMobs;

    @Shadow
    @Final
    List<ServerPlayer> players;

    @Shadow
    @Final
    private PersistentEntitySectionManager<Entity> entityManager;

    @org.spongepowered.asm.mixin.Unique
    private final TachyonPlayerSpatialBridge.WorkerView tachyon$playerView = new TachyonPlayerSpatialBridge.WorkerView();

    @org.spongepowered.asm.mixin.Unique
    private long tachyon$entityTickStartNanos;

    private ServerLevelMixin() {
        super(null, null, null, null, null, false, false, 0L, 0);
    }

    @Override
    public PlayerSpatialIndex.Snapshot tachyon$getPlayerSpatialSnapshot() {
        return this.tachyon$playerView.current();
    }

    @Override
    @SuppressWarnings("unchecked")
    public EntitySectionStorage<Entity> tachyon$getEntitySectionStorage() {
        if (this.entityManager == null) {
            return null;
        }
        return ((PersistentEntitySectionManagerAccessor<Entity>) (Object) this.entityManager).tachyon$getSectionStorage();
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void tachyon$rebuildPlayerSpatialIndex(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        if (this.players != null) {
            this.tachyon$playerView.rebuild(this.players);
        }
    }

    /** Only parallel worker lookups use the published frame; ordinary calls run vanilla live. */
    @Override
    public @Nullable Player getNearestPlayer(
        double x,
        double y,
        double z,
        double maxDist,
        @Nullable Predicate<Entity> predicate
    ) {
        if (Thread.currentThread() instanceof TachyonWorkerThread) {
            return this.tachyon$playerView.nearest(x, y, z, maxDist, predicate);
        }
        return super.getNearestPlayer(x, y, z, maxDist, predicate);
    }

    @Override
    public boolean hasNearbyAlivePlayer(double x, double y, double z, double range) {
        if (Thread.currentThread() instanceof TachyonWorkerThread) {
            return this.tachyon$playerView.hasAliveNearby(x, y, z, range);
        }
        return super.hasNearbyAlivePlayer(x, y, z, range);
    }

    @Override
    public @Nullable Player getNearestPlayer(TargetingConditions conditions, LivingEntity source) {
        return this.getNearestPlayer(conditions, source, source.getX(), source.getY(), source.getZ());
    }

    @Override
    public @Nullable Player getNearestPlayer(
        TargetingConditions conditions,
        @Nullable LivingEntity source,
        double x,
        double y,
        double z
    ) {
        if (conditions == null) {
            return super.getNearestPlayer(null, source, x, y, z);
        }
        TargetingConditionsAccessor acc = (TargetingConditionsAccessor) (Object) conditions;
        double range = acc.tachyon$getRange();
        boolean testInv = acc.tachyon$getTestInvisible();
        boolean boundedRange = source != null
            && range > 0.0D
            && (!testInv || TachyonTargetingHelper.isVisibilityBoundedToOne());

        if (Thread.currentThread() instanceof TachyonWorkerThread) {
            PlayerSpatialIndex.Snapshot snap = this.tachyon$playerView.current();
            if (snap == null || snap.size() == 0) {
                return null;
            }
            if (boundedRange) {
                double maxR = Math.max(range, 2.0D);
                if (!snap.hasAliveNonSpectatorAtMost(source.getX(), source.getY(), source.getZ(), maxR)) {
                    return null;
                }
            }
            // BL-46 / BL-59: NEVER iterate live ServerLevel.players or dispatch LivingVisibilityEvent off-thread!
            throw new IllegalStateException("Tachyon off-thread TargetingConditions player scan requires main thread");
        }

        List<ServerPlayer> list = this.players;
        int n = list.size();
        if (n == 0) {
            return null;
        }
        boolean canPreFilterDist = boundedRange && acc.tachyon$getSelector() == null;
        double maxRSq = canPreFilterDist ? Math.max(range, 2.0D) * Math.max(range, 2.0D) : Double.POSITIVE_INFINITY;
        double sx = source != null ? source.getX() : 0.0D;
        double sy = source != null ? source.getY() : 0.0D;
        double sz = source != null ? source.getZ() : 0.0D;

        ServerPlayer best = null;
        double bestSq = -1.0D;
        for (int i = 0; i < n; i++) {
            ServerPlayer p = list.get(i);
            if (canPreFilterDist) {
                if (p == source || !p.canBeSeenByAnyone()) {
                    continue;
                }
                double dxs = p.getX() - sx;
                double dys = p.getY() - sy;
                double dzs = p.getZ() - sz;
                if (dxs * dxs + dys * dys + dzs * dzs > maxRSq) {
                    continue;
                }
            }
            if (!conditions.test(source, p)) {
                continue;
            }
            double d2 = p.distanceToSqr(x, y, z);
            if (bestSq == -1.0D || d2 < bestSq) {
                bestSq = d2;
                best = p;
            }
        }
        return best;
    }

    @Override
    public List<Player> getNearbyPlayers(TargetingConditions conditions, LivingEntity source, AABB area) {
        if (conditions == null || area == null) {
            return super.getNearbyPlayers(conditions, source, area);
        }
        if (Thread.currentThread() instanceof TachyonWorkerThread) {
            PlayerSpatialIndex.Snapshot snap = this.tachyon$playerView.current();
            if (snap == null || snap.size() == 0) {
                return new ArrayList<>(0);
            }
            TargetingConditionsAccessor acc = (TargetingConditionsAccessor) (Object) conditions;
            double range = acc.tachyon$getRange();
            boolean testInv = acc.tachyon$getTestInvisible();
            if (source != null && range > 0.0D && (!testInv || TachyonTargetingHelper.isVisibilityBoundedToOne())) {
                if (!snap.hasAliveNonSpectatorAtMost(source.getX(), source.getY(), source.getZ(), Math.max(range, 2.0D))) {
                    return new ArrayList<>(0);
                }
            }
            // BL-46 / BL-59: NEVER iterate live ServerLevel.players or dispatch LivingVisibilityEvent off-thread!
            throw new IllegalStateException("Tachyon off-thread TargetingConditions nearby-player scan requires main thread");
        }
        List<ServerPlayer> list = this.players;
        int n = list.size();
        ArrayList<Player> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ServerPlayer p = list.get(i);
            if (area.contains(p.getX(), p.getY(), p.getZ()) && conditions.test(source, p)) {
                out.add(p);
            }
        }
        return out;
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$wrapNavigatingMobsThreadSafe(CallbackInfo ci) {
        if (this.navigatingMobs != null && EcosystemCompatController.get().shouldEnableParallelEntityEngine()) {
            this.navigatingMobs = Collections.synchronizedSet(this.navigatingMobs);
        }
    }

    @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
    private void tachyon$deferOffThreadEntitySpawn(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        if (Thread.currentThread() instanceof TachyonWorkerThread worker && entity != null) {
            ServerLevel self = (ServerLevel) (Object) this;
            worker.getJournal().record(entity.getId(), () -> self.addFreshEntity(entity));
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "gameEvent", at = @At("HEAD"), cancellable = true)
    private void tachyon$deferOffThreadGameEvent(
        Holder<GameEvent> event,
        Vec3 pos,
        GameEvent.Context ctx,
        CallbackInfo ci
    ) {
        if (Thread.currentThread() instanceof TachyonWorkerThread worker && event != null && pos != null) {
            ServerLevel self = (ServerLevel) (Object) this;
            int key = (ctx != null && ctx.sourceEntity() != null) ? ctx.sourceEntity().getId() : pos.hashCode();
            worker.getJournal().record(key, () -> self.gameEvent(event, pos, ctx));
            ci.cancel();
        }
    }

    @Inject(method = "broadcastEntityEvent", at = @At("HEAD"), cancellable = true)
    private void tachyon$deferOffThreadBroadcastEntityEvent(Entity entity, byte status, CallbackInfo ci) {
        if (Thread.currentThread() instanceof TachyonWorkerThread worker && entity != null) {
            ServerLevel self = (ServerLevel) (Object) this;
            worker.getJournal().record(entity.getId(), () -> self.broadcastEntityEvent(entity, status));
            ci.cancel();
        }
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/entity/EntityTickList;forEach(Ljava/util/function/Consumer;)V",
            shift = At.Shift.BEFORE
        )
    )
    private void tachyon$beforeEntityTickList(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        ServerLevel self = (ServerLevel) (Object) this;
        // Guard 1: Exclude Create/Modded fake ServerLevel subclasses
        if (self.getClass() != ServerLevel.class) {
            return;
        }
        this.tachyon$entityTickStartNanos = System.nanoTime();
        // Guard 2: Respect config, companion matrix, and vanilla /debug profiler active state
        if (!TachyonConfig.get().parallelEntitiesEnabled
            || !EcosystemCompatController.get().shouldEnableParallelEntityEngine()
            || self.getProfiler() != InactiveProfiler.INSTANCE) {
            return;
        }
        TachyonEntityWaveContext.enter(self);
    }

    @Inject(
        method = "tick",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/entity/EntityTickList;forEach(Ljava/util/function/Consumer;)V",
            shift = At.Shift.AFTER
        )
    )
    private void tachyon$afterEntityTickList(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        TachyonEntityWaveContext.exit();
        ServerLevel self = (ServerLevel) (Object) this;
        if (self.getClass() == ServerLevel.class && this.tachyon$entityTickStartNanos != 0L) {
            dev.tachyoncore.mc.TachyonParallelEntityRunner.recordOuterEntityPassNanos(
                self.dimension() == net.minecraft.world.level.Level.OVERWORLD,
                System.nanoTime() - this.tachyon$entityTickStartNanos
            );
            this.tachyon$entityTickStartNanos = 0L;
        }
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void tachyon$pumpChunkHandoffPostEntityWave(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        dev.tachyoncore.mc.TachyonTrackerFlushScope.flushCurrentPhase();
        ServerLevel self = (ServerLevel) (Object) this;
        if (self.getClass() == ServerLevel.class
            && self.getChunkSource() instanceof dev.tachyoncore.mc.TachyonChunkPumpAccessor pump) {
            pump.tachyon$pumpPostEntityStageHandoff(hasTimeLeft);
        }
    }
}
