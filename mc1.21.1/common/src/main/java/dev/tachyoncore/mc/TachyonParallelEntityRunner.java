package dev.tachyoncore.mc;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.scheduler.TopologyAwareScheduler;
import dev.tachyoncore.engine.scheduler.WaveDispatchPolicy;
import dev.tachyoncore.engine.spatial.Morton3D;
import dev.tachyoncore.engine.spatial.PinnedChunkMask;
import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import dev.tachyoncore.engine.spatial.SafetyCircuitBreaker;
import dev.tachyoncore.engine.spatial.SpatialIslandPartitioner;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.mixin.SheepAccessor;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.MushroomCow;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.animal.Squid;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.frog.Tadpole;
import net.minecraft.world.entity.animal.horse.Donkey;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.entity.animal.horse.Mule;
import net.minecraft.world.entity.animal.sniffer.Sniffer;
import net.minecraft.world.entity.GlowSquid;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Endermite;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.monster.Silverfish;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;

/**
 * Deterministic Hybrid Spatial-Island + 5x5 Stride Parallel Entity Tick Engine ({@code BL-14}, {@code BL-31}).
 *
 * <p>Guarantees >= 5-chunk Chebyshev separation (64-block corridor), pins non-pushables
 * ({@code ItemEntity}, {@code ExperienceOrb}, {@code Projectile}) without marking {@code PINNED_CHUNKS},
 * pins long-range/teleporting/dying/despawn-eligible mobs with 3x3 chunk marking, and guards
 * {@link TachyonEntityWaveContext#setWaveActive(boolean)} strictly around multi-threaded waves.
 */
public final class TachyonParallelEntityRunner {
    private static final boolean SELFTEST_MODE = Boolean.getBoolean("tachyon.selftest");
    private static final boolean PARTITION_MEMO = !"false".equalsIgnoreCase(System.getProperty("tachyon.partitionMemo"));
    private static final boolean LAB = Boolean.getBoolean("tachyon.mmo.bench");
    private static long singleWaves, multiWaves, singleEntities, multiEntities, outerPassNanos;
    private static final double PLAYER_PROXIMITY_PIN_DIST_SQ = 16.0D * 16.0D;

    private static final SpatialIslandPartitioner PARTITIONER = new SpatialIslandPartitioner();
    private static final PinnedChunkMask PINNED_CHUNKS = new PinnedChunkMask();

    private static Entity[] parallelBuf = new Entity[256];
    private static Entity[] syncPinnedBuf = new Entity[128];
    private static int[] pChunkX = new int[256];
    private static int[] pChunkZ = new int[256];
    private static int[] pBlockX = new int[256];
    private static int[] pBlockY = new int[256];
    private static int[] pBlockZ = new int[256];
    private static long[] pMorton = new long[256];
    private static boolean[] pIsShortRange = new boolean[256];
    private static int calmTicksBelowShrinkThreshold = 0;

    private static volatile long lastEntityPassNanos = 0L;
    private static volatile long lastOverworldEntityPassNanos = 0L;

    // Main-thread confined caches (0 ConcurrentHashMap overhead)
    private static final IdentityHashMap<Class<?>, Boolean> STATIC_CLASS_PIN_CACHE = new IdentityHashMap<>(64);
    private static final IdentityHashMap<EntityType<?>, Boolean> STATIC_TYPE_PIN_CACHE = new IdentityHashMap<>(64);
    private static int cachedPinRuleVersion = -1;

    private TachyonParallelEntityRunner() {}

    public static boolean isPartitionMemoEnabled() { return PARTITION_MEMO; }
    public static long getPartitionMemoHits() { return PARTITIONER.getPartitionMemoHits(); }
    public static long getPartitionMemoMisses() { return PARTITIONER.getPartitionMemoMisses(); }
    public static void resetPartitionMemoStats() {
        PARTITIONER.resetPartitionMemoStats();
        singleWaves=multiWaves=singleEntities=multiEntities=outerPassNanos=0L;
    }

