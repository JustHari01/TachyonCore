package dev.tachyoncore.mc;

import dev.tachyoncore.engine.cache.IdentityEpochBytesMemo;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagNetworkSerialization;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * Platform-neutral packet wire-bytes memoization hooks for vanilla MC 1.21.1 / Netty.
 *
 * <p>Never imports {@code net.neoforged.*}. On Fabric, {@link #isVanillaRecipeChannel(Channel)}
 * defaults to {@code true}; on NeoForge, {@code TachyonNeoForgeMod} registers a predicate checking
 * {@code ChannelAttributes.CONNECTION_TYPE} and {@code ChannelAttributes.PAYLOAD_SETUP} so modded
 * NeoForge connections bypass vanilla-only wire memos cleanly.
 *
 * <p>Backed by {@link IdentityEpochBytesMemo} with {@link WeakReference} identity snapshots so
 * discarded servers, registries, recipe holders, and tag payloads GC without leaks.
 */
public final class TachyonPacketMemoHooks {
    public static final int MAX_RECIPE_PAYLOAD_BYTES = 4 * 1024 * 1024;
    public static final int MAX_TAGS_PAYLOAD_BYTES = 2 * 1024 * 1024;
    public static final int MAX_TRACKER_BROADCAST_BYTES = 96;
    public static final int MAX_CHUNK_WIRE_BYTES = 512 * 1024;
    private static final int TRACKER_RING_SLOTS = 8;
    private static final int CHUNK_RING_SLOTS = 4;

    private static final Predicate<Channel> ALWAYS_VANILLA = channel -> true;
    private static volatile Predicate<Channel> vanillaChannelPredicate = ALWAYS_VANILLA;

    private static final IdentityEpochBytesMemo RECIPE_MEMO = new IdentityEpochBytesMemo(MAX_RECIPE_PAYLOAD_BYTES);
    private static final Object RECIPE_PUBLISH_LOCK = new Object();
    private static volatile RecipeSnapshot activeRecipeSnapshot;

    private static final IdentityEpochBytesMemo CONFIG_TAGS_MEMO = new IdentityEpochBytesMemo(MAX_TAGS_PAYLOAD_BYTES);
    private static final IdentityEpochBytesMemo PLAY_TAGS_MEMO = new IdentityEpochBytesMemo(MAX_TAGS_PAYLOAD_BYTES);
    private static final Object TAGS_PUBLISH_LOCK = new Object();
    private static volatile TagsSnapshot activeConfigTagsSnapshot;
    private static volatile TagsSnapshot activePlayTagsSnapshot;

    private static final ThreadLocal<CaptureState> PENDING_CAPTURE = new ThreadLocal<>();

    private static final ThreadLocal<SmallBroadcastRing> TRACKER_WIRE_RING =
        ThreadLocal.withInitial(SmallBroadcastRing::new);

    private static final ChunkWireSlot[] CHUNK_WIRE_RING = new ChunkWireSlot[CHUNK_RING_SLOTS];
    private static final Object CHUNK_WIRE_LOCK = new Object();
    private static int chunkWireCursor = 0;

    private TachyonPacketMemoHooks() {}

    public static boolean isCacheableTrackerBroadcast(Packet<?> packet) {
        return packet instanceof ClientboundMoveEntityPacket
            || packet instanceof ClientboundRotateHeadPacket
            || packet instanceof ClientboundTeleportEntityPacket
            || packet instanceof ClientboundSetEntityMotionPacket;
    }

    public static boolean writeCachedTrackerBytes(Packet<?> packet, ByteBuf out) {
        SmallBroadcastRing ring = TRACKER_WIRE_RING.get();
        return ring.writeIfPresent(packet, out);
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

    public static void clearPendingCapture() {
        if (PENDING_CAPTURE.get() != null) {
            PENDING_CAPTURE.remove();
        }
    }

    public static void beginRecipeCapture(Packet<?> packet, ByteBuf out, int startWriterIndex, RegistryAccess access) {
        PENDING_CAPTURE.set(new CaptureState(packet, out, startWriterIndex, access, null));
    }

    public static void beginTagsCapture(Packet<?> packet, ByteBuf out, int startWriterIndex, ConnectionProtocol protocol) {
        PENDING_CAPTURE.set(new CaptureState(packet, out, startWriterIndex, null, protocol));
    }

    public static void finishCapture(Packet<?> packet, ByteBuf out) {
        CaptureState pending = PENDING_CAPTURE.get();
        if (pending == null) {
            return;
        }
        PENDING_CAPTURE.remove();
        if (!pending.matches(packet, out)) {
            return;
        }
        int endWriterIndex = out.writerIndex();
        int length = endWriterIndex - pending.startWriterIndex;
        if (length <= 0) {
            return;
        }
        if (pending.protocol == null) {
            if (length > MAX_RECIPE_PAYLOAD_BYTES || !(packet instanceof ClientboundUpdateRecipesPacket recipesPacket)) {
                return;
            }
            RegistryAccess access = pending.registryAccess != null ? pending.registryAccess.get() : null;
            if (access == null) {
                return;
            }
            byte[] encoded = new byte[length];
            out.getBytes(pending.startWriterIndex, encoded);
            storeRecipePacketBytes(access, recipesPacket.getRecipes(), encoded);
        } else {
            if (length > MAX_TAGS_PAYLOAD_BYTES || !(packet instanceof ClientboundUpdateTagsPacket tagsPacket)) {
                return;
            }
            byte[] encoded = new byte[length];
            out.getBytes(pending.startWriterIndex, encoded);
            storeTagsPacketBytes(pending.protocol, tagsPacket.getTags(), encoded);
        }
    }

    public static byte[] lookupRecipePacketBytes(RegistryAccess registryAccess, List<RecipeHolder<?>> recipes) {
        if (registryAccess == null || recipes == null || recipes.isEmpty()) {
            return null;
        }
        RecipeSnapshot snapshot = activeRecipeSnapshot;
        if (snapshot == null || !snapshot.matches(registryAccess, recipes)) {
            return null;
        }
        return RECIPE_MEMO.lookup(registryAccess, snapshot);
    }

    public static void storeRecipePacketBytes(
        RegistryAccess registryAccess,
        List<RecipeHolder<?>> recipes,
        byte[] encoded
    ) {
        if (registryAccess == null || recipes == null || recipes.isEmpty()
                || encoded == null || encoded.length == 0 || encoded.length > MAX_RECIPE_PAYLOAD_BYTES) {
            return;
        }
        synchronized (RECIPE_PUBLISH_LOCK) {
            RecipeSnapshot existing = activeRecipeSnapshot;
            if (existing != null && existing.matches(registryAccess, recipes)
                    && RECIPE_MEMO.contains(registryAccess, existing)) {
                return;
            }
            RecipeSnapshot fresh = RecipeSnapshot.capture(registryAccess, recipes);
            if (fresh != null && RECIPE_MEMO.store(registryAccess, fresh, encoded)) {
                activeRecipeSnapshot = fresh;
            }
        }
    }

    public static byte[] lookupTagsPacketBytes(
        ConnectionProtocol protocol,
        Map<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> tags
    ) {
        if (tags == null || tags.isEmpty()) {
            return null;
        }
        if (protocol == ConnectionProtocol.CONFIGURATION) {
            TagsSnapshot snapshot = activeConfigTagsSnapshot;
            if (snapshot == null || !snapshot.matches(tags)) {
                return null;
            }
            return CONFIG_TAGS_MEMO.lookup(protocol, snapshot);
        }
        if (protocol == ConnectionProtocol.PLAY) {
            TagsSnapshot snapshot = activePlayTagsSnapshot;
            if (snapshot == null || !snapshot.matches(tags)) {
                return null;
            }
            return PLAY_TAGS_MEMO.lookup(protocol, snapshot);
        }
        return null;
    }

    public static void storeTagsPacketBytes(
        ConnectionProtocol protocol,
        Map<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> tags,
        byte[] encoded
    ) {
        if (tags == null || tags.isEmpty()
                || encoded == null || encoded.length == 0 || encoded.length > MAX_TAGS_PAYLOAD_BYTES) {
            return;
        }
        if (protocol != ConnectionProtocol.CONFIGURATION && protocol != ConnectionProtocol.PLAY) {
            return;
        }
        synchronized (TAGS_PUBLISH_LOCK) {
            boolean isConfig = (protocol == ConnectionProtocol.CONFIGURATION);
            IdentityEpochBytesMemo memo = isConfig ? CONFIG_TAGS_MEMO : PLAY_TAGS_MEMO;
            TagsSnapshot existing = isConfig ? activeConfigTagsSnapshot : activePlayTagsSnapshot;
            if (existing != null && existing.matches(tags) && memo.contains(protocol, existing)) {
                return;
            }
            TagsSnapshot fresh = TagsSnapshot.capture(tags);
            if (fresh != null && memo.store(protocol, fresh, encoded)) {
                if (isConfig) {
                    activeConfigTagsSnapshot = fresh;
                } else {
                    activePlayTagsSnapshot = fresh;
                }
            }
        }
    }

    public static void clearAll() {
        synchronized (RECIPE_PUBLISH_LOCK) {
            activeRecipeSnapshot = null;
            RECIPE_MEMO.clear();
        }
        synchronized (TAGS_PUBLISH_LOCK) {
            activeConfigTagsSnapshot = null;
            activePlayTagsSnapshot = null;
            CONFIG_TAGS_MEMO.clear();
            PLAY_TAGS_MEMO.clear();
        }
        synchronized (CHUNK_WIRE_LOCK) {
            for (int i = 0; i < CHUNK_RING_SLOTS; i++) {
                CHUNK_WIRE_RING[i] = null;
            }
            chunkWireCursor = 0;
        }
        TRACKER_WIRE_RING.remove();
        clearPendingCapture();
    }

    public static long recipeHits() {
        return RECIPE_MEMO.hits();
    }

    public static long tagsHits() {
        return CONFIG_TAGS_MEMO.hits() + PLAY_TAGS_MEMO.hits();
    }

    private static final class CaptureState {
        final WeakReference<Packet<?>> packet;
        final WeakReference<ByteBuf> out;
        final int startWriterIndex;
        final WeakReference<RegistryAccess> registryAccess;
        final ConnectionProtocol protocol;

        CaptureState(
            Packet<?> packet,
            ByteBuf out,
            int startWriterIndex,
            RegistryAccess registryAccess,
            ConnectionProtocol protocol
        ) {
            this.packet = new WeakReference<>(packet);
            this.out = new WeakReference<>(out);
            this.startWriterIndex = startWriterIndex;
            this.registryAccess = registryAccess != null ? new WeakReference<>(registryAccess) : null;
            this.protocol = protocol;
        }

        boolean matches(Packet<?> candidatePacket, ByteBuf candidateOut) {
            return candidatePacket != null
                && candidateOut != null
                && this.packet.refersTo(candidatePacket)
                && this.out.refersTo(candidateOut);
        }
    }

    private static final class WeakRef extends WeakReference<Object> {
        WeakRef(Object referent) {
            super(referent);
        }
    }

    private static final class RecipeSnapshot {
        final WeakReference<RegistryAccess> registryAccess;
        final WeakRef[] holders;

        private RecipeSnapshot(RegistryAccess access, WeakRef[] holders) {
            this.registryAccess = new WeakReference<>(access);
            this.holders = holders;
        }

        static RecipeSnapshot capture(RegistryAccess access, List<RecipeHolder<?>> recipes) {
            int size = recipes.size();
            WeakRef[] refs = new WeakRef[size];
            for (int i = 0; i < size; i++) {
                RecipeHolder<?> holder = recipes.get(i);
                if (holder == null) {
                    return null;
                }
                refs[i] = new WeakRef(holder);
            }
            return new RecipeSnapshot(access, refs);
        }

        boolean matches(RegistryAccess access, List<RecipeHolder<?>> recipes) {
            if (!this.registryAccess.refersTo(access)) {
                return false;
            }
            WeakRef[] refs = this.holders;
            int n = refs.length;
            if (recipes.size() != n) {
                return false;
            }
            if (n > 0) {
                RecipeHolder<?> first = recipes.get(0);
                if (first == null || !refs[0].refersTo(first)) {
                    return false;
                }
                if (n > 1) {
                    RecipeHolder<?> last = recipes.get(n - 1);
                    if (last == null || !refs[n - 1].refersTo(last)) {
                        return false;
                    }
                }
            }
            for (int i = 1; i < n - 1; i++) {
                RecipeHolder<?> holder = recipes.get(i);
                if (holder == null || !refs[i].refersTo(holder)) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final class TagsSnapshot {
        final WeakRef[] keys;
        final WeakRef[] payloads;

        private TagsSnapshot(WeakRef[] keys, WeakRef[] payloads) {
            this.keys = keys;
            this.payloads = payloads;
        }

        static TagsSnapshot capture(
            Map<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> tags
        ) {
            int size = tags.size();
            WeakRef[] keyRefs = new WeakRef[size];
            WeakRef[] payloadRefs = new WeakRef[size];
            int i = 0;
            for (Map.Entry<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> entry : tags.entrySet()) {
                if (i >= size) {
                    return null;
                }
                ResourceKey<?> key = entry.getKey();
                TagNetworkSerialization.NetworkPayload payload = entry.getValue();
                if (key == null || payload == null) {
                    return null;
                }
                keyRefs[i] = new WeakRef(key);
                payloadRefs[i] = new WeakRef(payload);
                i++;
            }
            if (i != size) {
                return null;
            }
            return new TagsSnapshot(keyRefs, payloadRefs);
        }

        boolean matches(Map<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> tags) {
            int size = this.keys.length;
            if (tags.size() != size) {
                return false;
            }
            int i = 0;
            for (Map.Entry<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> entry : tags.entrySet()) {
                if (i >= size) {
                    return false;
                }
                ResourceKey<?> key = entry.getKey();
                TagNetworkSerialization.NetworkPayload payload = entry.getValue();
                if (key == null || payload == null
                        || !this.keys[i].refersTo(key)
                        || !this.payloads[i].refersTo(payload)) {
                    return false;
                }
                i++;
            }
            return i == size;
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
