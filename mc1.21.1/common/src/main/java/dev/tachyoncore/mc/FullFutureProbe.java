package dev.tachyoncore.mc;

import dev.tachyoncore.mc.mixin.FullFutureProbeAccessor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** Fixture-only concurrent native FEATURES-to-FULL promotion within one owner server tick. */
public final class FullFutureProbe {
    private static final int TARGET_COUNT=16;
    private static final long TIMEOUT_NANOS=25_000_000_000L;
    private static final long IDLE_PARK_NANOS=100_000L;

    private FullFutureProbe() {}

    /**
     * Each target is initially resident FEATURES but not FULL. A bounded queue window is refilled
     * after observed native completions. No world ticks, joins, forced chunks, or ticket resets.
     * The caller owns the isolated lab, preconditions, stop, save and independent state assessment.
     */
    public static Map<String,Object> measure(ServerLevel level,int[][] orderedTargets,int width,
            List<ChunkAccess> completedInOrder) {
        MinecraftServer server=level.getServer();
        if (!Boolean.getBoolean("tachyon.fullQueue.probe") || !server.isDedicatedServer() || !server.isSameThread()
            || !"127.0.0.1".equals(server.getLocalIp()) || server.overworld()!=level
            || !server.getPlayerList().getPlayers().isEmpty())
            throw new IllegalStateException("FULL future probe requires its isolated loopback overworld owner");
        if ((width!=4 && width!=16) || orderedTargets.length!=TARGET_COUNT || !completedInOrder.isEmpty())
            throw new IllegalArgumentException("Need 16 ordered targets, width 4 or 16, and an empty result sink");

        ServerChunkCache source=level.getChunkSource();
        if (!((Object)source instanceof FullFutureProbeAccessor accessor))
            throw new IllegalStateException("Native owner enqueue diagnostic is not bound");
        Request[] requests=verifyInitiallyFeatures(source,orderedTargets);
        IdentityHashMap<CompletableFuture<ChunkResult<ChunkAccess>>,Boolean> uniqueFutures=new IdentityHashMap<>();
        int admitted=0,completed=0,peakPending=0,initialWavePending=0,polls=0,progressPolls=0,idleParks=0;
        long maxCallback=0L,idleParkWallNanos=0L;
        long gameTime=level.getGameTime();
        int gameTick=server.getTickCount();
        long started=System.nanoTime();
        while (completed<TARGET_COUNT) {
            checkDeadline(started,admitted,completed);
            for (int i=0;i<admitted;i++) {
                Request request=requests[i];
                Completion result=request.completion;
                if (request.full==null && result!=null) {
                    if (result.error!=null)
                        throw new IllegalStateException("Exceptional native FULL future for "+request.coord(),result.error);
                    ChunkAccess chunk=result.value==null ? null : result.value.orElse(null);
                    if (!(chunk instanceof LevelChunk full) || full.getPos().x!=request.x || full.getPos().z!=request.z
                        || full.getLevel()!=level || full.getPersistedStatus()!=ChunkStatus.FULL || !full.isLightCorrect()) {
                        throw new IllegalStateException("Unexpected native FULL result for "+request.coord()+": "
                            +(result.value==null ? "null" : result.value.getError()));
                    }
                    request.full=full;
                    request.completedObservedNanos=System.nanoTime()-started;
                    maxCallback=Math.max(maxCallback,result.observedNanos);
                    ++completed;
                }
            }
            while (admitted<TARGET_COUNT && admitted-completed<width) {
                checkDeadline(started,admitted,completed);
                Request request=requests[admitted];
                // Leading requests can initialize lighting in neighboring targets. Reject only
                // missing/degraded state or FULL promotion before this target's explicit request.
                ChunkStatus before=residentNotFull(source,request.x,request.z);
                request.stageAtInvoke=before.toString();
                request.invokeNanos=System.nanoTime()-started;
                CompletableFuture<ChunkResult<ChunkAccess>> future=accessor.tachyon$enqueueNativeFullFuture(
                    request.x,request.z,ChunkStatus.FULL,true);
                request.returnNanos=System.nanoTime()-started;
                if (future==null || uniqueFutures.put(future,Boolean.TRUE)!=null)
                    throw new IllegalStateException("Missing or shared native FULL future for "+request.coord());
                request.future=future;
                request.doneOnReturn=future.isDone();
                future.whenComplete((value,error) -> request.completion=
                    new Completion(System.nanoTime()-started,value,error,Thread.currentThread().getName()));
                ++admitted;
                int pending=0;
                // Futures can only transition to done. These not-done observations are a lower
                // bound on overlap at the start of the sample, not the number of worker threads.
                for (int i=0;i<admitted;i++) if (!requests[i].future.isDone()) ++pending;
                request.pendingAfterAdmission=pending;
                peakPending=Math.max(peakPending,pending);
                if (admitted==width) initialWavePending=pending;
            }
            if (completed==TARGET_COUNT) break;
            boolean harvestable=false;
            for (int i=0;i<admitted;i++) {
                Request r=requests[i];
                if (r.full==null && r.completion!=null) {
                    harvestable=true;
                    break;
                }
            }
            if (harvestable) continue;
            ++polls;
            if (source.pollTask()) ++progressPolls;
            else {
                ++idleParks;
                long parked=System.nanoTime();
                LockSupport.parkNanos(Math.min(IDLE_PARK_NANOS,TIMEOUT_NANOS-(parked-started)));
                idleParkWallNanos+=System.nanoTime()-parked;
            }
        }
        long elapsed=System.nanoTime()-started;
        if (elapsed>TIMEOUT_NANOS || admitted!=TARGET_COUNT || completed!=TARGET_COUNT || peakPending<2
            || peakPending>width || level.getGameTime()!=gameTime || server.getTickCount()!=gameTick
            || !server.getPlayerList().getPlayers().isEmpty())
            throw new IllegalStateException("Missing bounded simultaneous FULL proof or fixture lost tick isolation");

        List<Map<String,Object>> raw=new ArrayList<>(TARGET_COUNT);
        List<ChunkAccess> exact=new ArrayList<>(TARGET_COUNT);
        int index=0;
        for (Request request : requests) {
            Completion completion=request.completion;
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("index",index++);
            row.put("x",request.x);
            row.put("z",request.z);
            row.put("initialStage",request.initialStage);
            row.put("stageAtInvoke",request.stageAtInvoke);
            row.put("invokeNanos",request.invokeNanos);
            row.put("returnNanos",request.returnNanos);
            row.put("callbackNanos",completion.observedNanos);
            row.put("ownerObservedNanos",request.completedObservedNanos);
            row.put("callbackThread",completion.thread);
            row.put("doneOnReturn",request.doneOnReturn);
            row.put("pendingAfterAdmission",request.pendingAfterAdmission);
            raw.add(row);
            exact.add(request.full);
        }
        completedInOrder.addAll(exact); // Exact future results in target order, not a cache re-lookup.
        Map<String,Object> report=new LinkedHashMap<>();
        report.put("scope","one owner tick; fixed residence before native FULL promotion; no players");
        report.put("entryPoint","ServerChunkCache.getChunkFutureMainThread");
        report.put("targetCount",TARGET_COUNT);
        report.put("width",width);
        report.put("invocations",admitted);
        report.put("completed",completed);
        report.put("peakActuallyPending",peakPending);
        report.put("initialWavePending",initialWavePending);
        report.put("ownerQueuePolls",polls);
        report.put("ownerQueueProgressPolls",progressPolls);
        report.put("idleParks",idleParks);
        report.put("idleParkWallNanos",idleParkWallNanos);
        report.put("elapsedNanos",elapsed);
        report.put("lastCallbackNanos",maxCallback);
        report.put("deadlineNanos",TIMEOUT_NANOS);
        report.put("worldTime",gameTime);
        report.put("gameTick",gameTick);
        report.put("targets",raw);
        return report;
    }

