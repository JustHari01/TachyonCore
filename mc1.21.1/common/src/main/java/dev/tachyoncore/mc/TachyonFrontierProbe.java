package dev.tachyoncore.mc;

import com.google.gson.Gson;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Diagnostic-only, cold deterministic-order probe. No claims of speed, natural-world behavior
 * or cross-order equivalence. The launcher must separately verify the authorized fixture clone.
 */
public final class TachyonFrontierProbe {
    private static final boolean ENABLED=Boolean.getBoolean("tachyon.frontier.probe");
    private static final long SEED=20261216999L;
    private static final String TEMPLATE="fcfdcfe0976436a869ded6bf542491d7d39efe33c15ec3d0160267efeccc25f0";
    private static final int WITNESS_X=120;
    private static final int WITNESS_Z=139;
    private static final int[][] TARGETS={{120,139},{121,139},{120,138},{121,138}};
    private static final BlockPos[] SAMPLES={
        new BlockPos(1924,48,2224),new BlockPos(1928,48,2224),new BlockPos(1923,48,2208),
        new BlockPos(1930,48,2208),new BlockPos(1936,48,2224)
    };
    private static final AtomicBoolean STARTED=new AtomicBoolean();
    private static final Gson JSON=new Gson();
    private static volatile Trace active;

    private TachyonFrontierProbe() {}

