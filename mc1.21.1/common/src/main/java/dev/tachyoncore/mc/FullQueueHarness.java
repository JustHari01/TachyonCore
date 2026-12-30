package dev.tachyoncore.mc;

import com.google.gson.Gson;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Owner-thread loader diagnostic, not natural player streaming. Pre-stage each
 * 6x6 FEATURES footprint in a fixed order before submitting completion futures
 * for its 4x4 interior. Keep setup time and full-promotion time separate.
 */
public final class FullQueueHarness {
    private static final int[] ORIGINS={120,184};
    private static final AtomicBoolean STARTED=new AtomicBoolean();
    private static final Gson JSON=new Gson();

    private FullQueueHarness() {}

    public static void tick(MinecraftServer server) {
        if (!STARTED.compareAndSet(false,true)) return;
        if (!TachyonFrontierProbe.ownedLab(server)) {
            System.out.println("[TachyonFullQueue] REFUSED");
            return;
        }
        try {
            ServerLevel level=server.overworld();
            boolean reversed=Boolean.getBoolean("tachyon.fullQueue.reverse");
            if (!Boolean.getBoolean("tachyon.forceVanillaWorldgen") || !"4".equals(System.getProperty("max.bg.threads"))
                    || server.getTickCount()!=1) throw new IllegalStateException("Unexpected fixture");
            long clock=level.getGameTime();
            var result=new LinkedHashMap<String,Object>();
            result.put("mcVersion","1.21.1");
            result.put("protocol","fixed-features-interior-16-v1");
            result.put("observer",Boolean.getBoolean("tachyon.benchmarkObserverOnly"));
            result.put("loader",TachyonCoreMod.getActiveLoader());
            result.put("seed",level.getSeed());
            result.put("worldTime",clock);
            result.put("serverTick",server.getTickCount());
            result.put("reverse",reversed);
            result.put("maxBgSetting",4);
            for(int c:ORIGINS) {
                Path region=Path.of("generated-world","region","r."+(c>>5)+"."+(c>>5)+".mca");
                if (!Files.notExists(region)) throw new IllegalStateException("Not an absent region "+region);
            }
            var tests=new ArrayList<Map<String,Object>>();
            for(int i=0;i<2;i++) {
                int width=(i==0)^reversed ? 16 : 4;
                tests.add(one(level,ORIGINS[i],width));
                if(level.getGameTime()!=clock || server.getTickCount()!=1 || !server.getPlayerList().getPlayers().isEmpty())
                    throw new IllegalStateException("Clock or peer count changed");
            }
            if(CpsTelemetry.get().getParallelStagesOffloaded()!=0 || CpsTelemetry.get().getParallelFeatureDagTasks()!=0)
                throw new IllegalStateException("Unexpected parallel decoration treatment");
            result.put("cases",tests);
            result.put("offloads",0);
            result.put("completed",true);
            System.out.println("[TachyonFullQueue] REPORT "+JSON.toJson(result));
        } catch (Throwable t) {
            System.err.println("[TachyonFullQueue] FAILED "+t);
            t.printStackTrace(System.err);
        } finally {
            server.halt(false);
        }
    }

    private static Map<String,Object> one(ServerLevel level,int c,int width) throws Exception {
        var source=level.getChunkSource();
        var out=new LinkedHashMap<String,Object>();
        out.put("origin",c);
        out.put("limit",width);
        int[][] targets=new int[16][2];
        int i=0;
        for (int x=c;x<c+4;x++) for (int z=c;z<c+4;z++) targets[i++]=new int[]{x,z};
        for(int x=c-1;x<=c+4;x++) for(int z=c-1;z<=c+4;z++) {
            if (source.getChunkNow(x,z)!=null) throw new IllegalStateException("Prematurely resident FULL");
        }
        var targetsAtFeatures=new ArrayList<ChunkAccess>();
        long start=System.nanoTime();
        for (int x=c-1;x<=c+4;x++) for(int z=c-1;z<=c+4;z++) {
            ChunkAccess at=TachyonFrontierProbe.require(source,x,z,ChunkStatus.CARVERS);
            if(at.getPersistedStatus()!=ChunkStatus.CARVERS) throw new IllegalStateException("Expected CARVERS");
        }
        long features=System.nanoTime();
        for (int x=c-1;x<=c+4;x++) for(int z=c-1;z<=c+4;z++) {
            ChunkAccess at=TachyonFrontierProbe.require(source,x,z,ChunkStatus.FEATURES);
            if(at.getPersistedStatus()!=ChunkStatus.FEATURES) throw new IllegalStateException("Expected FEATURES");
            if(x>=c && z>=c && x<c+4 && z<c+4) targetsAtFeatures.add(at);
        }
        long prepared=System.nanoTime();
        out.put("prepareThroughCarversNs",features-start);
        out.put("carversToFeaturesNs",prepared-features);
        out.put("prepared",36);
        var hash=new TachyonFrontierProbe.Canonical();
        out.put("features",snapshots(hash,targetsAtFeatures,ChunkStatus.FEATURES));
        var completed=new ArrayList<ChunkAccess>(16);
        out.put("startUtc",Instant.now().toString());
        var proof=FullFutureProbe.measure(level,targets,width,completed);
        out.put("endUtc",Instant.now().toString());
        out.put("receipts",proof);
        out.put("full",snapshots(hash,completed,ChunkStatus.FULL));
        return out;
    }

    private static List<Map<String,Object>> snapshots(TachyonFrontierProbe.Canonical proof,
            List<ChunkAccess> targets,ChunkStatus phase) {
        if(targets.size()!=16) throw new IllegalStateException("Expected 16 interior targets");
        var records=new ArrayList<Map<String,Object>>();
        for(ChunkAccess at:targets) {
            if(at.getPersistedStatus()!=phase)
                throw new IllegalStateException("Unexpected witness phase "+at.getPersistedStatus());
            records.add(proof.fingerprint(at));
        }
        return records;
    }
}
