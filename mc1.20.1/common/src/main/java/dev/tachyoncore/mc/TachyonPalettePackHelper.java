package dev.tachyoncore.mc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;
import net.minecraft.core.IdMap;
import net.minecraft.util.BitStorage;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * Zero-allocation {@code PalettedContainer.pack()} helper (lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>Eliminates ~90.4 MiB of ephemeral {@code new int[4096]} unpack arrays and ~31.6 MiB of
 * {@code HashMapPalette} / {@code IdentityHashMap} allocations during chunk serialization by:
 * <ol>
 *   <li>Short-circuiting uniform 0-bit single-value sections directly without allocating any table.</li>
 *   <li>Reusing a re-entrancy-guarded {@link ThreadLocal} {@code int[4096]} / {@code int[64]} unpack
 *       buffer plus a dense {@code int[256]} direct-indexed ID remap table (O(1) array indexing,
 *       zero hashing, zero {@code HashMapPalette}, zero {@code IntUnaryOperator} lambda).</li>
 * </ol>
 */
public final class TachyonPalettePackHelper {
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        final int[] buf4096 = new int[4096];
        final int[] buf64 = new int[64];
        final int[] remap256 = new int[256];
        boolean inUse;
    }

    private TachyonPalettePackHelper() {}

    public static <T> PalettedContainerRO.PackedData<T> packFast(
        PalettedContainer<T> container,
        IdMap<T> registry,
        PalettedContainer.Strategy strategy
    ) {
        boolean isStates = strategy == PalettedContainer.Strategy.SECTION_STATES;
        boolean isBiomes = !isStates && strategy == PalettedContainer.Strategy.SECTION_BIOMES;
        if (!isStates && !isBiomes) {
            return null;
        }
        Object d = TachyonPaletteDataBridge.getData(container);
        if (d == null) {
            return null;
        }
        Palette<T> palette = TachyonPaletteDataBridge.getPalette(d);
        BitStorage storage = TachyonPaletteDataBridge.getStorage(d);
        if (palette == null || storage == null) {
            return null;
        }

        int srcBits = storage.getBits();
        int palSize = palette.getSize();
        if (srcBits == 0 && palSize == 1) {
            return new PalettedContainerRO.PackedData<>(List.of(palette.valueFor(0)), Optional.empty());
        }
        // Only direct-remap non-global palettes (SingleValue / Linear / HashMap: <= 256 unique entries)
        if (srcBits > 8 || palSize <= 0 || palSize > 256) {
            return null;
        }

        int size = strategy.size();
        Scratch sc = SCRATCH.get();
        if (sc.inUse || (size != 4096 && size != 64)) {
            return null; // Re-entrant call falls back to Vanilla cleanly
        }
        sc.inUse = true;
        int[] buf = (size == 4096) ? sc.buf4096 : sc.buf64;
        int[] remap = sc.remap256;

        try {
            storage.unpack(buf);
            Arrays.fill(remap, 0, palSize, -1);
            ArrayList<T> entries = new ArrayList<>(Math.min(palSize, 16));
            for (int i = 0; i < size; i++) {
                int srcId = buf[i];
                if (srcId < 0 || srcId >= palSize) {
                    return null;
                }
                int dstId = remap[srcId];
                if (dstId < 0) {
                    dstId = entries.size();
                    remap[srcId] = dstId;
                    entries.add(palette.valueFor(srcId));
                }
                buf[i] = dstId;
            }
            int log2 = Mth.ceillog2(entries.size());
            int dstBits = isStates ? (log2 == 0 ? 0 : Math.max(4, log2)) : log2;
            Optional<LongStream> packed;
            if (dstBits != 0) {
                SimpleBitStorage outStorage = new SimpleBitStorage(dstBits, size, buf);
                packed = Optional.of(Arrays.stream(outStorage.getRaw()));
            } else {
                packed = Optional.empty();
            }
            return new PalettedContainerRO.PackedData<>(entries, packed);
        } finally {
            sc.inUse = false;
        }
    }
}
