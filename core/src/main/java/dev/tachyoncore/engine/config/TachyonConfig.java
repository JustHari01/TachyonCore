package dev.tachyoncore.engine.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Properties;

/**
 * Runtime-hot-reloadable configuration for TachyonCore.
 * Persists cleanly to config/tachyoncore.properties with three curated profiles:
 * ULTRA, BALANCED, and VANILLA_STRICT.
 */
public final class TachyonConfig {
    public enum Profile {
        ULTRA,
        BALANCED,
        VANILLA_STRICT
    }

    private static final TachyonConfig INSTANCE = new TachyonConfig();

    public volatile Profile profile = Profile.ULTRA;
    public volatile boolean parallelEntitiesEnabled = true;
    public volatile int parallelEntityThreshold = 24;
    public volatile boolean workerChunkCacheEnabled = true;
    public volatile boolean predictiveChunkPrefetchEnabled = true;
    public volatile boolean chunkStageBoosterEnabled = true;
    public volatile boolean parallelWorldgenStagesEnabled = !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
    public volatile boolean regionWriteDedupEnabled = true;
    public volatile boolean vectorizedNoiseEnabled = !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
    public volatile boolean fastPathNodeCacheEnabled = true;
    public volatile boolean temporalAiLodEnabled = true;
    public volatile boolean fastVarIntEnabled = true;
    public volatile boolean entityTrackerFastPathEnabled = true;
    public volatile boolean collisionEarlyOutEnabled = true;
    public volatile int maxCrammingCollisions = 24;
    public volatile int regionCacheBudgetMb = 64;
    public volatile double targetMspt = 32.0;
    public volatile int explicitWorkerThreads = 0; // 0 = auto topology-aware

    // TachyonCore v2.0.0 Omega Standalone & Mass-Multiplayer flags
    public volatile boolean playerSpatialTrackerEnabled = true;
    public volatile boolean sharedChunkPacketCacheEnabled = true;
    public volatile boolean zeroCopyNettyCompressionEnabled = true;
    public volatile boolean asyncPlayerDataPrefetchEnabled = true;
    public volatile int maxLoginsPerTick = 16;
    public volatile boolean fastHopperEnabled = true;
    public volatile boolean fastExplosionCacheEnabled = true;
    public volatile boolean fastRecipeCacheEnabled = true;
    public volatile boolean fastGoalBitmaskEnabled = true;
    public volatile boolean villagerSensorCoalescingEnabled = true;
    public volatile boolean itemXpMergeThrottleEnabled = true;
    public volatile int incrementalAutosaveMaxChunksPerTick = 24;

    private volatile Path configPath = Paths.get("config", "tachyoncore.properties");

    private TachyonConfig() {
        if (Boolean.getBoolean("tachyon.selftest")) {
            this.parallelEntityThreshold = 1;
        }
    }

    public static TachyonConfig get() {
        return INSTANCE;
    }

    public synchronized void loadOrCreate(Path path) {
        this.configPath = path;
        Properties props = new Properties();
        if (Files.exists(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                props.load(in);
                applyProperties(props);
            } catch (IOException ignored) {
                // Keep defaults on malformed file
            }
        } else {
            save();
        }
        if (Boolean.getBoolean("tachyon.selftest")) {
            this.parallelEntityThreshold = 1;
        }
    }

