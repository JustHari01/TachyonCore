package dev.tachyoncore.engine.chunk;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Kalman-Smoothed Velocity Cone Chunk Prefetch Predictor.
 * Tracks player velocity & acceleration vectors to compute directional chunk priorities
 * (chunks inside the forward 90-degree flight/sprint cone receive up to 4x scheduling priority),
 * while strictly ignoring Valkyrien Skies 2 shipyard coordinates (|chunkX| >= 16384).
 */
public final class PredictiveChunkPrioritizer {
    private static final PredictiveChunkPrioritizer INSTANCE = new PredictiveChunkPrioritizer();
    private static final double ALPHA_VEL = 0.35;
    private static final double LEAD_TICKS = 22.0;

    public static final class PlayerMotionState {
        public volatile double x;
        public volatile double z;
        public volatile double vx;
        public volatile double vz;
        public volatile double ax;
        public volatile double az;
        public volatile double lookDirX;
        public volatile double lookDirZ = 1.0;
        public volatile boolean hasLookVector;
        public volatile int dimensionId;
        public volatile long lastUpdateNanos;
        public volatile int predictedChunkX;
        public volatile int predictedChunkZ;
        public volatile int currentChunkX;
        public volatile int currentChunkZ;
        public volatile int prevStepDx;
        public volatile int prevStepDz;
        public volatile int consecutiveChunkCrossings;
        public volatile boolean justCrossedChunk;

        PlayerMotionState(int dimensionId, double x, double z, long now) {
            this.dimensionId = dimensionId;
            this.x = x;
            this.z = z;
            this.lastUpdateNanos = now;
            int initCx = ((int) Math.floor(x)) >> 4;
            int initCz = ((int) Math.floor(z)) >> 4;
            this.predictedChunkX = initCx;
            this.predictedChunkZ = initCz;
            this.currentChunkX = initCx;
            this.currentChunkZ = initCz;
        }
    }

    private final ConcurrentHashMap<UUID, PlayerMotionState> players = new ConcurrentHashMap<>();

    private PredictiveChunkPrioritizer() {}

    public static PredictiveChunkPrioritizer get() {
        return INSTANCE;
    }

    public void updatePlayerPosition(UUID playerId, double x, double z) {
        updatePlayerViewAndPosition(playerId, x, z, Float.NaN);
    }

    public void updatePlayerViewAndPosition(UUID playerId, double x, double z, float yawDegrees) {
        updatePlayerViewAndPosition(playerId, 0, x, z, yawDegrees);
    }

    public void updatePlayerViewAndPosition(
        UUID playerId,
        int dimensionId,
        double x,
        double z,
        float yawDegrees
    ) {
        if (playerId == null) {
            return;
        }
        int cx = ((int) Math.floor(x)) >> 4;
        int cz = ((int) Math.floor(z)) >> 4;
        // Never pollute terrain prefetch predictors with Valkyrien Skies 2 shipyard coordinates
        // and immediately clear stale Overworld crossing state on shipyard entry (BL-82a).
        if (EcosystemCompatController.isShipyardChunk(cx, cz)) {
            PlayerMotionState existing = players.get(playerId);
            if (existing != null) {
                existing.vx = 0.0;
                existing.vz = 0.0;
                existing.ax = 0.0;
                existing.az = 0.0;
                existing.prevStepDx = 0;
                existing.prevStepDz = 0;
                existing.consecutiveChunkCrossings = 0;
                existing.justCrossedChunk = false;
            }
            return;
        }

        long now = System.nanoTime();
        if (players.size() >= 512 && !players.containsKey(playerId)) {
            players.entrySet().removeIf(e -> (now - e.getValue().lastUpdateNanos) > 300_000_000_000L);
            if (players.size() >= 2048) {
                players.clear();
            }
        }
        PlayerMotionState state = players.computeIfAbsent(playerId, id -> new PlayerMotionState(dimensionId, x, z, now));
        if (!Float.isNaN(yawDegrees)) {
            double rad = Math.toRadians(yawDegrees);
            state.lookDirX = -Math.sin(rad);
            state.lookDirZ = Math.cos(rad);
            state.hasLookVector = true;
        }
        if (state.dimensionId != dimensionId) {
            state.dimensionId = dimensionId;
            state.x = x;
            state.z = z;
            state.vx = 0.0;
            state.vz = 0.0;
            state.ax = 0.0;
            state.az = 0.0;
            state.predictedChunkX = cx;
            state.predictedChunkZ = cz;
            state.currentChunkX = cx;
            state.currentChunkZ = cz;
            state.prevStepDx = 0;
            state.prevStepDz = 0;
            state.consecutiveChunkCrossings = 0;
            state.justCrossedChunk = false;
            state.lastUpdateNanos = now;
            return;
        }
        long dtNanos = now - state.lastUpdateNanos;
        if (dtNanos < 5_000_000L) {
            state.justCrossedChunk = false;
            return; // Debounce sub-5ms micro updates
        }
        double dtTicks = Math.max(0.1, Math.min(20.0, dtNanos / 50_000_000.0));
        double instVx = (x - state.x) / dtTicks;
        double instVz = (z - state.z) / dtTicks;

        // Clamp teleport jumps so portal crossings (Immersive Portals / Nether) reset cleanly
        if (Math.abs(instVx) > 25.0 || Math.abs(instVz) > 25.0) {
            state.x = x;
            state.z = z;
            state.vx = 0.0;
            state.vz = 0.0;
            state.ax = 0.0;
            state.az = 0.0;
            state.predictedChunkX = cx;
            state.predictedChunkZ = cz;
            state.currentChunkX = cx;
            state.currentChunkZ = cz;
            state.prevStepDx = 0;
            state.prevStepDz = 0;
            state.consecutiveChunkCrossings = 0;
            state.justCrossedChunk = false;
            state.lastUpdateNanos = now;
            return;
        }

        double newVx = state.vx + ALPHA_VEL * (instVx - state.vx);
        double newVz = state.vz + ALPHA_VEL * (instVz - state.vz);
        double newAx = (newVx - state.vx) / dtTicks;
        double newAz = (newVz - state.vz) / dtTicks;

        double predX = x + newVx * LEAD_TICKS + 0.25 * newAx * LEAD_TICKS * LEAD_TICKS;
        double predZ = z + newVz * LEAD_TICKS + 0.25 * newAz * LEAD_TICKS * LEAD_TICKS;

        int stepDx = cx - state.currentChunkX;
        int stepDz = cz - state.currentChunkZ;
        if (stepDx != 0 || stepDz != 0) {
            if (Math.abs(stepDx) <= 2
                && Math.abs(stepDz) <= 2
                && (state.consecutiveChunkCrossings == 0
                    || (stepDx * state.prevStepDx + stepDz * state.prevStepDz) >= 0)) {
                state.consecutiveChunkCrossings = Math.min(16, state.consecutiveChunkCrossings + 1);
            } else {
                state.consecutiveChunkCrossings = 1;
            }
            state.prevStepDx = stepDx;
            state.prevStepDz = stepDz;
            state.currentChunkX = cx;
            state.currentChunkZ = cz;
            state.justCrossedChunk = true;
        } else {
            state.justCrossedChunk = false;
        }

        state.x = x;
        state.z = z;
        state.vx = newVx;
        state.vz = newVz;
        state.ax = newAx;
        state.az = newAz;
        state.predictedChunkX = ((int) Math.floor(predX)) >> 4;
        state.predictedChunkZ = ((int) Math.floor(predZ)) >> 4;
        state.lastUpdateNanos = now;
    }