    /** Main-thread counters of scheduled tasks, not a claim about physical parallelism. */
    public static long[] sampleLabCounters() {
        return new long[]{singleWaves,multiWaves,singleEntities,multiEntities,outerPassNanos};
    }

    public static long getLastEntityPassNanos() {
        return lastEntityPassNanos;
    }

    public static long getLastOverworldEntityPassNanos() {
        return lastOverworldEntityPassNanos;
    }

    public static void recordOuterEntityPassNanos(boolean isOverworld, long nanos) {
        lastEntityPassNanos = nanos;
        if (isOverworld) {
            lastOverworldEntityPassNanos = nanos;
            if (LAB) outerPassNanos+=nanos;
        }
    }

    public static void runTick(
        ServerLevel level,
        Entity[] snapshot,
        int count,
        Consumer<Entity> vanillaAction
    ) {
        if (count <= 0) {
            lastEntityPassNanos = 0L;
            return;
        }
        long passStart = System.nanoTime();
        int pCount = 0;
        int sCount = 0;
        try {
            TachyonConfig cfg = TachyonConfig.get();
            if (!cfg.parallelEntitiesEnabled || count < cfg.parallelEntityThreshold) {
                for (int i = 0; i < count; i++) {
                    Entity e = snapshot[i];
                    if (e != null) {
                        vanillaAction.accept(e);
                    }
                }
                TickTelemetry.get().recordSequentialEntities(count);
                return;
            }

            EcosystemCompatController compat = EcosystemCompatController.get();
            SafetyCircuitBreaker breaker = SafetyCircuitBreaker.get();
            boolean vsPresent = compat.getMatrix().isValkyrienSkiesPresent();
            int pinRuleVer = compat.getPinRuleVersion();
            if (pinRuleVer != cachedPinRuleVersion) {
                STATIC_CLASS_PIN_CACHE.clear();
                STATIC_TYPE_PIN_CACHE.clear();
                cachedPinRuleVersion = pinRuleVer;
            }
            PlayerSpatialIndex.Snapshot playerSnap = (level instanceof TachyonLevelSpatialAccess access)
                ? access.tachyon$getPlayerSpatialSnapshot()
                : null;
            boolean hasPlayers = playerSnap != null && playerSnap.size() > 0;
            boolean peaceful = level.getDifficulty() == Difficulty.PEACEFUL;
            double voidPinY = level.getMinBuildHeight() - 48.0D;

            ensureParallelCap(count);
            if (syncPinnedBuf.length < count) {
                syncPinnedBuf = new Entity[Math.max(count, syncPinnedBuf.length << 1)];
            }
            maybeShrinkScratchBuffers(count);

            // This mask is consumed only by the optional, behavior-changing push approximation.
            // Never skip pinning an entity itself merely because mask recording is disabled.
            final boolean prepareCollisionCache=TachyonLiveCollisionCache.approximationEnabled();
            if (prepareCollisionCache) PINNED_CHUNKS.reset();

            int shortRangeCount = 0;
            for (int i = 0; i < count; i++) {
                Entity e = snapshot[i];
                if (e == null) {
                    continue;
                }
                // BL-14 / BL-31: Non-pushable items, XP orbs, and projectiles run synchronously on Main Thread
                // WITHOUT marking PINNED_CHUNKS (they never affect LivingEntity.pushEntities() AVX2 cache!).
                if (e instanceof ItemEntity || e instanceof ExperienceOrb || e instanceof Projectile) {
                    syncPinnedBuf[sCount++] = e;
                    continue;
                }
                if (mustRunOnMainThread(e, compat, breaker, vsPresent, playerSnap, hasPlayers, peaceful, voidPinY)) {
                    syncPinnedBuf[sCount++] = e;
                    if (prepareCollisionCache) PINNED_CHUNKS.mark3x3(e.getBlockX() >> 4, e.getBlockZ() >> 4);
                } else {
                    boolean sr = isShortRangeVanillaPassive(e);
                    if (sr) {
                        shortRangeCount++;
                    }
                    int bx = e.getBlockX();
                    int by = e.getBlockY();
                    int bz = e.getBlockZ();
                    parallelBuf[pCount] = e;
                    pIsShortRange[pCount] = sr;
                    pBlockX[pCount] = bx;
                    pBlockY[pCount] = by;
                    pBlockZ[pCount] = bz;
                    pChunkX[pCount] = bx >> 4;
                    pChunkZ[pCount] = bz >> 4;
                    pCount++;
                }
            }

            boolean allShortRangePassive;
            int longRangeCount = pCount - shortRangeCount;
            if (pCount >= 24 && shortRangeCount >= 24 && longRangeCount > 0
                && longRangeCount <= Math.max(16, shortRangeCount >>> 3)) {
                int writeIdx = 0;
                for (int idx = 0; idx < pCount; idx++) {
                    Entity e = parallelBuf[idx];
                    if (pIsShortRange[idx]) {
                        if (writeIdx != idx) {
                            parallelBuf[writeIdx] = e;
                            pIsShortRange[writeIdx] = true;
                            pBlockX[writeIdx] = pBlockX[idx];
                            pBlockY[writeIdx] = pBlockY[idx];
                            pBlockZ[writeIdx] = pBlockZ[idx];
                            pChunkX[writeIdx] = pChunkX[idx];
                            pChunkZ[writeIdx] = pChunkZ[idx];
                        }
                        writeIdx++;
                    } else {
                        syncPinnedBuf[sCount++] = e;
                        if (prepareCollisionCache) {
                            PINNED_CHUNKS.mark3x3(pChunkX[idx], pChunkZ[idx]);
                        }
                    }
                }
                Arrays.fill(parallelBuf, writeIdx, pCount, null);
                pCount = writeIdx;
                allShortRangePassive = true;
            } else {
                allShortRangePassive = (longRangeCount == 0);
            }

            if (pCount == 1) {
                Entity single = parallelBuf[0];
                parallelBuf[0] = null;
                if (single != null) {
                    vanillaAction.accept(single);
                }
                TickTelemetry.get().recordSequentialEntities(1);
                pCount = 0;
            } else if (pCount > 1) {
                int minSep = allShortRangePassive
                    ? SpatialIslandPartitioner.SHORT_RANGE_CHEBYSHEV_SEPARATION
                    : SpatialIslandPartitioner.MIN_CHEBYSHEV_SEPARATION;
                int minCx = pChunkX[0], maxCx = minCx;
                int minCz = pChunkZ[0], maxCz = minCz;
                for (int idx = 1; idx < pCount; idx++) {
                    int cx = pChunkX[idx];
                    int cz = pChunkZ[idx];
                    if (cx < minCx) minCx = cx; else if (cx > maxCx) maxCx = cx;
                    if (cz < minCz) minCz = cz; else if (cz > maxCz) maxCz = cz;
                }
                if (!SELFTEST_MODE && (long) maxCx - (long) minCx < minSep && (long) maxCz - (long) minCz < minSep) {
                    if (LAB) { singleWaves++; singleEntities += pCount; }
                    for (int i = 0; i < pCount; i++) {
                        Entity e = parallelBuf[i];
                        parallelBuf[i] = null;
                        if (e != null) {
                            vanillaAction.accept(e);
                        }
                    }
                    TickTelemetry.get().recordSequentialEntities(pCount);
                    pCount = 0;
                } else {
                SpatialIslandPartitioner.ExecutionPlan plan = PARTITION_MEMO
                    ? PARTITIONER.partitionMemoized(pChunkX, pChunkZ, pCount, minSep)
                    : PARTITIONER.partition(pChunkX, pChunkZ, pCount, minSep);

                boolean mortonReady = false;
                for (int w = 0; w < plan.waveCount; w++) {
                    int ws = plan.waveTaskStart[w];
                    int we = plan.waveTaskEnd[w];
                    for (int t = ws; t < we; t++) {
                        int ts = plan.taskStart[t];
                        int te = plan.taskEnd[t];
                        if (te - ts > 4) {
                            if (!mortonReady) {
                                // Very sparse plans use raw slice order; they never consume keys.
                                Morton3D.encodeBatch(pBlockX, pBlockY, pBlockZ, pMorton, pCount);
                                mortonReady = true;
                            }
                            Morton3D.sortSubRangeByKey(plan.entityIndices, pMorton, ts, te);
                        }
                    }
                }

                ServerChunkCache chunkSource = level.getChunkSource();
                BooleanSupplier queueOnlyPump = (chunkSource instanceof TachyonChunkPumpAccessor accessor)
                    ? accessor::tachyon$pollQueueOnlyTask
                    : null;

                TopologyAwareScheduler scheduler = TopologyAwareScheduler.get();
                final Entity[] pEntities = parallelBuf;
                final PinnedChunkMask pinnedMask = !prepareCollisionCache || PINNED_CHUNKS.isEmpty() ? null : PINNED_CHUNKS;

                for (int w = 0; w < plan.waveCount; w++) {
                    final int wStart = plan.waveTaskStart[w];
                    final int wTasks = plan.waveTaskEnd[w] - wStart;
                    if (wTasks <= 0) {
                        continue;
                    }
                    int entitiesInWave = 0;
                    for (int t = wStart; t < wStart + wTasks; t++) {
                        entitiesInWave += (plan.taskEnd[t] - plan.taskStart[t]);
                    }

                    int effectiveMinWave = (wTasks >= 2 && entitiesInWave >= 8 && (entitiesInWave / wTasks) >= 2)
                        ? 8
                        : WaveDispatchPolicy.DEFAULT_MIN_WAVE_ENTITIES;
                    if (!WaveDispatchPolicy.shouldDispatchToWorkers(
                        wTasks, entitiesInWave, effectiveMinWave, SELFTEST_MODE)) {
                        if (LAB) { singleWaves++; singleEntities += entitiesInWave; }
                        for (int t = wStart; t < wStart + wTasks; t++) {
                            executeTaskSlice(
                                pEntities, plan.entityIndices, plan.taskStart[t], plan.taskEnd[t],
                                prepareCollisionCache, pinnedMask, vanillaAction, null
                            );
                        }
                    } else {
                        if (LAB) { multiWaves++; multiEntities += entitiesInWave; }
                        int workHint = (entitiesInWave >= wTasks * 4) ? 0 : entitiesInWave;
                        TachyonEntityWaveContext.setWaveActive(true);
                        try {
                            scheduler.executeWave(wTasks, workHint, localTask -> {
                                int t = wStart + localTask;
                                executeTaskSlice(
                                    pEntities, plan.entityIndices, plan.taskStart[t], plan.taskEnd[t],
                                    prepareCollisionCache, pinnedMask, vanillaAction, breaker
                                );
                            }, queueOnlyPump);
                        } finally {
                            TachyonEntityWaveContext.setWaveActive(false);
                        }
                    }
                    TickTelemetry.get().recordParallelWave(entitiesInWave, plan.islandCount);
                }
                Arrays.fill(parallelBuf, 0, pCount, null);
                }
            }

            if (sCount > 0) {
                for (int i = 0; i < sCount; i++) {
                    Entity e = syncPinnedBuf[i];
                    syncPinnedBuf[i] = null;
                    if (e != null) {
                        vanillaAction.accept(e);
                    }
                }
                TickTelemetry.get().recordSequentialEntities(sCount);
            }
        } finally {
            if (pCount > 0) {
                Arrays.fill(parallelBuf, 0, pCount, null);
            }
            if (sCount > 0) {
                Arrays.fill(syncPinnedBuf, 0, sCount, null);
            }
            lastEntityPassNanos = System.nanoTime() - passStart;
        }
    }