    /** Called at server tick end. Returns true in this dedicated diagnostic even if already handled. */
    public static boolean tick(MinecraftServer server) {
        if (!ENABLED) return false;
        if (!STARTED.compareAndSet(false,true)) return true;
        String order=System.getProperty("tachyon.frontier.order","");
        boolean forcedVanilla=Boolean.getBoolean("tachyon.forceVanillaWorldgen");
        boolean fixedHalo=Boolean.getBoolean("tachyon.frontier.fixedHalo");
        boolean observer=EcosystemCompatController.get().isBenchmarkObserverOnly();
        if (!ownedLab(server)) {
            emit("RESULT",Map.of("ok",false,"state","REFUSED","order",order,"seed",server.overworld().getSeed(),
                "forcedVanilla",forcedVanilla,"completed",0,"stageRecords",0,"traceEvents",0,
                "shutdown","not_requested","reason","Requires the authorized loopback clone, exact seed and no peers"));
            return true;
        }
        ServerLevel world=server.overworld();
        Trace trace=new Trace(world);
        boolean captured=false;
        int stages=0;
        int completed=0;
        String error=null;
        try {
            if (!order.equals("A") && !order.equals("B")) throw new IllegalArgumentException("Expected order A or B");
            if ((!observer && !fixedHalo) || !forcedVanilla || !"1".equals(System.getProperty("max.bg.threads"))
                || EcosystemCompatController.get().shouldApplyParallelWorldgenMixin()) {
                throw new IllegalStateException("Require observer (or fixed halo), forced vanilla worldgen and max.bg.threads=1");
            }
            ServerChunkCache chunks=world.getChunkSource();
            // The four requests and all their direct neighbors lie inside this absent MCA file.
            Path region=worldRoot(server).resolve("region/r.3.4.mca");
            if (!Files.notExists(region)) throw new IllegalStateException("Expected a pristine target region");
            for (int x=119;x<=122;x++) for (int z=137;z<=140;z++) {
                if (chunks.getChunkNow(x,z)!=null) throw new IllegalStateException("Target halo already FULL");
            }
            long gameTime=world.getGameTime();
            int tick=server.getTickCount();
            long stageOffloads=CpsTelemetry.get().getParallelStagesOffloaded();
            long featureTasks=CpsTelemetry.get().getParallelFeatureDagTasks();
            if (stageOffloads!=0 || featureTasks!=0) throw new IllegalStateException("Non-vanilla worldgen already observed");

            List<List<Integer>> requests=new ArrayList<>();
            for (int i=0;i<TARGETS.length;i++) {
                int[] point=TARGETS[order.equals("A") ? i : TARGETS.length-1-i];
                requests.add(List.of(point[0],point[1]));
            }
            emit("CONFIG",Map.ofEntries(Map.entry("order",order),Map.entry("seed",SEED),Map.entry("templateSha256",TEMPLATE),
                Map.entry("backgroundWorkers",1),Map.entry("requests",requests),Map.entry("featureTraceCenter",List.of(WITNESS_X,WITNESS_Z)),
                Map.entry("featureTraceUnion",List.of(119,137,122,140)),Map.entry("pristineRegion","r.3.4.mca"),
                Map.entry("worldTime",gameTime),Map.entry("tick",tick),Map.entry("fixedHalo",fixedHalo),Map.entry("observer",observer)));

            active=trace;
            trace.phase="CARVERS";
            Map<Long,ChunkAccess> selected=new LinkedHashMap<>();
            // Fixed ordering across A/B; CARVERS needs no later stage. Pre-stage the 2x2 union halo.
            for (int x=119;x<=122;x++) for (int z=137;z<=140;z++) {
                ChunkAccess chunk=require(chunks,x,z,ChunkStatus.CARVERS);
                if (chunk.getPersistedStatus()!=ChunkStatus.CARVERS)
                    throw new IllegalStateException("Unexpected pre-FEATURES status at "+x+","+z);
                if (isTarget(x,z)) selected.put(ChunkPos.asLong(x,z),chunk);
            }
            if (trace.size()!=0) throw new IllegalStateException("FEATURES reached inside CARVERS phase");
            Canonical canonical=new Canonical();
            emitStage("CARVERS",selected,canonical,gameTime,tick);
            ++stages;

            for (ChunkStatus stage : new ChunkStatus[]{ChunkStatus.FEATURES,ChunkStatus.FULL}) {
                String phase=stage==ChunkStatus.FEATURES ? "FEATURES" : "FULL";
                trace.phase=phase;
                selected.clear();
                if (fixedHalo && stage==ChunkStatus.FEATURES) {
                    // Only change FEATURES: complete the entire neighbor union in one fixed order
                    // before hashing any selected target. FULL retains its original A/B request path.
                    for (int x=119;x<=122;x++) for (int z=137;z<=140;z++) {
                        ChunkAccess chunk=require(chunks,x,z,ChunkStatus.FEATURES);
                        if (chunk.getPersistedStatus()!=ChunkStatus.FEATURES)
                            throw new IllegalStateException("Target halo reached "+chunk.getPersistedStatus()+" before FULL at "+x+","+z);
                        if (isTarget(x,z)) selected.put(ChunkPos.asLong(x,z),chunk);
                    }
                    trace.verifyFixedHalo();
                    if (CpsTelemetry.get().getParallelStagesOffloaded()!=0L || CpsTelemetry.get().getParallelFeatureDagTasks()!=0L)
                        throw new IllegalStateException("Parallel worldgen entered the fixed FEATURES phase");
                } else {
                    for (List<Integer> point : requests) {
                        int x=point.get(0);
                        int z=point.get(1);
                        selected.put(ChunkPos.asLong(x,z),require(chunks,x,z,stage));
                        if (stage==ChunkStatus.FULL) ++completed;
                    }
                }
                if (world.getGameTime()!=gameTime || server.getTickCount()!=tick)
                    throw new IllegalStateException("World tick advanced within the cold probe");
                emitStage(phase,selected,canonical,gameTime,tick);
                ++stages;
            }
            if (world.getGameTime()!=gameTime || server.getTickCount()!=tick || !server.getPlayerList().getPlayers().isEmpty()
                || CpsTelemetry.get().getParallelStagesOffloaded()!=0L || CpsTelemetry.get().getParallelFeatureDagTasks()!=0L) {
                throw new IllegalStateException("Probe lost its no-peers, same-tick vanilla isolation");
            }
            // Re-run the fixed verification after FULL; a late halo decorator invalidates the receipt.
            trace.verify(fixedHalo);
            captured=true;
        } catch (Throwable failure) {
            error=failure.getClass().getSimpleName()+": "+String.valueOf(failure.getMessage());
        } finally {
            active=null;
            try {
                List<TraceEvent> events=trace.close();
                for (TraceEvent event : events) emit("TRACE",Map.of("seq",event.seq,"phase",event.phase,"edge",event.edge,
                    "x",event.x,"z",event.z,"thread",event.thread,"threadId",event.threadId,"witnessHalo",event.witnessHalo));
                emit("RESULT",Map.of("ok",captured,"state",captured ? "CAPTURED" : "FAILED","order",order,"seed",SEED,
                    "forcedVanilla",forcedVanilla,"completed",completed,"stageRecords",stages,"traceEvents",events.size(),
                    "shutdown","requested","reason",captured ? "unscored diagnostic" : error==null ? "Unspecified" : error));
            } finally {
                server.halt(false);
            }
        }
        return true;
    }

