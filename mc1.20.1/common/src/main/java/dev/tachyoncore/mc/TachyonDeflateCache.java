package dev.tachyoncore.mc;

import dev.tachyoncore.engine.cache.ChunkDeflateMemo;

/** Enabled by default (opt-out via {@code -Dtachyon.chunkDeflateMemo=false}). No Netty or world objects escape a request. */
public final class TachyonDeflateCache {
    public static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("tachyon.chunkDeflateMemo"))
        && !Boolean.getBoolean("tachyon.benchmarkObserverOnly");
    private static final int CHUNK_PACKET_ID = 0x24; // MC 1.20.1 (Protocol 763) ClientboundLevelChunkWithLightPacket
    private static volatile ChunkDeflateMemo table = ENABLED ? new ChunkDeflateMemo(CHUNK_PACKET_ID) : null;
    private TachyonDeflateCache() {}
    public static ChunkDeflateMemo get() {return table;}
    public static void onServerStop() {
        if (!ENABLED) return;
        ChunkDeflateMemo old=table;
        // Late Netty publishers on a closing connection cannot repopulate the next server's table.
        table=new ChunkDeflateMemo(CHUNK_PACKET_ID);
        if (Boolean.getBoolean("tachyon.memoReceipt"))
            System.out.println("[TachyonDeflate] publications="+old.publications()+
                " hits="+old.hits()+" remainingBeforeStop="+old.retainedPayloadBytes());
        old.clear();
    }
}