    public synchronized void applyProfile(Profile newProfile) {
        this.profile = newProfile;
        switch (newProfile) {
            case ULTRA -> {
                parallelEntitiesEnabled = true;
                parallelEntityThreshold = Boolean.getBoolean("tachyon.selftest") ? 1 : 20;
                workerChunkCacheEnabled = true;
                predictiveChunkPrefetchEnabled = true;
                chunkStageBoosterEnabled = true;
                parallelWorldgenStagesEnabled = !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
                regionWriteDedupEnabled = true;
                vectorizedNoiseEnabled = !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
                fastPathNodeCacheEnabled = true;
                temporalAiLodEnabled = true;
                fastVarIntEnabled = true;
                entityTrackerFastPathEnabled = true;
                collisionEarlyOutEnabled = true;
                maxCrammingCollisions = 24;
                targetMspt = 30.0;
                playerSpatialTrackerEnabled = true;
                sharedChunkPacketCacheEnabled = true;
                zeroCopyNettyCompressionEnabled = true;
                asyncPlayerDataPrefetchEnabled = true;
                maxLoginsPerTick = 16;
                fastHopperEnabled = true;
                fastExplosionCacheEnabled = true;
                fastRecipeCacheEnabled = true;
                fastGoalBitmaskEnabled = true;
                villagerSensorCoalescingEnabled = true;
                itemXpMergeThrottleEnabled = true;
                incrementalAutosaveMaxChunksPerTick = 24;
            }
            case BALANCED -> {
                parallelEntitiesEnabled = true;
                parallelEntityThreshold = Boolean.getBoolean("tachyon.selftest") ? 1 : 40;
                workerChunkCacheEnabled = true;
                predictiveChunkPrefetchEnabled = true;
                chunkStageBoosterEnabled = true;
                parallelWorldgenStagesEnabled = !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
                regionWriteDedupEnabled = true;
                vectorizedNoiseEnabled = !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
                fastPathNodeCacheEnabled = true;
                temporalAiLodEnabled = false;
                fastVarIntEnabled = true;
                entityTrackerFastPathEnabled = true;
                collisionEarlyOutEnabled = true;
                maxCrammingCollisions = 24;
                targetMspt = 35.0;
                playerSpatialTrackerEnabled = true;
                sharedChunkPacketCacheEnabled = true;
                zeroCopyNettyCompressionEnabled = true;
                asyncPlayerDataPrefetchEnabled = true;
                maxLoginsPerTick = 16;
                fastHopperEnabled = true;
                fastExplosionCacheEnabled = true;
                fastRecipeCacheEnabled = true;
                fastGoalBitmaskEnabled = true;
                villagerSensorCoalescingEnabled = true;
                itemXpMergeThrottleEnabled = true;
                incrementalAutosaveMaxChunksPerTick = 24;
            }
            case VANILLA_STRICT -> {
                parallelEntitiesEnabled = false;
                parallelEntityThreshold = 64;
                workerChunkCacheEnabled = true;
                predictiveChunkPrefetchEnabled = true;
                chunkStageBoosterEnabled = true;
                parallelWorldgenStagesEnabled = false;
                regionWriteDedupEnabled = true;
                vectorizedNoiseEnabled = !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
                fastPathNodeCacheEnabled = true;
                temporalAiLodEnabled = false;
                fastVarIntEnabled = true;
                entityTrackerFastPathEnabled = false;
                collisionEarlyOutEnabled = false;
                maxCrammingCollisions = 24;
                targetMspt = 40.0;
                playerSpatialTrackerEnabled = true;
                sharedChunkPacketCacheEnabled = true;
                zeroCopyNettyCompressionEnabled = true;
                asyncPlayerDataPrefetchEnabled = true;
                maxLoginsPerTick = 16;
                fastHopperEnabled = true;
                fastExplosionCacheEnabled = true;
                fastRecipeCacheEnabled = true;
                fastGoalBitmaskEnabled = true;
                villagerSensorCoalescingEnabled = false;
                itemXpMergeThrottleEnabled = false;
                incrementalAutosaveMaxChunksPerTick = 24;
            }
        }
        save();
    }