    static boolean ownedLab(MinecraftServer server) {
        if (!server.isDedicatedServer() || !server.isSameThread() || !"127.0.0.1".equals(server.getLocalIp())
            || !server.getPlayerList().getPlayers().isEmpty() || server.overworld().getSeed()!=SEED
            || !TEMPLATE.equals(System.getProperty("tachyon.frontier.templateSha256"))) return false;
        try {
            Path cwd=Path.of("").toRealPath();
            Path expected=cwd.resolve("generated-world");
            if (!worldRoot(server).toRealPath().equals(expected)) return false;
            for (Path p=cwd.getParent();p!=null && p.getParent()!=null;p=p.getParent()) {
                if (p.endsWith("runs") && p.getParent().endsWith("bench")) return true;
            }
        } catch (IOException ignored) {
            return false;
        }
        return false;
    }

    private static Path worldRoot(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
    }

    static ChunkAccess require(ServerChunkCache source,int x,int z,ChunkStatus status) {
        // Main-thread getChunk waits through the actual loader's managed task pump.
        ChunkAccess result=source.getChunk(x,z,status,true);
        if (result==null || result.getPos().x!=x || result.getPos().z!=z
            || !result.getPersistedStatus().isOrAfter(status)) {
            throw new IllegalStateException("Did not obtain "+status+" at "+x+","+z);
        }
        return result;
    }

    private static boolean isTarget(int x,int z) {
        for (int[] point : TARGETS) {
            if (x==point[0] && z==point[1]) return true;
        }
        return false;
    }

    private static void emitStage(String phase,Map<Long,ChunkAccess> selected,Canonical canonical,long time,int tick) {
        List<Map<String,Object>> states=new ArrayList<>();
        for (int[] point : TARGETS) {
            ChunkAccess c=selected.get(ChunkPos.asLong(point[0],point[1]));
            if (c==null) throw new IllegalStateException("Missing hash target "+point[0]+","+point[1]);
            states.add(canonical.fingerprint(c));
        }
        List<Map<String,Object>> samples=new ArrayList<>();
        for (BlockPos pos : SAMPLES) {
            ChunkAccess c=selected.get(ChunkPos.asLong(pos.getX() >> 4,pos.getZ() >> 4));
            if (c==null) throw new IllegalStateException("Sample outside captured chunks");
            BlockState state=c.getBlockState(pos);
            samples.add(Map.of("pos",List.of(pos.getX(),pos.getY(),pos.getZ()),"block",Canonical.blockName(state)));
        }
        emit("STAGE",Map.of("stage",phase,"tick",tick,"worldTime",time,"encoding","v1-y-z-x-name-state-nul",
            "chunks",states,"samples",samples));
    }

    private static void emit(String kind,Object data) {
        System.out.println("[TachyonFrontierProbe] "+kind+" "+JSON.toJson(data));
    }

    /** Observer trace only: do not read or queue other chunks from inside a generation task. */
    public static void featureStage(ServerLevel level,ChunkAccess chunk,boolean entering) {
        Trace trace=active;
        if (trace==null || level!=trace.world) return;
        ChunkPos p=chunk.getPos();
        if (p.x>=119 && p.x<=122 && p.z>=137 && p.z<=140) trace.record(p,entering);
    }

    private record TraceEvent(int seq,String phase,String edge,int x,int z,String thread,long threadId,boolean witnessHalo) {}

    private static final class Trace {
        final ServerLevel world;
        volatile String phase="SETUP";
        private boolean overflow;
        private boolean closed;
        private final List<TraceEvent> events=new ArrayList<>();
        Trace(ServerLevel world) { this.world=world; }

        synchronized void record(ChunkPos p,boolean entering) {
            if (closed) return;
            if (events.size()==128) {
                overflow=true;
                return;
            }
            events.add(new TraceEvent(events.size()+1,phase,entering ? "enter" : "return",p.x,p.z,
                Thread.currentThread().getName(),Thread.currentThread().threadId(),
                Math.abs(p.x-WITNESS_X)<=1 && Math.abs(p.z-WITNESS_Z)<=1));
        }

        synchronized int size() { return events.size(); }
        synchronized List<TraceEvent> close() {
            closed=true;
            return List.copyOf(events);
        }

