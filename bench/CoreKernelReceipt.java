package dev.tachyoncore.bench;

import dev.tachyoncore.engine.cache.TickEpochDirectCache;
import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.BiFunction;

public final class CoreKernelReceipt {
    private static final double LIMIT = 112.0 * 112.0;
    private static final long SEED = 20261216999L;
    private static final int PAIRS = 7;
    private static volatile long sink;
    private static final com.sun.management.ThreadMXBean ALLOC = allocBean();

    private static com.sun.management.ThreadMXBean allocBean() {
        if (!(ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported()) return null;
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }
    private static long allocated() {
        return ALLOC == null ? -1 : ALLOC.getThreadAllocatedBytes(Thread.currentThread().threadId());
    }

    private record Query(double x,double y,double z) {}
    private enum Distribution { EARLY_NEAR, LATE_NEAR, NONE_ELIGIBLE, DISPERSED }

    private static PlayerSpatialIndex.Snapshot players(Distribution scenario) {
        Random random = new Random(SEED);
        var index = new PlayerSpatialIndex.Snapshot();
        index.beginBuild(100);
        for (int i=0;i<100;i++) {
            double x=random.nextDouble(-2.0, 2.0), z=random.nextDouble(-2.0, 2.0);
            boolean alive=scenario!=Distribution.NONE_ELIGIBLE;
            if (scenario==Distribution.LATE_NEAR && i!=99) x += 500.0;
            if (scenario==Distribution.DISPERSED) {
                x=random.nextDouble(-2500.0,2500.0);
                z=random.nextDouble(-2500.0,2500.0);
            }
            index.addPlayer(null,x,64.0,z,alive,alive);
        }
        return index;
    }
    private static Query[] queries(Distribution scenario) {
        Random random = new Random(SEED+1);
        Query[] out=new Query[1024];
        double span=scenario==Distribution.DISPERSED ? 2500.0 : 65.0;
        for (int i=0;i<out.length;i++) out[i]=new Query(random.nextDouble(-span,span),
                random.nextDouble(48.0,90.0),random.nextDouble(-span,span));
        return out;
    }
    private static long queryOld(PlayerSpatialIndex.Snapshot p, Query[] queries, int rounds) {
        long matches=0;
        for (int repeat=0;repeat<rounds;repeat++) for (Query q : queries)
            if (p.nearestAliveNonSpectatorDistSq(q.x(),q.y(),q.z())<=LIMIT) matches++;
        return matches;
    }
    private static long queryNew(PlayerSpatialIndex.Snapshot p, Query[] queries, int rounds) {
        long matches=0;
        for (int repeat=0;repeat<rounds;repeat++) for (Query q : queries)
            if (p.nearestAliveNonSpectatorAtMostSq(q.x(),q.y(),q.z(),LIMIT)) matches++;
        return matches;
    }
    private static void distance(List<String> results) {
        for (Distribution scenario : Distribution.values()) {
            var p=players(scenario);
            var q=queries(scenario);
            long expected=queryOld(p,q,1);
            if (queryNew(p,q,1)!=expected) throw new AssertionError(scenario);
            for (int warm=0;warm<7;warm++) sink ^= queryOld(p,q,15)^queryNew(p,q,15);
            int rounds=96;
            for (int pair=0;pair<PAIRS;pair++) for (int reverse=0;reverse<2;reverse++) {
                boolean newKernel=(pair+reverse)%2!=0;
                long before=allocated(), start=System.nanoTime();
                long hit=newKernel?queryNew(p,q,rounds):queryOld(p,q,rounds);
                long elapsed=System.nanoTime()-start, bytes=allocated()-before;
                if (hit!=expected*rounds) throw new AssertionError(scenario);
                sink+=hit;
                results.add(row("distance",scenario.name(),pair,newKernel,q.length*rounds,elapsed,bytes,hit,0L));
            }
        }
    }

    private record Packet(int a,int b) {}
    private static final BiFunction<Integer,Integer,Packet> FACTORY=Packet::new;
    private static long hits;
    private static final Runnable HIT=()->hits++;
    private static final Integer[] X=new Integer[81], Z=new Integer[81];
    private static final long[] KEYS=new long[81];
    static {
        int n=0;
        for (int x=-4;x<=4;x++) for (int z=-4;z<=4;z++) {
            X[n]=x; Z[n]=z; KEYS[n++]=TickEpochDirectCache.packKey(2,x,z);
        }
    }
    private static void send(TickEpochDirectCache<Packet> cache,boolean newKernel,int rounds,long tick) {
        long check=0;
        for (int rep=0;rep<rounds;rep++) for (int i=0;i<KEYS.length;i++) {
            Integer x=X[i],z=Z[i];
            Packet pkt;
            if (newKernel) {
                pkt=cache.getOrBuild(KEYS[i],tick,x,z,FACTORY,HIT);
            } else {
                boolean[] fresh={false};
                pkt=cache.getOrBuild(KEYS[i],tick,()->{
                    fresh[0]=true;
                    return FACTORY.apply(x,z);
                });
                if (!fresh[0] && pkt!=null) HIT.run();
            }
            if (pkt.a()!=x || pkt.b()!=z) throw new AssertionError("packet fields differ");
            check+=pkt.a()*109L+pkt.b()*17L;
        }
        if (check!=0) throw new AssertionError("packet mismatch");
        sink+=check;
    }
    private static void cache(List<String> results) {
        var cache=new TickEpochDirectCache<Packet>();
        long tick=1;
        for (int i=0;i<9;i++) {
            send(cache,false,600,tick++); send(cache,true,600,tick++);
        }
        for (int pair=0;pair<PAIRS;pair++) for(int j=0;j<2;j++) {
            boolean newKernel=(pair+j)%2!=0;
            hits=0;
            long before=allocated(), start=System.nanoTime();
            send(cache,newKernel,4096,tick++);
            long elapsed=System.nanoTime()-start, bytes=allocated()-before;
            long expectedHits=58L*4095L; // deterministic reused slots for exact 9×9 grid and salt
            if (hits!=expectedHits) throw new AssertionError("unexpected hit count "+hits+" instead of "+expectedHits);
            results.add(row("packet-dispatch","DETERMINISTIC_HUB",pair,newKernel,
                4096*KEYS.length,elapsed,bytes,hits,4096L*KEYS.length-hits));
        }
    }

    private static String row(String measure,String workload,int pair,boolean candidate,int ops,
            long nanos,long allocation,long checks,long builds) {
        return String.format(java.util.Locale.ROOT,
                "{\"family\":\"%s\",\"workload\":\"%s\",\"pair\":%d,\"candidate\":%s,"
                +"\"operations\":%d,\"elapsedNanos\":%d,\"threadAllocatedBytes\":%d,"
                +"\"matchesOrHits\":%d,\"builds\":%d}",
                measure,workload,pair+1,candidate,ops,nanos,allocation,checks,builds);
    }
    public static void main(String[] args) {
        List<String> results=new ArrayList<>();
        distance(results);
        cache(results);
        System.out.println("{\"seed\":"+SEED+",\"pairs\":"+PAIRS+",\"scope\":\"JDK-only core microbenchmark; no Minecraft\",\n\"raw\":["
                +String.join(",\n",results)+"]}");
    }
}

