package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonLevelSpatialAccess;
import dev.tachyoncore.mc.TachyonPlayerSpatialBridge;
import java.util.List;
import java.util.RandomAccess;
import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Default-on 100% live zero-allocation {@code getEffectiveRange()} + exact-order horizontal range
 * pre-filter for {@code ChunkMap$TrackedEntity.updatePlayers(List<ServerPlayer>)} (MC 1.21.1), plus
 * opt-in experimental spatial snapshot mode. Automatically yielded to VMP, Moonrise, and IP.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity", priority = 450)
public abstract class ChunkMapTrackedEntityMixin implements PlayerSpatialIndex.SlotVisitor<PlayerSpatialIndex.Snapshot> {
    @Unique
    private static final int SPATIAL_TRACKER_PLAYER_THRESHOLD = 16;

    @Unique
    private static ServerPlayer[] tachyon$seenSnapshot;

    @Shadow @Final Entity entity;
    @Shadow @Final private int range;
    @Shadow @Final private Set<ServerPlayerConnection> seenBy;

    @Shadow
    public abstract void updatePlayer(ServerPlayer player);

    @Shadow
    private int scaledRange(int range) {
        throw new AssertionError();
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation fast path skipping Guava getIndirectPassengers() iterator when entity has no passengers.
     */
    @Overwrite
    private int getEffectiveRange() {
        int i = this.range;
        if (!this.entity.getPassengers().isEmpty()) {
            for (Entity passenger : this.entity.getIndirectPassengers()) {
                int r = passenger.getType().clientTrackingRange() * 16;
                if (r > i) {
                    i = r;
                }
            }
        }
        return this.scaledRange(i);
    }

    @Override
    public void accept(PlayerSpatialIndex.Snapshot snap, int slot) {
        Object ref = snap.getPlayerRef(slot);
        if (ref instanceof ServerPlayer candidate && candidate != this.entity) {
            if (!this.seenBy.contains(candidate.connection)) {
                this.updatePlayer(candidate);
            }
        }
    }

    @Inject(method = "updatePlayers", at = @At("HEAD"), cancellable = true)
    private void tachyon$spatialUpdatePlayers(List<ServerPlayer> players, CallbackInfo ci) {
        if (!TachyonConfig.get().playerSpatialTrackerEnabled || players == null) {
            return;
        }
        if (!TachyonPlayerSpatialBridge.experimentalStaleSpatialEnabled()) {
            if (players.isEmpty()) {
                ci.cancel();
                return;
            }
            if (!(players instanceof RandomAccess)) {
                return;
            }
            int effRange = this.getEffectiveRange();
            if (effRange < 0) {
                return;
            }
            double ex = this.entity.getX();
            double ez = this.entity.getZ();
            double maxDistSq = (double) effRange * (double) effRange;
            boolean seenEmpty = this.seenBy.isEmpty();
            for (int i = 0, n = players.size(); i < n; i++) {
                ServerPlayer p = players.get(i);
                if (p == this.entity) {
                    continue;
                }
                double dx = p.getX() - ex;
                double dz = p.getZ() - ez;
                if (dx * dx + dz * dz > maxDistSq && (seenEmpty || !this.seenBy.contains(p.connection))) {
                    continue;
                }
                this.updatePlayer(p);
                seenEmpty = this.seenBy.isEmpty();
            }
            ci.cancel();
            return;
        }
        if (players.size() < SPATIAL_TRACKER_PLAYER_THRESHOLD) {
            return;
        }
        if (!(this.entity.level() instanceof TachyonLevelSpatialAccess access)) {
            return;
        }
        PlayerSpatialIndex.Snapshot snap = access.tachyon$getPlayerSpatialSnapshot();
        if (snap == null || snap.size() != players.size()) {
            return;
        }

        TickTelemetry.get().recordPlayerSpatialQuery();
        int effRange = this.getEffectiveRange();
        double ex = this.entity.getX();
        double ez = this.entity.getZ();

        int seenCount = this.seenBy.size();
        if (seenCount > 0) {
            if (tachyon$seenSnapshot == null) {
                tachyon$seenSnapshot = new ServerPlayer[Math.max(64, seenCount)];
            } else if (tachyon$seenSnapshot.length < seenCount) {
                tachyon$seenSnapshot = new ServerPlayer[Math.max(seenCount, tachyon$seenSnapshot.length << 1)];
            }
            int k = 0;
            for (ServerPlayerConnection conn : this.seenBy) {
                tachyon$seenSnapshot[k++] = conn.getPlayer();
            }
            boolean canCoalesceInner = seenCount >= 16
                && effRange >= 48
                && ((TickTelemetry.get().getTickEpoch() + this.entity.getId()) & 3L) != 0L;
            for (int i = 0; i < k; i++) {
                ServerPlayer existing = tachyon$seenSnapshot[i];
                tachyon$seenSnapshot[i] = null;
                if (existing == null) {
                    continue;
                }
                if (canCoalesceInner && !existing.isRemoved() && existing.level() == this.entity.level()) {
                    double dx = existing.getX() - ex;
                    double dz = existing.getZ() - ez;
                    if (dx * dx + dz * dz <= 576.0D) {
                        continue;
                    }
                }
                this.updatePlayer(existing);
            }
        }

        double searchRange = (double) effRange + 32.0D;
        snap.forEachWithinHorizontalRange(ex, ez, searchRange, snap, this);
        ci.cancel();
    }
}