        synchronized void verifyFixedHalo() {
            if (overflow || events.size()!=32)
                throw new IllegalStateException("Expected precisely 32 fixed FEATURES boundary events, found "+events.size());
            for (int i=0;i<16;i++) {
                int x=119+i/4;
                int z=137+i%4;
                TraceEvent enter=events.get(i*2);
                TraceEvent exit=events.get(i*2+1);
                if (enter.x!=x || enter.z!=z || exit.x!=x || exit.z!=z
                    || !enter.phase.equals("FEATURES") || !exit.phase.equals("FEATURES")
                    || !enter.edge.equals("enter") || !exit.edge.equals("return")
                    // The worker suffix is a creation sequence, not a concurrency limit.
                    // Ordered non-overlapping pairs are the invariant. Require same
                    // thread ID and name for each call, not across separate calls.
                    || !enter.thread.matches("Worker-Main-[1-9][0-9]*") || !enter.thread.equals(exit.thread)
                    || enter.threadId<=0 || enter.threadId!=exit.threadId) {
                    throw new IllegalStateException("Fixed FEATURES trace departed from serialized x-major order at "+x+","+z);
                }
            }
        }

        synchronized void verify(boolean fixedHalo) {
            closed=true;
            if (fixedHalo) {
                verifyFixedHalo();
                return;
            }
            if (overflow) throw new IllegalStateException("FEATURES trace overflow");
            int[] outstanding=new int[16];
            int[] completed=new int[16];
            for (TraceEvent event : events) {
                int index=(event.x-119)*4+(event.z-137);
                if (event.edge.equals("enter")) ++outstanding[index];
                else {
                    if (--outstanding[index]<0) throw new IllegalStateException("Unpaired FEATURES return for "+event.x+","+event.z);
                    ++completed[index];
                }
            }
            for (int pending : outstanding)
                if (pending!=0) throw new IllegalStateException("Unpaired FEATURES entry at receipt");
            for (int[] point : TARGETS) {
                int index=(point[0]-119)*4+(point[1]-137);
                if (completed[index]!=1) throw new IllegalStateException("Expected one FEATURES continuation for "+point[0]+","+point[1]);
            }
        }
    }

    static final class Canonical {
        private final Map<BlockState,byte[]> blocks=new IdentityHashMap<>();
        private final Map<Holder<Biome>,byte[]> biomes=new IdentityHashMap<>();

        Map<String,Object> fingerprint(ChunkAccess chunk) {
            MessageDigest blockDigest=sha256();
            MessageDigest biomeDigest=sha256();
            int nBlocks=0;
            int nBiomes=0;
            for (LevelChunkSection section : chunk.getSections()) {
                if (section==null) throw new IllegalStateException("Unexpected missing chunk section");
                section.acquire();
                try {
                    for (int y=0;y<16;y++) for (int z=0;z<16;z++) for (int x=0;x<16;x++) {
                        BlockState state=section.getBlockState(x,y,z);
                        blockDigest.update(blocks.computeIfAbsent(state,s -> field(blockName(s))));
                        ++nBlocks;
                    }
                    for (int y=0;y<4;y++) for (int z=0;z<4;z++) for (int x=0;x<4;x++) {
                        Holder<Biome> biome=section.getNoiseBiome(x,y,z);
                        biomeDigest.update(biomes.computeIfAbsent(biome,h -> field(h.unwrapKey().orElseThrow().location().toString())));
                        ++nBiomes;
                    }
                } finally {
                    section.release();
                }
            }
            return Map.of("x",chunk.getPos().x,"z",chunk.getPos().z,"minY",chunk.getMinBuildHeight(),
                "status",chunk.getPersistedStatus().toString(),"blockCells",nBlocks,"quartBiomeCells",nBiomes,
                "blocksSha256",HexFormat.of().formatHex(blockDigest.digest()),
                "biomesSha256",HexFormat.of().formatHex(biomeDigest.digest()));
        }

        static String blockName(BlockState state) {
            StringBuilder name=new StringBuilder(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
            if (!state.getProperties().isEmpty()) {
                name.append('[');
                boolean first=true;
                for (Property<?> p : state.getProperties().stream().sorted(Comparator.comparing((Property<?> property) -> property.getName())).toList()) {
                    if (!first) name.append(',');
                    name.append(p.getName()).append('=').append(value(state,p));
                    first=false;
                }
                name.append(']');
            }
            return name.toString();
        }

        private static <T extends Comparable<T>> String value(BlockState state,Property<T> property) {
            return property.getName(state.getValue(property));
        }

        private static byte[] field(String name) {
            return (name+"\0").getBytes(StandardCharsets.UTF_8);
        }

        private static MessageDigest sha256() {
            try {
                return MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }
}