    private void applyProperties(Properties p) {
        String profStr = p.getProperty("profile", "ULTRA").trim().toUpperCase(Locale.ROOT);
        try {
            this.profile = Profile.valueOf(profStr);
        } catch (IllegalArgumentException ignored) {
            this.profile = Profile.ULTRA;
        }
        parallelEntitiesEnabled = parseBool(p, "parallelEntitiesEnabled", parallelEntitiesEnabled);
        parallelEntityThreshold = parseInt(p, "parallelEntityThreshold", parallelEntityThreshold, 1, 2048);
        workerChunkCacheEnabled = parseBool(p, "workerChunkCacheEnabled", workerChunkCacheEnabled);
        predictiveChunkPrefetchEnabled = parseBool(p, "predictiveChunkPrefetchEnabled", predictiveChunkPrefetchEnabled);
        chunkStageBoosterEnabled = parseBool(p, "chunkStageBoosterEnabled", chunkStageBoosterEnabled);
        parallelWorldgenStagesEnabled = parseBool(p, "parallelWorldgenStagesEnabled", parallelWorldgenStagesEnabled)
            && !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
        regionWriteDedupEnabled = parseBool(p, "regionWriteDedupEnabled", regionWriteDedupEnabled);
        vectorizedNoiseEnabled = parseBool(p, "vectorizedNoiseEnabled", vectorizedNoiseEnabled)
            && !Boolean.getBoolean("tachyon.forceVanillaWorldgen");
        fastPathNodeCacheEnabled = parseBool(p, "fastPathNodeCacheEnabled", fastPathNodeCacheEnabled);
        temporalAiLodEnabled = parseBool(p, "temporalAiLodEnabled", temporalAiLodEnabled);
        fastVarIntEnabled = parseBool(p, "fastVarIntEnabled", fastVarIntEnabled);
        entityTrackerFastPathEnabled = parseBool(p, "entityTrackerFastPathEnabled", entityTrackerFastPathEnabled);
        collisionEarlyOutEnabled = parseBool(p, "collisionEarlyOutEnabled", collisionEarlyOutEnabled);
        maxCrammingCollisions = parseInt(p, "maxCrammingCollisions", maxCrammingCollisions, 4, 256);
        regionCacheBudgetMb = parseInt(p, "regionCacheBudgetMb", regionCacheBudgetMb, 8, 1024);
        explicitWorkerThreads = parseInt(p, "explicitWorkerThreads", explicitWorkerThreads, 0, 128);
        playerSpatialTrackerEnabled = parseBool(p, "playerSpatialTrackerEnabled", playerSpatialTrackerEnabled);
        sharedChunkPacketCacheEnabled = parseBool(p, "sharedChunkPacketCacheEnabled", sharedChunkPacketCacheEnabled);
        zeroCopyNettyCompressionEnabled = parseBool(p, "zeroCopyNettyCompressionEnabled", zeroCopyNettyCompressionEnabled);
        asyncPlayerDataPrefetchEnabled = parseBool(p, "asyncPlayerDataPrefetchEnabled", asyncPlayerDataPrefetchEnabled);
        maxLoginsPerTick = parseInt(p, "maxLoginsPerTick", maxLoginsPerTick, 1, 256);
        fastHopperEnabled = parseBool(p, "fastHopperEnabled", fastHopperEnabled);
        fastExplosionCacheEnabled = parseBool(p, "fastExplosionCacheEnabled", fastExplosionCacheEnabled);
        fastRecipeCacheEnabled = parseBool(p, "fastRecipeCacheEnabled", fastRecipeCacheEnabled);
        fastGoalBitmaskEnabled = parseBool(p, "fastGoalBitmaskEnabled", fastGoalBitmaskEnabled);
        villagerSensorCoalescingEnabled = parseBool(p, "villagerSensorCoalescingEnabled", villagerSensorCoalescingEnabled);
        itemXpMergeThrottleEnabled = parseBool(p, "itemXpMergeThrottleEnabled", itemXpMergeThrottleEnabled);
        incrementalAutosaveMaxChunksPerTick = parseInt(p, "incrementalAutosaveMaxChunksPerTick", incrementalAutosaveMaxChunksPerTick, 4, 512);
    }

