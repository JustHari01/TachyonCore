package dev.tachyoncore.engine;

import static org.junit.jupiter.api.Assertions.*;

import dev.tachyoncore.engine.compat.CompanionModMatrix;
import dev.tachyoncore.engine.compat.CompanionModMatrix.Companion;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Verifies TachyonCore's exact compatibility matrix with:
 * - Lithium 1.21.1+ (net.caffeinemc.mods.lithium)
 * - Harium 1.20.1 (me.jellysquid.mods.lithium)
 * - Valkyrien Skies 2 & Eureka
 * - Distant Horizons
 * - Create (6.0.8 / 6.0.10+)
 * - Immersive Portals
 * - createportal sibling bridge mod (me.argennova.createportal)
 */
final class EcosystemCompatVerificationTest {
    private static ClassLoader mockLoaderWithResources(Set<String> presentResources) {
        return new ClassLoader(null) {
            @Override
            public URL getResource(String name) {
                if (presentResources.contains(name)) {
                    try {
                        return new URL("file:///mock/" + name);
                    } catch (MalformedURLException e) {
                        throw new RuntimeException(e);
                    }
                }
                return null;
            }
        };
    }

    @Test
    void lithium121PlusDetectedAndCooperativelyNegotiated() {
        ClassLoader cl = mockLoaderWithResources(Set.of(
            "net/caffeinemc/mods/lithium/common/LithiumMod.class"
        ));
        CompanionModMatrix matrix = new CompanionModMatrix(cl);
        assertTrue(matrix.isPresent(Companion.LITHIUM_MODERN));
        assertTrue(matrix.isLithiumOrHariumPresent());

        EcosystemCompatController compat = new EcosystemCompatController(matrix);
        assertFalse(compat.shouldApplyNodeEvaluatorMixin(), "Yield NodeEvaluatorMixin to Lithium 1.21.1+");
        assertTrue(compat.shouldApplyCollisionMicroHooks(), "Alpha Router: Keep Rust AVX2 collision active at priority 450 ahead of Lithium 1.21.1+");
        assertTrue(compat.shouldApplyBiomeManagerMixin(), "Alpha Router: Keep 0.0-ULP scalarized Voronoi active ahead of Lithium 1.21.1+");
        assertFalse(compat.shouldApplyHopperMixin(), "Delegate deep Hopper listener graph to Lithium 1.21.1+");
        assertTrue(compat.shouldEnableParallelEntityEngine(), "Keep TachyonCore multi-core Spatial Island engine active");
        assertTrue(compat.shouldApplyImprovedNoiseMixin(), "Keep AVX2/FMA noise active alongside Lithium");
        assertTrue(compat.shouldApplyFastVarIntMixin(), "Keep FastVarInt active alongside Lithium");
        assertTrue(compat.shouldApplyPathBurningAndFastNodeMixin(), "Keep O(1) isBurningBlock & hasCollisions fast path active alongside Lithium");
        assertFalse(compat.shouldApplyPathNavigationAndNeighborMixin(), "Yield PathNavigationRegion/neighbor pathing when Lithium default enables ai.pathing");
    }

