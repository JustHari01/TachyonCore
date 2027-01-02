package dev.tachyoncore.engine.compat;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Classload-safe companion mod detector designed explicitly for IMixinConfigPlugin bootstrap.
 * NEVER calls Class.forName on target mods — probes exclusively via ClassLoader.getResource(...)
 * so Minecraft & third-party classes are never loaded prematurely before Mixin transforms apply.
 */
public final class CompanionModMatrix {
    public enum Companion {
        // Performance mods (1.20.1 & 1.21.1+)
        LITHIUM_MODERN("lithium-1.21+",
            "net/caffeinemc/mods/lithium/common/LithiumMod.class",
            "net/caffeinemc/mods/lithium/mixin/LithiumMixinPlugin.class",
            "lithium.mixins.json"),
        HARIUM_OR_LITHIUM_LEGACY("harium/radium/lithium-1.20.1",
            "me/jellysquid/mods/lithium/common/LithiumMod.class",
            "me/jellysquid/mods/lithium/common/ai/useless_behaviors/LithiumEmptyBehavior.class",
            "me/jellysquid/mods/lithium/mixin/LithiumMixinPlugin.class",
            "me/jellysquid/mods/lithium/common/RadiumMod.class",
            "me/jellysquid/mods/lithium/mixin/RadiumMixinPlugin.class",
            "com/abdelaziz/canary/common/CanaryMod.class",
            "harium.mixins.json",
            "radium.mixins.json",
            "canary.mixins.json"),
        MOONRISE("moonrise",
            "ca/spottedleaf/moonrise/common/PlatformHooks.class",
            "ca/spottedleaf/moonrise/patches/chunk_system/scheduling/ChunkTaskScheduler.class",
            "moonrise.mixins.json"),
        C2ME("c2me",
            "com/ishland/c2me/base/common/util/CFUtil.class",
            "com/ishland/c2me/C2MEMod.class",
            "c2me.mixins.json"),
        ASYNC_OR_HARIMT("async/harimt",
            "com/axalotl/async/common/ParallelProcessor.class",
            "async.mixins.json",
            "com/hari/harimt/HariMT.class",
            "harimt.mixins.json",
            "harientity.mixins.json"),
        NOISIUM("noisium",
            "io/github/steveplays28/noisium/Noisium.class",
            "noisium.mixins.json"),
        KRYPTON("krypton",
            "me/steinborn/krypton/mod/Krypton.class"),
        FERRITECORE("ferritecore",
            "malte0811/ferritecore/FerriteCore.class"),
        MODERNFIX("modernfix",
            "org/embeddedt/modernfix/ModernFix.class"),
        VMP("vmp",
            "com/ishland/vmp/mixins/VMPMixinPlugin.class",
            "com/ishland/vmp/common/VMPMod.class"),
        SCALABLELUX_OR_SOLIX("scalablelux/solix",
            "com/ishland/scalablelux/common/ScalableLuxEntrypoint.class",
            "scalablelux.mixins.json",
            "ca/spottedleaf/moonrise/patches/starlight/light/StarLightInterface.class",
            "ca/spottedleaf/starlight/common/util/SaveUtil.class",
            "starlight.mixins.json"),
        SODIUM_OR_EMBEDDIUM("sodium/embeddium",
            "net/caffeinemc/mods/sodium/client/SodiumClientMod.class",
            "me/jellysquid/mods/sodium/client/SodiumClientMod.class",
            "org/embeddedt/embeddium/impl/Embeddium.class"),
        ADRENALINE("adrenaline",
            "me/flyinmyeye/adrenaline/Adrenaline.class",
            "com/flyinmyeye/adrenaline/Adrenaline.class",
            "adrenaline.mixins.json"),
        ENTITY_CULLING("entityculling",
            "dev/tr7zw/entityculling/EntityCullingModBase.class",
            "entityculling.mixins.json"),
        MORE_CULLING("moreculling",
            "ca/fxco/moreculling/MoreCulling.class",
            "moreculling.mixins.json"),
        IMMEDIATELY_FAST("immediatelyfast",
            "net/raphimc/immediatelyfast/ImmediatelyFast.class",
            "immediatelyfast.mixins.json"),
        ASYNC_PARTICLES("asyncparticles",
            "fun/qu_an/minecraft/asyncparticles/AsyncParticles.class",
            "asyncparticles.mixins.json"),
        ACCELERATED_RENDERING("acceleratedrendering",
            "com/github/argon4w/acceleratedrendering/AcceleratedRenderingModEntry.class",
            "acceleratedrendering.mixins.json"),
        IRIS_OR_OCULUS("iris/oculus",
            "net/irisshaders/iris/Iris.class",
            "net/coderbot/iris/Iris.class",
            "mixins.iris.json",
            "mixins.oculus.json"),

