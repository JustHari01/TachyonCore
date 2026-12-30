package dev.tachyoncore.engine.cache;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * Single-slot weak-keyed immutable byte-array memo keyed by exact reference identity of two
 * keys ({@code primary}, {@code secondary}).
 */
public final class IdentityEpochBytesMemo {
    private final int maxPayloadBytes;
    private final AtomicReference<Entry> slot = new AtomicReference<>();
    private final LongAdder hits = new LongAdder();
    private final LongAdder stores = new LongAdder();

    public IdentityEpochBytesMemo(int maxPayloadBytes) {
        if (maxPayloadBytes <= 0) {
            throw new IllegalArgumentException("maxPayloadBytes must be positive: " + maxPayloadBytes);
        }
        this.maxPayloadBytes = maxPayloadBytes;
    }

    public int maxPayloadBytes() {
        return this.maxPayloadBytes;
    }

    public byte[] lookup(Object primary, Object secondary) {
        if (primary == null || secondary == null) {
            return null;
        }
        Entry entry = this.slot.get();
        if (entry == null) {
            return null;
        }
        if (entry.matches(primary, secondary)) {
            this.hits.increment();
            return entry.payload;
        }
        if (entry.isCleared()) {
            this.slot.compareAndSet(entry, null);
        }
        return null;
    }

    public boolean contains(Object primary, Object secondary) {
        if (primary == null || secondary == null) {
            return false;
        }
        Entry entry = this.slot.get();
        return entry != null && entry.matches(primary, secondary);
    }

    public boolean store(Object primary, Object secondary, byte[] bytes) {
        if (primary == null || secondary == null || bytes == null) {
            return false;
        }
        return store(primary, secondary, bytes, 0, bytes.length);
    }

    public boolean store(Object primary, Object secondary, byte[] bytes, int offset, int length) {
        if (primary == null || secondary == null || bytes == null) {
            return false;
        }
        if (offset < 0 || length <= 0 || offset > bytes.length - length || length > this.maxPayloadBytes) {
            return false;
        }
        byte[] copy = Arrays.copyOfRange(bytes, offset, offset + length);
        this.slot.set(new Entry(primary, secondary, copy));
        this.stores.increment();
        return true;
    }

    public void clear() {
        this.slot.set(null);
    }

    public int retainedPayloadBytes() {
        Entry entry = this.slot.get();
        return (entry != null && !entry.isCleared()) ? entry.payload.length : 0;
    }

    public long hits() {
        return this.hits.sum();
    }

    public long stores() {
        return this.stores.sum();
    }

    private static final class Entry {
        final WeakReference<Object> primary;
        final WeakReference<Object> secondary;
        final byte[] payload;

        Entry(Object primary, Object secondary, byte[] payload) {
            this.primary = new WeakReference<>(primary);
            this.secondary = new WeakReference<>(secondary);
            this.payload = payload;
        }

        boolean matches(Object p, Object s) {
            return this.primary.refersTo(p) && this.secondary.refersTo(s);
        }

        boolean isCleared() {
            return this.primary.refersTo(null) || this.secondary.refersTo(null);
        }
    }
}
