package dev.tachyoncore.mc;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Zero-Conflict Capability-Negotiating Mixin Config Plugin (lives outside {@code .mixin} per {@code BL-07}).
 * Uses ClassLoader resource probes (NEVER {@code Class.forName} and NEVER {@code MixinService.getClassNode}
 * per {@code BL-37} which silently rejects all mixins on Forge 1.20.1 ModLauncher) to gate EVERY mixin
 * cleanly across Lithium/Harium, Moonrise, C2ME, Noisium, ScalableLux, Krypton, VMP, Async/HariMT,
 * Valkyrien Skies 2, Distant Horizons, Create, IP, and createportal.
 */
public final class TachyonMixinPlugin implements IMixinConfigPlugin {
    private EcosystemCompatController compat;

    @Override
    public void onLoad(String mixinPackage) {
        this.compat = EcosystemCompatController.get();
        if (!this.compat.isBenchmarkObserverOnly()
            && !this.compat.getMatrix().isChunkEngineReplaced()
            && System.getProperty("max.bg.threads") == null) {
            int optimalBg = this.compat.computeOptimalVanillaBgThreads(Runtime.getRuntime().availableProcessors());
            System.setProperty("max.bg.threads", String.valueOf(optimalBg));
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    // These switches can reduce or change game work, not just overhead. Old
    // configuration files enabled them by default; require a separate choice.
    private static boolean experimental(String name) {
        return Boolean.getBoolean("tachyon.experimental"+name);
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (compat == null) {
            compat = EcosystemCompatController.get();
        }
        if (mixinClassName.endsWith(".FullFutureProbeAccessor")) {
            return Boolean.getBoolean("tachyon.fullQueue.probe") && Boolean.getBoolean("tachyon.forceVanillaWorldgen")
                && "4".equals(System.getProperty("max.bg.threads")) && !compat.getMatrix().isChunkEngineReplaced();
        }
        if (mixinClassName.endsWith(".FrontierTraceMixin")) {
            return Boolean.getBoolean("tachyon.frontier.probe") && (compat.isBenchmarkObserverOnly()
                || (Boolean.getBoolean("tachyon.frontier.fixedHalo") && Boolean.getBoolean("tachyon.forceVanillaWorldgen")
                    && "1".equals(System.getProperty("max.bg.threads"))));
        }
        if (compat.isBenchmarkObserverOnly()) {
            return mixinClassName.endsWith(".MinecraftServerMixin");
        }
        if (mixinClassName.endsWith(".SecondaryPoiSensorMixin")) {
            return !"false".equalsIgnoreCase(System.getProperty("tachyon.secondaryPoi"))
                && !compat.getMatrix().isLithiumOrHariumPresent();
        }
        if (mixinClassName.endsWith(".OrderedInventoryReadMixin")) {
            return compat.shouldApplyOrderedInventoryMixin();
        }
        if (mixinClassName.endsWith(".MoveCoordsMixin")) {
            return compat.shouldApplyMoveCoordsMixin();
        }
        if (mixinClassName.endsWith(".BlockCollisionsMixin")) {
            return compat.shouldApplyBlockCollisionsMixin();
        }
        if (mixinClassName.endsWith(".EntityCollideFastMixin")) {
            return compat.shouldApplyBlockCollisionsMixin() && !compat.isImmersivePortalsPresent();
        }
        if (mixinClassName.endsWith(".TemptGoalMixin")
            || mixinClassName.endsWith(".TargetingConditionsAccessor")) {
            return compat.shouldApplyTemptGoalMixin();
        }
        if (mixinClassName.endsWith(".VanillaRegistriesMixin")) {
            return compat.shouldApplyVanillaRegistriesMixin();
        }
        if (mixinClassName.endsWith(".PacketEncoderRecipeMemoMixin")) {
            return compat.shouldApplyPacketEncoderMemoMixin();
        }
        if (mixinClassName.endsWith(".AbstractContainerMenuFastBroadcastMixin")) {
            return compat.shouldApplyContainerBroadcastMixin();
        }
        if (mixinClassName.endsWith(".BrainFastTaskMixin")
            || mixinClassName.endsWith(".BehaviorMemoryCacheMixin")) {
            return compat.shouldApplyBrainFastTaskMixin();
        }
        if (mixinClassName.endsWith(".EntitySuffocationFastMixin")) {
            return compat.shouldApplyEntitySuffocationMixin();
        }
        if (mixinClassName.endsWith(".LivingEntityEquipmentFastMixin")) {
            return compat.shouldApplyLivingEquipmentMixin();
        }
        if (mixinClassName.endsWith(".ItemEntityFastMergeMixin")) {
            return compat.shouldApplyItemFastMergeMixin();
        }
        if (mixinClassName.endsWith(".BlockStateCacheDedupMixin")) {
            return compat.shouldApplyBlockStateCacheDedupMixin();
        }
        if (mixinClassName.endsWith(".WorkerChunkBranchMixin") || mixinClassName.endsWith(".WorkerChunkHeadMixin")) {
            boolean branch = !"false".equalsIgnoreCase(System.getProperty("tachyon.chunkThreadGate"))
                    && !compat.getMatrix().isChunkEngineReplaced()
                    && !compat.getMatrix().isCreatePortalBridgePresent();
            return compat.shouldApplyServerChunkCacheMixin() && branch==mixinClassName.endsWith(".WorkerChunkBranchMixin");
        }
        if (mixinClassName.endsWith(".NodeEvaluatorMixin")) {
            return compat.shouldApplyNodeEvaluatorMixin();
        }
        if (mixinClassName.endsWith(".HolderReferenceTagEpochMixin")
            || mixinClassName.endsWith(".BlockStateBasePathCacheMixin")
            || mixinClassName.endsWith(".NodeEvaluatorBurningMixin")
            || mixinClassName.endsWith(".WalkNodeEvaluatorInvoker")
            || mixinClassName.endsWith(".WalkNodeEvaluatorFastMixin")) {
            return compat.shouldApplyPathBurningAndFastNodeMixin();
        }
        if (mixinClassName.endsWith(".PathNavigationRegionFastMixin")) {
            return compat.shouldApplyPathNavigationAndNeighborMixin();
        }
        if (mixinClassName.endsWith(".LivingEntityCollisionMixin")
            || mixinClassName.endsWith(".LivingEntityPushAccessor")
            || mixinClassName.endsWith(".PlayerTouchFastMixin")
            || mixinClassName.endsWith(".EntityPushGridHookMixin")
            || mixinClassName.endsWith(".EntitySectionPushGridMixin")
            || mixinClassName.endsWith(".ClassInstanceMultiMapAccessor")) {
            return compat.shouldApplyCollisionMicroHooks();
        }
        if (mixinClassName.endsWith(".LevelChunkSectionFluidTrackerMixin")
            || mixinClassName.endsWith(".EntityFluidFastMixin")) {
            return compat.shouldApplyDryFluidFastMixin();
        }
        if (mixinClassName.endsWith(".PalettedContainerMixin")
            || mixinClassName.endsWith(".SimpleBitStorageFastMixin")) {
            return compat.shouldApplyPalettedContainerMixin();
        }
        if (mixinClassName.endsWith(".VoxelShapeBoxesMixin")
            || mixinClassName.endsWith(".ServerLevelSupportingBlockMixin")) {
            return compat.shouldApplyVoxelShapeAndSupportFastMixin();
        }
        if (mixinClassName.endsWith(".ConnectionBatchFlushMixin")
            || mixinClassName.endsWith(".ChunkMapTrackerFlushMixin")) {
            return compat.shouldApplyTrackerBatchFlushMixin();
        }
        if (mixinClassName.endsWith(".LevelChunkSectionMixin")) {
            return compat.shouldApplyLevelChunkSectionMixin();
        }
        if (mixinClassName.endsWith(".ServerChunkCacheMixin")
            || mixinClassName.endsWith(".BlockableEventLoopAccessor")) {
            return compat.shouldApplyServerChunkCacheMixin();
        }
        if (mixinClassName.endsWith(".ChunkMapVelocityMixin")) {
            return compat.shouldApplyChunkMapVelocityMixin();
        }
        if (mixinClassName.endsWith(".ImprovedNoiseMixin")
            || mixinClassName.endsWith(".PerlinNoiseMixin")
            || mixinClassName.endsWith(".BlendedNoiseMixin")
            || mixinClassName.endsWith(".SimplexNoiseMixin")) {
            return compat.shouldApplyImprovedNoiseMixin();
        }
        if (mixinClassName.endsWith(".NoiseBasedAquiferMixin")
            || mixinClassName.endsWith(".AquiferFluidStatusAccessor")) {
            return compat.shouldApplyAquiferMixin();
        }
        if (mixinClassName.endsWith(".NoiseChunkMixin")
            || mixinClassName.endsWith(".NoiseInterpolatorAccessor")
            || mixinClassName.endsWith(".NoiseCellCacheAccessor")
            || mixinClassName.endsWith(".NoiseChunkAccessor")) {
            return compat.shouldApplyNoiseChunkMixin();
        }
        if (mixinClassName.endsWith(".NoiseBasedChunkGeneratorMixin")
            || mixinClassName.endsWith(".MaterialRuleListMixin")
            || mixinClassName.endsWith(".HeightmapFastMixin")
            || mixinClassName.endsWith(".PalettedContainerDataFastMixin")
            || mixinClassName.endsWith(".BeardifierMixin")
            || mixinClassName.endsWith(".OreFeatureFastMixin")) {
            return compat.shouldApplyNoiseGeneratorMixin();
        }
        if (mixinClassName.endsWith(".ForceLoadCommandBatchMixin")) {
            return compat.shouldApplyParallelWorldgenMixin()
                && compat.shouldApplyServerChunkCacheMixin()
                && !compat.isImmersivePortalsPresent();
        }
        if (mixinClassName.endsWith(".ClimateTargetPointMixin")
            || mixinClassName.endsWith(".ClimateParameterListMixin")) {
            return compat.shouldApplyClimateMixin();
        }
        if (mixinClassName.endsWith(".ThreadedLevelLightEngineMixin")
            || mixinClassName.endsWith(".DataLayerStorageMapMixin")
            || mixinClassName.endsWith(".LightEngineMixin")
            || mixinClassName.endsWith(".LevelLightEngineMixin")
            || mixinClassName.endsWith(".ProcessorMailboxAccessor")
            || mixinClassName.endsWith(".AbstractConsecutiveExecutorAccessor")) {
            return compat.shouldApplyLightBatchMixin();
        }
        if (mixinClassName.endsWith(".ServerEntityMixin")) {
            return compat.shouldApplyEntityTrackerMixin();
        }
        if (mixinClassName.endsWith(".BiomeManagerMixin")) {
            return compat.shouldApplyBiomeManagerMixin();
        }
        if (mixinClassName.endsWith(".RegionFileMixin")
            || mixinClassName.endsWith(".ChunkSerializerFastMixin")) {
            return compat.shouldApplyRegionFileMixin();
        }
        if (mixinClassName.endsWith(".ChunkMapSaveFlushMixin")) {
            return compat.shouldApplyRegionFileMixin() && !compat.isImmersivePortalsPresent();
        }
        if (mixinClassName.endsWith(".IOWorkerMixin")
            || mixinClassName.endsWith(".IOWorkerBatchCompressMixin")
            || mixinClassName.endsWith(".IOWorkerPendingStoreAccessor")
            || mixinClassName.endsWith(".RegionFileStorageAccessor")
            || mixinClassName.endsWith(".RegionFileStorageInvoker")
            || mixinClassName.endsWith(".RegionFileBatchAccessor")) {
            return compat.shouldApplyIoWorkerMixin();
        }
        if (mixinClassName.endsWith(".ChunkStatusTasksMixin")
            || mixinClassName.endsWith(".ChunkStatusMixin")
            || mixinClassName.endsWith(".StructureCheckMixin")
            || mixinClassName.endsWith(".StructureStartMixin")
            || mixinClassName.endsWith(".StructureTemplatePaletteMixin")) {
            return compat.shouldApplyParallelWorldgenMixin();
        }
        if (mixinClassName.endsWith(".FriendlyByteBufMixin")) {
            return compat.shouldApplyFastVarIntMixin();
        }
        if (mixinClassName.endsWith(".HopperBlockEntityMixin")) {
            return compat.shouldApplyHopperMixin();
        }
        if (mixinClassName.endsWith(".GoalSelectorMixin") || mixinClassName.endsWith(".WrappedGoalMixin")) {
            return compat.shouldApplyGoalSelectorMixin();
        }
        if (mixinClassName.endsWith(".ExplosionMixin")) {
            // Exact vanilla-order HashSet raycast deduplicator; vanilla/NeoForge entity damage,
            // knockback, EventHooks.onExplosionDetonate and ExplosionKnockbackEvent run untouched.
            return compat.shouldApplyExplosionMixin();
        }
        if (mixinClassName.endsWith(".ServerExplosionMixin")) {
            return experimental("ApproximateExplosion") && compat.shouldApplyExplosionMixin();
        }
        if (mixinClassName.endsWith(".CompressionEncoderMixin")) {
            return compat.shouldApplyNettyCompressionMixin();
        }
        if (mixinClassName.endsWith(".ChunkMapTrackedEntityMixin")) {
            return compat.shouldApplyPlayerSpatialTrackerMixin();
        }
        if (mixinClassName.endsWith(".PlayerChunkSenderMixin")
            || mixinClassName.endsWith(".LevelBlockEntityInvalidationMixin")) {
            return compat.shouldApplySharedChunkPacketMixin();
        }
        if (mixinClassName.endsWith(".RecipeManagerMixin")) {
            return compat.shouldApplyRecipeCacheMixin();
        }
        if (mixinClassName.endsWith(".ItemEntityMixin") || mixinClassName.endsWith(".ExperienceOrbMixin")) {
            return experimental("MergeThrottle") && compat.shouldApplyItemXpMergeMixin();
        }
        if (mixinClassName.endsWith(".BrainMixin")) {
            return experimental("ReducedAi") && compat.shouldApplyVillagerBrainMixin();
        }
        if (mixinClassName.endsWith(".PlayerDataStorageMixin")
            || mixinClassName.endsWith(".ServerLoginPacketListenerMixin")) {
            return compat.shouldApplyAsyncPlayerDataMixin();
        }
        if (mixinClassName.endsWith(".MobAiLodMixin")) {
            return experimental("ReducedAi") && compat.shouldApplyMobAiLodMixin();
        }
        if (mixinClassName.endsWith(".ServerLevelMixin")
            || mixinClassName.endsWith(".PersistentEntitySectionManagerAccessor")) {
            return compat.shouldApplyServerLevelMixin();
        }
        if (mixinClassName.endsWith(".EntityTickListMixin")
            || mixinClassName.endsWith(".SheepAccessor")) {
            return compat.shouldEnableParallelEntityEngine();
        }
        if (mixinClassName.endsWith(".EntitySectionStorageMixin")
            || mixinClassName.endsWith(".PersistentEntitySectionManagerMixin")) {
            return compat.shouldApplyEntitySectionStorageMixin();
        }
        if (mixinClassName.endsWith(".EntitySectionStorageFastQueryMixin")) {
            return compat.shouldApplyStandaloneEntitySectionFastPath();
        }
        if (mixinClassName.endsWith(".EntitySectionStorageLargeBoxMixin")) {
            return compat.shouldApplyEntitySectionStorageMixin()
                && compat.getMatrix().isLithiumOrHariumPresent();
        }
        if (mixinClassName.endsWith(".EntitySectionMixin")) {
            return compat.shouldApplyEntitySectionMixin();
        }
        if (mixinClassName.endsWith(".ServerLevelHardColliderMixin")) {
            return compat.shouldApplyHardColliderFastPathMixin();
        }
        if (mixinClassName.endsWith(".SectionStorageMixin")) {
            return compat.shouldApplySectionStorageMixin();
        }
        if (mixinClassName.endsWith(".SectionStorageInvoker")
            || mixinClassName.endsWith(".PoiSectionAccessor")
            || mixinClassName.endsWith(".PoiManagerFastMixin")) {
            return compat.shouldApplySectionStorageMixin()
                && !compat.getMatrix().isLithiumOrHariumPresent();
        }
        if (mixinClassName.endsWith(".LevelProfilerAndRandomMixin")) {
            return compat.shouldApplyLevelConcurrencyMixin();
        }
        if (mixinClassName.endsWith(".LegacyRandomSourceMixin")) {
            return compat.shouldApplyLegacyRandomSourceMixin();
        }
        if (mixinClassName.endsWith(".ClientEntityRenderMixin")) {
            return compat.shouldApplyClientEntityOcclusionMixin();
        }
        if (mixinClassName.endsWith(".ClientBlockEntityRenderMixin")) {
            return compat.shouldApplyClientBlockEntityOcclusionMixin();
        }
        if (mixinClassName.endsWith(".ClientParticleRenderMixin")) {
            return compat.shouldApplyClientParticleFastMixin();
        }
        if (mixinClassName.endsWith(".ClientBlockFaceCullMixin")) {
            return compat.shouldApplyClientBlockFaceOcclusionMixin();
        }
        if (mixinClassName.endsWith(".ClientMinecraftFrameMixin")
            || mixinClassName.endsWith(".ClientLevelOpacityMixin")) {
            return compat.shouldApplyClientFramePacingMixin();
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
