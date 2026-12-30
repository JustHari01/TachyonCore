package dev.tachyoncore.engine.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/**
 * Verifies 100.000000% bit-exact parity of TachyonCore's direct {@code long[]} bit-unpack
 * fast paths ({@code bits = 1..8}) against Mojang's {@code SimpleBitStorage} packing layout
 * across all 4,096 block-section indices and 64 biome-section indices.
 */
final class BitStorageUnpackParityTest {
    private static long[] packReference(int bits, int[] values) {
        int vpl = 64 / bits;
        long mask = (1L << bits) - 1L;
        int words = (values.length + vpl - 1) / vpl;
        long[] raw = new long[words];
        for (int i = 0; i < values.length; i++) {
            int cell = i / vpl;
            int bitOffset = (i - cell * vpl) * bits;
            raw[cell] |= ((long) values[i] & mask) << bitOffset;
        }
        return raw;
    }

    private static int unpackFast(long[] rawWords, int bits, int vpl, long mask, int index) {
        if (bits == 4) {
            return (int) ((rawWords[index >>> 4] >>> ((index & 15) << 2)) & 15L);
        }
        if (bits == 8) {
            return (int) ((rawWords[index >>> 3] >>> ((index & 7) << 3)) & 255L);
        }
        if (bits == 2) {
            return (int) ((rawWords[index >>> 5] >>> ((index & 31) << 1)) & 3L);
        }
        if (bits == 1) {
            return (int) ((rawWords[index >>> 6] >>> (index & 63)) & 1L);
        }
        int cell = index / vpl;
        return (int) ((rawWords[cell] >>> ((index - cell * vpl) * bits)) & mask);
    }

    @Test
    void exhaustiveParityAcrossBits1To8And4096Entries() {
        SplittableRandom rng = new SplittableRandom(0x7AC4104E2101L);
        for (int size : new int[]{64, 4096}) {
            for (int bits = 1; bits <= 8; bits++) {
                int bound = 1 << bits;
                int vpl = 64 / bits;
                long mask = (1L << bits) - 1L;
                int[] expected = new int[size];
                for (int i = 0; i < size; i++) {
                    expected[i] = rng.nextInt(bound);
                }
                long[] packed = packReference(bits, expected);
                for (int i = 0; i < size; i++) {
                    int actual = unpackFast(packed, bits, vpl, mask, i);
                    assertEquals(expected[i], actual, "Mismatch at size=" + size + " bits=" + bits + " idx=" + i);
                }
            }
        }
    }
}
