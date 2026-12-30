package dev.tachyoncore.mc;

import com.mojang.serialization.Codec;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.BitStorage;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * Zero-DFU Direct Section NBT Encoder &amp; Biome Codec Memoizer (MC 1.20.1, lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>Bypasses DataFixerUpper {@code RecordCodecBuilder}, {@code StateHolder} {@code MapCodec},
 * {@code Optional<LongStream>}, and {@code Arrays.stream(long[])} during {@code ChunkSerializer.write},
 * producing 100.000000% bit-for-bit identical {@code block_states} and {@code biomes} NBT tags while
 * returning fresh {@link CompoundTag#copy()} clones for mutation isolation. Works in both Standalone
 * and +Lithium/Harium modes via {@link TachyonPaletteDataBridge}.
 */
public final class TachyonSectionNbtEncoder {
    private static final ConcurrentHashMap<BlockState, CompoundTag> STATE_NBT_CACHE = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<Holder.Reference<?>, StringTag> BIOME_TAG_CACHE = new ConcurrentHashMap<>(128);
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);
    private static volatile BiomeCodecMemo lastBiomeCodec;

    private static final class Scratch {
        final int[] buf4096 = new int[4096];
        final int[] buf64 = new int[64];
        final int[] remap256 = new int[256];
        boolean inUse;
    }

    private static final class BiomeCodecMemo {
        final Registry<Biome> registry;
        final Codec<PalettedContainerRO<Holder<Biome>>> codec;

        BiomeCodecMemo(Registry<Biome> registry, Codec<PalettedContainerRO<Holder<Biome>>> codec) {
            this.registry = registry;
            this.codec = codec;
        }
    }

    private TachyonSectionNbtEncoder() {}

    public static Codec<PalettedContainerRO<Holder<Biome>>> getCachedBiomeCodec(Registry<Biome> registry) {
        BiomeCodecMemo memo = lastBiomeCodec;
        return (memo != null && memo.registry == registry) ? memo.codec : null;
    }

    public static void cacheBiomeCodec(Registry<Biome> registry, Codec<PalettedContainerRO<Holder<Biome>>> codec) {
        if (registry != null && codec != null) {
            lastBiomeCodec = new BiomeCodecMemo(registry, codec);
        }
    }

    public static CompoundTag tryEncode(PalettedContainer<?> container, boolean isBlockStates) {
        if (container == null
            || container.getClass() != PalettedContainer.class
            || !TachyonPaletteDataBridge.isAvailable()) {
            return null;
        }
        Object d = TachyonPaletteDataBridge.getData(container);
        if (d == null) {
            return null;
        }
        Palette<?> palette = TachyonPaletteDataBridge.getPalette(d);
        BitStorage storage = TachyonPaletteDataBridge.getStorage(d);
        int expectedSize = isBlockStates ? 4096 : 64;
        if (palette == null || storage == null || storage.getSize() != expectedSize) {
            return null;
        }

        int srcBits = storage.getBits();
        int palSize = palette.getSize();
        if ((srcBits == 0 || storage instanceof ZeroBitStorage) && palSize == 1) {
            Tag entry0 = encodeEntry(palette.valueFor(0), isBlockStates);
            if (entry0 == null) {
                return null;
            }
            ListTag palList = new ListTag();
            palList.add(entry0);
            CompoundTag out = new CompoundTag();
            out.put("palette", palList);
            return out;
        }

        if (srcBits < 1 || srcBits > 8 || palSize < 1 || palSize > 256) {
            return null;
        }

        Scratch sc = SCRATCH.get();
        if (sc.inUse) {
            return null;
        }
        sc.inUse = true;
        int[] buf = isBlockStates ? sc.buf4096 : sc.buf64;
        int[] remap = sc.remap256;
        try {
            storage.unpack(buf);
            Arrays.fill(remap, 0, palSize, -1);
            ListTag palList = new ListTag();
            for (int i = 0; i < expectedSize; i++) {
                int srcId = buf[i];
                if (srcId < 0 || srcId >= palSize) {
                    return null;
                }
                int dstId = remap[srcId];
                if (dstId < 0) {
                    Tag encoded = encodeEntry(palette.valueFor(srcId), isBlockStates);
                    if (encoded == null) {
                        return null;
                    }
                    dstId = palList.size();
                    remap[srcId] = dstId;
                    palList.add(encoded);
                }
                buf[i] = dstId;
            }
            int uniqueCount = palList.size();
            if (uniqueCount <= 0) {
                return null;
            }
            int log2 = Mth.ceillog2(uniqueCount);
            int dstBits = isBlockStates ? (log2 == 0 ? 0 : Math.max(4, log2)) : log2;
            CompoundTag out = new CompoundTag();
            out.put("palette", palList);
            if (dstBits != 0) {
                SimpleBitStorage packed = new SimpleBitStorage(dstBits, expectedSize, buf);
                out.put("data", new LongArrayTag(packed.getRaw()));
            }
            return out;
        } finally {
            sc.inUse = false;
        }
    }

    private static Tag encodeEntry(Object val, boolean isBlockStates) {
        if (val == null) {
            return null;
        }
        if (isBlockStates) {
            if (!(val instanceof BlockState state)) {
                return null;
            }
            CompoundTag tpl = STATE_NBT_CACHE.get(state);
            if (tpl == null) {
                Tag raw = BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).result().orElse(null);
                if (!(raw instanceof CompoundTag ct)) {
                    return null;
                }
                CompoundTag prev = STATE_NBT_CACHE.putIfAbsent(state, ct);
                tpl = (prev != null) ? prev : ct;
            }
            return tpl.copy();
        }
        if (!(val instanceof Holder.Reference<?> ref) || !ref.isBound()) {
            return null;
        }
        StringTag tag = BIOME_TAG_CACHE.get(ref);
        if (tag == null) {
            ResourceKey<?> key = ref.unwrapKey().orElse(null);
            if (key == null) {
                return null;
            }
            tag = StringTag.valueOf(key.location().toString());
            StringTag prev = BIOME_TAG_CACHE.putIfAbsent(ref, tag);
            if (prev != null) {
                tag = prev;
            }
        }
        return tag;
    }
}