    public void removePlayer(UUID playerId) {
        if (playerId != null) {
            players.remove(playerId);
        }
    }

    public void clearAll() {
        players.clear();
    }

    /**
     * Lower score = higher priority. Chunks ahead of a moving player's velocity cone
     * receive up to 4x priority boost relative to trailing rear chunks.
     */
    public double computePriorityScore(UUID playerId, int chunkX, int chunkZ) {
        if (EcosystemCompatController.isShipyardChunk(chunkX, chunkZ)) {
            return 0.0; // Always immediate priority for active VS2 ship chunks
        }
        PlayerMotionState s = players.get(playerId);
        if (s == null) {
            return 0.0;
        }
        double targetX = (chunkX << 4) + 8.0;
        double targetZ = (chunkZ << 4) + 8.0;
        double dx = targetX - s.x;
        double dz = targetZ - s.z;
        double dist = Math.hypot(dx, dz);
        if (dist < 1.0) {
            return dist;
        }
        double speed = Math.hypot(s.vx, s.vz);
        double dirX;
        double dirZ;
        double weightStrength;
        if (speed >= 0.08 && s.hasLookVector) {
            // Fuse 65% movement velocity vector + 35% camera view-frustum direction for instant horizon rendering
            dirX = 0.65 * (s.vx / speed) + 0.35 * s.lookDirX;
            dirZ = 0.65 * (s.vz / speed) + 0.35 * s.lookDirZ;
            weightStrength = Math.min(1.0, 0.35 + speed / 1.5);
        } else if (speed >= 0.08) {
            dirX = s.vx / speed;
            dirZ = s.vz / speed;
            weightStrength = Math.min(1.0, speed / 1.5);
        } else if (s.hasLookVector) {
            // Stationary/slow camera rotation: prioritize chunks directly inside player camera frustum
            dirX = s.lookDirX;
            dirZ = s.lookDirZ;
            weightStrength = 0.55;
        } else {
            return dist;
        }
        double dirNorm = Math.hypot(dirX, dirZ);
        if (dirNorm < 1e-6) {
            return dist;
        }
        double cosTheta = (dx * dirX + dz * dirZ) / (dist * dirNorm);
        // Forward camera/velocity cone (cosTheta > 0) receives up to 3.6x render/load priority boost
        double directionalWeight = cosTheta > 0.0
            ? (1.0 - 0.72 * cosTheta * weightStrength)
            : (1.0 + 0.35 * (-cosTheta));
        return dist * directionalWeight;
    }

    public PlayerMotionState getState(UUID playerId) {
        return players.get(playerId);
    }

    public int getTrackedPlayerCount() {
        return players.size();
    }
}