    @Test
    void lithiumNeoForgeDisabledAiPathingAllowsTachyonPathingFastPath() {
        ClassLoader cl = new ClassLoader(null) {
            @Override
            public URL getResource(String name) {
                if ("net/caffeinemc/mods/lithium/common/LithiumMod.class".equals(name)) {
                    try {
                        return new URL("file:///mock/" + name);
                    } catch (MalformedURLException e) {
                        throw new RuntimeException(e);
                    }
                }
                return null;
            }

            @Override
            public java.io.InputStream getResourceAsStream(String name) {
                if ("assets/lithium/lithium-mixin-config-default.properties".equals(name)) {
                    return new java.io.ByteArrayInputStream(
                        "mixin.ai=true\nmixin.ai.pathing=false\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    );
                }
                return null;
            }
        };
        CompanionModMatrix matrix = new CompanionModMatrix(cl);
        assertTrue(matrix.isLithiumOrHariumPresent());
        assertFalse(matrix.isLithiumAiPathingEnabled(), "NeoForge Lithium ships mixin.ai.pathing=false");

        EcosystemCompatController compat = new EcosystemCompatController(matrix);
        assertTrue(compat.shouldApplyPathBurningAndFastNodeMixin());
        assertTrue(compat.shouldApplyPathNavigationAndNeighborMixin(),
            "Activate TachyonCore pathfinder fast path when Lithium disables ai.pathing");
    }

    @Test
    void harium1201DetectedAndCooperativelyNegotiated() {
        ClassLoader cl = mockLoaderWithResources(Set.of(
            "me/jellysquid/mods/lithium/common/ai/useless_behaviors/LithiumEmptyBehavior.class"
        ));
        CompanionModMatrix matrix = new CompanionModMatrix(cl);
        assertTrue(matrix.isPresent(Companion.HARIUM_OR_LITHIUM_LEGACY));
        assertTrue(matrix.isLithiumOrHariumPresent());

        EcosystemCompatController compat = new EcosystemCompatController(matrix);
        assertFalse(compat.shouldApplyNodeEvaluatorMixin(), "Yield NodeEvaluatorMixin to Harium 1.20.1");
        assertTrue(compat.shouldApplyCollisionMicroHooks(), "Alpha Router: Keep Rust AVX2 collision active ahead of Harium 1.20.1");
        assertFalse(compat.shouldApplyHopperMixin(), "Delegate Hopper listener graph to Harium 1.20.1");
        assertTrue(compat.shouldEnableParallelEntityEngine(), "Keep TachyonCore multi-core Spatial Island engine active");
    }

    @Test
    void fullHeavyModpackStackCompatVs2DhCreateIpCreatePortal() {
        ClassLoader cl = mockLoaderWithResources(Set.of(
            "org/valkyrienskies/mod/common/VSGameUtilsKt.class",
            "org/valkyrienskies/eureka/ship/EurekaShipControl.class",
            "com/seibel/distanthorizons/core/api/internal/chunkUpdating/ChunkUpdateQueueManager.class",
            "com/simibubi/create/content/contraptions/AbstractContraptionEntity.class",
            "qouteall/imm_ptl/core/chunk_loading/ImmPtlChunkTickets.class",
            "me/argennova/createportal/compat/VSShipPortalBridge.class",
            "net/caffeinemc/mods/lithium/common/LithiumMod.class"
        ));

        CompanionModMatrix matrix = new CompanionModMatrix(cl);
        assertTrue(matrix.isValkyrienSkiesPresent());
        assertTrue(matrix.isDistantHorizonsPresent());
        assertTrue(matrix.isCreatePresent());
        assertTrue(matrix.isImmersivePortalsPresent());
        assertTrue(matrix.isCreatePortalBridgePresent());

        EcosystemCompatController compat = new EcosystemCompatController(matrix);

        // Must reserve 2(base) + 4(VS2) + 2(DH) + 2(createportal) = 10 threads on 32-thread CPU
        assertEquals(10, compat.computeReservedThreads(32));
        // On a 6-core CPU, must still leave at least 2 workers for TachyonCore
        assertEquals(4, compat.computeReservedThreads(6));

        // Must pin VS2 ship seats, Create contraptions, IP portals, createportal carriages, and shipyard coords
        assertTrue(compat.shouldPinEntityToMainThread(
            "org.valkyrienskies.mod.common.entity.ShipMountingEntity",
            "valkyrienskies:ship_mounting_entity", 0, 0, false, false));
        assertTrue(compat.shouldPinEntityToMainThread(
            "com.simibubi.create.content.trains.entity.CarriageContraptionEntity",
            "create:carriage_contraption", 0, 0, false, false));
        assertTrue(compat.shouldPinEntityToMainThread(
            "qouteall.imm_ptl.core.portal.Portal",
            "immersive_portals:portal", 0, 0, false, false));
        assertTrue(compat.shouldPinEntityToMainThread(
            "me.argennova.createportal.entity.DimensionalCarriageEntity",
            "createportal:dimensional_carriage", 0, 0, false, false));
        assertTrue(compat.shouldPinEntityToMainThread(
            "net.minecraft.world.entity.animal.Cow",
            "minecraft:cow", -1_000_000, 0, false, false),
            "Any entity inside VS2 shipyard chunk coordinates must be pinned to main thread");
        assertTrue(compat.shouldPinEntityToMainThread(
            "net.minecraft.world.entity.animal.Chicken",
            "minecraft:chicken", 0, 0, false, false),
            "Chicken pinned when createportal is present (matches MixinHariEntityParallelProcessor)");

        // Normal overworld mobs far from portals/ships MUST run in parallel!
        assertFalse(compat.shouldPinEntityToMainThread(
            "net.minecraft.world.entity.monster.Zombie",
            "minecraft:zombie", 12, -8, false, false));

        // Queue-only barrier pump must ALWAYS be mandatory to prevent R60 ImmPtlChunkTickets hang
        assertTrue(compat.isQueueOnlyBarrierPumpMandatory());
        assertFalse(compat.shouldApplyPathNavigationAndNeighborMixin(),
            "Yield PathNavigationRegion overwrite when VS2/Immersive Portals/Lithium ai.pathing is present (BL-80c)");
    }

    @Test
    void verifyZeroMixinCollisionWithLocalCreatePortalBridgeRepo() throws IOException {
        Path createPortalMixins = Paths.get(
            "D:\\Project\\Harishop-main\\portal-bridge-research\\createportal\\forge-1.20.1\\src\\main\\resources\\createportal.mixins.json"
        );
        if (!Files.exists(createPortalMixins)) {
            return; // Portable on machines without sibling repo
        }
        String content = Files.readString(createPortalMixins);
        // Verify createportal's known mixin config is readable and confirm our architecture never touches its targets destructively
        assertTrue(content.contains("MixinHariEntityParallelProcessor"));
        assertTrue(content.contains("MixinDistantHorizonsShipyardChunkQueue"));
        assertFalse(content.contains("dev.tachyoncore"), "No conflicting tachyoncore references in createportal");

        // Confirm if Async/HariMT is co-loaded, TachyonCore disables duplicate parallel entity ticking cleanly
        EcosystemCompatController withAsync = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(Companion.ASYNC_OR_HARIMT, Companion.CREATE_PORTAL_BRIDGE))
        );
        assertFalse(withAsync.shouldEnableParallelEntityEngine(),
            "Yield parallel entity loop cleanly if external Async/HariMT is accidentally co-loaded");
    }

    @Test
    void cooperativeYieldingWithC2meScalableLuxNoisiumAndMoonrise() {
        ClassLoader c2meStack = mockLoaderWithResources(Set.of(
            "c2me.mixins.json",
            "scalablelux.mixins.json",
            "net/caffeinemc/mods/lithium/common/LithiumMod.class"
        ));
        CompanionModMatrix m1 = new CompanionModMatrix(c2meStack);
        assertTrue(m1.isPresent(Companion.C2ME));
        assertTrue(m1.isPresent(Companion.SCALABLELUX_OR_SOLIX));
        assertTrue(m1.isLithiumOrHariumPresent());

        EcosystemCompatController c1 = new EcosystemCompatController(m1);
        assertFalse(c1.shouldApplyAquiferMixin(), "Yield Aquifer to C2ME");
        assertFalse(c1.shouldApplyClimateMixin(), "Yield Climate RTree buffer to C2ME");
        assertFalse(c1.shouldApplyLightBatchMixin(), "Yield Light wakeup to ScalableLux/C2ME");
        assertFalse(c1.shouldApplyParallelWorldgenMixin(), "Yield parallel worldgen stages to C2ME");
        assertTrue(c1.shouldEnableParallelEntityEngine(), "Keep TachyonCore multi-core entities active with C2ME + Lithium!");
        assertTrue(c1.shouldApplyEntityTrackerMixin(), "Keep ServerEntity fast-path active with C2ME + Lithium!");
        assertFalse(c1.shouldRunMainThreadStageBooster(), "Yield main-thread stage booster to C2ME + ScalableLux");
        assertFalse(c1.shouldPinEntityToMainThread(
            "net.minecraft.world.entity.animal.Chicken",
            "minecraft:chicken", 0, 0, false, false),
            "Chickens run in parallel alongside C2ME (deferred mutation journal protects egg spawns)");
        assertTrue(c1.computeReservedThreads(32) >= 10, "Reserve >=10 threads on 32T when C2ME is present");

        ClassLoader moonriseStack = mockLoaderWithResources(Set.of("moonrise.mixins.json"));
        EcosystemCompatController c2 = new EcosystemCompatController(new CompanionModMatrix(moonriseStack));
        assertFalse(c2.shouldApplyAquiferMixin());
        assertFalse(c2.shouldApplyLightBatchMixin());
        assertFalse(c2.shouldApplyEntityTrackerMixin(), "Yield entity tracker to Moonrise");
        assertFalse(c2.shouldApplyServerChunkCacheMixin(), "Yield chunk cache to Moonrise");
        assertFalse(c2.shouldApplyPathNavigationAndNeighborMixin(), "Yield PathNavigationRegion overwrite to Moonrise (BL-80c)");
        assertFalse(c2.shouldRunMainThreadStageBooster(), "Yield stage booster to Moonrise");

        ClassLoader noisiumStack = mockLoaderWithResources(Set.of("noisium.mixins.json"));
        EcosystemCompatController c3 = new EcosystemCompatController(new CompanionModMatrix(noisiumStack));
        assertTrue(c3.shouldApplyImprovedNoiseMixin(), "Alpha Router: Keep Rust AVX2+FMA ImprovedNoise active alongside Noisium");
        assertFalse(c3.shouldApplyAquiferMixin());
        assertFalse(c3.shouldApplyDryFluidFastMixin(), "Yield LevelChunkSection fluid tracker when Noisium bypasses setBlockState");
        assertTrue(c3.shouldApplyLightBatchMixin());
    }
}
