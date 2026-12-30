package dev.tachyoncore.mc;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.spatial.PinnedChunkMask;
import dev.tachyoncore.engine.spatial.SoaAabbCollisionEngine;
import dev.tachyoncore.mc.mixin.LivingEntityPushAccessor;
import java.util.Arrays;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;

/**
 * Live Per-Worker Rust AVX2 SoA AABB Entity Broadphase & CSR Collision Cache.
 * Uses shared {@link PinnedChunkMask} from {@code core}.
 */
public final class TachyonLiveCollisionCache {
    // A capped list cannot preserve vanilla push ordering, damage rolls or
    // cross-slice contacts. Old config files have collisionEarlyOutEnabled=true;
    // do not silently re-enable these approximations on startup or profile swaps.
    private static final boolean ALLOW_APPROXIMATION = Boolean.getBoolean("tachyon.experimentalTruncatedCollisions");
    public static boolean approximationEnabled() {
        return ALLOW_APPROXIMATION && TachyonConfig.get().collisionEarlyOutEnabled;
    }
    private static final float BOX_EPSILON = 1.0e-4f;
    private static final int MAX_AVX2_PAIRS_PER_ENTITY = 26;

    private static final class WorkerContext {
        final SoaAabbCollisionEngine engine = new SoaAabbCollisionEngine(128);
        LivingEntity[] entities = new LivingEntity[128];
        AABB[] boxes = new AABB[128];
        int[] head = new int[128];
        int[] degree = new int[128];
        int[] edgeNext = new int[512];
        int[] edgeTarget = new int[512];
        int edgeCount = 0;
        int entityCount = 0;

        // Open-addressing entityId -> localSlot table with O(1) epoch clear
        int[] idKeys = new int[256];
        int[] idVals = new int[256];
        int[] idStamps = new int[256];
        int idMask = 255;
        int idEpoch = 1;

        boolean active = false;

        void ensureEntityCap(int needed) {
            if (needed <= entities.length) {
                return;
            }
            int cap = Math.max(needed, entities.length << 1);
            entities = new LivingEntity[cap];
            boxes = new AABB[cap];
            head = new int[cap];
            degree = new int[cap];
        }

        void ensureEdgeCap(int needed) {
            if (needed <= edgeTarget.length) {
                return;
            }
            int cap = Math.max(needed, edgeTarget.length << 1);
            edgeNext = Arrays.copyOf(edgeNext, cap);
            edgeTarget = Arrays.copyOf(edgeTarget, cap);
        }

        void resetIdMap(int expectedEntries) {
            int req = 16;
            while (req < expectedEntries * 2 + 8) {
                req <<= 1;
            }
            if (idKeys.length < req) {
                idKeys = new int[req];
                idVals = new int[req];
                idStamps = new int[req];
                idMask = req - 1;
                idEpoch = 1;
            } else if (++idEpoch == 0) {
                Arrays.fill(idStamps, 0);
                idEpoch = 1;
            }
        }

        void putEntityId(int entityId, int slot) {
            int idx = (entityId * 0x9E3779B9) & idMask;
            while (idStamps[idx] == idEpoch) {
                if (idKeys[idx] == entityId) {
                    idVals[idx] = slot;
                    return;
                }
                idx = (idx + 1) & idMask;
            }
            idKeys[idx] = entityId;
            idVals[idx] = slot;
            idStamps[idx] = idEpoch;
        }

        int getSlot(int entityId) {
            int idx = (entityId * 0x9E3779B9) & idMask;
            while (idStamps[idx] == idEpoch) {
                if (idKeys[idx] == entityId) {
                    return idVals[idx];
                }
                idx = (idx + 1) & idMask;
            }
            return -1;
        }

        void addDirectedEdge(int from, int to) {
            int e = edgeCount++;
            ensureEdgeCap(edgeCount);
            edgeTarget[e] = to;
            edgeNext[e] = head[from];
            head[from] = e;
            degree[from]++;
        }
    }

    private static final ThreadLocal<WorkerContext> CTX = ThreadLocal.withInitial(WorkerContext::new);
    private static final boolean COLLISION_HOOKS_ACTIVE =
        dev.tachyoncore.engine.compat.EcosystemCompatController.get().shouldApplyCollisionMicroHooks();

    private TachyonLiveCollisionCache() {}

