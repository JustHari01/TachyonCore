package dev.tachyoncore.mc;

import dev.tachyoncore.engine.scheduler.TachyonWorkerThread;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** Read-only worker calls, outside all benchmark windows. Only the main thread pumps native tasks. */
final class WorkerLookupCanary {
    private WorkerLookupCanary() {}
    static void verify(ServerLevel level) throws Exception {
        GameplayCanary.requireLab(level.getServer());
        ServerChunkCache cache=level.getChunkSource();
        LevelChunk hot=cache.getChunkNow(0,0);
        LevelChunk different=cache.getChunkNow(1,0);
        if(hot==null || different==null || !cache.isPositionTicking(ChunkPos.asLong(0,0)))
            throw new IllegalStateException("No resident ticking hub");
        // C3 already created these chunks but they are outside the loaded player/forceload area.
        ChunkAccess outside=cache.getChunk(20,20,ChunkStatus.FULL,false);
        if(outside==null || cache.isPositionTicking(ChunkPos.asLong(20,20)))
            throw new IllegalStateException("No non-ticking FULL witness");
        if(cache.getChunk(840,-834,ChunkStatus.FULL,false)!=null)
            throw new IllegalStateException("Absent witness is loaded");
        boolean active=!Boolean.getBoolean("tachyon.benchmarkObserverOnly");
        LevelChunk wrongDimension=new LevelChunk(level.getServer().getLevel(Level.NETHER),new ChunkPos(0,0));
        var answer=new FutureTask<Boolean>(() -> {
            TachyonWorkerThread self=(TachyonWorkerThread)Thread.currentThread();
            int dim=System.identityHashCode(level);
            long epoch=TickTelemetry.get().getTickEpoch();
            long key=ChunkPos.asLong(0,0);
            self.storeChunk(dim,key,epoch,wrongDimension);
            require(cache.getChunk(0,0,ChunkStatus.FULL,false)==hot,"Wrong dimension");
            self.storeChunk(dim,key,epoch,different);
            require(cache.getChunk(0,0,ChunkStatus.FULL,true)==hot,"Wrong position");
            require(cache.getChunk(0,0,ChunkStatus.FULL,false)==hot,"Resident repeat");
            boolean hit=self.lookupChunk(dim,key,epoch)==hot;
            require(hit==active,"Expected worker hit or untouched observer");
            require(cache.getChunk(20,20,ChunkStatus.FULL,false)==outside,"Loaded non-ticking reference lost");
            require(cache.getChunk(840,-834,ChunkStatus.FULL,false)==null,"Unexpected allocation on miss");
            return hit;
        });
        var worker=new TachyonWorkerThread(answer,"TachyonProbe-ChunkRead",0);
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(7);
        int tasks=0;
        worker.start();
        while(!answer.isDone() && System.nanoTime()<deadline) {
            boolean ran=cache instanceof TachyonChunkPumpAccessor pump ? pump.tachyon$pollQueueOnlyTask() : cache.pollTask();
            if(ran) ++tasks;
            else LockSupport.parkNanos(100_000L);
        }
        if(!answer.isDone()) throw new IllegalStateException("Worker fallback stalled");
        boolean hit=answer.get(1,TimeUnit.SECONDS);
        worker.join(1000);
        require(!worker.isAlive() && tasks>=2,"Worker did not close with both native fallbacks");
        require(cache.getChunk(840,-834,ChunkStatus.FULL,false)==null,"Missing chunk allocated");
        System.out.println("[TachyonWorkerRead] resident="+hit+" wrongDimension=rejected wrongPosition=rejected"
            +" nonTicking=present absent=absent tasks="+tasks+" workerClosed=true");
    }
    private static void require(boolean condition,String message) {
        if(!condition) throw new IllegalStateException(message);
    }
}
