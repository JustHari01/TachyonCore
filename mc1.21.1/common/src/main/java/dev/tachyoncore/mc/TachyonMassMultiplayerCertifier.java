package dev.tachyoncore.mc;

import com.mojang.authlib.GameProfile;
import dev.tachyoncore.engine.compat.CompanionModMatrix;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.nativeaccel.SimdKernel;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.Inflater;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.UnconfiguredPipelineHandler;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;

/**
 * Instrumented 1.21.1 lab: serial post-configuration joins over EmbeddedChannel,
 * scripted positions, protected passive mobs, and isolated subsystem loops.
 * Not an end-to-end login test, a populated public server, or a network capacity test.
 */
public final class TachyonMassMultiplayerCertifier {
    private static final int PLAYER_COUNT = 100;
    private static final int HUB_RADIUS = 4; // 9x9 = 81 broadcast chunks
    private static final int PRELOAD_RADIUS = 5; // 11x11 = 121 chunks preloaded (covers view-distance=4 cleanly)
    private static final int HOTSPOT_WARMUP_TICKS = positiveProperty("tachyon.mmo.warmupTicks", 15, 7200);
    private static final int HOTSPOT_MEASURE_TICKS = positiveProperty("tachyon.mmo.measureTicks", 60, 256);

    private static int stage = 0; // 0=init, 1=hotspot running, 2=done, 3=unscored interactions
    private static final boolean INTERACTIONS = Boolean.getBoolean("tachyon.mmo.interactions");
    private static GameplayCanary gameplay;
    private static java.util.function.Consumer<MinecraftServer> hopperCanary, blastCanary;

    public static void registerHopperCanary(java.util.function.Consumer<MinecraftServer> proof) {
        hopperCanary=java.util.Objects.requireNonNull(proof);
    }

    public static void registerBlastCanary(java.util.function.Consumer<MinecraftServer> proof) {
        blastCanary=java.util.Objects.requireNonNull(proof);
    }
    private static int hotspotStartTick = 0;
    private static final List<ServerPlayer> SIM_PLAYERS = new ArrayList<>(PLAYER_COUNT);
    private static final List<Connection> SIM_CONNECTIONS = new ArrayList<>(PLAYER_COUNT);
    private static final List<EmbeddedChannel> SIM_CHANNELS = new ArrayList<>(PLAYER_COUNT);
    private static final List<Entity> SURROUNDING_ENTITIES = new ArrayList<>(320);
    private static double spawnCenterX = 0.5D;
    private static double spawnCenterY = 80.0D;
    private static double spawnCenterZ = 0.5D;

    // Measured Workload A results
    private static double login100PlayersTotalMs = 0.0;
    private static double hubChunkBroadcast8100Ms = 0.0;
    private static double nettyCompression8100Ms = 0.0;
    private static long compressedTotalBytes = 0L;
    private static int zlibRoundtripSampleCount;
    private static boolean zlibIntegrityVerified = false;
    private static long sharedChunkPacketHits = 0L;
    private static long zeroCopyNettyPackets = 0L;
    private static long memoizedFrames, memoEntries;
    private static int retainedDeflatePayload;
    private static String deflateStreamDigest="";
    private static long asyncPlayerDataHits = 0L;

    // Measured Workload B results
    private static double hotspotAvgMspt = 0.0;
    private static double hotspotP50Mspt = 0.0;
    private static double hotspotP95Mspt = 0.0;
    private static double hotspotP99Mspt = 0.0;
    private static double hotspotTps = 20.0;
    private static long hotspotPlayerSpatialQueries = 0L;

    // Measured Workload C results
    private static double hopper256x80Ms = 0.0;
    private static long hopperEmptySectionSkips = 0L;
    private static double explosion16Ms = 0.0;
    private static int explosionBlocksBlownTotal = 0;
    private static long explosionBlocksHash64 = 0L;
    private static long explosionCacheHits = 0L;
    private static double villagerHall128x80Ms = 0.0;
    private static String villagerWindowStartUtc,villagerWindowEndUtc;
    private static long villagerSensorSkips = 0L;
    private static double itemXpStorm600x40Ms = 0.0;
    private static long itemXpMergeSkips = 0L;
    private static double recipe10000Ms = 0.0;
    private static int recipeMatchedCount = 0;
    private static long recipeHash64 = 0L;
    private static long recipeCacheHits = 0L;

    private static long windowStartNanos;
    private static long windowEndNanos;
    private static String windowStartUtc;
    private static String windowEndUtc;
    private static long[] hotspotTickNanos;
    private static ResourceEdge resourceStart,resourceEnd;

