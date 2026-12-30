package dev.tachyoncore.engine.memory;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 64-Way Striped Weak Canonical Interner (FerriteCore principle) for deduplicating
 * immutable NBT string keys, property strings, and resource descriptors with minimal
 * lock contention and zero memory leaks (entries vanish automatically once unreachable).
 */
public final class StripedCanonicalInterner<T> {
    private static final int STRIPES = 64;
    private static final int MASK = STRIPES - 1;

    private final Object[] locks = new Object[STRIPES];
    @SuppressWarnings("unchecked")
    private final WeakHashMap<T, WeakReference<T>>[] tables = new WeakHashMap[STRIPES];
    private final LongAdder deduplicatedCount = new LongAdder();

    public StripedCanonicalInterner() {
        for (int i = 0; i < STRIPES; i++) {
            locks[i] = new Object();
            tables[i] = new WeakHashMap<>(64);
        }
    }

    public T intern(T value) {
        if (value == null) {
            return null;
        }
        int h = value.hashCode();
        int stripe = (h ^ (h >>> 16)) & MASK;
        synchronized (locks[stripe]) {
            WeakHashMap<T, WeakReference<T>> map = tables[stripe];
            WeakReference<T> ref = map.get(value);
            if (ref != null) {
                T existing = ref.get();
                if (existing != null) {
                    if (existing != value) {
                        deduplicatedCount.increment();
                    }
                    return existing;
                }
            }
            map.put(value, new WeakReference<>(value));
            return value;
        }
    }

    public long getDeduplicatedCount() {
        return deduplicatedCount.sum();
    }
}
