package dev.tachyoncore.mc;

import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.chunk.Palette;

/**
 * O(1) Zero-Bit &amp; Direct Word-Packing {@code PalettedContainer$Data.copyFrom} Accelerator (MC 1.21.1,
 * lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>Eliminates 16,384 interface calls + 8,192 {@code Validate.inclusiveBetween} checks when empty
 * 0-bit sections resize to 4-bit, and remaps {@code <= 256} palette entries once instead of 4,096
 * times on 4-&gt;5+ bit resizes while writing exact {@link SimpleBitStorage} packed bit words.
 * Active in both Standalone and +Lithium modes.
 */
public final class TachyonPaletteResizeHelper {
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        final int[] buf4096 = new int[4096];
        final int[] buf64 = new int[64];
        final int[] idMap256 = new int[256];
        boolean inUse;
    }

    private TachyonPaletteResizeHelper() {}

    public static <T> boolean tryFastCopyFrom(
        Palette<T> dstPalette,
        BitStorage dstStorage,
        Palette<T> srcPalette,
        BitStorage srcStorage
    ) {
        if (dstPalette == null || dstStorage == null || srcPalette == null || srcStorage == null) {
            return false;
        }
        int size = srcStorage.getSize();
        if (size <= 0 || dstStorage.getSize() != size) {
            return false;
        }
        int srcBits = srcStorage.getBits();
        int srcPalSize = srcPalette.getSize();

        if ((srcBits == 0 || srcStorage instanceof ZeroBitStorage) && srcPalSize == 1) {
            T val0 = srcPalette.valueFor(0);
            int newId = dstPalette.idFor(val0);
            if (newId < 0) {
                return false;
            }
            if (newId == 0 && dstStorage instanceof SimpleBitStorage dstSbs) {
                long[] raw = dstSbs.getRaw();
                for (int i = 0; i < raw.length; i++) {
                    if (raw[i] != 0L) {
                        raw[i] = 0L;
                    }
                }
                return true;
            }
            for (int i = 0; i < size; i++) {
                dstStorage.set(i, newId);
            }
            return true;
        }

        if (srcBits < 1 || srcBits > 8
            || srcPalSize < 1 || srcPalSize > 256
            || (size != 4096 && size != 64)
            || !(dstStorage instanceof SimpleBitStorage dstSbs)) {
            return false;
        }

        int dstBits = dstSbs.getBits();
        if (dstBits < 1 || dstBits > 16) {
            return false;
        }

        Scratch sc = SCRATCH.get();
        if (sc.inUse) {
            return false;
        }
        sc.inUse = true;
        try {
            int maxAllowedId = (1 << dstBits) - 1;
            int[] idMap = sc.idMap256;
            boolean identity = true;
            for (int p = 0; p < srcPalSize; p++) {
                int nid = dstPalette.idFor(srcPalette.valueFor(p));
                if (nid < 0 || nid > maxAllowedId) {
                    return false;
                }
                idMap[p] = nid;
                if (nid != p) {
                    identity = false;
                }
            }
            int[] buf = (size == 4096) ? sc.buf4096 : sc.buf64;
            srcStorage.unpack(buf);
            if (!identity) {
                for (int i = 0; i < size; i++) {
                    int oldId = buf[i];
                    if (oldId < 0 || oldId >= srcPalSize) {
                        return false;
                    }
                    buf[i] = idMap[oldId];
                }
            }
            long[] dstRaw = dstSbs.getRaw();
            int vpl = 64 / dstBits;
            long mask = (1L << dstBits) - 1L;
            int fullWords = size / vpl;
            if (fullWords > dstRaw.length) {
                return false;
            }
            int idx = 0;
            for (int w = 0; w < fullWords; w++) {
                long word = 0L;
                int shift = 0;
                for (int k = 0; k < vpl; k++) {
                    word |= ((long) buf[idx++] & mask) << shift;
                    shift += dstBits;
                }
                dstRaw[w] = word;
            }
            int rem = size - idx;
            if (rem > 0) {
                if (fullWords >= dstRaw.length) {
                    return false;
                }
                long word = 0L;
                int shift = 0;
                for (int k = 0; k < rem; k++) {
                    word |= ((long) buf[idx++] & mask) << shift;
                    shift += dstBits;
                }
                dstRaw[fullWords] = word;
            }
            return true;
        } finally {
            sc.inUse = false;
        }
    }
}
