package dev.tachyoncore.mc;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import java.lang.ref.WeakReference;
import java.util.function.Predicate;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;

/**
 * Packet wire-byte memoization hooks for MC 1.21.11 (outside {@code .mixin} per {@code BL-07}).
 */
public final class TachyonPacketMemoHooks {
    public static final int MAX_TRACKER_BROADCAST_BYTES = 96;
    public static final int MAX_CHUNK_WIRE_BYTES = 512 * 1024;
    private static final int TRACKER_RING_SLOTS = 8;
    private static final int CHUNK_RING_SLOTS = 4;

    private static final Predicate<Channel> ALWAYS_VANILLA = channel -> true;
    private static volatile Predicate<Channel> vanillaChannelPredicate = ALWAYS_VANILLA;

    private static final ThreadLocal<SmallBroadcastRing> TRACKER_WIRE_RING =
        ThreadLocal.withInitial(SmallBroadcastRing::new);

    private static final ChunkWireSlot[] CHUNK_WIRE_RING = new ChunkWireSlot[CHUNK_RING_SLOTS];
    private static final Object CHUNK_WIRE_LOCK = new Object();
    private static int chunkWireCursor = 0;

    private TachyonPacketMemoHooks() {}

    public static void registerVanillaChannelPredicate(Predicate<Channel> pred) {
        vanillaChannelPredicate = (pred != null) ? pred : ALWAYS_VANILLA;
    }

    public static boolean isVanillaRecipeChannel(Channel ch) {
        if (ch == null) {
            return false;
        }
        Predicate<Channel> pred = vanillaChannelPredicate;
        return pred == null || pred.test(ch);
    }

    public static boolean isCacheableTrackerBroadcast(Packet<?> packet) {
        return packet instanceof ClientboundMoveEntityPacket
            || packet instanceof ClientboundRotateHeadPacket
            || packet instanceof ClientboundTeleportEntityPacket
            || packet instanceof ClientboundEntityPositionSyncPacket
            || packet instanceof ClientboundSetEntityMotionPacket;
    }

    public static boolean writeCachedTrackerBytes(Packet<?> packet, ByteBuf out) {
        return TRACKER_WIRE_RING.get().writeIfPresent(packet, out);
    }

    public static void storeTrackerBytes(Packet<?> packet, ByteBuf out, int startIndex, int length) {
        if (length <= 0 || length > MAX_TRACKER_BROADCAST_BYTES) {
            return;
        }
        TRACKER_WIRE_RING.get().store(packet, out, startIndex, length);
    }

    public static byte[] lookupChunkPacketBytes(ClientboundLevelChunkWithLightPacket packet, RegistryAccess access) {
        if (packet == null || access == null) {
            return null;
        }
        for (int i = 0; i < CHUNK_RING_SLOTS; i++) {
            ChunkWireSlot slot = CHUNK_WIRE_RING[i];
            if (slot != null && slot.matches(packet, access)) {
                return slot.bytes;
            }
        }
        return null;
    }

    public static void storeChunkPacketBytes(
        ClientboundLevelChunkWithLightPacket packet,
        RegistryAccess access,
        ByteBuf out,
        int startIndex,
        int length
    ) {
        if (packet == null || access == null || length <= 0 || length > MAX_CHUNK_WIRE_BYTES) {
            return;
        }
        byte[] encoded = new byte[length];
        out.getBytes(startIndex, encoded);
        ChunkWireSlot entry = new ChunkWireSlot(packet, access, encoded);
        synchronized (CHUNK_WIRE_LOCK) {
            int idx = chunkWireCursor;
            chunkWireCursor = (idx + 1) & (CHUNK_RING_SLOTS - 1);
            CHUNK_WIRE_RING[idx] = entry;
        }
    }

    public static void clearAll() {
        synchronized (CHUNK_WIRE_LOCK) {
            for (int i = 0; i < CHUNK_RING_SLOTS; i++) {
                CHUNK_WIRE_RING[i] = null;
            }
            chunkWireCursor = 0;
        }
        TRACKER_WIRE_RING.remove();
    }

    private static final class WeakRef extends WeakReference<Object> {
        WeakRef(Object referent) {
            super(referent);
        }
    }

    private static final class SmallBroadcastRing {
        private final WeakRef[] keys = new WeakRef[TRACKER_RING_SLOTS];
        private final byte[][] bufs = new byte[TRACKER_RING_SLOTS][MAX_TRACKER_BROADCAST_BYTES];
        private final int[] lens = new int[TRACKER_RING_SLOTS];
        private int cursor = 0;

        boolean writeIfPresent(Packet<?> packet, ByteBuf out) {
            for (int i = 0; i < TRACKER_RING_SLOTS; i++) {
                WeakRef ref = this.keys[i];
                if (ref != null && ref.refersTo(packet)) {
                    int len = this.lens[i];
                    if (len > 0) {
                        out.writeBytes(this.bufs[i], 0, len);
                        return true;
                    }
                }
            }
            return false;
        }

        void store(Packet<?> packet, ByteBuf out, int startIndex, int length) {
            int idx = this.cursor;
            this.cursor = (idx + 1) & (TRACKER_RING_SLOTS - 1);
            out.getBytes(startIndex, this.bufs[idx], 0, length);
            this.lens[idx] = length;
            this.keys[idx] = new WeakRef(packet);
        }
    }

    private static final class ChunkWireSlot {
        final WeakReference<ClientboundLevelChunkWithLightPacket> packet;
        final WeakReference<RegistryAccess> access;
        final byte[] bytes;

        ChunkWireSlot(ClientboundLevelChunkWithLightPacket packet, RegistryAccess access, byte[] bytes) {
            this.packet = new WeakReference<>(packet);
            this.access = new WeakReference<>(access);
            this.bytes = bytes;
        }

        boolean matches(ClientboundLevelChunkWithLightPacket p, RegistryAccess a) {
            return this.packet.refersTo(p) && this.access.refersTo(a);
        }
    }
}
