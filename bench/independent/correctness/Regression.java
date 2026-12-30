import dev.tachyoncore.engine.chunk.AsyncRegionIoCache;
import dev.tachyoncore.engine.scheduler.ParallelWaveBarrier;
import dev.tachyoncore.engine.scheduler.TopologyAwareScheduler;
import dev.tachyoncore.mc.TachyonAsyncPlayerDataCache;
import dev.tachyoncore.mc.mixin.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Run via check.py. These are method-level fixtures, not a transformed Minecraft world. */
public final class Regression {
    static final UUID ID = new UUID(1,2);
    static void check(String id, boolean ok, Object details) {
        System.out.println(id+"\t"+(ok?"OK":"FAIL")+"\t"+details);
    }
    static Field field(Class<?> type,String name) throws Exception {
        Field f=type.getDeclaredField(name); f.setAccessible(true); return f;
    }
    static Method hook(Class<?> type,String prefix) {
        Method m=Arrays.stream(type.getDeclaredMethods()).filter(x->x.getName().startsWith("tachyon$"+prefix)).findFirst().orElseThrow();
        m.setAccessible(true);
        return m;
    }
    static void presence() throws Exception {
        IOWorkerMixin w=new IOWorkerMixin(){};
        field(IOWorkerMixin.class,"storage").set(w,new RegionFileStorage());
        check("absent-region",!w.tachyon$mightRegionHaveSavedChunks(0,0),"initial index, empty fixture directory");
        Method store=hook(IOWorkerMixin.class,"markRegionPresentOnStore");
        store.invoke(w,new ChunkPos(0,0),null,null);
        check("store-over-negative",w.tachyon$mightRegionHaveSavedChunks(0,0),"absent then store HEAD");
        for(int i=1;i<16384;i++)store.invoke(w,new ChunkPos(i<<5,0),null,null);
        w.tachyon$mightRegionHaveSavedChunks(-1,0);
        boolean present=w.tachyon$mightRegionHaveSavedChunks(0,0);
        check("store-at-capacity",present,"store markers=16384; disk still absent; first queued region visible="+present);
    }

    static final class RF extends RegionFileMixin {
        public boolean hasChunk(ChunkPos p){return true;}
        boolean head(int k,ByteBuffer data) throws Exception {
            CallbackInfo c=new CallbackInfo();
            hook(RegionFileMixin.class,"dedup").invoke(this,new ChunkPos(k,0),data,c);
            return c.cancelled;
        }
        void commit(int k,ByteBuffer data) throws Exception {
            hook(RegionFileMixin.class,"commit").invoke(this,new ChunkPos(k,0),data,new CallbackInfo());
        }
    }
    @SuppressWarnings("unchecked")
    static void storage() throws Exception {
        AsyncRegionIoCache c=new AsyncRegionIoCache(1<<20);
        // Probe the access lock deterministically, without relying on a corrupted list or timeouts.
        var maps=(LinkedHashMap<Long,Object>[])field(c.getClass(),"maps").get(c);
        var locks=(ReentrantReadWriteLock[])field(c.getClass(),"locks").get(c);
        AtomicInteger reads=new AtomicInteger(),unsafe=new AtomicInteger();
        maps[0]=new LinkedHashMap<>(4,0.75f,true){
            @Override public Object get(Object key){
                reads.incrementAndGet();
                if(!locks[0].isWriteLockedByCurrentThread())unsafe.incrementAndGet();
                return super.get(key);
            }
        };
        byte[] b={1,2,3};
        c.putAndCheckChanged(0,0,b); b[1]=9;
        byte[] out=c.get(0,0);
        check("snapshot-from-caller",out[1]==2,"caller changed index 1, cache returned "+out[1]);
        out[1]=7;
        check("snapshot-to-caller",c.get(0,0)[1]==2,"consumer changed index 1, cache returned "+c.get(0,0)[1]);
        c.matchesExactCached(0,0,new byte[]{1,2,3},0,3);
        check("lru-lock",reads.get()>=3 && unsafe.get()==0,"observed gets="+reads+", gets without exclusive lock="+unsafe);
        RF r=new RF();
        for(int k=1;k<=2;k++) {
            ByteBuffer a=ByteBuffer.wrap(new byte[]{11,21});
            if(r.head(k,a))throw new AssertionError("unexpected first skip");
            r.commit(k,a);
            check("identical-commit-"+k,r.head(k,a),"same committed bytes");
            ByteBuffer replacement=k==1 ? ByteBuffer.allocateDirect(2).putShort((short)1).flip() : ByteBuffer.wrap(new byte[]{72,82});
            if(r.head(k,replacement))throw new AssertionError("unexpected replacement skip");
            if(k==1)r.commit(k,replacement); // k=2 models a partial write with no RETURN.
            boolean skip=r.head(k,a);
            check(k==1?"direct-buffer-rewrite":"failed-rewrite",!skip,"subsequent old bytes skipped="+skip);
        }
    }

    static void invokeSave(String at) throws Exception {
        Method m=hook(PlayerDataStorageMixin.class,"invalidate");
        for(var injection:m.getAnnotation(Inject.class).at())if(at.equals(injection.value()))
            m.invoke(new PlayerDataStorageMixin(){},new Player(ID),new CallbackInfo());
    }
    static String consume(){
        var got=TachyonAsyncPlayerDataCache.consume(ID);
        return got==null?"fallback":got.isEmpty()?"cancelled-empty":got.get().value();
    }
    static void player() throws Exception {
        Path a=Files.createDirectory(Path.of("world-a")), b=Files.createDirectory(Path.of("world-b"));
        Files.writeString(a.resolve(ID+".dat"),"A");
        TachyonAsyncPlayerDataCache.registerPlayerDir(a.toFile());
        TachyonAsyncPlayerDataCache.prefetch(ID);
        String valid=consume();
        check("prefetch-once","A".equals(valid)&&"fallback".equals(consume()),"valid prefetch="+valid);
        TachyonAsyncPlayerDataCache.prefetch(ID);
        TachyonAsyncPlayerDataCache.registerPlayerDir(b.toFile());
        String cross=consume();
        check("same-uuid-new-world","fallback".equals(cross),"B received="+cross);
        TachyonAsyncPlayerDataCache.prefetch(ID);
        Files.writeString(b.resolve(ID+".dat"),"B0");
        String absent=consume();
        check("absent-prefetch","fallback".equals(absent),"file created after absent probe: "+absent);
        invokeSave("HEAD");
        TachyonAsyncPlayerDataCache.prefetch(ID);
        Files.writeString(b.resolve(ID+".dat"),"B1");
        invokeSave("RETURN");
        String stale=consume();
        check("save-window","fallback".equals(stale),"prefetch between HEAD and save RETURN: "+stale);
        TopologyAwareScheduler.hold=true;
        TachyonAsyncPlayerDataCache.prefetch(ID);
        TachyonAsyncPlayerDataCache.registerPlayerDir(a.toFile());
        TopologyAwareScheduler.pending.run();
        TopologyAwareScheduler.hold=false;
        String delayed=consume();
        check("detached-future","fallback".equals(delayed),"A received late read from B: "+delayed);
        TopologyAwareScheduler.reject=true;
        boolean thrown=false;
        try { TachyonAsyncPlayerDataCache.prefetch(ID); } catch(RejectedExecutionException e){thrown=true;}
        check("executor-rejected",!thrown&&"fallback".equals(consume()),"escaped rejection="+thrown);
    }
    public static void main(String[] args) throws Exception {
        presence(); storage(); player();
    }
}