    // Two boundary observations only. Memory at an edge is neither peak nor retained heap.
    private record ResourceEdge(long uptimeMs,long processCpuNs,long gameThreadCpuNs,long allocatedMainBytes,
                                long usedHeapBytes,long usedNioDirectBytes,long gcs,long gcMillis) {
        static ResourceEdge observe() {
            var thread=ManagementFactory.getThreadMXBean();
            long mainCpu=thread.isCurrentThreadCpuTimeSupported() && thread.isThreadCpuTimeEnabled()
                ?thread.getCurrentThreadCpuTime():-1;
            long mainAllocated=thread instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported()
                && sun.isThreadAllocatedMemoryEnabled()?sun.getCurrentThreadAllocatedBytes():-1;
            long procCpu=ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os
                ?os.getProcessCpuTime():-1;
            long direct=-1;
            for(var pool:ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class))
                if(pool.getName().equals("direct")) direct=pool.getMemoryUsed();
            long count=0,time=0;
            for(var gc:ManagementFactory.getGarbageCollectorMXBeans()) {
                long n=gc.getCollectionCount(),ms=gc.getCollectionTime();
                if(n<0 || ms<0) {count=time=-1;break;}
                count+=n; time+=ms;
            }
            return new ResourceEdge(ManagementFactory.getRuntimeMXBean().getUptime(),procCpu,mainCpu,mainAllocated,
                ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),direct,count,time);
        }

        String json() {
            return "{\"uptimeMs\":"+uptimeMs+",\"processCpuNs\":"+processCpuNs+
                ",\"gameThreadCpuNs\":"+gameThreadCpuNs+",\"allocatedMainBytes\":"+allocatedMainBytes+
                ",\"usedHeapBytes\":"+usedHeapBytes+",\"usedNioDirectBytes\":"+usedNioDirectBytes+
                ",\"gcs\":"+gcs+",\"gcMillis\":"+gcMillis+"}";
        }
    }

    private static final java.util.ArrayList<OutboundAudit> OUTBOUND_AUDITS = new java.util.ArrayList<>(100);
    private static java.util.function.Consumer<Connection> configureEmbeddedTransport = ignored -> {};
    private static java.util.function.LongSupplier chunkWatchSent;
    private static java.util.function.BiPredicate<ClientboundLevelChunkWithLightPacket,ClientboundCustomPayloadPacket> auxiliaryLight;
    private static long chunkWatchSentCount;
    private static int acceptedLightPairs;
    private static ServerPlayer expectedPlayer;
    private static LevelChunk expectedChunk;
    private static OutboundAudit expectedAudit;
    private static int orderedSentEvents;
    private static java.util.function.BiConsumer<ServerPlayer,EmbeddedChannel> dispatchCanary;

    public static void registerDispatchCanary(java.util.function.BiConsumer<ServerPlayer,EmbeddedChannel> proof) {
        dispatchCanary=java.util.Objects.requireNonNull(proof);
    }

    public static void checkDispatch(ServerPlayer player,ServerLevel level,LevelChunk chunk) {
        if (expectedAudit==null) return;
        if (player!=expectedPlayer || level!=player.serverLevel() || chunk!=expectedChunk
                || expectedAudit.observedHub!=orderedSentEvents%81+1) {
            throw new IllegalStateException("ChunkWatchEvent.Sent recipient, order, or chunk mismatch");
        }
        orderedSentEvents++;
    }

    public static void registerChunkWatchProbe(java.util.function.LongSupplier counter,
            java.util.function.BiPredicate<ClientboundLevelChunkWithLightPacket,ClientboundCustomPayloadPacket> sidecar) {
        chunkWatchSent=java.util.Objects.requireNonNull(counter);
        auxiliaryLight=java.util.Objects.requireNonNull(sidecar);
    }

    /**
     * Called only by a platform's benchmark entry point, before benchmark worlds start.
     * Models an already configured embedded/admitted client, not network negotiation.
     */
    public static void registerEmbeddedTransportSetup(java.util.function.Consumer<Connection> setup) {
        configureEmbeddedTransport = java.util.Objects.requireNonNull(setup);
    }
    private static int admittedEmbeddedPlayers;
    private static int deliveredHubChunkPackets;
    private static long hotspotCircuitBreakerTrips;
    private static long hubBlockBiomeFingerprint;
    private static String codecInputSha256;
    private static long codecTotalInputBytes;
    private static double admissionIncludingPrefetchMs;
    private static int checkedInventorySlots;
    private static int hotspotMobsBefore;
    private static int hotspotMobsAfter;
    private static final int[] mobStartTicks = new int[320];
    private static int trackedMobTickCount;
    private static int stormTicksExecuted;
    private static int stormStone, stormLogs, stormXp;
    private static int hopperCount, villagerCount;
    private static int actualPlayerTicks, actualPlayerPushPasses, actualPlayerContacts;
    private static int minPlayerContacts = Integer.MAX_VALUE;
    private static long playerContactHash = 0xCBF29CE484222325L;
    private static long playerMotionHash = 0xCBF29CE484222325L;
    private static long partitionHits, partitionMisses;
    private static long[] waveCounters;
    private static int keepAliveAcks, teleportAcks, batchAcks, batchChunks;
    private static int encodedHubChunks;
    private static long encodedHubBytes;
    private static final boolean VERIFY_HUB = Boolean.getBoolean("tachyon.mmo.lightCanary");
    private static long preloadFingerprint, beforeCanaryFingerprint;

    /** Tick count alone is insufficient: ServerPlayer.tick() and doTick() are separate paths. */
    private static final class TrackedPlayer extends ServerPlayer {
        final int index;
        int activeTicks, pushPasses, contacts;
        int acknowledgedTeleports,acknowledgedBatches,naturalBatchChunks=-1;
        long contactHash;

        TrackedPlayer(MinecraftServer server, ServerLevel level, GameProfile profile, int index) {
            super(server,level,profile,ClientInformation.createDefault());
            this.index=index;
        }
        @Override public void doTick() {
            super.doTick();
            activeTicks++;
        }
        @Override protected void pushEntities() {
            super.pushEntities();
            pushPasses++;
        }
        @Override protected void doPush(Entity other) {
            super.doPush(other);
            if (other instanceof TrackedPlayer target) {
                contacts++;
                contactHash=(contactHash ^ (target.index+1))*0x100000001B3L;
            }
        }
        void resetCounters() {
            activeTicks=pushPasses=contacts=0;
            contactHash=0xCBF29CE484222325L;
        }
    }

    private static int checkedHotspotMobs(ServerLevel level) {
        int alive=0;
        for (Entity e : SURROUNDING_ENTITIES) {
            if (e.isAlive() && !e.isRemoved() && level.getEntity(e.getUUID())==e) alive++;
        }
        if (alive!=320) throw new IllegalStateException("Expected 320 protected registered mobs; observed " + alive);
        return alive;
    }

    private static final class OutboundAudit extends ChannelOutboundHandlerAdapter {
        int acceptedLogin;
        int acceptedChunk;
        int observedHub;
        int acceptedLight;
        boolean auditingHub;
        int failed;

        @Override
        public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
            boolean login = message instanceof ClientboundLoginPacket;
            ClientboundLevelChunkWithLightPacket snapshot = message instanceof ClientboundLevelChunkWithLightPacket p ? p : null;
            ClientboundCustomPayloadPacket auxiliary = null;
            if (auditingHub && message instanceof ClientboundBundlePacket bundle) {
                int length=0;
                for (Object nested : bundle.subPackets()) {
                    if (nested instanceof ClientboundLevelChunkWithLightPacket p) {
                        if (snapshot!=null || length!=0) failed++;
                        snapshot=p;
                    } else if (nested instanceof ClientboundCustomPayloadPacket extra) {
                        if (length==1 && snapshot!=null && auxiliaryLight!=null && auxiliaryLight.test(snapshot,extra)) auxiliary=extra;
                    }
                    length++;
                }
                if (snapshot!=null && auxiliaryLight!=null && length!=2) failed++;
            }
            boolean chunk = snapshot!=null;
            boolean matchedLight = auxiliary!=null;
            if (auditingHub && chunk) {
                int index=observedHub++;
                if (snapshot.getX()!=index/9-4 || snapshot.getZ()!=index%9-4 || (auxiliaryLight!=null && !matchedLight)) failed++;
            }
            if (!login && !chunk) {
                ctx.write(message, promise);
                return;
            }
            ChannelPromise tracking = promise.unvoid();
            tracking.addListener(outcome -> {
                if (!outcome.isSuccess()) {
                    failed++;
                } else if (login) {
                    acceptedLogin++;
                } else if (chunk) {
                    acceptedChunk++;
                    if (matchedLight) acceptedLight++;
                }
            });
            ctx.write(message, tracking);
        }
    }

    private TachyonMassMultiplayerCertifier() {}

    private static int positiveProperty(String key, int defaultValue, int max) {
        int value = Integer.parseInt(System.getProperty(key, Integer.toString(defaultValue)));
        if (value < 1 || value > max) {
            throw new IllegalArgumentException(key + " must be in [1, " + max + "]");
        }
        return value;
    }

    public static void onServerTickEnd(MinecraftServer server) {
        if (stage == 2) {
            return;
        }
        if (stage == 3) {
            try {
                if (!gameplay.tick(server)) return;
                stage=2;
                gameplay.cleanup();
                gameplay=null;
                GameplayCanary.requireLab(server);
                hopperCanary.accept(server);
                blastCanary.accept(server);
                writeReportAndHalt(server);
            } catch (Throwable t) {
                stage=2;
                if (gameplay!=null) try { gameplay.cleanup(); } catch(Throwable ex){ t.addSuppressed(ex); }
                System.err.println("[TachyonCore-MMOBench] FATAL during live proof: "+t);
                t.printStackTrace(System.err);
                haltClean(server);
            }
            return;
        }
        int tick = server.getTickCount();
        if (stage == 0 && tick >= 6) {
            stage = 1;
            try {
                runWorkloadAAndPrepareHotspot(server);
                ResourceEdge.observe(); // initialize the management providers outside the window
                hotspotStartTick = server.getTickCount();
            } catch (Throwable t) {
                System.err.println("[TachyonCore-MMOBench] FATAL during setup: " + t);
                t.printStackTrace(System.err);
                stage = 2;
                haltClean(server);
            }
            return;
        }

        if (stage == 1) {
            // Keep all 100 players actively jittering inside the 1.5x1.5 Spawn Hotspot
            // and drain Netty outbound queues so EmbeddedChannels don't accumulate unbounded RAM.
            int elapsed = tick - hotspotStartTick;
            for (int i = 0; i < SIM_PLAYERS.size(); i++) {
                ServerPlayer p = SIM_PLAYERS.get(i);
                if (elapsed>HOTSPOT_WARMUP_TICKS) {
                    var velocity=p.getDeltaMovement();
                    if (!p.isAlive() || !p.isInvulnerable() || !Double.isFinite(velocity.lengthSqr()))
                        throw new IllegalStateException("Invalid protected player's state: "+i);
                    playerMotionHash=(playerMotionHash ^ Math.round(velocity.x*1e6))*0x100000001B3L;
                    playerMotionHash=(playerMotionHash ^ Math.round(velocity.y*1e6))*0x100000001B3L;
                    playerMotionHash=(playerMotionHash ^ Math.round(velocity.z*1e6))*0x100000001B3L;
                }
                // Script identical next-tick input, after recording the post-contact velocity.
                p.setDeltaMovement(0.0D,0.0D,0.0D);
                double angle = ((elapsed + i) & 63) * (Math.PI * 2.0 / 64.0);
                double ox = Math.cos(angle) * 0.65D;
                double oz = Math.sin(angle) * 0.65D;
                p.setPos(spawnCenterX + ox, spawnCenterY, spawnCenterZ + oz);
                p.setYRot((float) ((elapsed * 7 + i * 13) % 360));
                p.setXRot((float) (((elapsed + i) % 40) - 20));
            }
            for (int i = 0; i < SIM_CHANNELS.size(); i++) {
                drainConfiguredClient(SIM_CHANNELS.get(i),SIM_PLAYERS.get(i));
            }

            if (elapsed == HOTSPOT_WARMUP_TICKS) {
                for (ServerPlayer sp : SIM_PLAYERS) {
                    TrackedPlayer p=(TrackedPlayer)sp;
                    if (p.activeTicks!=HOTSPOT_WARMUP_TICKS || p.pushPasses!=HOTSPOT_WARMUP_TICKS || p.contacts==0)
                        throw new IllegalStateException("Unexercised player in warmup: "+p.index+"/"+p.activeTicks+"/"+p.pushPasses+"/"+p.contacts);
                    p.resetCounters();
                }
                hotspotMobsBefore=checkedHotspotMobs(server.overworld());
                for (int i=0;i<320;i++) mobStartTicks[i]=SURROUNDING_ENTITIES.get(i).tickCount;
                TachyonParallelEntityRunner.resetPartitionMemoStats();
                TickTelemetry.get().resetForTest();
                resourceStart=ResourceEdge.observe();
                windowStartUtc = java.time.Instant.now().toString();
                windowStartNanos = System.nanoTime();
            } else if (elapsed >= HOTSPOT_WARMUP_TICKS + HOTSPOT_MEASURE_TICKS) {
                stage = 2;
                try {
                    windowEndNanos = System.nanoTime();
                    windowEndUtc = java.time.Instant.now().toString();
                    resourceEnd=ResourceEdge.observe();
                    partitionHits=TachyonParallelEntityRunner.getPartitionMemoHits();
                    partitionMisses=TachyonParallelEntityRunner.getPartitionMemoMisses();
                    waveCounters=TachyonParallelEntityRunner.sampleLabCounters();
                    hotspotMobsAfter=checkedHotspotMobs(server.overworld());
                    for (int i=0;i<320;i++) {
                        int actual=SURROUNDING_ENTITIES.get(i).tickCount-mobStartTicks[i];
                        if (actual!=HOTSPOT_MEASURE_TICKS) throw new IllegalStateException(
                            "Entity tick count not comparable: index="+i+", ticks="+actual+", expected="+HOTSPOT_MEASURE_TICKS);
                        trackedMobTickCount+=actual;
                    }
                    hotspotTickNanos = TickTelemetry.get().copyRecentTickNanosForTest();
                    TickTelemetry.Snapshot snap = TickTelemetry.get().snapshot();
                    if (hotspotTickNanos.length != HOTSPOT_MEASURE_TICKS
                            || snap.totalTicks() != HOTSPOT_MEASURE_TICKS
                            || SIM_PLAYERS.size() != PLAYER_COUNT
                            || windowEndNanos <= windowStartNanos) {
                        throw new IllegalStateException("Unexpected benchmark sample or player count");
                    }
                    hotspotAvgMspt = snap.avgMspt();
                    hotspotP50Mspt = snap.p50Mspt();
                    hotspotP95Mspt = snap.p95Mspt();
                    hotspotP99Mspt = snap.p99Mspt();
                    hotspotTps = snap.estimatedTps();
                    hotspotCircuitBreakerTrips = snap.circuitBreakerTrips();
                    for (int i = 0; i < SIM_PLAYERS.size(); i++) {
                        TrackedPlayer player = (TrackedPlayer) SIM_PLAYERS.get(i);
                        if (player.activeTicks!=HOTSPOT_MEASURE_TICKS || player.pushPasses!=HOTSPOT_MEASURE_TICKS
                                || player.contacts<=0 || !server.getConnection().getConnections().contains(SIM_CONNECTIONS.get(i))
                                || player.acknowledgedTeleports==0 || player.acknowledgedBatches==0)
                            throw new IllegalStateException("Incomplete active peer or flow: player="+i+
                                ",ticks="+player.activeTicks+",contacts="+player.contacts+",teleports="+player.acknowledgedTeleports+
                                ",batches="+player.acknowledgedBatches);
                        actualPlayerTicks+=player.activeTicks;
                        actualPlayerPushPasses+=player.pushPasses;
                        actualPlayerContacts+=player.contacts;
                        minPlayerContacts=Math.min(minPlayerContacts,player.contacts);
                        playerContactHash=(playerContactHash ^ player.contactHash)*0x100000001B3L;
                        SIM_CHANNELS.get(i).checkException();
                        if (!SIM_CHANNELS.get(i).isActive()
                                || server.getPlayerList().getPlayer(player.getUUID()) != player
                                || OUTBOUND_AUDITS.get(i).failed != 0) {
                            throw new IllegalStateException("Embedded player did not stay connected");
                        }
                    }
                    if (hotspotCircuitBreakerTrips != 0) {
                        throw new IllegalStateException("Benchmark tripped entity circuit breaker");
                    }
                    hotspotPlayerSpatialQueries = TickTelemetry.get().getPlayerSpatialQueries();

                    System.out.printf(
                        Locale.ROOT,
                        "[TachyonCore-MMOBench] Workload B (100 simulated players + 320 spawned mobs): Avg=%.3fms P50=%.3fms P95=%.3fms P99=%.3fms TPS=%.2f%n",
                        hotspotAvgMspt, hotspotP50Mspt, hotspotP95Mspt, hotspotP99Mspt, hotspotTps
                    );

                    if (INTERACTIONS) {
                        GameplayCanary.probeSpatial(server,SIM_PLAYERS);
                        InventoryCanary.verify(SIM_PLAYERS.get(0));
                    }
                    // Cleanly disconnect simulated players before Workload C SMP microprobes
                    disconnectSimPlayers(server);
                    if (INTERACTIONS) {
                        SectionOrderCanary.verify(server.overworld());
                        MoveCoordsCanary.verify(server.overworld());
                        SecondaryPoiCanary.verify(server.overworld());
                    }
                    runWorkloadCSmpSubsystems(server);
                    if (INTERACTIONS) {
                        WorkerLookupCanary.verify(server.overworld());
                        gameplay=new GameplayCanary(server);
                        try { gameplay.start(server); }
                        catch (Throwable t) {
                            try { gameplay.cleanup(); } catch(Throwable ex) { t.addSuppressed(ex); }
                            throw t;
                        }
                        stage=3;
                        return;
                    }
                    writeReportAndHalt(server);
                } catch (Throwable t) {
                    System.err.println("[TachyonCore-MMOBench] FATAL during completion: " + t);
                    t.printStackTrace(System.err);
                    haltClean(server);
                }
            }
        }
    }

    private static void runWorkloadAAndPrepareHotspot(MinecraftServer server) throws Exception {
        ServerLevel overworld = server.overworld();
        boolean observerOnly = EcosystemCompatController.get().isBenchmarkObserverOnly();
        if (TachyonLiveCollisionCache.approximationEnabled())
            throw new IllegalStateException("Refusing approximate collision workload");
        if (INTERACTIONS) {
            GameplayCanary.requireLab(server);
            if (!VERIFY_HUB || hopperCanary==null || blastCanary==null)
                throw new IllegalStateException("Missing NeoForge proof bindings");
        }
        for (String shortcut:List.of("StaleSpatial","ApproximateExplosion","ReducedAi","MergeThrottle")) {
            if (Boolean.getBoolean("tachyon.experimental"+shortcut))
                throw new IllegalStateException("Refusing altered-work treatment: "+shortcut);
        }
        String label = System.getProperty("tachyon.mmo.label", "unknown");

        System.out.println("[TachyonCore-MMOBench] Starting Workload A (100 simulated joins + Hub Broadcast + Netty Compression) label=" + label);

        // 1. Pre-load 11x11 Spawn Hub (121 chunks covering view-distance=4 cleanly) and collect inner 9x9 = 81 hubChunks
        List<LevelChunk> hubChunks = new ArrayList<>(81);
        for (int cx = -PRELOAD_RADIUS; cx <= PRELOAD_RADIUS; cx++) {
            for (int cz = -PRELOAD_RADIUS; cz <= PRELOAD_RADIUS; cz++) {
                LevelChunk lc = overworld.getChunk(cx, cz);
                if (Math.abs(cx) <= HUB_RADIUS && Math.abs(cz) <= HUB_RADIUS) {
                    hubChunks.add(lc);
                }
            }
        }
        int[][] hubCoords = new int[hubChunks.size()][2];
        for(int c=0;c<hubChunks.size();c++) {
            hubCoords[c][0]=hubChunks.get(c).getPos().x;
            hubCoords[c][1]=hubChunks.get(c).getPos().z;
        }
        if (Boolean.getBoolean("tachyon.mmo.lightCanary")) {
            preloadFingerprint=TachyonCpsAndWorldCertifier.fingerprintFullBlockBiomes(overworld,hubCoords);
            System.out.printf(Locale.ROOT,"[TachyonHubPhase] preload=0x%016X%n",preloadFingerprint);
        }
        int surfY = Math.max(overworld.getMinBuildHeight() + 8, overworld.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 8, 8) + 1);
        spawnCenterX = 8.5D;
        spawnCenterY = (double) surfY;
        spawnCenterZ = 8.5D;

        // 2. Write 100 real GZip-compressed <uuid>.dat files with realistic inventories to world/playerdata/
        File playerDir = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).toFile();
        playerDir.mkdirs();
        UUID[] uuids = new UUID[PLAYER_COUNT];
        GameProfile[] profiles = new GameProfile[PLAYER_COUNT];
        for (int i = 0; i < PLAYER_COUNT; i++) {
            UUID id = UUID.nameUUIDFromBytes(("TachyonStressPlayer_" + i).getBytes(StandardCharsets.UTF_8));
            uuids[i] = id;
            profiles[i] = new GameProfile(id, "SimPlayer" + i);
            ServerPlayer template = new ServerPlayer(server, overworld, profiles[i], ClientInformation.createDefault());
            template.setPos(spawnCenterX, spawnCenterY, spawnCenterZ);
            for (int s = 0; s < 36; s++) {
                template.getInventory().setItem(s, new ItemStack(Items.COBBLESTONE, (s % 64) + 1));
            }
            CompoundTag saved = new CompoundTag();
            template.saveWithoutId(saved);
            File datFile = new File(playerDir, id.toString() + ".dat");
            NbtIo.writeCompressed(saved, datFile.toPath());
        }

        // 3. If TachyonCore is active, issue real off-thread pre-login prefetches (modeling auth RTT window)
        long admissionIncludingPrefetchStart=System.nanoTime();
        if (!observerOnly && TachyonConfig.get().asyncPlayerDataPrefetchEnabled) {
            TachyonAsyncPlayerDataCache.registerPlayerDir(playerDir);
            for (int i = 0; i < PLAYER_COUNT; i++) {
                TachyonAsyncPlayerDataCache.prefetch(playerDir, uuids[i]);
            }
            // Wait up to 250ms for background I/O pool (realistic client auth RTT)
            long waitDeadline = System.nanoTime() + 250_000_000L;
            while (System.nanoTime() < waitDeadline) {
                boolean anyPending = false;
                for (int i = 0; i < PLAYER_COUNT; i++) {
                    if (TachyonAsyncPlayerDataCache.isPrefetchPending(uuids[i])) {
                        anyPending = true;
                        break;
                    }
                }
                if (!anyPending) break;
                Thread.sleep(1L);
            }
        }

        // 4. Serial post-configuration admission of 100 synthetic players on the server thread.
        // This uses an embedded, protocol-valid connection, not a native socket or real login handshake.
        TickTelemetry.get().resetForTest();
        long tLoginStart = System.nanoTime();
        for (int i = 0; i < PLAYER_COUNT; i++) {
            Connection conn = new Connection(PacketFlow.SERVERBOUND);
            EmbeddedChannel channel = new EmbeddedChannel();
            Connection.configureInMemoryPipeline(channel.pipeline(), PacketFlow.SERVERBOUND);
            // Start this post-configuration fixture in the state left by the terminal
            // configuration packet. Otherwise the handshake decoder remains installed
            // and the inbound PLAY setup task leaks into the outbound queue.
            channel.pipeline().replace("decoder","inbound_config",new UnconfiguredPipelineHandler.Inbound());
            conn.configurePacketHandler(channel.pipeline());
            channel.pipeline().fireChannelActive();
            // NeoForge needs the supported connection/payload attributes of a configured vanilla peer.
            configureEmbeddedTransport.accept(conn);
            // Mirror ServerConfigurationPacketListenerImpl.handleConfigurationFinished before admission.
            conn.setupOutboundProtocol(GameProtocols.CLIENTBOUND_TEMPLATE.bind(
                    RegistryFriendlyByteBuf.decorator(server.registryAccess())));
            OutboundAudit audit = new OutboundAudit();
            channel.pipeline().addLast("tachyon_bench_outbound_audit", audit);
            ServerPlayer sp = new TrackedPlayer(server, overworld, profiles[i],i);
            CommonListenerCookie cookie = CommonListenerCookie.createInitial(profiles[i], false);
            server.getPlayerList().placeNewPlayer(conn, sp, cookie);
            sp.setInvulnerable(true); // all 100 survive identical crowded contact pressure
            // placeNewPlayer configures PLAY but does not tick an embedded connection.
            // Attach it to the real network loop so ServerPlayer.doTick actually runs.
            if (server.getConnection().getConnections().contains(conn))
                throw new IllegalStateException("Duplicate embedded connection");
            server.getConnection().getConnections().add(conn);
            SIM_CONNECTIONS.add(conn);
            channel.runPendingTasks();
            drainConfiguredClient(channel,sp);
            sp.setPos(spawnCenterX + ((i % 10) - 5) * 0.12D, spawnCenterY, spawnCenterZ + ((i / 10) - 5) * 0.12D);
            channel.runPendingTasks();
            channel.checkException();
            drainChannelOutbound(channel);
            if (!channel.isActive() || !conn.isConnected() || audit.acceptedLogin != 1 || audit.failed != 0
                    || server.getPlayerList().getPlayer(sp.getUUID()) != sp) {
                throw new IllegalStateException("Invalid synthetic PLAY admission for player " + i
                        + ": acceptedLogin=" + audit.acceptedLogin + ", failedWrites=" + audit.failed);
            }
            admittedEmbeddedPlayers++;
            SIM_PLAYERS.add(sp);
            SIM_CHANNELS.add(channel);
            OUTBOUND_AUDITS.add(audit);
        }
        long tLoginEnd = System.nanoTime();
        login100PlayersTotalMs = (tLoginEnd - tLoginStart) / 1_000_000.0;
        admissionIncludingPrefetchMs = (tLoginEnd - admissionIncludingPrefetchStart) / 1_000_000.0;
        for (ServerPlayer player: SIM_PLAYERS) {
            for (int slot=0;slot<36;slot++) {
                ItemStack st=player.getInventory().getItem(slot);
                if (!st.is(Items.COBBLESTONE) || st.getCount()!=slot+1)
                    throw new IllegalStateException("Mismatched player inventory at "+player.getUUID()+" slot "+slot);
                checkedInventorySlots++;
            }
        }
        asyncPlayerDataHits = TickTelemetry.get().getAsyncPlayerDataHits();

        // 5. Measure 100 players x 81 Spawn Hub chunks = 8,100 real PlayerChunkSender.sendChunk calls
        Method sendChunkMethod = resolveSendChunkMethod();
        long sentBefore = chunkWatchSent==null ? 0L : chunkWatchSent.getAsLong();
        byte[][] referenceHub=null;
        if (VERIFY_HUB) {
            referenceHub=new byte[hubChunks.size()][];
            for (int c=0;c<hubChunks.size();c++) {
                ByteBuf tmp=Unpooled.buffer();
                try {
                    var packet=new ClientboundLevelChunkWithLightPacket(hubChunks.get(c),overworld.getLightEngine(),null,null);
                    GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(server.registryAccess()))
                        .codec().encode(new RegistryFriendlyByteBuf(tmp,server.registryAccess()),packet);
                    referenceHub[c]=new byte[tmp.readableBytes()];
                    tmp.readBytes(referenceHub[c]);
                } finally { tmp.release(); }
            }
        }

        long tChunkStart = System.nanoTime();
        for (int p = 0; p < PLAYER_COUNT; p++) {
            ServerGamePacketListenerImpl listener = SIM_PLAYERS.get(p).connection;
            OutboundAudit audit = OUTBOUND_AUDITS.get(p);
            int beforeHub = audit.acceptedChunk;
            audit.auditingHub=true;
            try {
                expectedAudit=audit;
                expectedPlayer=SIM_PLAYERS.get(p);
                for (int c = 0; c < hubChunks.size(); c++) {
                    expectedChunk=hubChunks.get(c);
                    sendChunkMethod.invoke(null, listener, overworld, expectedChunk);
                }
            } finally {
                expectedAudit=null;
                expectedChunk=null;
                expectedPlayer=null;
            }
            EmbeddedChannel channel = SIM_CHANNELS.get(p);
            channel.runPendingTasks();
            channel.checkException();
            drainHubChannel(channel,referenceHub);
            int sent = audit.acceptedChunk - beforeHub;
            audit.auditingHub=false;
            if (!channel.isActive() || sent != hubChunks.size() || audit.observedHub!=81 || audit.failed != 0) {
                throw new IllegalStateException("Unexpected hub packet delivery to player " + p
                        + ": acceptedChunks=" + sent + ", matchingLight=" + audit.acceptedLight + ", invalidWrites=" + audit.failed);
            }
            acceptedLightPairs+=audit.acceptedLight;
            deliveredHubChunkPackets += sent;
        }
        long tChunkEnd = System.nanoTime();
        if (encodedHubChunks!=8100) throw new IllegalStateException("Post-encode chunk delivery mismatch");
        if (VERIFY_HUB) System.out.println("[TachyonHubEncoded] fresh=8100 ordered=true bytes="+encodedHubBytes);
        if (chunkWatchSent!=null) {
            chunkWatchSentCount=chunkWatchSent.getAsLong()-sentBefore;
            if (chunkWatchSentCount!=8100 || acceptedLightPairs!=8100 || orderedSentEvents!=8100)
                throw new IllegalStateException("NeoForge dispatch parity: lights="+acceptedLightPairs+", sentEvents="+chunkWatchSentCount);
        }
        // The setup auditor must not allocate promises during the measured hotspot/resource phase.
        for (int i = 0; i < PLAYER_COUNT; i++) {
            SIM_CHANNELS.get(i).pipeline().remove(OUTBOUND_AUDITS.get(i));
        }
        hubChunkBroadcast8100Ms = (tChunkEnd - tChunkStart) / 1_000_000.0;
        sharedChunkPacketHits = TickTelemetry.get().getSharedChunkPacketHits();
        if (Boolean.getBoolean("tachyon.mmo.lightCanary")) {
            beforeCanaryFingerprint=TachyonCpsAndWorldCertifier.fingerprintFullBlockBiomes(overworld,hubCoords);
            System.out.printf(Locale.ROOT,"[TachyonHubPhase] preCanary=0x%016X%n",beforeCanaryFingerprint);
            if (dispatchCanary==null) throw new IllegalStateException("Requested platform dispatch proof unavailable");
            dispatchCanary.accept(SIM_PLAYERS.get(0),SIM_CHANNELS.get(0));
            drainChannelOutbound(SIM_CHANNELS.get(0));
        }

        // 6. Measure real Netty CompressionEncoder(256) across 8,100 serialized chunk payloads
        //    + check sampled payloads byte-for-byte, not just their decompressed size.
        EmbeddedChannel compChannel = new EmbeddedChannel(new CompressionEncoder(256));
        ByteBuf[] rawChunkPayloads = new ByteBuf[hubChunks.size()];
        for (int c = 0; c < hubChunks.size(); c++) {
            ClientboundLevelChunkWithLightPacket pkt =
                new ClientboundLevelChunkWithLightPacket(hubChunks.get(c), overworld.getLightEngine(), null, null);
            ByteBuf raw = Unpooled.directBuffer(16384);
            RegistryFriendlyByteBuf rbuf = new RegistryFriendlyByteBuf(raw, server.registryAccess());
            // Full PLAY packet, including protocol ID, just like the compression handler sees.
            GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(server.registryAccess()))
                    .codec().encode(rbuf, pkt);
            if (raw.getUnsignedByte(raw.readerIndex()) != 0x27) {
                throw new IllegalStateException("Unexpected 1.21.1 PLAY chunk packet ID");
            }
            rawChunkPayloads[c] = raw;
        }

        java.security.MessageDigest codecDigest = java.security.MessageDigest.getInstance("SHA-256");
        long bytesPerSet = 0L;
        for (int c = 0; c < hubChunks.size(); c++) {
            ByteBuf raw = rawChunkPayloads[c];
            int size = raw.readableBytes();
            codecDigest.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(0,size));
            codecDigest.update(raw.nioBuffer(raw.readerIndex(),size));
            bytesPerSet += size;
        }
        codecInputSha256 = java.util.HexFormat.of().formatHex(codecDigest.digest());
        codecTotalInputBytes = bytesPerSet * PLAYER_COUNT;
        hubBlockBiomeFingerprint = TachyonCpsAndWorldCertifier.fingerprintFullBlockBiomes(overworld,hubCoords);
        if (Boolean.getBoolean("tachyon.mmo.lightCanary")) {
            System.out.printf(Locale.ROOT,"[TachyonHubPhase] restored=0x%016X%n",hubBlockBiomeFingerprint);
            if (beforeCanaryFingerprint!=hubBlockBiomeFingerprint) throw new IllegalStateException("Canary changed hub");
        }
        boolean allZlibValid = true;
        long totalCompBytes = 0L;
        Inflater verifier = new Inflater();
        byte[] verifyOut = new byte[131072];

        var memo=TachyonDeflateCache.get();
        long initialHits=memo==null?0:memo.hits();
        long initialEntries=memo==null?0:memo.publications();
        long initialDeflates=TickTelemetry.get().getZeroCopyNettyPackets();
        var streamDigest=java.security.MessageDigest.getInstance("SHA-256");
        long tCompStart = System.nanoTime();
        for (int p = 0; p < PLAYER_COUNT; p++) {
            for (int c = 0; c < rawChunkPayloads.length; c++) {
                ByteBuf slice = rawChunkPayloads[c].retainedSlice();
                int expectedLen = slice.readableBytes();
                compChannel.writeOutbound(slice);
                ByteBuf encoded = compChannel.readOutbound();
                if (encoded == null) {
                    allZlibValid = false;
                    continue;
                }
                totalCompBytes += encoded.readableBytes();
                if (VERIFY_HUB) {
                    streamDigest.update(java.nio.ByteBuffer.allocate(4).putInt(0,encoded.readableBytes()));
                    streamDigest.update(encoded.nioBuffer(encoded.readerIndex(),encoded.readableBytes()));
                }
                if (VERIFY_HUB || ((p == 0 || p == PLAYER_COUNT - 1) && c < 10)) {
                    zlibRoundtripSampleCount++;
                    ByteBuf expected = rawChunkPayloads[c];
                    int start = expected.readerIndex();
                    int declaredUncomp = VarInt.read(encoded);
                    if (declaredUncomp == 0) {
                        if (encoded.readableBytes() != expectedLen) {
                            allZlibValid = false;
                        } else {
                            for (int i = 0; i < expectedLen; i++) {
                                if (expected.getByte(start + i) != encoded.getByte(encoded.readerIndex() + i)) {
                                    allZlibValid = false;
                                    break;
                                }
                            }
                        }
                    } else {
                        if (declaredUncomp != expectedLen) {
                            allZlibValid = false;
                        } else {
                            byte[] compArr = new byte[encoded.readableBytes()];
                            encoded.readBytes(compArr);
                            verifier.reset();
                            verifier.setInput(compArr);
                            int inflated = verifier.inflate(verifyOut);
                            if (inflated != expectedLen || !verifier.finished() || verifier.getRemaining() != 0) {
                                allZlibValid = false;
                            } else {
                                for (int i = 0; i < expectedLen; i++) {
                                    if (expected.getByte(start + i) != verifyOut[i]) {
                                        allZlibValid = false;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
                encoded.release();
            }
        }
        long tCompEnd = System.nanoTime();
        if (VERIFY_HUB) deflateStreamDigest=java.util.HexFormat.of().formatHex(streamDigest.digest());
        if (memo!=null) {
            memoizedFrames=memo.hits()-initialHits;
            memoEntries=memo.publications()-initialEntries;
            retainedDeflatePayload=memo.retainedPayloadBytes();
        }
        verifier.end();
        compChannel.finishAndReleaseAll();
        for (ByteBuf buf : rawChunkPayloads) {
            buf.release();
        }
        nettyCompression8100Ms = (tCompEnd - tCompStart) / 1_000_000.0;
        compressedTotalBytes = totalCompBytes;
        zlibIntegrityVerified = allZlibValid;
        zeroCopyNettyPackets = TickTelemetry.get().getZeroCopyNettyPackets()-initialDeflates;
        if (memo!=null && (memoizedFrames+zeroCopyNettyPackets!=8100 || memoizedFrames<=0 || memoEntries<=0))
            throw new IllegalStateException("Repeated-frame treatment not exercised: "+memoizedFrames+"/"+zeroCopyNettyPackets);

        System.out.printf(
            Locale.ROOT,
            "[TachyonCore-MMOBench] Workload A DONE: Login100=%.2fms (asyncHits=%d) | Hub8100=%.2fms (sharedHits=%d) | NettyComp8100=%.2fms (bytes=%d, zeroCopy=%d, zlibOk=%s)%n",
            login100PlayersTotalMs, asyncPlayerDataHits,
            hubChunkBroadcast8100Ms, sharedChunkPacketHits,
            nettyCompression8100Ms, compressedTotalBytes, zeroCopyNettyPackets, zlibIntegrityVerified
        );

        // 7. Eight spawn groups, NOT necessarily eight independent collision islands.
        int[][] islandCenters = {
            { 48, 0 }, { -48, 0 }, { 0, 48 }, { 0, -48 },
            { 48, 48 }, { -48, 48 }, { 48, -48 }, { -48, -48 }
        };
        for (int isl = 0; isl < islandCenters.length; isl++) {
            int icx = islandCenters[isl][0];
            int icz = islandCenters[isl][1];
            overworld.setChunkForced(icx >> 4, icz >> 4, true);
            overworld.getChunk(icx >> 4, icz >> 4);
            for (int k = 0; k < 40; k++) {
                double mx = icx + ((k % 8) * 1.4D) - 4.0D;
                double mz = icz + ((k / 8) * 1.4D) - 3.0D;
                int my = overworld.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, (int) Math.floor(mx), (int) Math.floor(mz)) + 1;
                Entity mob = (k % 3 == 0)
                    ? EntityType.COW.create(overworld)
                    : ((k % 3 == 1) ? EntityType.SHEEP.create(overworld) : EntityType.PIG.create(overworld));
                if (mob != null) {
                    mob.moveTo(mx, my, mz, 0.0f, 0.0f);
                    mob.setInvulnerable(true);
                    if (mob instanceof net.minecraft.world.entity.Mob active) active.setPersistenceRequired();
                    if (!overworld.addFreshEntity(mob)) throw new IllegalStateException("Could not register mob");
                    SURROUNDING_ENTITIES.add(mob);
                }
            }
        }
        // Chunk tracking can lag the addFreshEntity acknowledgement. Do not
        // score it as an active entity until resolved by UUID after warmup.
        if (SURROUNDING_ENTITIES.size()!=320) throw new IllegalStateException("Missing mob admission");
    }

    private static void runWorkloadCSmpSubsystems(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        TickTelemetry.get().resetForTest();

        // --- C1: 256 Uncovered HopperBlockEntity Array (80 ticks = 20,480 hopper ticks) ---
        int hopBaseX = 160;
        int hopBaseY = 200;
        int hopBaseZ = 160;
        List<HopperBlockEntity> hoppers = new ArrayList<>(256);
        List<BlockPos> hopperPos = new ArrayList<>(256);
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                BlockPos pos = new BlockPos(hopBaseX + dx, hopBaseY, hopBaseZ + dz);
                overworld.setBlock(pos, Blocks.HOPPER.defaultBlockState(), 2);
                overworld.setBlock(pos.above(), Blocks.AIR.defaultBlockState(), 2);
                BlockEntity be = overworld.getBlockEntity(pos);
                if (be instanceof HopperBlockEntity hbe) {
                    hoppers.add(hbe);
                    hopperPos.add(pos);
                }
            }
        }
        hopperCount=hoppers.size();
        if (hopperCount!=256) throw new IllegalStateException("Missing hopper");
        // Common warmup. This does not prove that the JIT reached the same compilation tier.
        for (int w = 0; w < 4; w++) {
            for (int i = 0; i < hoppers.size(); i++) {
                BlockPos p = hopperPos.get(i);
                HopperBlockEntity.pushItemsTick(overworld, p, overworld.getBlockState(p), hoppers.get(i));
            }
        }
        TickTelemetry.get().resetForTest();
        long tHopStart = System.nanoTime();
        for (int t = 0; t < 80; t++) {
            for (int i = 0; i < hoppers.size(); i++) {
                BlockPos p = hopperPos.get(i);
                HopperBlockEntity.pushItemsTick(overworld, p, overworld.getBlockState(p), hoppers.get(i));
            }
        }
        hopper256x80Ms = (System.nanoTime() - tHopStart) / 1_000_000.0;
        hopperEmptySectionSkips = TickTelemetry.get().getHopperEmptySectionSkips();

        // --- C2: 16 Deterministic Realistic Crater TNT Explosions (5x5x5 air core inside 15x15x15 dirt/stone shell) ---
        int expBaseX = 240;
        int expBaseY = 180;
        int expBaseZ = 240;
        for (int dx = -7; dx <= 7; dx++) {
            for (int dy = -7; dy <= 7; dy++) {
                for (int dz = -7; dz <= 7; dz++) {
                    BlockPos bp = new BlockPos(expBaseX + dx, expBaseY + dy, expBaseZ + dz);
                    if (Math.abs(dx) <= 2 && Math.abs(dy) <= 2 && Math.abs(dz) <= 2) {
                        overworld.setBlock(bp, Blocks.AIR.defaultBlockState(), 2);
                    } else if (Math.abs(dx) <= 4 && Math.abs(dy) <= 4 && Math.abs(dz) <= 4) {
                        overworld.setBlock(bp, Blocks.DIRT.defaultBlockState(), 2);
                    } else {
                        overworld.setBlock(bp, Blocks.STONE.defaultBlockState(), 2);
                    }
                }
            }
        }
        for (int w = 0; w < 2; w++) {
            overworld.random.setSeed(1000L + w);
            new Explosion(overworld, null, expBaseX + 0.5D, expBaseY + 0.5D, expBaseZ + 0.5D, 4.0F, false, Explosion.BlockInteraction.DESTROY).explode();
        }
        TickTelemetry.get().resetForTest();
        long blownHash = 0xCBF29CE484222325L;
        int blownTotal = 0;
        long tExpStart = System.nanoTime();
        for (int e = 0; e < 16; e++) {
            overworld.random.setSeed(2026121700L + e);
            Explosion exp = new Explosion(
                overworld, null,
                expBaseX + 0.5D, expBaseY + 0.5D, expBaseZ + 0.5D,
                4.0F, false, Explosion.BlockInteraction.DESTROY
            );
            exp.explode();
            List<BlockPos> blown = exp.getToBlow();
            blownTotal += blown.size();
            long[] packed = new long[blown.size()];
            for (int i = 0; i < blown.size(); i++) {
                packed[i] = blown.get(i).asLong();
            }
            Arrays.sort(packed);
            for (long pk : packed) {
                blownHash = (blownHash ^ pk) * 0x100000001B3L;
            }
        }
        explosion16Ms = (System.nanoTime() - tExpStart) / 1_000_000.0;
        explosionBlocksBlownTotal = blownTotal;
        explosionBlocksHash64 = blownHash;
        explosionCacheHits = TickTelemetry.get().getExplosionCacheHits();

        // --- C3: 128 Enclosed 1x1 Trading-Hall Villagers (80 ticks) ---
        int vilBaseX = 320;
        int vilBaseY = 200;
        int vilBaseZ = 320;
        List<Villager> villagers = new ArrayList<>(128);
        for (int i = 0; i < 128; i++) {
            int vx = vilBaseX + (i % 16) * 3;
            int vz = vilBaseZ + (i / 16) * 3;
            BlockPos cell = new BlockPos(vx, vilBaseY, vz);
            overworld.setBlock(cell.below(), Blocks.STONE.defaultBlockState(), 2);
            overworld.setBlock(cell, Blocks.AIR.defaultBlockState(), 2);
            overworld.setBlock(cell.above(), Blocks.AIR.defaultBlockState(), 2);
            overworld.setBlock(cell.north(), Blocks.STONE.defaultBlockState(), 2);
            overworld.setBlock(cell.south(), Blocks.STONE.defaultBlockState(), 2);
            overworld.setBlock(cell.east(), Blocks.STONE.defaultBlockState(), 2);
            overworld.setBlock(cell.west(), Blocks.STONE.defaultBlockState(), 2);
            Villager v = EntityType.VILLAGER.create(overworld);
            if (v != null) {
                v.moveTo(vx + 0.5D, vilBaseY, vz + 0.5D, 0.0f, 0.0f);
                if (!overworld.addFreshEntity(v)) throw new IllegalStateException("Could not register villager");
                villagers.add(v);
            }
        }
        villagerCount=villagers.size();
        if (villagerCount!=128) throw new IllegalStateException("Missing villager");
        // Direct, serial nonpassenger calls run the loader's pre/post hooks and increment tickCount.
        // The level clock does not advance here: these are not 84 full server ticks.
        for (int w = 0; w < 4; w++) {
            for (Villager v : villagers) {
                overworld.tickNonPassenger(v);
            }
        }
        villagerWindowStartUtc=java.time.Instant.now().toString();
        long tVilStart = System.nanoTime();
        for (int t = 0; t < 80; t++) {
            for (Villager v : villagers) {
                overworld.tickNonPassenger(v);
            }
        }
        villagerHall128x80Ms = (System.nanoTime() - tVilStart) / 1_000_000.0;
        villagerWindowEndUtc=java.time.Instant.now().toString();
        villagerSensorSkips = TickTelemetry.get().getVillagerSensorSkips();
        for (Villager v : villagers) {
            if (!v.isAlive()) throw new IllegalStateException("Lost villager");
            v.discard();
        }

        // --- C4: 600 Dropped ItemEntity + ExperienceOrb Merge Storm (40 ticks) ---
        List<Entity> storm = new ArrayList<>(600);
        for (int cx = 25; cx <= 32; cx++) {
            for (int cz = 25; cz <= 32; cz++) {
                overworld.getChunk(cx, cz);
            }
        }
        for (int i = 0; i < 400; i++) {
            ItemStack st = (i % 2 == 0) ? new ItemStack(Items.STONE, 64) : new ItemStack(Items.OAK_LOG, 1);
            double ix = (i < 300) ? (420.5D + ((i % 20) * 1.6D)) : (408.5D + (((i - 300) % 5) * 20.0D));
            // Keep the sparse tail inside preloaded chunks 25..32, not z=836 outside them.
            double iz = (i < 300) ? (420.5D + ((i / 20) * 1.6D)) : (456.5D + (((i - 300) / 5) * 3.0D));
            double iy = (i < 300) ? 202.0D : (120.0D + ((i % 5) * 20.0D));
            ItemEntity ie = new ItemEntity(overworld, ix, iy, iz, st);
            ie.setDeltaMovement(0.0, 0.0, 0.0);
            if (!overworld.addFreshEntity(ie)) throw new IllegalStateException("Could not register item");
            storm.add(ie);
        }
        for (int i = 0; i < 200; i++) {
            double ox = 460.5D + ((i % 10) * 2.0D);
            double oz = 460.5D + ((i / 10) * 2.0D);
            ExperienceOrb orb = new ExperienceOrb(
                overworld,
                (i < 150) ? ox : (408.5D + (((i - 150) % 5) * 20.0D)),
                (i < 150) ? 202.0D : (100.0D + ((i % 5) * 20.0D)),
                (i < 150) ? oz : (456.5D + (((i - 150) / 5) * 3.0D)),
                3
            );
            orb.setDeltaMovement(0.0,0.0,0.0);
            if (!overworld.addFreshEntity(orb)) throw new IllegalStateException("Could not register XP orb");
            storm.add(orb);
        }
        for (int w = 0; w < 4; w++) {
            for (int i = 0; i < storm.size(); i++) {
                Entity e = storm.get(i);
                if (!e.isRemoved()) {
                    overworld.tickNonPassenger(e);
                }
            }
        }
        TickTelemetry.get().resetForTest();
        long tStormStart = System.nanoTime();
        for (int t = 0; t < 40; t++) {
            for (int i = 0; i < storm.size(); i++) {
                Entity e = storm.get(i);
                if (!e.isRemoved()) {
                    overworld.tickNonPassenger(e);
                    stormTicksExecuted++;
                }
            }
        }
        itemXpStorm600x40Ms = (System.nanoTime() - tStormStart) / 1_000_000.0;
        itemXpMergeSkips = TickTelemetry.get().getItemXpMergeSkips();
        for (Entity e : storm) {
            if (e.isRemoved()) continue;
            if (e instanceof ItemEntity ie) {
                ItemStack st=ie.getItem();
                if (st.is(Items.STONE)) stormStone+=st.getCount();
                else if (st.is(Items.OAK_LOG)) stormLogs+=st.getCount();
                else throw new IllegalStateException("Unexpected item after storm");
            } else if (e instanceof ExperienceOrb orb) {
                CompoundTag tag=orb.saveWithoutId(new CompoundTag());
                stormXp+=tag.getShort("Value")*tag.getInt("Count");
            }
            if (!e.isRemoved()) e.discard();
        }
        if (stormStone!=12800 || stormLogs!=200 || stormXp!=600)
            throw new IllegalStateException("Storm conservation failure: stone/log/xp="+stormStone+"/"+stormLogs+"/"+stormXp);

        // --- C5: 10,000 Live RecipeManager.getRecipeFor(SMELTING) Lookups + Exact Parity Hash ---
        RecipeManager rm = server.getRecipeManager();
        SingleRecipeInput[] inputs = {
            new SingleRecipeInput(new ItemStack(Items.RAW_IRON)),
            new SingleRecipeInput(new ItemStack(Items.COBBLESTONE)),
            new SingleRecipeInput(new ItemStack(Items.SAND)),
            new SingleRecipeInput(new ItemStack(Items.RAW_GOLD)),
            new SingleRecipeInput(new ItemStack(Items.BEEF)),
            new SingleRecipeInput(new ItemStack(Items.POTATO))
        };
        int matched = 0;
        long rHash = 0xCBF29CE484222325L;
        long tRecStart = System.nanoTime();
        for (int i = 0; i < 10_000; i++) {
            SingleRecipeInput inp = inputs[i % inputs.length];
            Optional<RecipeHolder<SmeltingRecipe>> res = rm.getRecipeFor(RecipeType.SMELTING, inp, overworld);
            if (res.isPresent()) {
                matched++;
                rHash = (rHash ^ res.get().id().toString().hashCode()) * 0x100000001B3L;
            }
        }
        recipe10000Ms = (System.nanoTime() - tRecStart) / 1_000_000.0;
        recipeMatchedCount = matched;
        recipeHash64 = rHash;
        recipeCacheHits = TickTelemetry.get().getFastRecipeCacheHits();

        System.out.printf(
            Locale.ROOT,
            "[TachyonCore-MMOBench] Workload C DONE: Hopper256=%.2fms (skips=%d) | Explosion16=%.2fms (blown=%d, hash=0x%016X, cacheHits=%d) | Villager128=%.2fms (skips=%d) | ItemXp600=%.2fms (skips=%d) | Recipe10k=%.2fms (matched=%d, hash=0x%016X, hits=%d)%n",
            hopper256x80Ms, hopperEmptySectionSkips,
            explosion16Ms, explosionBlocksBlownTotal, explosionBlocksHash64, explosionCacheHits,
            villagerHall128x80Ms, villagerSensorSkips,
            itemXpStorm600x40Ms, itemXpMergeSkips,
            recipe10000Ms, recipeMatchedCount, recipeHash64, recipeCacheHits
        );
    }

    private static void disconnectSimPlayers(MinecraftServer server) {
        for (Connection c:SIM_CONNECTIONS) {
            if (!server.getConnection().getConnections().remove(c))
                throw new IllegalStateException("Embedded PLAY connection missing during teardown");
        }
        SIM_CONNECTIONS.clear();
        for (ServerPlayer sp : SIM_PLAYERS) {
            try {
                server.getPlayerList().remove(sp);
            } catch (Throwable ignored) {
            }
        }
        for (EmbeddedChannel ch : SIM_CHANNELS) {
            try {
                ch.finishAndReleaseAll();
            } catch (Throwable ignored) {
            }
        }
        for (Entity e : SURROUNDING_ENTITIES) {
            if (!e.isRemoved()) e.discard();
        }
        SIM_PLAYERS.clear();
        SIM_CHANNELS.clear();
        SURROUNDING_ENTITIES.clear();
    }

    // Protocol 767. configureInMemoryPipeline installs PacketEncoder + NoOpFrameEncoder:
    // readOutbound yields an encoded ByteBuf starting at the packet ID, not a packet object
    // and not a TCP-length-prefixed frame. Read only selected PLAY types on this fixture.
    private static void drainHubChannel(EmbeddedChannel ch,byte[][] reference) {
        int count=0;
        Object msg;
        while ((msg=ch.readOutbound())!=null) {
            if (!(msg instanceof ByteBuf b)) throw new IllegalStateException("Not encoded PLAY: "+msg.getClass());
            try {
                int start=b.readerIndex(),size=b.readableBytes();
                if (size==0 || b.getUnsignedByte(start)!=0x27) continue;
                if (size<9 || count>=81 || b.getInt(start+1)!=count/9-4 || b.getInt(start+5)!=count%9-4)
                    throw new IllegalStateException("Encoded chunk coordinates or order differ: "+count);
                if (reference!=null && !b.nioBuffer(start,size).equals(java.nio.ByteBuffer.wrap(reference[count])))
                    throw new IllegalStateException("Encoded hub frame differs from fresh snapshot: "+count);
                count++; encodedHubChunks++; encodedHubBytes+=size;
            } finally { b.release(); }
        }
        if(count!=81) throw new IllegalStateException("Only "+count+" encoded 0x27 hub chunks for one peer");
    }

    private static void drainConfiguredClient(EmbeddedChannel ch,ServerPlayer player) {
        ch.runPendingTasks();
        ch.checkException();
        TrackedPlayer peer=(TrackedPlayer)player;
        Object msg;
        while ((msg=ch.readOutbound())!=null) {
            if (!(msg instanceof ByteBuf b)) throw new IllegalStateException("Not encoded PLAY: "+msg.getClass());
            try {
                if (!b.isReadable()) continue;
                switch(VarInt.read(b)) {
                    case 0x40 -> {
                        int id=ClientboundPlayerPositionPacket.STREAM_CODEC.decode(new FriendlyByteBuf(b)).getId();
                        acknowledge(ch,player,new ServerboundAcceptTeleportationPacket(id));
                        teleportAcks++;peer.acknowledgedTeleports++;
                    }
                    case 0x26 -> {
                        long id=ClientboundKeepAlivePacket.STREAM_CODEC.decode(new FriendlyByteBuf(b)).getId();
                        acknowledge(ch,player,new ServerboundKeepAlivePacket(id));
                        keepAliveAcks++;
                    }
                    case 0x0d -> {
                        if(peer.naturalBatchChunks!=-1) throw new IllegalStateException("Nested chunk batch");
                        peer.naturalBatchChunks=0;
                    }
                    case 0x27 -> {
                        if (peer.naturalBatchChunks<0) throw new IllegalStateException("Natural chunk outside a batch");
                        peer.naturalBatchChunks++;
                        continue;
                    }
                    case 0x0c -> {
                        int got=ClientboundChunkBatchFinishedPacket.STREAM_CODEC.decode(new FriendlyByteBuf(b)).batchSize();
                        if (got!=peer.naturalBatchChunks || got<=0)
                            throw new IllegalStateException("Chunk batch "+peer.naturalBatchChunks+" vs "+got);
                        acknowledge(ch,player,new ServerboundChunkBatchReceivedPacket(10.0F));
                        batchAcks++;batchChunks+=got;peer.acknowledgedBatches++;peer.naturalBatchChunks=-1;
                    }
                    default -> { continue; }
                }
                if (b.isReadable()) throw new IllegalStateException("Partial PLAY receipt");
            } finally { b.release(); }
        }
    }

    private static void acknowledge(EmbeddedChannel ch, ServerPlayer player, Packet<? super ServerGamePacketListener> ack) {
        var registries=player.serverLevel().getServer().registryAccess();
        ByteBuf data=Unpooled.buffer(16);
        try {
            GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries))
                .codec().encode(new RegistryFriendlyByteBuf(data,registries),ack);
        } catch(RuntimeException | Error ex) {
            data.release();
            throw ex;
        }
        if (ch.writeInbound(data)) throw new IllegalStateException("Server failed to consume PLAY acknowledgement");
        ch.checkException();
    }

    private static void drainChannelOutbound(EmbeddedChannel ch) {
        Object msg;
        while ((msg = ch.readOutbound()) != null) {
            if (msg instanceof ByteBuf buf) {
                buf.release();
            }
        }
    }

    private static Method resolveSendChunkMethod() {
        for (Method m : PlayerChunkSender.class.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 3
                && params[0] == ServerGamePacketListenerImpl.class
                && params[1] == ServerLevel.class
                && params[2] == LevelChunk.class) {
                m.setAccessible(true);
                return m;
            }
        }
        throw new IllegalStateException("Could not find PlayerChunkSender.sendChunk(ServerGamePacketListenerImpl, ServerLevel, LevelChunk)");
    }

    private static void writeReportAndHalt(MinecraftServer server) throws Exception {
        TachyonWorldAuditor.WorldAuditSummary audit = TachyonWorldAuditor.auditSpawnAndIslands(server.overworld());
        String label = System.getProperty("tachyon.mmo.label", "unknown");
        String outPath = System.getProperty("tachyon.mmo.report", "");
        String json = String.format(
            Locale.ROOT,
            "{\n"
            + "  \"label\": \"%s\",\n"
            + "  \"mcVersion\": \"%s\",\n"
            + "  \"observerOnly\": %s,\n"
            + "  \"forceVanillaWorldgen\": %s,\n"
            + "  \"parallelStageOffloadsProcessTotal\": %d,\n"
            + "  \"featureDagTasksProcessTotal\": %d,\n"
            + "  \"hubBlockBiomeFingerprint64\": \"0x%016X\",\n"
            + "  \"codecInputPayloadSha256\": \"%s\",\n"
            + "  \"codecTotalInputBytes\": %d,\n"
            + "  \"simdTier\": \"%s\",\n"
            + "  \"companions\": \"%s\",\n"
            + "  \"simulatedPlayers\": %d,\n"
            + "  \"embeddedSuccessfullyAdmittedPlayers\": %d,\n"
            + "  \"embeddedSuccessfulHubChunkWrites\": %d,\n"
            + "  \"encodedHubChunks\": %d,\n"
            + "  \"encodedHubBytes\": %d,\n"
            + "  \"neoForgeMatchingAuxLightPackets\": %d,\n"
            + "  \"neoForgeChunkWatchSentEvents\": %d,\n"
            + "  \"neoForgeOrderedSentEvents\": %d,\n"
            + "  \"hotspotCircuitBreakerTrips\": %d,\n"
            + "  \"login100PlayersTotalMs\": %.3f,\n"
            + "  \"protectedHotspotFixture\": 3,\n"
            + "  \"gameplayPolicy\": \"native-order-v1\",\n"
            + "  \"interactionProbe\": %s,\n"
            + "  \"tickIncludesGovernor\": true,\n"
            + "  \"approximateCollisions\": %s,\n"
            + "  \"fullPlayerDoTicks\": %d,\n"
            + "  \"playerPushPasses\": %d,\n"
            + "  \"playerContacts\": %d,\n"
            + "  \"minPlayerContacts\": %d,\n"
            + "  \"playerContactSequence64\": \"0x%016X\",\n"
            + "  \"playerVelocityQuantized64\": \"0x%016X\",\n"
            + "  \"keepAliveAcks\": %d,\n"
            + "  \"teleportAcks\": %d,\n"
            + "  \"flowControlAcks\": %d,\n"
            + "  \"flowControlChunks\": %d,\n"
            + "  \"partitionMemoEnabled\": %s,\n"
            + "  \"partitionMemoHits\": %d,\n"
            + "  \"partitionMemoMisses\": %d,\n"
            + "  \"singleTaskWaves\": %d,\n"
            + "  \"multiTaskWaves\": %d,\n"
            + "  \"singleTaskWaveEntities\": %d,\n"
            + "  \"multiTaskWaveEntities\": %d,\n"
            + "  \"instrumentedOverworldEntityPassNanos\": %d,\n"
            + "  \"admissionIncludingPrefetchMs\": %.3f,\n"
            + "  \"checkedInventorySlots\": %d,\n"
            + "  \"hotspotMobsBefore\": %d,\n"
            + "  \"hotspotMobsAfter\": %d,\n"
            + "  \"trackedMobTicks\": %d,\n"
            + "  \"liveHoppers\": %d,\n"
            + "  \"liveVillagers\": %d,\n"
            + "  \"stormTicksExecuted\": %d,\n"
            + "  \"stormStone\": %d,\n"
            + "  \"stormLogs\": %d,\n"
            + "  \"stormXp\": %d,\n"
            + "  \"asyncPlayerDataHits\": %d,\n"
            + "  \"hubChunkBroadcast8100Ms\": %.3f,\n"
            + "  \"sharedChunkPacketHits\": %d,\n"
            + "  \"nettyCompression8100Ms\": %.3f,\n"
            + "  \"compressedTotalBytes\": %d,\n"
            + "  \"zeroCopyNettyPackets\": %d,\n"
            + "  \"deflateMemoEnabled\": %s,\n"
            + "  \"deflateMemoHits\": %d,\n"
            + "  \"deflateMemoPublications\": %d,\n"
            + "  \"deflateMemoRetainedPayloadBytes\": %d,\n"
            + "  \"diagnosticDeflateSha256\": \"%s\",\n"
            + "  \"zlibIntegrityVerified\": %s,\n"
            + "  \"zlibPayloadsComparedByteForByte\": %d,\n"
            + "  \"hotspot100pAvgMspt\": %.3f,\n"
            + "  \"hotspot100pP50Mspt\": %.3f,\n"
            + "  \"hotspot100pP95Mspt\": %.3f,\n"
            + "  \"hotspot100pP99Mspt\": %.3f,\n"
            + "  \"hotspot100pTps\": %.2f,\n"
            + "  \"hotspotObservedTps\": %.3f,\n"
            + "  \"hotspotWindowStartUtc\": \"%s\",\n"
            + "  \"hotspotWindowEndUtc\": \"%s\",\n"
            + "  \"hotspotWindowElapsedNanos\": %d,\n"
            + "  \"hotspotResourcesStart\": %s,\n"
            + "  \"hotspotResourcesEnd\": %s,\n"
            + "  \"hotspotWarmupTicks\": %d,\n"
            + "  \"hotspotMeasureTicks\": %d,\n"
            + "  \"hotspotTickNanos\": %s,\n"
            + "  \"hotspotPlayerSpatialQueries\": %d,\n"
            + "  \"hopper256x80Ms\": %.3f,\n"
            + "  \"hopperEmptySectionSkips\": %d,\n"
            + "  \"explosion16Ms\": %.3f,\n"
            + "  \"explosionBlocksBlownTotal\": %d,\n"
            + "  \"explosionBlocksHash64\": \"0x%016X\",\n"
            + "  \"explosionCacheHits\": %d,\n"
            + "  \"villagerHall128x80Ms\": %.3f,\n"
            + "  \"villagerWindowStartUtc\": \"%s\",\n"
            + "  \"villagerWindowEndUtc\": \"%s\",\n"
            + "  \"workerBranchRequested\": %s,\n"
            + "  \"secondaryPoiRequested\": %s,\n"
            + "  \"sectionOrderChecked\": %s,\n"
            + "  \"localExperiments\": {\"orderedSlots\":%s,\"moveCoords\":%s,\"gateIteration\":%s},\n"
            + "  \"lazyHybridRequested\": %s,\n"
            + "  \"tachyonConfigPolicy\": \"default-on-v2\",\n"
            + "  \"hybridCalibrated\": %s,\n"
            + "  \"hybridDispatches\": %d,\n"
            + "  \"hybridGpuSamples\": %d,\n"
            + "  \"hybridCpuSamples\": %d,\n"
            + "  \"villagerSensorSkips\": %d,\n"
            + "  \"itemXpStorm600x40Ms\": %.3f,\n"
            + "  \"itemXpMergeSkips\": %d,\n"
            + "  \"recipe10000Ms\": %.3f,\n"
            + "  \"recipeMatchedCount\": %d,\n"
            + "  \"recipeHash64\": \"0x%016X\",\n"
            + "  \"recipeCacheHits\": %d,\n"
            + "  \"corruptedSections\": %d\n"
            + "}\n",
            label.replace("\"", "\\\""),
            TachyonCoreMod.MC_VERSION,
            EcosystemCompatController.get().isBenchmarkObserverOnly(),
            Boolean.getBoolean("tachyon.forceVanillaWorldgen"),
            dev.tachyoncore.engine.telemetry.CpsTelemetry.get().getParallelStagesOffloaded(),
            dev.tachyoncore.engine.telemetry.CpsTelemetry.get().getParallelFeatureDagTasks(),
            hubBlockBiomeFingerprint,
            codecInputSha256,
            codecTotalInputBytes,
            SimdKernel.describeTier().replace("\"", "\\\""),
            CompanionModMatrix.get().formatSummary().replace("\"", "\\\""),
            PLAYER_COUNT,
            admittedEmbeddedPlayers,
            deliveredHubChunkPackets,
            encodedHubChunks,encodedHubBytes,
            acceptedLightPairs, chunkWatchSentCount, orderedSentEvents,
            hotspotCircuitBreakerTrips,
            login100PlayersTotalMs,
            INTERACTIONS,
            TachyonLiveCollisionCache.approximationEnabled(),
            actualPlayerTicks,actualPlayerPushPasses,actualPlayerContacts,minPlayerContacts,
            playerContactHash,playerMotionHash,keepAliveAcks,teleportAcks,batchAcks,batchChunks,
            TachyonParallelEntityRunner.isPartitionMemoEnabled(),partitionHits,partitionMisses,
            waveCounters[0],waveCounters[1],waveCounters[2],waveCounters[3],waveCounters[4],
            admissionIncludingPrefetchMs,
            checkedInventorySlots, hotspotMobsBefore, hotspotMobsAfter, trackedMobTickCount, hopperCount, villagerCount,
            stormTicksExecuted, stormStone, stormLogs, stormXp,
            asyncPlayerDataHits,
            hubChunkBroadcast8100Ms,
            sharedChunkPacketHits,
            nettyCompression8100Ms,
            compressedTotalBytes,
            zeroCopyNettyPackets,
            TachyonDeflateCache.ENABLED,memoizedFrames,memoEntries,retainedDeflatePayload,deflateStreamDigest,
            zlibIntegrityVerified,
            zlibRoundtripSampleCount,
            hotspotAvgMspt,
            hotspotP50Mspt,
            hotspotP95Mspt,
            hotspotP99Mspt,
            hotspotTps,
            hotspotTickNanos.length * 1_000_000_000.0 / (windowEndNanos - windowStartNanos),
            windowStartUtc,
            windowEndUtc,
            windowEndNanos - windowStartNanos,
            resourceStart.json(),resourceEnd.json(),
            HOTSPOT_WARMUP_TICKS,
            HOTSPOT_MEASURE_TICKS,
            java.util.Arrays.toString(hotspotTickNanos),
            hotspotPlayerSpatialQueries,
            hopper256x80Ms,
            hopperEmptySectionSkips,
            explosion16Ms,
            explosionBlocksBlownTotal,
            explosionBlocksHash64,
            explosionCacheHits,
            villagerHall128x80Ms,
            villagerWindowStartUtc,villagerWindowEndUtc,
            !EcosystemCompatController.get().isBenchmarkObserverOnly() && !"false".equalsIgnoreCase(System.getProperty("tachyon.chunkThreadGate")),
            !EcosystemCompatController.get().isBenchmarkObserverOnly() && !"false".equalsIgnoreCase(System.getProperty("tachyon.secondaryPoi")),
            INTERACTIONS,
            !EcosystemCompatController.get().isBenchmarkObserverOnly() && !"false".equalsIgnoreCase(System.getProperty("tachyon.orderedSlots")),
            !EcosystemCompatController.get().isBenchmarkObserverOnly() && !"false".equalsIgnoreCase(System.getProperty("tachyon.moveCoords")),
            false,
            !EcosystemCompatController.get().isBenchmarkObserverOnly() && !"false".equalsIgnoreCase(System.getProperty("tachyon.lazyHybrid")),
            dev.tachyoncore.engine.hybrid.HybridComputeRouter.get().isCalibrated(),
            dev.tachyoncore.engine.hybrid.HybridComputeRouter.get().getHybridDispatches(),
            dev.tachyoncore.engine.hybrid.HybridComputeRouter.get().getGpuSamplesEvaluated(),
            dev.tachyoncore.engine.hybrid.HybridComputeRouter.get().getCpuSamplesEvaluated(),
            villagerSensorSkips,
            itemXpStorm600x40Ms,
            itemXpMergeSkips,
            recipe10000Ms,
            recipeMatchedCount,
            recipeHash64,
            recipeCacheHits,
            audit.corruptedSections()
        );
        if (!outPath.isEmpty()) {
            Path p = Paths.get(outPath);
            if (p.getParent() != null) {
                Files.createDirectories(p.getParent());
            }
            Files.writeString(p, json);
        }
        String profilePath = System.getProperty("tachyon.mmo.profile", "");
        if (!profilePath.isEmpty()) {
            jdk.jfr.Recording profile = jdk.jfr.FlightRecorder.getFlightRecorder().getRecordings().stream()
                    .filter(recording -> "tachyon_hotspot".equals(recording.getName()))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Missing benchmark JFR recording"));
            profile.stop();
            profile.dump(Paths.get(profilePath));
            profile.close();
        }
        System.out.println("[TachyonCore-MMOBench] Report:\n" + json);
        System.out.println("[TachyonCore-MMOBench] BENCH_PASSED");
        haltClean(server);
    }

    private static void haltClean(MinecraftServer server) {
        // Let Minecraft finish saving. Process-level timeouts are handled by the runner.
        server.halt(false);
    }
}