    private static void executeTaskSlice(
        Entity[] pEntities,
        int[] entityIndices,
        int start,
        int end,
        boolean prepareCollisionCache,
        PinnedChunkMask pinnedMask,
        Consumer<Entity> vanillaAction,
        SafetyCircuitBreaker breaker
    ) {
        if (prepareCollisionCache) TachyonLiveCollisionCache.beginTask(pEntities, entityIndices, start, end, pinnedMask);
        try {
            for (int k = start; k < end; k++) {
                Entity e = pEntities[entityIndices[k]];
                if (e == null) {
                    continue;
                }
                if (breaker == null) {
                    vanillaAction.accept(e);
                } else {
                    try {
                        vanillaAction.accept(e);
                    } catch (Throwable fault) {
                        if (fault instanceof Error err) {
                            throw err;
                        }
                        breaker.recordFault(e.getClass(), fault);
                    }
                }
            }
        } finally {
            if (prepareCollisionCache) TachyonLiveCollisionCache.endTask();
        }
    }

    private static boolean mustRunOnMainThread(
        Entity e,
        EcosystemCompatController compat,
        SafetyCircuitBreaker breaker,
        boolean vsPresent,
        PlayerSpatialIndex.Snapshot playerSnap,
        boolean hasPlayers,
        boolean peaceful,
        double voidPinY
    ) {
        if (e instanceof Player
            || e instanceof AbstractVillager
            || e instanceof EnderDragon
            || e instanceof WitherBoss
            || e instanceof PrimedTnt
            || e instanceof FallingBlockEntity
            || e instanceof AreaEffectCloud
            || e instanceof EnderMan
            || e instanceof Ghast
            || e instanceof Blaze
            || e instanceof Warden
            || e instanceof Shulker
            || e instanceof Vex
            || e instanceof Endermite
            || e instanceof Silverfish
            || e instanceof Tadpole
            || e instanceof AbstractPiglin
            || e instanceof Hoglin
            || (!(e instanceof LivingEntity) && e.isPushable())
            || e.isRemoved()
            || e.getY() < voidPinY) {
            return true;
        }
        if (peaceful && e instanceof Enemy) {
            return true; // BL-41: Peaceful Mob.checkDespawn() discards hostile mobs at ANY distance
        }
        if (e instanceof Sheep && e instanceof SheepAccessor sheepAcc && sheepAcc.tachyon$getEatAnimationTick() > 0) {
            return true; // EatBlockGoal mutates grass/tall-grass blocks on eatAnimationTick == 4
        }
        // Fast player-proximity short-circuit for ALL mobs (Enemy eff >= 16.0 always pins within 16 blocks, BL-76c)
        if (hasPlayers && e instanceof Mob
            && playerSnap.nearestAliveNonSpectatorAtMostSq(e.getX(), e.getY(), e.getZ(), PLAYER_PROXIMITY_PIN_DIST_SQ)) {
            return true;
        }
        if (e instanceof LivingEntity living) {
            // BL-56: Pin dying, burning, drowning, freezing, hurt-by-player/mob, low-health, or potion-affected entities
            // so LivingEntity.die() / conversion / ServerStatsCounter / PlayerAdvancements / Forge death events run on Main Thread.
            if (living.isDeadOrDying()
                || living.getKillCredit() != null
                || living.getLastHurtByMob() != null
                || living.getRemainingFireTicks() > 0
                || living.getAirSupply() <= 20
                || living.getHealth() <= 4.0F
                || !living.getActiveEffects().isEmpty()
                || living.isInWater()
                || living.isInLava()
                || living.isInPowderSnow) {
                return true;
            }
        }
        // BL-46 / BL-56 / BL-59: Pin Enemy Mobs within followRange+2 and despawn-eligible mobs dynamically per MobCategory
        if (e instanceof Mob mob) {
            if (hasPlayers && e instanceof Enemy) {
                double follow = mob.getAttributeValue(Attributes.FOLLOW_RANGE);
                double eff = Math.max(16.0D, Math.min(64.0D, follow + 2.0D));
                if (playerSnap.nearestAliveNonSpectatorAtMostSq(e.getX(), e.getY(), e.getZ(), eff * eff)) {
                    return true;
                }
            }
            if (!mob.isPersistenceRequired() && !mob.requiresCustomPersistence()) {
                if (mob.getNoActionTime() >= 599) {
                    return true;
                }
                if (hasPlayers) {
                    int safeDespawn = Math.max(16, mob.getType().getCategory().getDespawnDistance() - 16);
                    double safeDespawnSq = (double) safeDespawn * (double) safeDespawn;
                    if (!playerSnap.nearestAliveNonSpectatorAtMostSq(e.getX(), e.getY(), e.getZ(), safeDespawnSq)) {
                        return true;
                    }
                }
            }
        }
        Class<?> cls = e.getClass();
        if (breaker.isTripped(cls)) {
            return true;
        }
        if (e.isPassenger() || e.isVehicle() || e.isOnPortalCooldown()) {
            return true;
        }
        if (vsPresent && EcosystemCompatController.isShipyardChunk(e.getBlockX() >> 4, e.getBlockZ() >> 4)) {
            return true;
        }
        Boolean classPinned = STATIC_CLASS_PIN_CACHE.get(cls);
        if (classPinned == null) {
            classPinned = compat.isClassNameStaticallyPinned(cls.getName());
            STATIC_CLASS_PIN_CACHE.put(cls, classPinned);
        }
        if (classPinned) {
            return true;
        }
        EntityType<?> type = e.getType();
        Boolean typePinned = STATIC_TYPE_PIN_CACHE.get(type);
        if (typePinned == null) {
            ResourceLocation key = EntityType.getKey(type);
            String typeId = key != null ? key.toString() : null;
            typePinned = compat.isEntityTypeIdStaticallyPinned(typeId);
            STATIC_TYPE_PIN_CACHE.put(type, typePinned);
        }
        return typePinned;
    }

