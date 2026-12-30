package dev.tachyoncore.engine.cache;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lock-free 2-choice 8-way associative chunk-packet deflate memo with 2-bank probation filter
 * and per-protocol packet ID scoping ({@code 0x24} 1.20.1, {@code 0x27} 1.21.1, {@code 0x2C} 1.21.11).
 */
public final class ChunkDeflateMemo {
    private static final int MIN_RAW = 8192;
    private static final int MAX_RAW = 65536;
    private static final int MAX_DEFLATED = 16384;
    private static final int BUCKETS = 16;
    private static final int WAYS = 8;
    private static final int SLOTS = BUCKETS * WAYS;
    private static final int PROBATION = 4;
    private static final int TTL = 4;
    private static final int BANK = 512;
    private static final int DEFAULT_ID = 0x27;

    private final int expectedPacketId;
    private final AtomicReferenceArray<Entry> table = new AtomicReferenceArray<>(SLOTS);
    private final AtomicLongArray recent = new AtomicLongArray(BANK * 2);
    private final LongAdder hits = new LongAdder();
    private final LongAdder publications = new LongAdder();

    public ChunkDeflateMemo() {
        this(DEFAULT_ID);
    }

    public ChunkDeflateMemo(int expectedPacketId) {
        this.expectedPacketId = expectedPacketId;
    }

    public static boolean eligible(ByteBuffer raw) {
        return raw.remaining() >= MIN_RAW
            && raw.remaining() <= MAX_RAW
            && raw.get(raw.position()) == DEFAULT_ID;
    }

    public boolean isEligible(ByteBuffer raw) {
        return raw.remaining() >= MIN_RAW
            && raw.remaining() <= MAX_RAW
            && (raw.get(raw.position()) & 0xFF) == this.expectedPacketId;
    }

    private static int hash(ByteBuffer buf) {
        long h = buf.getLong(buf.position() + 1) ^ ((long) buf.remaining() * 0x9E3779B97F4A7C15L);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return (int) (h ^ (h >>> 31));
    }

    private static int alternate(int h) {
        return (h ^ ((h >>> 17) | 1)) & (BUCKETS - 1);
    }

    public ByteBuffer lookup(ByteBuffer raw, long epoch) {
        if (!isEligible(raw) || epoch <= 0L) {
            return null;
        }
        int h = hash(raw);
        for (int choice = 0; choice < 2; choice++) {
            int base = (choice == 0 ? (h & (BUCKETS - 1)) : alternate(h)) * WAYS;
            for (int slot = base; slot < base + WAYS; slot++) {
                Entry entry = this.table.get(slot);
                if (entry != null && entry.hash == h && entry.live(epoch) && entry.raw.equals(raw)) {
                    this.hits.increment();
                    return entry.deflated.asReadOnlyBuffer();
                }
            }
        }
        return null;
    }

    private static boolean current(long packed, long epoch) {
        return packed != 0L && Integer.compareUnsigned((int) (epoch - (packed >>> 32)), PROBATION) < 0;
    }

    private boolean repeated(int h, long epoch) {
        int i0 = h & (BANK - 1);
        int i1 = BANK + ((h >>> 9) & (BANK - 1));
        long v0 = this.recent.get(i0);
        long v1 = this.recent.get(i1);
        boolean c0 = current(v0, epoch);
        boolean c1 = current(v1, epoch);
        if ((c0 && (int) v0 == h) || (c1 && (int) v1 == h)) {
            return true;
        }
        boolean pick0 = !c0
            || (c1 && ((v0 >>> 32) < (v1 >>> 32)
                || ((v0 >>> 32) == (v1 >>> 32) && (h & 0x40000000) == 0)));
        this.recent.compareAndSet(
            pick0 ? i0 : i1,
            pick0 ? v0 : v1,
            (epoch << 32) | Integer.toUnsignedLong(h)
        );
        return false;
    }

    public void remember(ByteBuffer raw, ByteBuffer deflated, long epoch) {
        if (!isEligible(raw) || deflated.remaining() == 0 || deflated.remaining() > MAX_DEFLATED || epoch <= 0L) {
            return;
        }
        int h = hash(raw);
        if (!repeated(h, epoch)) {
            return;
        }
        int bestSlot = -1;
        int bestFreeCount = 0;
        Entry bestOld = null;

        for (int choice = 0; choice < 2; choice++) {
            int base = (choice == 0 ? (h & (BUCKETS - 1)) : alternate(h)) * WAYS;
            int freeCount = 0;
            int firstFreeSlot = -1;
            Entry firstFreeOld = null;
            for (int slot = base; slot < base + WAYS; slot++) {
                Entry entry = this.table.get(slot);
                if (entry == null || (epoch >= entry.epoch && !entry.live(epoch))) {
                    if (firstFreeSlot < 0) {
                        firstFreeSlot = slot;
                        firstFreeOld = entry;
                    }
                    freeCount++;
                } else if (entry.hash == h && entry.live(epoch) && entry.raw.equals(raw)) {
                    return;
                }
            }
            if (freeCount > bestFreeCount) {
                bestSlot = firstFreeSlot;
                bestOld = firstFreeOld;
                bestFreeCount = freeCount;
            }
        }
        if (bestSlot >= 0) {
            if (this.table.compareAndSet(bestSlot, bestOld, new Entry(epoch, h, raw, deflated))) {
                this.publications.increment();
            }
        }
    }

    public void sweep(long epoch) {
        int base = ((int) epoch & (BUCKETS - 1)) * WAYS;
        for (int slot = base; slot < base + WAYS; slot++) {
            Entry entry = this.table.get(slot);
            if (entry != null && epoch >= entry.epoch && !entry.live(epoch)) {
                this.table.compareAndSet(slot, entry, null);
            }
        }
    }

    public int retainedPayloadBytes() {
        int total = 0;
        for (int i = 0; i < SLOTS; i++) {
            Entry entry = this.table.get(i);
            if (entry != null) {
                total += entry.raw.remaining() + entry.deflated.remaining();
            }
        }
        return total;
    }

    public long hits() {
        return this.hits.sum();
    }

    public long publications() {
        return this.publications.sum();
    }

    public void clear() {
        for (int i = 0; i < SLOTS; i++) {
            this.table.set(i, null);
        }
        for (int i = 0; i < BANK * 2; i++) {
            this.recent.set(i, 0L);
        }
    }

    private static final class Entry {
        final long epoch;
        final int hash;
        final ByteBuffer raw;
        final ByteBuffer deflated;

        Entry(long epoch, int hash, ByteBuffer raw, ByteBuffer deflated) {
            this.epoch = epoch;
            this.hash = hash;
            this.raw = freeze(raw);
            this.deflated = freeze(deflated);
        }

        private static ByteBuffer freeze(ByteBuffer src) {
            byte[] copy = new byte[src.remaining()];
            src.get(src.position(), copy, 0, copy.length);
            return ByteBuffer.wrap(copy).asReadOnlyBuffer();
        }

        boolean live(long currentEpoch) {
            return currentEpoch >= this.epoch && (currentEpoch - this.epoch) < TTL;
        }
    }
}
