package dev.tachyoncore.engine.cache;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * Lock-free tick-epoch direct-mapped cache with monotonic negative invalidation sequences ({@code BL-34}).
 */
public final class TickEpochDirectCache<V> {
    public static final int DEFAULT_SLOTS = 2048;

    private final int mask;
    private final AtomicLongArray epochs;
    private final long[] keys;
    private final Object[] values;
    private final AtomicLong invalidationSeq = new AtomicLong(-2L);

    public TickEpochDirectCache() {
        this(DEFAULT_SLOTS);
    }

    public TickEpochDirectCache(int slots) {
        if (slots <= 0 || (slots & (slots - 1)) != 0) {
            throw new IllegalArgumentException("slots must be a positive power of two: " + slots);
        }
        this.mask = slots - 1;
        this.epochs = new AtomicLongArray(slots);
        this.keys = new long[slots];
        this.values = new Object[slots];
        for (int i = 0; i < slots; i++) {
            this.epochs.set(i, -1L);
        }
    }

    public static long packKey(int dimHash, int cx, int cz) {
        long xz = (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL);
        return xz ^ ((long) dimHash * 0x9E3779B97F4A7C15L);
    }

    public V getOrBuild(long key, long tickEpoch, Supplier<V> factory) {
        return getOrBuild(key, tickEpoch, factory, null, (s, ignored) -> s.get(), null);
    }

    @SuppressWarnings("unchecked")
    public <A, B> V getOrBuild(
        long key,
        long tickEpoch,
        A argA,
        B argB,
        BiFunction<A, B, V> factory,
        Runnable onHit
    ) {
        int slot = slotFor(key);
        long beforeEpoch = this.epochs.getAcquire(slot);
        if (beforeEpoch == tickEpoch && this.keys[slot] == key) {
            V cached = (V) this.values[slot];
            if (cached != null) {
                if (onHit != null) {
                    onHit.run();
                }
                return cached;
            }
        }
        V built = factory.apply(argA, argB);
        if (built == null) {
            return null;
        }
        this.keys[slot] = key;
        this.values[slot] = built;
        if (!this.epochs.compareAndSet(slot, beforeEpoch, tickEpoch)) {
            if (this.epochs.getAcquire(slot) != tickEpoch) {
                this.values[slot] = null;
            }
        }
        return built;
    }

    public void invalidateKey(long key) {
        int slot = slotFor(key);
        this.epochs.setRelease(slot, this.invalidationSeq.getAndDecrement());
    }

    public void invalidateAll() {
        for (int i = 0; i <= this.mask; i++) {
            this.epochs.setRelease(i, this.invalidationSeq.getAndDecrement());
            this.values[i] = null;
        }
    }

    private int slotFor(long key) {
        long z = key ^ (key >>> 33);
        z *= 0xFF51AFD7ED558CCDL;
        z ^= (z >>> 33);
        return (int) z & this.mask;
    }
}
