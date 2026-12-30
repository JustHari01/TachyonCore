package dev.tachyoncore.neoforge;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonMassMultiplayerCertifier;
import dev.tachyoncore.mc.TachyonSharedChunkPacketCache;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.network.payload.AuxiliaryLightDataPayload;

/** Isolated diagnostic only. No registration or world mutation in normal games/timings. */
final class ChunkDispatchCanary extends ChannelOutboundHandlerAdapter {
    private static final BlockPos LOCATION = new BlockPos(3,230,3);
    private static final int[] LEVELS = {0,0,7,13,0,0};
    private static ChunkDispatchCanary current;
    private final ServerPlayer owner;
    private final LevelChunk chunk;
    private final List<ClientboundLevelChunkWithLightPacket> frames=new ArrayList<>();
    private final List<AuxiliaryLightDataPayload> sidecars=new ArrayList<>();
    private final List<byte[]> snapshotBytes=new ArrayList<>();
    private int orderedEvents;
    private int acknowledged;

    private ChunkDispatchCanary(ServerPlayer player,LevelChunk target) {
        owner=player;
        chunk=target;
    }

    static void register() {
        NeoForge.EVENT_BUS.addListener((ChunkWatchEvent.Sent event) -> {
            ChunkDispatchCanary self=current;
            if (self==null) return;
            if (event.getPlayer()!=self.owner || event.getChunk()!=self.chunk || event.getLevel()!=self.owner.serverLevel()
                || self.orderedEvents+1!=self.frames.size()) {
                throw new IllegalStateException("Wrong recipient, chunk or event order in sidecar proof");
            }
            self.orderedEvents++;
        });
        TachyonMassMultiplayerCertifier.registerDispatchCanary(ChunkDispatchCanary::run);
    }

    @Override public void write(ChannelHandlerContext ctx,Object message,ChannelPromise promise) {
        if (message instanceof ClientboundBundlePacket bundle) {
            var it=bundle.subPackets().iterator();
            if (it.hasNext() && it.next() instanceof ClientboundLevelChunkWithLightPacket snapshot) {
                if (snapshot.getX()!=0 || snapshot.getZ()!=0 || !it.hasNext()
                    || !(it.next() instanceof ClientboundCustomPayloadPacket extra)
                    || !(extra.payload() instanceof AuxiliaryLightDataPayload light)
                    || !chunk.getPos().equals(light.pos()) || it.hasNext())
                    throw new IllegalStateException("Chunk/light order or coordinates wrong");
                // Compare the actual constructor result in the outbound bundle, not another
                // packet constructed later by the compression workload. Take the reference here,
                // before the send callback or the next mutation can change the world.
                ServerLevel world=owner.serverLevel();
                RegistryAccess registries=world.getServer().registryAccess();
                byte[] actual=encode(registries,snapshot);
                byte[] fresh=encode(registries,new ClientboundLevelChunkWithLightPacket(chunk,world.getLightEngine(),null,null));
                if (!Arrays.equals(actual,fresh))
                    throw new IllegalStateException("Captured chunk snapshot differs from fresh PLAY bytes at send "+frames.size());
                frames.add(snapshot);
                sidecars.add(light);
                snapshotBytes.add(actual);
                ChannelPromise receipt=promise.unvoid();
                receipt.addListener(future -> { if(future.isSuccess()) acknowledged++; });
                ctx.write(message,receipt);
                return;
            }
        }
        ctx.write(message,promise);
    }

    private static byte[] encode(RegistryAccess registries,ClientboundLevelChunkWithLightPacket snapshot) {
        ByteBuf buf=Unpooled.buffer(16384);
        try {
            var template=GameProtocols.CLIENTBOUND_TEMPLATE;
            template.bind(RegistryFriendlyByteBuf.decorator(registries)).codec()
                .encode(new RegistryFriendlyByteBuf(buf,registries),snapshot);
            if (!buf.isReadable() || buf.getUnsignedByte(buf.readerIndex())!=0x27)
                throw new IllegalStateException("Expected full 1.21.1 PLAY chunk packet (0x27)");
            byte[] encoded=new byte[buf.readableBytes()];
            buf.getBytes(buf.readerIndex(),encoded);
            return encoded;
        } finally {
            buf.release();
        }
    }

    private static void sendOne(Method send,ServerPlayer player,ServerLevel world,LevelChunk target,
            EmbeddedChannel channel,ChunkDispatchCanary proof) throws ReflectiveOperationException {
        int before=proof.frames.size();
        send.invoke(null,player.connection,world,target);
        channel.runPendingTasks();
        channel.checkException();
        if (proof.frames.size()!=before+1 || proof.acknowledged!=proof.frames.size()
            || proof.orderedEvents!=proof.frames.size() || proof.snapshotBytes.size()!=proof.frames.size())
            throw new IllegalStateException("Partial or rejected canary bundle");
    }

