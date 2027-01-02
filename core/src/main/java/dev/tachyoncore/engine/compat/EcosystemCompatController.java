package dev.tachyoncore.engine.compat;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Central compatibility governor coordinating TachyonCore's subsystems with:
 * - Lithium 1.21.1+ (net.caffeinemc.mods.lithium) & Harium 1.20.1 (me.jellysquid.mods.lithium)
 * - Valkyrien Skies 2 / Eureka (Krunch physics CPU reservation + shipyard coordinate isolation)
 * - Distant Horizons (LOD builder thread budget + lock-free volatile PalettedContainer reads)
 * - Create 6.0.8 / 6.0.10+ (Contraption/Train pinning + FakeWorld/Ponder exclusion)
 * - Immersive Portals (Portal pinning + R60 queue-only barrier pump avoiding flushThrottling re-entry)
 * - createportal sibling bridge mod (me.argennova.createportal + PortalCutWorkerPolicy core reservation)
 * - C2ME / Moonrise / Async / HariMT / Noisium / Krypton cooperative yielding
 */
public final class EcosystemCompatController {
    /**
     * Valkyrien Skies 2 allocates shipyards in distant chunk coordinates (typically <= -1_000_000,
     * well outside normal +/-16,384 chunk bounds = +/-262,144 blocks).
     */
    public static final int VS_SHIPYARD_CHUNK_THRESHOLD = 16_384;
    private static final boolean FORCE_VANILLA_WORLDGEN = Boolean.getBoolean("tachyon.forceVanillaWorldgen");
    private static final boolean BENCHMARK_OBSERVER_ONLY = Boolean.getBoolean("tachyon.benchmarkObserverOnly");

    private static volatile EcosystemCompatController defaultInstance;

    private final CompanionModMatrix matrix;
    private final Set<String> pinnedEntityClassPrefixes = ConcurrentHashMap.newKeySet();
    private final Set<String> pinnedEntityNamespaces = ConcurrentHashMap.newKeySet();
    private final Set<String> pinnedEntityIds = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Integer> extraReservedThreads = new ConcurrentHashMap<>();
    private final AtomicInteger pinRuleVersion = new AtomicInteger(1);

    public EcosystemCompatController(CompanionModMatrix matrix) {
        this.matrix = matrix;
        initBuiltInPinRules();
    }

    public static EcosystemCompatController get() {
        EcosystemCompatController inst = defaultInstance;
        if (inst == null) {
            synchronized (EcosystemCompatController.class) {
                inst = defaultInstance;
                if (inst == null) {
                    inst = new EcosystemCompatController(CompanionModMatrix.get());
                    defaultInstance = inst;
                }
            }
        }
        return inst;
    }

    private void initBuiltInPinRules() {
        // Valkyrien Skies 2 & Eureka ship / seat / physics entities MUST tick on server thread
        pinnedEntityClassPrefixes.add("org.valkyrienskies.");
        pinnedEntityNamespaces.add("valkyrienskies");
        pinnedEntityNamespaces.add("vs_eureka");
        pinnedEntityIds.add("valkyrienskies:ship_mounting_entity");

        // Create contraptions, trains, seats, and package carriers mutate multi-chunk world state
        pinnedEntityClassPrefixes.add("com.simibubi.create.");
        pinnedEntityNamespaces.add("create");

        // Immersive Portals portal entities and cross-dimension transit hooks
        pinnedEntityClassPrefixes.add("qouteall.imm_ptl.");
        pinnedEntityNamespaces.add("immersive_portals");
        pinnedEntityNamespaces.add("imm_ptl_core");

        // Sibling createportal bridge entities (DimensionalCarriageEntity, portal-cut handlers)
        pinnedEntityClassPrefixes.add("me.argennova.createportal.");
        pinnedEntityNamespaces.add("createportal");

        // Sibling createportal/HariMT bridge pins chickens; TachyonCore journals off-thread addFreshEntity safely
        if (matrix.isCreatePortalBridgePresent()) {
            pinnedEntityIds.add("minecraft:chicken");
        }
    }

    public CompanionModMatrix getMatrix() {
        return matrix;
    }