        // Major Content, Physics, LOD, Portal & Sibling Bridge Mods
        VALKYRIEN_SKIES("valkyrienskies",
            "org/valkyrienskies/mod/common/VSGameUtilsKt.class",
            "org/valkyrienskies/core/internal/world/VsiPipeline.class",
            "valkyrienskies-common.mixins.json"),
        VS_EUREKA("vs_eureka",
            "org/valkyrienskies/eureka/ship/EurekaShipControl.class",
            "vs_eureka-common.mixins.json"),
        DISTANT_HORIZONS("distanthorizons",
            "com/seibel/distanthorizons/core/api/internal/chunkUpdating/ChunkUpdateQueueManager.class",
            "com/seibel/distanthorizons/api/DhApi.class"),
        CREATE("create",
            "com/simibubi/create/Create.class",
            "com/simibubi/create/content/contraptions/AbstractContraptionEntity.class",
            "create.mixins.json"),
        IMMERSIVE_PORTALS("immersive_portals",
            "qouteall/imm_ptl/core/IPGlobal.class",
            "qouteall/imm_ptl/core/chunk_loading/ImmPtlChunkTickets.class",
            "imm_ptl.mixins.json"),
        CREATE_PORTAL_BRIDGE("createportal",
            "me/argennova/createportal/compat/VSShipPortalBridge.class",
            "me/argennova/createportal/mixin/CreatePortalMixinConfigPlugin.class",
            "createportal.mixins.json");

        private final String displayName;
        private final String[] probeResources;

        Companion(String displayName, String... probeResources) {
            this.displayName = displayName;
            this.probeResources = probeResources;
        }

        public String getDisplayName() {
            return displayName;
        }

        public String[] getProbeResources() {
            return probeResources;
        }
    }

    private static volatile CompanionModMatrix defaultInstance;

    private final EnumSet<Companion> detected;
    private final boolean lithiumAiPathingEnabled;

    public CompanionModMatrix(ClassLoader loader) {
        this(loader, null);
    }

    public CompanionModMatrix(ClassLoader primary, ClassLoader fallback) {
        this.detected = EnumSet.noneOf(Companion.class);
        for (Companion companion : Companion.values()) {
            for (String res : companion.probeResources) {
                boolean found = (primary != null && primary.getResource(res) != null)
                    || (fallback != null && fallback != primary && fallback.getResource(res) != null);
                if (found) {
                    this.detected.add(companion);
                    break;
                }
            }
        }
        this.lithiumAiPathingEnabled = probeLithiumAiPathingEnabled(this.detected, primary, fallback);
    }

    public CompanionModMatrix(Set<Companion> explicitCompanions) {
        this.detected = EnumSet.noneOf(Companion.class);
        this.detected.addAll(explicitCompanions);
        this.lithiumAiPathingEnabled = isLithiumOrHariumPresent();
    }

    private static boolean probeLithiumAiPathingEnabled(
        EnumSet<Companion> detected,
        ClassLoader primary,
        ClassLoader fallback
    ) {
        if (!detected.contains(Companion.LITHIUM_MODERN)
            && !detected.contains(Companion.HARIUM_OR_LITHIUM_LEGACY)) {
            return false;
        }
        Boolean defaultSetting = readBooleanPropertyFromResource(
            primary, fallback, "assets/lithium/lithium-mixin-config-default.properties", "mixin.ai.pathing"
        );
        boolean enabled = (defaultSetting == null) ? true : defaultSetting.booleanValue();
        Boolean userOverride = readBooleanPropertyFromFile(
            Paths.get("config", "lithium.properties"), "mixin.ai.pathing"
        );
        if (userOverride != null) {
            enabled = userOverride.booleanValue();
        }
        return enabled;
    }