    private static BlockPos terrainPosition(ServerLevel world) {
        // Both paired states are solid non-emitting blocks with no block entity. This exercises
        // production block-change invalidation without introducing an asynchronous lighting change.
        for (int y=48;y>=-48;y--) {
            BlockPos pos=new BlockPos(4,y,4);
            BlockState state=world.getBlockState(pos);
            if (state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE)) return pos;
        }
        throw new IllegalStateException("No supported solid terrain block in isolated canary column");
    }

    private static void setCanaryBlock(ServerLevel world,BlockPos pos,BlockState state) {
        if (world.getBlockState(pos)!=state
            && (!world.setBlock(pos,state,Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)
                || world.getBlockState(pos)!=state))
            throw new IllegalStateException("Could not set/restore isolated chunk canary state at "+pos);
    }

    private static void verifyTerrain(Method send,ServerPlayer player,ServerLevel world,LevelChunk target,
            EmbeddedChannel channel,ChunkDispatchCanary proof,boolean expectHit) throws ReflectiveOperationException {
        BlockPos pos=terrainPosition(world);
        BlockState original=world.getBlockState(pos);
        BlockState changed=(original.is(Blocks.STONE) ? Blocks.COBBLESTONE : Blocks.COBBLED_DEEPSLATE).defaultBlockState();
        int start=proof.frames.size();
        try {
            sendOne(send,player,world,target,channel,proof);
            sendOne(send,player,world,target,channel,proof);
            if ((proof.frames.get(start)==proof.frames.get(start+1))!=expectHit)
                throw new IllegalStateException("Terrain cache-hit/fallback path not exercised");
            setCanaryBlock(world,pos,changed);
            sendOne(send,player,world,target,channel,proof);
        } finally {
            setCanaryBlock(world,pos,original);
        }
        sendOne(send,player,world,target,channel,proof);
        byte[] before=proof.snapshotBytes.get(start);
        byte[] mutated=proof.snapshotBytes.get(start+2);
        byte[] restored=proof.snapshotBytes.get(start+3);
        // A chunk section may retain the extra palette entry after restoration. The captured
        // restored packet must differ from the mutation and match a fresh packet for the explicitly
        // restored world state, but need not have identical palette bytes to the initial packet.
        if (world.getBlockState(pos)!=original
            || !Arrays.equals(before,proof.snapshotBytes.get(start+1))
            || Arrays.equals(before,mutated) || Arrays.equals(mutated,restored)
            || proof.frames.get(start+1)==proof.frames.get(start+2)
            || proof.frames.get(start+2)==proof.frames.get(start+3))
            throw new IllegalStateException("Chunk terrain bytes failed unchanged/changed/restored sequence at "+pos);
    }

    private static void run(ServerPlayer player,EmbeddedChannel channel) {
        ServerLevel world=player.serverLevel();
        LevelChunk target=world.getChunk(0,0);
        var lights=target.getAuxLightManager(target.getPos());
        if (lights.getLightAt(LOCATION)!=0) throw new IllegalStateException("Expected empty isolated light canary location");
        Method send=Arrays.stream(PlayerChunkSender.class.getDeclaredMethods())
            .filter(m -> Arrays.equals(m.getParameterTypes(),new Class<?>[] {
                ServerGamePacketListenerImpl.class,ServerLevel.class,LevelChunk.class}))
            .findFirst().orElseThrow();
        send.setAccessible(true);
        boolean original=TachyonConfig.get().sharedChunkPacketCacheEnabled;
        boolean observer=Boolean.getBoolean("tachyon.benchmarkObserverOnly");
        ChunkDispatchCanary proof=new ChunkDispatchCanary(player,target);
        long epoch=TickTelemetry.get().getTickEpoch();
        try {
            current=proof;
            channel.pipeline().addLast("tachyon_lab_aux_light",proof);
            for(boolean cache : new boolean[]{true,false}) {
                TachyonConfig.get().sharedChunkPacketCacheEnabled=cache;
                TachyonSharedChunkPacketCache.invalidateChunk(world,0,0);
                int start=proof.frames.size();
                for(int value:LEVELS) {
                    if(lights.getLightAt(LOCATION)!=value) lights.setLightAt(LOCATION,value);
                    sendOne(send,player,world,target,channel,proof);
                }
                // The first two snapshots have no intervening mutation. Test both the active
                // cache hit and the forced original constructor, never reuse the light payload.
                boolean same=proof.frames.get(start)==proof.frames.get(start+1);
                if (same != (cache && !observer)) throw new IllegalStateException("Cache/fallback path not exercised");
            }
            for(int i=0;i<proof.sidecars.size();i++) {
                AuxiliaryLightDataPayload sidecar=proof.sidecars.get(i);
                int value=sidecar.entries().getOrDefault(LOCATION,(byte)0);
                if(value!=LEVELS[i%LEVELS.length] || (value==0 && sidecar.entries().containsKey(LOCATION)))
                    throw new IllegalStateException("Stale mutable light sidecar at "+i+": "+value);
                if (i>0 && sidecar==proof.sidecars.get(i-1)) throw new IllegalStateException("Light payload reused");
            }
            for (boolean cache : new boolean[]{true,false}) {
                TachyonConfig.get().sharedChunkPacketCacheEnabled=cache;
                TachyonSharedChunkPacketCache.invalidateChunk(world,0,0);
                verifyTerrain(send,player,world,target,channel,proof,cache && !observer);
            }
            if (proof.snapshotBytes.size()!=20 || TickTelemetry.get().getTickEpoch()!=epoch)
                throw new IllegalStateException("Incomplete chunk bytes proof or canary crossed tick epochs");
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Could not invoke production sendChunk",ex);
        } finally {
            current=null;
            if(channel.pipeline().context(proof)!=null) channel.pipeline().remove(proof);
            TachyonConfig.get().sharedChunkPacketCacheEnabled=original;
            if(lights.getLightAt(LOCATION)!=0) lights.setLightAt(LOCATION,0);
            TachyonSharedChunkPacketCache.invalidateChunk(world,0,0);
        }
        System.out.println("[TachyonDispatchCanary] ordered=12 confirmed=12 lights=0,0,7,13,0,0/0,0,7,13,0,0 cacheHit="+!observer+" fallback=true");
        System.out.println("[TachyonDispatchCanaryBytes] exact=20/20 mutationChanged=true restored=true sameEpoch=true");
    }
}