    /**
     * Exact-class whitelist of short-range vanilla passive mobs whose maximum EntitySectionStorage
     * query radius is <= 8.5 + 2.0 = 10.5 blocks (Chunk 0 touches {-1,0,+1}, Chunk 3 touches {+2,+3,+4},
     * 100% disjoint at Chebyshev separation >= 3). Modded subclasses and predators return false.
     */
    private static boolean isShortRangeVanillaPassive(Entity e) {
        Class<?> cls = e.getClass();
        return cls == Cow.class
            || cls == Sheep.class
            || cls == Pig.class
            || cls == Chicken.class
            || cls == MushroomCow.class
            || cls == Squid.class
            || cls == GlowSquid.class
            || cls == Camel.class
            || cls == Sniffer.class
            || cls == Strider.class
            || cls == Horse.class
            || cls == Donkey.class
            || cls == Mule.class;
    }

    private static void allocateParallelBuffers(int cap) {
        parallelBuf = new Entity[cap];
        pChunkX = new int[cap];
        pChunkZ = new int[cap];
        pBlockX = new int[cap];
        pBlockY = new int[cap];
        pBlockZ = new int[cap];
        pMorton = new long[cap];
        pIsShortRange = new boolean[cap];
    }

    private static void ensureParallelCap(int needed) {
        if (needed <= parallelBuf.length) {
            return;
        }
        allocateParallelBuffers(Math.max(needed, parallelBuf.length << 1));
        calmTicksBelowShrinkThreshold = 0;
    }

    private static void maybeShrinkScratchBuffers(int activeCount) {
        if (parallelBuf.length > 4096 && activeCount < (parallelBuf.length >>> 3)) {
            if (++calmTicksBelowShrinkThreshold >= 512) {
                int target = Math.max(512, Integer.highestOneBit(Math.max(64, activeCount)) << 2);
                allocateParallelBuffers(target);
                if (syncPinnedBuf.length > target) {
                    syncPinnedBuf = new Entity[target];
                }
                calmTicksBelowShrinkThreshold = 0;
            }
        } else {
            calmTicksBelowShrinkThreshold = 0;
        }
    }
}