    private static Boolean readBooleanPropertyFromResource(
        ClassLoader primary,
        ClassLoader fallback,
        String resource,
        String key
    ) {
        InputStream in = primary != null ? primary.getResourceAsStream(resource) : null;
        if (in == null && fallback != null && fallback != primary) {
            in = fallback.getResourceAsStream(resource);
        }
        if (in == null) {
            return null;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return parseBooleanProperty(reader, key);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Boolean readBooleanPropertyFromFile(Path path, String key) {
        if (!Files.isRegularFile(path)) {
            return null;
        }
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            return parseBooleanProperty(reader, key);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Boolean parseBooleanProperty(BufferedReader reader, String key) throws java.io.IOException {
        Boolean result = null;
        String line;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = trimmed.substring(0, eq).trim();
            if (key.equals(k)) {
                String v = trimmed.substring(eq + 1).trim();
                if ("true".equalsIgnoreCase(v)) {
                    result = Boolean.TRUE;
                } else if ("false".equalsIgnoreCase(v)) {
                    result = Boolean.FALSE;
                }
            }
        }
        return result;
    }

    public static CompanionModMatrix get() {
        CompanionModMatrix inst = defaultInstance;
        if (inst == null) {
            synchronized (CompanionModMatrix.class) {
                inst = defaultInstance;
                if (inst == null) {
                    ClassLoader cl = CompanionModMatrix.class.getClassLoader();
                    ClassLoader ctx = Thread.currentThread().getContextClassLoader();
                    inst = new CompanionModMatrix(cl, ctx);
                    defaultInstance = inst;
                }
            }
        }
        return inst;
    }

    public boolean isPresent(Companion companion) {
        return detected.contains(companion);
    }

    public boolean isLithiumOrHariumPresent() {
        return detected.contains(Companion.LITHIUM_MODERN)
            || detected.contains(Companion.HARIUM_OR_LITHIUM_LEGACY);
    }

    /**
     * Returns true when Lithium/Harium is installed AND its {@code mixin.ai.pathing} subsystem is
     * enabled. On NeoForge 1.21.1 Lithium 0.15.4 ships {@code mixin.ai.pathing=false} by default,
     * allowing TachyonCore's NeoForge-aware pathfinder fast path to activate safely alongside Lithium.
     */
    public boolean isLithiumAiPathingEnabled() {
        return lithiumAiPathingEnabled;
    }

    public boolean isValkyrienSkiesPresent() {
        return detected.contains(Companion.VALKYRIEN_SKIES)
            || detected.contains(Companion.VS_EUREKA);
    }

    public boolean isDistantHorizonsPresent() {
        return detected.contains(Companion.DISTANT_HORIZONS);
    }

    public boolean isCreatePresent() {
        return detected.contains(Companion.CREATE);
    }

    public boolean isImmersivePortalsPresent() {
        return detected.contains(Companion.IMMERSIVE_PORTALS);
    }

    public boolean isCreatePortalBridgePresent() {
        return detected.contains(Companion.CREATE_PORTAL_BRIDGE);
    }

    public boolean isChunkEngineReplaced() {
        return detected.contains(Companion.MOONRISE)
            || detected.contains(Companion.C2ME)
            || detected.contains(Companion.ADRENALINE);
    }

    public boolean isAdrenalinePresent() {
        return detected.contains(Companion.ADRENALINE);
    }

    public boolean isSodiumOrEmbeddiumPresent() {
        return detected.contains(Companion.SODIUM_OR_EMBEDDIUM);
    }

    public boolean isEntityCullingPresent() {
        return detected.contains(Companion.ENTITY_CULLING);
    }

    public boolean isMoreCullingPresent() {
        return detected.contains(Companion.MORE_CULLING);
    }

    public boolean isAsyncParticlesPresent() {
        return detected.contains(Companion.ASYNC_PARTICLES);
    }

    public boolean isIrisOrOculusPresent() {
        return detected.contains(Companion.IRIS_OR_OCULUS);
    }

    public boolean isExternalEntityParallelizerPresent() {
        return detected.contains(Companion.ASYNC_OR_HARIMT);
    }

    public Set<Companion> getDetected() {
        return Collections.unmodifiableSet(detected);
    }

    public String formatSummary() {
        if (detected.isEmpty()) {
            return "No recognized companion mods";
        }
        return detected.stream()
            .map(Companion::getDisplayName)
            .collect(Collectors.joining(", "));
    }
}