    private static Request[] verifyInitiallyFeatures(ServerChunkCache source,int[][] orderedTargets) {
        Request[] result=new Request[TARGET_COUNT];
        Set<Long> all=new HashSet<>();
        int minX=Integer.MAX_VALUE,maxX=Integer.MIN_VALUE,minZ=Integer.MAX_VALUE,maxZ=Integer.MIN_VALUE;
        for (int i=0;i<TARGET_COUNT;i++) {
            int[] point=orderedTargets[i];
            if (point==null || point.length!=2 || !all.add(ChunkPos.asLong(point[0],point[1])))
                throw new IllegalArgumentException("Missing or duplicate FULL target "+i);
            int x=point[0],z=point[1];
            minX=Math.min(minX,x);
            maxX=Math.max(maxX,x);
            minZ=Math.min(minZ,z);
            maxZ=Math.max(maxZ,z);
            ChunkStatus stage=residentNotFull(source,x,z);
            if (stage!=ChunkStatus.FEATURES) throw new IllegalStateException("Target did not start at FEATURES: "+x+","+z);
            result[i]=new Request(x,z,stage.toString());
        }
        if ((long)maxX-minX!=3L || (long)maxZ-minZ!=3L)
            throw new IllegalArgumentException("Diagnostic requires one complete 4x4 interior");
        return result;
    }

    private static ChunkStatus residentNotFull(ServerChunkCache source,int x,int z) {
        // In this pinned native runtime getChunkForLighting reads the holder's completed
        // INITIALIZE_LIGHT parent (FEATURES) without generating, blocking, or adding a ticket.
        if (source.getChunkNow(x,z)!=null || !(source.getChunkForLighting(x,z) instanceof ChunkAccess resident)
            || resident.getPos().x!=x || resident.getPos().z!=z) {
            throw new IllegalStateException("Expected resident not-FULL target at "+x+","+z);
        }
        ChunkStatus stage=resident.getPersistedStatus();
        if (!stage.isOrAfter(ChunkStatus.FEATURES) || stage==ChunkStatus.FULL)
            throw new IllegalStateException("Unexpected resident status "+stage+" at "+x+","+z);
        return stage;
    }

    private static void checkDeadline(long start,int admitted,int completed) {
        if (System.nanoTime()-start>=TIMEOUT_NANOS || Thread.currentThread().isInterrupted())
            throw new IllegalStateException("FULL future probe deadline or interruption: admitted="+admitted+", completed="+completed);
    }

    private static final class Request {
        final int x,z;
        final String initialStage;
        String stageAtInvoke;
        CompletableFuture<ChunkResult<ChunkAccess>> future;
        volatile Completion completion;
        LevelChunk full;
        long invokeNanos,returnNanos,completedObservedNanos;
        int pendingAfterAdmission;
        boolean doneOnReturn;

        Request(int x,int z,String initialStage) {
            this.x=x;
            this.z=z;
            this.initialStage=initialStage;
        }
        String coord() { return x+","+z; }
    }

    private record Completion(long observedNanos,ChunkResult<ChunkAccess> value,Throwable error,String thread) {}
}