    /**
     * Precomputes exact pushable LivingEntity AABB pairs for a Spatial Island task slice
     * using Tier-1 Rust AVX2 8-wide Sweep-and-Prune.
     */
    public static void beginTask(
        Entity[] pEntities,
        int[] entityIndices,
        int start,
        int end,
        PinnedChunkMask pinnedChunks
    ) {
        WorkerContext ctx = CTX.get();
        ctx.active = false;
        int sliceLen = end - start;
        if (!COLLISION_HOOKS_ACTIVE || sliceLen < 2 || !approximationEnabled()) {
            return;
        }

        ctx.ensureEntityCap(sliceLen);
        ctx.resetIdMap(sliceLen);
        ctx.engine.clear();

        int count = 0;
        for (int k = start; k < end; k++) {
            Entity raw = pEntities[entityIndices[k]];
            if (!(raw instanceof LivingEntity le)) {
                continue;
            }
            if (le.isRemoved() || le.isSpectator() || le.isDeadOrDying() || !le.isPushable() || le.getTeam() != null) {
                continue;
            }
            int cx = le.getBlockX() >> 4;
            int cz = le.getBlockZ() >> 4;
            if (pinnedChunks != null && pinnedChunks.contains(cx, cz)) {
                continue;
            }
            AABB bb = le.getBoundingBox();
            ctx.entities[count] = le;
            ctx.boxes[count] = bb;
            ctx.head[count] = -1;
            ctx.degree[count] = 0;
            ctx.putEntityId(le.getId(), count);
            ctx.engine.addBox(
                count,
                (float) bb.minX - BOX_EPSILON,
                (float) bb.minY - BOX_EPSILON,
                (float) bb.minZ - BOX_EPSILON,
                (float) bb.maxX + BOX_EPSILON,
                (float) bb.maxY + BOX_EPSILON,
                (float) bb.maxZ + BOX_EPSILON
            );
            count++;
        }

        ctx.entityCount = count;
        ctx.edgeCount = 0;
        if (count == 0) {
            return;
        }

        if (count >= 2) {
            int pairCount = ctx.engine.computeCollisionPairs(MAX_AVX2_PAIRS_PER_ENTITY);
            int[] pairs = ctx.engine.getPairBuffer();
            for (int p = 0; p < pairCount; p++) {
                int u = pairs[p << 1];
                int v = pairs[(p << 1) + 1];
                // Exact double-precision AABB verification eliminates any float epsilon over-match
                if (ctx.boxes[u].intersects(ctx.boxes[v])) {
                    ctx.addDirectedEdge(u, v);
                    ctx.addDirectedEdge(v, u);
                }
            }
        }
        ctx.active = true;
    }

    /**
     * Attempts to execute `LivingEntity.pushEntities()` directly from the thread's precomputed
     * Rust AVX2 CSR adjacency table. Returns `true` if fully handled (caller should `ci.cancel()`).
     */
    public static boolean tryExecuteAvx2Push(LivingEntity self) {
        WorkerContext ctx = CTX.get();
        if (!ctx.active) {
            return false;
        }
        int slot = ctx.getSlot(self.getId());
        if (slot < 0 || ctx.entities[slot] != self) {
            return false;
        }
        int deg = ctx.degree[slot];
        if (deg == 0) {
            return true; // ~3ns fast-out: zero colliding neighbors proven by Rust AVX2 Sweep-and-Prune!
        }
        int cramThreshold = Math.max(1, TachyonConfig.get().maxCrammingCollisions - 1);
        if (deg >= cramThreshold) {
            return false; // Delegate high-density cramming suffocation damage rolls to vanilla cleanly
        }
        LivingEntityPushAccessor pusher = (LivingEntityPushAccessor) self;
        for (int e = ctx.head[slot]; e != -1; e = ctx.edgeNext[e]) {
            LivingEntity other = ctx.entities[ctx.edgeTarget[e]];
            if (other != null
                && !other.isRemoved()
                && !other.isSpectator()
                && other.isPushable()
                && !self.isPassengerOfSameVehicle(other)) {
                pusher.tachyon$invokeDoPush(other);
            }
        }
        return true;
    }

    public static void endTask() {
        WorkerContext ctx = CTX.get();
        if (ctx.active || ctx.entityCount > 0) {
            if (ctx.entityCount > 0) {
                Arrays.fill(ctx.entities, 0, ctx.entityCount, null);
                Arrays.fill(ctx.boxes, 0, ctx.entityCount, null);
            }
            ctx.entityCount = 0;
            ctx.edgeCount = 0;
            ctx.active = false;
        }
    }
}