    public synchronized void save() {
        Properties p = new Properties();
        p.setProperty("profile", profile.name());
        p.setProperty("parallelEntitiesEnabled", String.valueOf(parallelEntitiesEnabled));
        p.setProperty("parallelEntityThreshold", String.valueOf(parallelEntityThreshold));
        p.setProperty("workerChunkCacheEnabled", String.valueOf(workerChunkCacheEnabled));
        p.setProperty("predictiveChunkPrefetchEnabled", String.valueOf(predictiveChunkPrefetchEnabled));
        p.setProperty("chunkStageBoosterEnabled", String.valueOf(chunkStageBoosterEnabled));
        p.setProperty("parallelWorldgenStagesEnabled", String.valueOf(parallelWorldgenStagesEnabled));
        p.setProperty("regionWriteDedupEnabled", String.valueOf(regionWriteDedupEnabled));
        p.setProperty("vectorizedNoiseEnabled", String.valueOf(vectorizedNoiseEnabled));
        p.setProperty("fastPathNodeCacheEnabled", String.valueOf(fastPathNodeCacheEnabled));
        p.setProperty("temporalAiLodEnabled", String.valueOf(temporalAiLodEnabled));
        p.setProperty("fastVarIntEnabled", String.valueOf(fastVarIntEnabled));
        p.setProperty("entityTrackerFastPathEnabled", String.valueOf(entityTrackerFastPathEnabled));
        p.setProperty("collisionEarlyOutEnabled", String.valueOf(collisionEarlyOutEnabled));
        p.setProperty("maxCrammingCollisions", String.valueOf(maxCrammingCollisions));
        p.setProperty("regionCacheBudgetMb", String.valueOf(regionCacheBudgetMb));
        p.setProperty("explicitWorkerThreads", String.valueOf(explicitWorkerThreads));
        p.setProperty("playerSpatialTrackerEnabled", String.valueOf(playerSpatialTrackerEnabled));
        p.setProperty("sharedChunkPacketCacheEnabled", String.valueOf(sharedChunkPacketCacheEnabled));
        p.setProperty("zeroCopyNettyCompressionEnabled", String.valueOf(zeroCopyNettyCompressionEnabled));
        p.setProperty("asyncPlayerDataPrefetchEnabled", String.valueOf(asyncPlayerDataPrefetchEnabled));
        p.setProperty("maxLoginsPerTick", String.valueOf(maxLoginsPerTick));
        p.setProperty("fastHopperEnabled", String.valueOf(fastHopperEnabled));
        p.setProperty("fastExplosionCacheEnabled", String.valueOf(fastExplosionCacheEnabled));
        p.setProperty("fastRecipeCacheEnabled", String.valueOf(fastRecipeCacheEnabled));
        p.setProperty("fastGoalBitmaskEnabled", String.valueOf(fastGoalBitmaskEnabled));
        p.setProperty("villagerSensorCoalescingEnabled", String.valueOf(villagerSensorCoalescingEnabled));
        p.setProperty("itemXpMergeThrottleEnabled", String.valueOf(itemXpMergeThrottleEnabled));
        p.setProperty("incrementalAutosaveMaxChunksPerTick", String.valueOf(incrementalAutosaveMaxChunksPerTick));
        try {
            if (configPath.getParent() != null) {
                Files.createDirectories(configPath.getParent());
            }
            try (OutputStream out = Files.newOutputStream(configPath)) {
                p.store(out, "TachyonCore Quantum Multi-Core & SIMD Acceleration Config");
            }
        } catch (IOException ignored) {
            // Non-fatal in read-only environments
        }
    }

    private static boolean parseBool(Properties p, String key, boolean def) {
        String v = p.getProperty(key);
        return v == null ? def : Boolean.parseBoolean(v.trim());
    }

    private static int parseInt(Properties p, String key, int def, int min, int max) {
        String v = p.getProperty(key);
        if (v == null) return def;
        try {
            int n = Integer.parseInt(v.trim());
            return Math.max(min, Math.min(max, n));
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