    public void pinEntityClassPrefix(String prefix) {
        addPinRule(pinnedEntityClassPrefixes, prefix);
    }

    public void pinEntityNamespace(String namespace) {
        addPinRule(pinnedEntityNamespaces, namespace);
    }

    public void pinEntityId(String entityId) {
        addPinRule(pinnedEntityIds, entityId);
    }

    private void addPinRule(Set<String> target, String rule) {
        if (rule != null && !rule.isEmpty() && target.add(rule)) {
            pinRuleVersion.incrementAndGet();
        }
    }

    public int getPinRuleVersion() {
        return pinRuleVersion.get();
    }

    public void registerReservedThreadBudget(String modId, int threads) {
        if (modId != null && threads > 0) {
            extraReservedThreads.put(modId, Math.min(threads, 8));
        }
    }

    /**
     * Computes hardware threads reserved for external native/physics/LOD/geometry engines so
     * Valkyrien Skies Krunch physics (60Hz), createportal's PortalCutWorkerPolicy, and Distant
     * Horizons LOD threads NEVER suffer thread starvation.
     */
    public int computeReservedThreads(int totalLogicalCores) {
        int reserved = 2; // Always keep 2 threads for OS + Main/Render loop headroom
        if (matrix.isValkyrienSkiesPresent()) {
            reserved += 4; // Prevents VS2 "Too many physics frames in the physics frame queue"
        }
        if (matrix.isDistantHorizonsPresent()) {
            reserved += 2; // Leaves room for DH LOD chunk generation & SQLite flush
        }
        if (matrix.isCreatePortalBridgePresent()) {
            reserved += 2; // Matches createportal PortalCutWorkerPolicy MAX_HELPERS = 2
        }
        if (matrix.isChunkEngineReplaced()) {
            reserved += Math.max(2, totalLogicalCores / 4); // Prevents P-Wave oversubscription against C2ME/Moonrise
        }
        for (int extra : extraReservedThreads.values()) {
            reserved += extra;
        }
        // Always leave at least 2 workers on >=4-core machines so TachyonCore stays effective
        int maxReservable = Math.max(0, totalLogicalCores - 2);
        return Math.min(reserved, maxReservable);
    }

    public static boolean isShipyardChunk(int chunkX, int chunkZ) {
        return Math.abs(chunkX) >= VS_SHIPYARD_CHUNK_THRESHOLD
            || Math.abs(chunkZ) >= VS_SHIPYARD_CHUNK_THRESHOLD;
    }

    public boolean isClassNameStaticallyPinned(String className) {
        if (className != null) {
            for (String prefix : pinnedEntityClassPrefixes) {
                if (className.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean isEntityTypeIdStaticallyPinned(String entityTypeId) {
        if (entityTypeId != null) {
            if (pinnedEntityIds.contains(entityTypeId)) {
                return true;
            }
            int colon = entityTypeId.indexOf(':');
            if (colon > 0 && pinnedEntityNamespaces.contains(entityTypeId.substring(0, colon))) {
                return true;
            }
        }
        return false;
    }

    public boolean shouldPinEntityToMainThread(
        String className,
        String entityTypeId,
        int chunkX,
        int chunkZ,
        boolean hasPassengersOrVehicle,
        boolean isPortalActive
    ) {
        if (hasPassengersOrVehicle || isPortalActive) {
            return true;
        }
        if (matrix.isValkyrienSkiesPresent() && isShipyardChunk(chunkX, chunkZ)) {
            return true;
        }
        if (isEntityTypeIdStaticallyPinned(entityTypeId)) {
            return true;
        }
        return isClassNameStaticallyPinned(className);
    }

    // ---- Mixin Negotiation Rules (Zero-Conflict Cooperative Layering) ----

    /**
     * When `-Dtachyon.benchmarkObserverOnly=true` is passed for untouched Pure Vanilla or Competitor
     * head-to-head server runs, ALL TachyonCore optimization mixins and background workers stay
     * 100% unapplied at classload time; ONLY the passive MinecraftServerMixin tick stopwatch loads.
     */
    public boolean isBenchmarkObserverOnly() {
        return BENCHMARK_OBSERVER_ONLY;
    }

    /**
     * Yield NodeEvaluatorMixin when Lithium (1.21.1+) or Harium (1.20.1) is installed so their
     * ai.pathing mixins operate cleanly without double-patching NodeEvaluator.
     */
    public boolean shouldApplyNodeEvaluatorMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isLithiumOrHariumPresent();
    }

    /**
     * Tag-epoch O(1) {@code isBurningBlock}, {@code BlockStateBase} path-cache fields,
     * {@code Holder$Reference.bindTags} invalidation, and zero-lambda {@code WalkNodeEvaluator}
     * {@code getCachedPathType}/{@code hasCollisions} fast path. Zero overlap with Lithium/Harium
     * on any loader (active in BOTH Standalone and +Lithium).
     */
    public boolean shouldApplyPathBurningAndFastNodeMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isValkyrienSkiesPresent();
    }

    /**
     * Direct {@code PathNavigationRegion} section lookup and {@code WalkNodeEvaluator}
     * {@code checkNeighbourBlocks}/{@code getPathTypeFromState} fast path. Active in ALL
     * Standalone loaders AND alongside NeoForge Lithium (where {@code mixin.ai.pathing=false});
     * yields automatically when Fabric Lithium or Harium has {@code mixin.ai.pathing=true}, or
     * when Valkyrien Skies 2, Moonrise, or Immersive Portals is present ({@code BL-80c}).
     */
    public boolean shouldApplyPathNavigationAndNeighborMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isLithiumAiPathingEnabled()
            && !matrix.isValkyrienSkiesPresent()
            && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE)
            && !matrix.isImmersivePortalsPresent();
    }

