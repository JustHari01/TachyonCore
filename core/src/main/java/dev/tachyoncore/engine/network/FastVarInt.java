package dev.tachyoncore.engine.network;

/**
 * Branchless CLZ VarInt Length & Packed Multi-Byte Encoder (Steinborn / Velocity / Krypton principle).
 * Replaces Minecraft's 1..5-iteration `while ((value & -128) != 0)` loop with single-instruction
 * bit math (`Integer.numberOfLeadingZeros`) and packed 2/3/4-byte integer word writes.
 */
public final class FastVarInt {
    private static final int[] VARINT_EXACT_BYTE_LENGTHS = new int[33];

    static {
        for (int i = 0; i <= 32; i++) {
            VARINT_EXACT_BYTE_LENGTHS[i] = (int) Math.ceil((31.0 - (i - 1)) / 7.0);
        }
        VARINT_EXACT_BYTE_LENGTHS[32] = 1; // value == 0
    }

    private FastVarInt() {}

    /** Branchless exact encoded byte length (1..5) in ~2 CPU cycles. */
    public static int getByteSize(int value) {
        return VARINT_EXACT_BYTE_LENGTHS[Integer.numberOfLeadingZeros(value)];
    }

    /** Packs 2-byte VarInt (128..16383) into big-endian 16-bit short for single writeShort(). */
    public static int pack2(int value) {
        return ((value & 0x7F | 0x80) << 8) | (value >>> 7);
    }

    /** Packs 3-byte VarInt (16384..2097151) into big-endian 24-bit int for single writeMedium(). */
    public static int pack3(int value) {
        return ((value & 0x7F | 0x80) << 16)
            | (((value >>> 7) & 0x7F | 0x80) << 8)
            | (value >>> 14);
    }

    /** Packs 4-byte VarInt (2097152..268435455) into big-endian 32-bit int for single writeInt(). */
    public static int pack4(int value) {
        return ((value & 0x7F | 0x80) << 24)
            | (((value >>> 7) & 0x7F | 0x80) << 16)
            | (((value >>> 14) & 0x7F | 0x80) << 8)
            | (value >>> 21);
    }

    /** Writes VarInt into raw byte array and returns new offset (used in benchmarks & tests). */
    public static int writeToArray(byte[] dst, int pos, int value) {
        if ((value & (0xFFFFFFFF << 7)) == 0) {
            dst[pos] = (byte) value;
            return pos + 1;
        }
        if ((value & (0xFFFFFFFF << 14)) == 0) {
            dst[pos] = (byte) ((value & 0x7F) | 0x80);
            dst[pos + 1] = (byte) (value >>> 7);
            return pos + 2;
        }
        if ((value & (0xFFFFFFFF << 21)) == 0) {
            dst[pos] = (byte) ((value & 0x7F) | 0x80);
            dst[pos + 1] = (byte) (((value >>> 7) & 0x7F) | 0x80);
            dst[pos + 2] = (byte) (value >>> 14);
            return pos + 3;
        }
        if ((value & (0xFFFFFFFF << 28)) == 0) {
            dst[pos] = (byte) ((value & 0x7F) | 0x80);
            dst[pos + 1] = (byte) (((value >>> 7) & 0x7F) | 0x80);
            dst[pos + 2] = (byte) (((value >>> 14) & 0x7F) | 0x80);
            dst[pos + 3] = (byte) (value >>> 21);
            return pos + 4;
        }
        dst[pos] = (byte) ((value & 0x7F) | 0x80);
        dst[pos + 1] = (byte) (((value >>> 7) & 0x7F) | 0x80);
        dst[pos + 2] = (byte) (((value >>> 14) & 0x7F) | 0x80);
        dst[pos + 3] = (byte) (((value >>> 21) & 0x7F) | 0x80);
        dst[pos + 4] = (byte) (value >>> 28);
        return pos + 5;
    }

    /** Vanilla reference decoder for exhaustive parity verification. */
    public static int readFromArray(byte[] src, int pos) {
        int value = 0;
        int shift = 0;
        while (true) {
            byte b = src[pos++];
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
            if (shift > 35) {
                throw new IllegalArgumentException("VarInt too big");
            }
        }
    }
}
