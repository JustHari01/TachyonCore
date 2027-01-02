package dev.tachyoncore.mc;

import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** Publishes the single, frozen per-level player view needed by off-thread entity ticks. */
public final class TachyonPlayerSpatialBridge {
    private static final boolean EXPERIMENTAL_STALE_SPATIAL = Boolean.getBoolean("tachyon.experimentalStaleSpatial");
    private static final int ALIVE = 1;
    private static final int SPECTATOR = 2;
    private static final int CREATIVE = 4;
    private static final int RIDING = 8;

    private TachyonPlayerSpatialBridge() {}

    public static boolean experimentalStaleSpatialEnabled() { return EXPERIMENTAL_STALE_SPATIAL; }

    /**
     * The two frames share the existing coordinate index buffers, adding only the raw flags that
     * cannot be derived from aliveNotSpectator. Publish once on the server thread before waves.
     * A frame is read only within the joined worker wave; it is not retained for background jobs.
     */
    public static final class WorkerView {
        private final PlayerSpatialIndex index = new PlayerSpatialIndex();
        private final Frame a = new Frame();
        private final Frame b = new Frame();
        private volatile Frame published = a;

        public WorkerView() {
            a.positions = index.current();
        }

        public PlayerSpatialIndex.Snapshot current() {
            return published.positions;
        }

        public void rebuild(List<ServerPlayer> players) {
            int count = players.size();
            Frame next = published == a ? b : a;
            if (next.flags.length < count) next.flags = new byte[Math.max(count, next.flags.length * 2)];
            PlayerSpatialIndex.Snapshot positions = index.acquireBackBuffer(count);
            int slot = 0;
            for (int i = 0; i < count; i++) {
                ServerPlayer player = players.get(i);
                if (player == null) continue;
                boolean alive = player.isAlive();
                boolean spectator = player.isSpectator();
                boolean creative = player.isCreative();
                boolean riding = player.isVehicle() || player.isPassenger();
                next.flags[slot++] = (byte) ((alive ? ALIVE : 0) | (spectator ? SPECTATOR : 0)
                    | (creative ? CREATIVE : 0) | (riding ? RIDING : 0));
                boolean aliveNotSpectator = alive && !spectator;
                positions.addPlayer(player, player.getX(), player.getY(), player.getZ(),
                    aliveNotSpectator, aliveNotSpectator && !creative);
            }
            next.positions = index.publish(positions);
            published = next;
        }

        /**
         * Known vanilla selectors need only the frozen primitive frame; never invoke a caller's
         * arbitrary predicate against a live Player on a worker. The entity runner catches this
         * explicit unsupported case and pins that class to the game thread for subsequent ticks.
         */
        public @Nullable Player nearest(double x, double y, double z, double range,
                                        @Nullable Predicate<Entity> predicate) {
            int required;
            int forbidden;
            if (predicate == null) {
                required = 0;
                forbidden = 0;
            } else if (predicate == EntitySelector.NO_SPECTATORS) {
                required = 0;
                forbidden = SPECTATOR;
            } else if (predicate == EntitySelector.NO_CREATIVE_OR_SPECTATOR) {
                required = 0;
                forbidden = CREATIVE | SPECTATOR;
            } else if (predicate == EntitySelector.ENTITY_STILL_ALIVE
                || predicate == EntitySelector.LIVING_ENTITY_STILL_ALIVE) {
                required = ALIVE;
                forbidden = 0;
            } else if (predicate == EntitySelector.ENTITY_NOT_BEING_RIDDEN) {
                required = ALIVE;
                forbidden = RIDING;
            } else {
                throw new IllegalStateException("Unsupported off-thread nearest-player predicate; requires the server thread");
            }
            Frame frame = published;
            PlayerSpatialIndex.Snapshot positions = frame.positions;
            TickTelemetry.get().recordPlayerSpatialQuery();
            int best = -1;
            double bestSq = -1.0D;
            double rangeSq = range * range;
            for (int slot = 0; slot < positions.size(); slot++) {
                int flags = frame.flags[slot];
                if ((flags & required) != required || (flags & forbidden) != 0) continue;
                double d2 = distanceSq(positions, slot, x, y, z);
                // Vanilla excludes equality at the outer bound, keeps the first matching tie,
                // treats negative range as unbounded, and does not treat NaN as negative.
                if ((range < 0.0D || d2 < rangeSq) && (bestSq == -1.0D || d2 < bestSq)) {
                    best = slot;
                    bestSq = d2;
                }
            }
            // Return the identity only; no live Player method was called on this thread.
            return best < 0 ? null : (Player) positions.getPlayerRef(best);
        }

        public boolean hasAliveNearby(double x, double y, double z, double range) {
            PlayerSpatialIndex.Snapshot positions = published.positions;
            TickTelemetry.get().recordPlayerSpatialQuery();
            double rangeSq = range * range;
            for (int slot = 0; slot < positions.size(); slot++) {
                if (positions.isAliveNotSpectator(slot)
                    && (range < 0.0D || distanceSq(positions, slot, x, y, z) < rangeSq)) return true;
            }
            return false;
        }
    }

    private static final class Frame {
        private PlayerSpatialIndex.Snapshot positions;
        private byte[] flags = new byte[32];
    }

    private static double distanceSq(PlayerSpatialIndex.Snapshot positions, int slot, double x, double y, double z) {
        double dx = positions.getX(slot) - x;
        double dy = positions.getY(slot) - y;
        double dz = positions.getZ(slot) - z;
        return dx * dx + dy * dy + dz * dz;
    }

    public static double nearestAliveNonSpectatorDistSq(Level level, double x, double y, double z) {
        if (level instanceof TachyonLevelSpatialAccess access) {
            PlayerSpatialIndex.Snapshot snap = access.tachyon$getPlayerSpatialSnapshot();
            if (snap != null && snap.size() > 0) {
                TickTelemetry.get().recordPlayerSpatialQuery();
                return snap.nearestAliveNonSpectatorDistSq(x, y, z);
            }
        }
        return Double.MAX_VALUE;
    }

    /** Retains the XP caller's API, but never uses a stale view on the synchronous tick. */
    public static boolean hasNearbyAlivePlayerFast(ServerLevel level, double x, double y, double z, double range) {
        return level.hasNearbyAlivePlayer(x, y, z, range);
    }
}