    /**
     * Alpha Best-of-Best Router: Keep TachyonCore's Rust AVX2 8-wide SoA AABB Entity Push &
     * Hotspot Player-Cluster Fast-Path ACTIVE at priority 450 even when Lithium/Harium is present!
     * TachyonCore's native AVX2 broadphase outperforms Lithium's pure-Java push loop while letting
     * Lithium continue accelerating block-movement collisions and hoppers cleanly.
     */
    public boolean shouldApplyCollisionMicroHooks() {
        return !BENCHMARK_OBSERVER_ONLY;
    }

    /**
     * Exact O(1) dry-section fluid &amp; path-hazard short-circuit; active in BOTH Standalone and +Lithium,
     * yielded cleanly to Valkyrien Skies 2 (ship-world water transforms) and Noisium (direct PalettedContainer
     * writes bypassing {@code LevelChunkSection.setBlockState}, {@code BL-77c}).
     */
    public boolean shouldApplyDryFluidFastMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isValkyrienSkiesPresent()
            && !matrix.isPresent(CompanionModMatrix.Companion.NOISIUM);
    }

    /**
     * Dyadic box-array VoxelShape cache + zero-allocation ServerLevel.findSupportingBlock fast path ({@code BL-75a}).
     * Active in BOTH Standalone and +Lithium/+Harium; yields cleanly to Valkyrien Skies 2 and Immersive Portals.
     */
    public boolean shouldApplyVoxelShapeAndSupportFastMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isValkyrienSkiesPresent()
            && !matrix.isImmersivePortalsPresent();
    }

    /**
     * ChunkMap.tick() per-player Netty packet batching & coalesced flush ({@code BL-75d}).
     * Active in BOTH Standalone and +Lithium; yields cleanly to Moonrise, Krypton, and Immersive Portals.
     */
    public boolean shouldApplyTrackerBatchFlushMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE)
            && !matrix.isPresent(CompanionModMatrix.Companion.KRYPTON)
            && !matrix.isImmersivePortalsPresent();
    }

    /**
     * Yield PalettedContainerMixin when Moonrise/C2ME replaces chunk locking OR when Lithium/Harium
     * already provides zero-lock `no_locking` + `LithiumHashPalette` (avoiding redundant CAS overhead).
     */
    public boolean shouldApplyPalettedContainerMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isChunkEngineReplaced()
            && !matrix.isLithiumOrHariumPresent()
            && !matrix.isPresent(CompanionModMatrix.Companion.FERRITECORE);
    }

    /**
     * Built-in Noisium-class LevelChunkSection.setBlockState fast block/fluid counter path for
     * Standalone 1-JAR mode; yields cleanly when Lithium/Harium, Noisium, C2ME, or Moonrise is present.
     */
    public boolean shouldApplyLevelChunkSectionMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isChunkEngineReplaced()
            && !matrix.isPresent(CompanionModMatrix.Companion.NOISIUM)
            && !matrix.isLithiumOrHariumPresent();
    }

    /**
     * Keep ServerChunkCache worker fast-path active unless Moonrise completely replaced
     * ServerChunkCache. Cooperates with C2ME & createportal at priority 450!
     */
    public boolean shouldApplyServerChunkCacheMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    /**
     * Yield the main-thread end-of-tick chunk/light stage booster whenever C2ME, Moonrise, or
     * ScalableLux owns the chunk or lighting scheduler to prevent CAS contention.
     */
    public boolean shouldRunMainThreadStageBooster() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isChunkEngineReplaced()
            && !matrix.isPresent(CompanionModMatrix.Companion.SCALABLELUX_OR_SOLIX);
    }

    /**
     * Alpha Best-of-Best Router: Keep Rust AVX2+FMA ImprovedNoise/Perlin/Blended/Simplex active
     * even alongside Noisium (Noisium only patches NoiseBasedChunkGenerator, never ImprovedNoise).
     */
    public boolean shouldApplyImprovedNoiseMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !FORCE_VANILLA_WORLDGEN;
    }

    /**
     * Yield NoiseChunk direct-array trilinear loop mixin if C2ME, Moonrise, or Noisium replaces NoiseChunk,
     * or when untouched Pure Vanilla worldgen baseline is requested.
     */
    public boolean shouldApplyNoiseChunkMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !FORCE_VANILLA_WORLDGEN
            && !matrix.isChunkEngineReplaced()
            && !matrix.isPresent(CompanionModMatrix.Companion.NOISIUM);
    }

    /**
     * Yield NoiseBasedAquiferMixin when C2ME, Moonrise, or Noisium replaces aquifer evaluation, or
     * when untouched Vanilla worldgen baseline is requested.
     */
    public boolean shouldApplyAquiferMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !FORCE_VANILLA_WORLDGEN
            && !matrix.isChunkEngineReplaced()
            && !matrix.isPresent(CompanionModMatrix.Companion.NOISIUM);
    }

    /**
     * Built-in Noisium-class NoiseBasedChunkGenerator.doFill top-down heightmap short-circuit &
     * hoisted inner-loop voxel fill. Active in both Standalone and TachyonCore+Lithium modes;
     * yields cleanly when C2ME, Moonrise, or Noisium replaces noise fill.
     */
    public boolean shouldApplyNoiseGeneratorMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !FORCE_VANILLA_WORLDGEN
            && !matrix.isChunkEngineReplaced()
            && !matrix.isPresent(CompanionModMatrix.Companion.NOISIUM);
    }

    /**
     * Yield Climate$TargetPoint zero-allocation buffer mixin when C2ME or Moonrise replaces biome lookup.
     */
    public boolean shouldApplyClimateMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !FORCE_VANILLA_WORLDGEN && !matrix.isChunkEngineReplaced();
    }

    /**
     * Yield ThreadedLevelLightEngine instant-wakeup mixin when ScalableLux, Starlight, C2ME, or Moonrise
     * owns the lighting engine.
     */
    public boolean shouldApplyLightBatchMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !FORCE_VANILLA_WORLDGEN
            && !matrix.isChunkEngineReplaced()
            && !matrix.isPresent(CompanionModMatrix.Companion.SCALABLELUX_OR_SOLIX);
    }

    /**
     * Keep ServerEntity unwatched fast-path active alongside C2ME + ScalableLux + Lithium;
     * yield to Moonrise, VMP, or Immersive Portals (cross-portal tracker visibility, BL-23).
     */
    public boolean shouldApplyEntityTrackerMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE)
            && !matrix.isPresent(CompanionModMatrix.Companion.VMP)
            && !matrix.isImmersivePortalsPresent();
    }

    /**
     * Alpha Best-of-Best Router: Keep TachyonCore's 0.0-ULP scalarized 3D Voronoi Biome lookup
     * active at priority 450 even when Lithium/Harium is installed; yield only to C2ME or vanilla-seed mode.
     */
    public boolean shouldApplyBiomeManagerMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !FORCE_VANILLA_WORLDGEN
            && !matrix.isPresent(CompanionModMatrix.Companion.C2ME);
    }

    /**
     * Yield RegionFileMixin when C2ME or Moonrise replaces regional storage I/O.
     */
    public boolean shouldApplyRegionFileMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isChunkEngineReplaced();
    }

    /**
     * Yield IOWorkerMixin negative region-presence cache when C2ME or Moonrise replaces
     * chunk storage I/O, or when untouched Pure Vanilla worldgen parity baseline is requested.
     */
    public boolean shouldApplyIoWorkerMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !FORCE_VANILLA_WORLDGEN && !matrix.isChunkEngineReplaced();
    }

    /**
     * Yield parallel worldgen stage mixins when C2ME or Moonrise replaces the worldgen pipeline,
     * or when untouched Pure Vanilla baseline is explicitly requested.
     */
    public boolean shouldApplyParallelWorldgenMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !FORCE_VANILLA_WORLDGEN && !matrix.isChunkEngineReplaced();
    }

    public boolean isImmersivePortalsPresent() {
        return matrix.isImmersivePortalsPresent();
    }

    /**
     * Queue-only barrier pump is mandatory whenever Immersive Portals OR sibling createportal
     * bridge is present to avoid ImmPtlChunkTickets.flushThrottling R60 re-entry (BL-11, BL-24).
     */
    public boolean isQueueOnlyPumpRequired() {
        return matrix.isImmersivePortalsPresent() || matrix.isCreatePortalBridgePresent();
    }

    public boolean isC2mePresent() {
        return matrix.isPresent(CompanionModMatrix.Companion.C2ME);
    }

    /**
     * Computes optimal `max.bg.threads` for Minecraft's Util.BACKGROUND_EXECUTOR ForkJoinPool
     * so parallel worldgen saturates CPU cores while preventing oversubscription against Main Thread,
     * OS compositor, Valkyrien Skies physics, and Distant Horizons LOD workers.
     */
    public int computeOptimalVanillaBgThreads(int totalLogicalCores) {
        int reserve = Math.max(2, computeReservedThreads(totalLogicalCores) / 2);
        return Math.max(2, totalLogicalCores - reserve);
    }

    /**
     * Yield FastVarInt mixin if Krypton already replaces VarInt/FriendlyByteBuf encoding.
     */
    public boolean shouldApplyFastVarIntMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.KRYPTON);
    }

    /**
     * Avoid double-parallelization if user accidentally also installed Async or HariMT.
     */
    public boolean shouldEnableParallelEntityEngine() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isExternalEntityParallelizerPresent();
    }

    // ---- TachyonCore v2.0.0 Omega Standalone & Mass-Multiplayer Mixin Rules ----

    public boolean shouldApplyHopperMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isLithiumOrHariumPresent();
    }

    public boolean shouldApplyGoalSelectorMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isLithiumOrHariumPresent();
    }

    /**
     * Alpha Best-of-Best Router: Keep TachyonCore's Zero-HashSet negative-cache Explosion raycast
     * deduplicator active at priority 450 even when Lithium/Harium is installed; yield to
     * Valkyrien Skies 2 so shipyard physics impulse/damage hooks run untouched (BL-23).
     */
    public boolean shouldApplyExplosionMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isValkyrienSkiesPresent();
    }

    public boolean shouldApplyNettyCompressionMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.KRYPTON);
    }

    public boolean shouldApplyPlayerSpatialTrackerMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isPresent(CompanionModMatrix.Companion.VMP)
            && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE)
            && !matrix.isImmersivePortalsPresent();
    }

    public boolean shouldApplySharedChunkPacketMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    // ---- Fine-Grained Concurrency & Standalone Fast-Path Gates (BL-24, BL-30, BL-31) ----

    public boolean shouldApplyServerLevelMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    public boolean shouldApplyChunkMapVelocityMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    public boolean shouldApplyMobAiLodMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    /**
     * Wait-free EntitySectionStorage.sections + Lock-free CoW sectionIds remain ACTIVE alongside
     * Lithium/Harium (Lithium does not make section maps thread-safe for parallel waves, BL-30/BL-31).
     */
    public boolean shouldApplyEntitySectionStorageMixin() {
        return shouldEnableParallelEntityEngine()
            && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    /**
     * Standalone-only EntitySectionStorage volume<=16 direct-box fast query; yields to Lithium/Harium.
     */
    public boolean shouldApplyStandaloneEntitySectionFastPath() {
        return shouldApplyEntitySectionStorageMixin() && !matrix.isLithiumOrHariumPresent();
    }

    /**
     * Standalone-only EntitySection synchronization & immutable-class hard-collider counter;
     * yields to Lithium/Harium so Lithium's ClassGroupFilterableList hooks are never skipped (BL-24).
     */
    public boolean shouldApplyEntitySectionMixin() {
        return shouldApplyEntitySectionStorageMixin() && !matrix.isLithiumOrHariumPresent();
    }

    /**
     * Standalone-only O(1) zero-hard-collider ServerLevel.getEntityCollisions fast-path;
     * yields to Lithium/Harium and Valkyrien Skies 2 (ship-world collision transforms).
     */
    public boolean shouldApplyHardColliderFastPathMixin() {
        return shouldApplyEntitySectionMixin() && !matrix.isValkyrienSkiesPresent();
    }

    public boolean shouldApplySectionStorageMixin() {
        return shouldEnableParallelEntityEngine()
            && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    public boolean shouldApplyLevelConcurrencyMixin() {
        return shouldEnableParallelEntityEngine()
            && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    public boolean shouldApplyLegacyRandomSourceMixin() {
        return shouldEnableParallelEntityEngine() && !FORCE_VANILLA_WORLDGEN;
    }

    public boolean shouldApplyRecipeCacheMixin() {
        return !BENCHMARK_OBSERVER_ONLY;
    }

    public boolean shouldApplyItemXpMergeMixin() {
        return !BENCHMARK_OBSERVER_ONLY;
    }

    public boolean shouldApplyVillagerBrainMixin() {
        return !BENCHMARK_OBSERVER_ONLY;
    }

    public boolean shouldApplyAsyncPlayerDataMixin() {
        return !BENCHMARK_OBSERVER_ONLY;
    }

    public boolean shouldApplyVanillaRegistriesMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.MODERNFIX);
    }

    public boolean shouldApplyPacketEncoderMemoMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isPresent(CompanionModMatrix.Companion.MODERNFIX)
            && !matrix.isPresent(CompanionModMatrix.Companion.KRYPTON);
    }

    public boolean shouldApplyContainerBroadcastMixin() {
        return !BENCHMARK_OBSERVER_ONLY;
    }

    public boolean shouldApplyBrainFastTaskMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isLithiumOrHariumPresent();
    }

    public boolean shouldApplyEntitySuffocationMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isLithiumOrHariumPresent();
    }

    public boolean shouldApplyLivingEquipmentMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isLithiumOrHariumPresent();
    }

    public boolean shouldApplyItemFastMergeMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isLithiumOrHariumPresent()
            && shouldApplyServerLevelMixin();
    }

    public boolean shouldApplyBlockStateCacheDedupMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.FERRITECORE);
    }

    public boolean shouldApplyBlockCollisionsMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isLithiumOrHariumPresent()
            && !matrix.isValkyrienSkiesPresent()
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.simpleBoxShapes"));
    }

    public boolean shouldApplyMoveCoordsMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isLithiumOrHariumPresent()
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.moveCoords"));
    }

    public boolean shouldApplyTemptGoalMixin() {
        return !BENCHMARK_OBSERVER_ONLY && !matrix.isPresent(CompanionModMatrix.Companion.MOONRISE);
    }

    public boolean shouldApplyOrderedInventoryMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.orderedSlots"));
    }

    // ---- TachyonCore v3.0.0 Client FPS & Frame-Pacing Mixin Gates (Pillars 13–15) ----

    public boolean shouldApplyClientEntityOcclusionMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isEntityCullingPresent()
            && !matrix.isImmersivePortalsPresent()
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.clientFps", "true"));
    }

    public boolean shouldApplyClientBlockEntityOcclusionMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isEntityCullingPresent()
            && !matrix.isImmersivePortalsPresent()
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.clientFps", "true"));
    }

    public boolean shouldApplyClientParticleFastMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isAsyncParticlesPresent()
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.clientFps", "true"));
    }

    public boolean shouldApplyClientBlockFaceOcclusionMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !matrix.isSodiumOrEmbeddiumPresent()
            && !matrix.isMoreCullingPresent()
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.clientFps", "true"));
    }

    public boolean shouldApplyClientFramePacingMixin() {
        return !BENCHMARK_OBSERVER_ONLY
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.clientFps", "true"));
    }

    /**
     * Returns an actionable Alpha Advisor warning when slower scheduler-replacing mods are
     * placed alongside TachyonCore, or empty string when configuration is optimal.
     */
    public String getAlphaAdvisorWarning() {
        if (BENCHMARK_OBSERVER_ONLY) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (matrix.isExternalEntityParallelizerPresent()) {
            sb.append("Async/HariMT (forces slower entity scheduler); ");
        }
        if (matrix.isPresent(CompanionModMatrix.Companion.C2ME)) {
            sb.append("C2ME (overrides TachyonCore parallel worldgen pipeline); ");
        }
        if (matrix.isPresent(CompanionModMatrix.Companion.MOONRISE)) {
            sb.append("Moonrise (replaces chunk & tracker schedulers); ");
        }
        if (matrix.isAdrenalinePresent()) {
            sb.append("Adrenaline (overrides worldgen & chunk serializer); ");
        }
        if (sb.length() == 0) {
            return "";
        }
        return "[TachyonCore Alpha Advisor] Detected redundant scheduler mod(s): " + sb
            + "TachyonCore isolated safely to prevent conflicts; remove them for maximum Standalone CPS & MSPT.";
    }

    /**
     * Always prefer queue-only pumping (never re-entering runDistanceManagerUpdates /
     * ImmPtlChunkTickets.flushThrottling) — critical when Immersive Portals or C2ME is loaded.
     */
    public boolean isQueueOnlyBarrierPumpMandatory() {
        return true;
    }

    public Set<String> getPinnedEntityNamespaces() {
        return Collections.unmodifiableSet(pinnedEntityNamespaces);
    }

    public String buildDiagnosticReport(int totalLogicalCores) {
        return "Companions=[" + matrix.formatSummary() + "], "
            + "ObserverOnly=" + isBenchmarkObserverOnly() + ", "
            + "ReservedThreads=" + computeReservedThreads(totalLogicalCores) + "/" + totalLogicalCores + ", "
            + "ParallelEntities=" + shouldEnableParallelEntityEngine() + ", "
            + "NodeEvalMixin=" + shouldApplyNodeEvaluatorMixin() + ", "
            + "CollisionHooks=" + shouldApplyCollisionMicroHooks() + ", "
            + "PalettedLock=" + shouldApplyPalettedContainerMixin() + ", "
            + "ChunkCacheFastPath=" + shouldApplyServerChunkCacheMixin() + ", "
            + "StageBooster=" + shouldRunMainThreadStageBooster() + ", "
            + "NoiseAccel=" + shouldApplyImprovedNoiseMixin() + ", "
            + "NoiseChunkDirect=" + shouldApplyNoiseChunkMixin() + ", "
            + "AquiferAccel=" + shouldApplyAquiferMixin() + ", "
            + "ClimateBuf=" + shouldApplyClimateMixin() + ", "
            + "LightWakeup=" + shouldApplyLightBatchMixin() + ", "
            + "EntityTrackerFast=" + shouldApplyEntityTrackerMixin() + ", "
            + "BiomeVoronoi=" + shouldApplyBiomeManagerMixin() + ", "
            + "RegionDedup=" + shouldApplyRegionFileMixin() + ", "
            + "ParallelWorldgenDAG=" + shouldApplyParallelWorldgenMixin() + ", "
            + "FastVarInt=" + shouldApplyFastVarIntMixin() + ", "
            + "QueueOnlyPump=" + isQueueOnlyBarrierPumpMandatory();
    }
}
