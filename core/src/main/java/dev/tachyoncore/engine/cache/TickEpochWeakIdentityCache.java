package dev.tachyoncore.engine.cache;

import java.lang.ref.WeakReference;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BiFunction;

/**
 * 2-way set-associative tick-epoch weak-identity cache with lock-free per-set revision invalidation.
 */
public final class TickEpochWeakIdentityCache<K, V> {
    private final int setMask;
    private final AtomicLongArray revisions;
    private final AtomicReferenceArray<Entry<K, V>> entries;

    public TickEpochWeakIdentityCache(int entryBudget) {
        if (entryBudget < 2 || (entryBudget & (entryBudget - 1)) != 0) {
            throw new IllegalArgumentException("Need a power-of-two entry budget of at least two");
        }
        int sets = entryBudget / 2;
        this.setMask = sets - 1;
        this.revisions = new AtomicLongArray(sets);
        this.entries = new AtomicReferenceArray<>(entryBudget);
    }

    public <A> V getOrBuild(
        long key,
        long epoch,
        K identity,
        A arg,
        BiFunction<? super A, ? super K, ? extends V> factory,
        Runnable onHit
    ) {
        Objects.requireNonNull(identity);
        int set = setFor(key);
        int base = set * 2;
        long rev = this.revisions.getAcquire(set);

        Entry<K, V> e0 = this.entries.getAcquire(base);
        if (e0 != null && e0.matches(key, rev, epoch, identity) && this.revisions.getAcquire(set) == rev) {
            if (onHit != null) {
                onHit.run();
            }
            return e0.value;
        }
        Entry<K, V> e1 = this.entries.getAcquire(base + 1);
        if (e1 != null && e1.matches(key, rev, epoch, identity) && this.revisions.getAcquire(set) == rev) {
            if (onHit != null) {
                onHit.run();
            }
            return e1.value;
        }

        V built = factory.apply(arg, identity);
        if (built != null && this.revisions.getAcquire(set) == rev) {
            boolean useSecond = (e0 != null && e0.live(rev, epoch)) && (e1 == null || !e1.live(rev, epoch));
            int targetIdx = useSecond ? (base + 1) : base;
            Entry<K, V> fresh = new Entry<>(identity, key, rev, epoch, built);
            if (this.entries.compareAndSet(targetIdx, useSecond ? e1 : e0, fresh)) {
                if (this.revisions.getAcquire(set) != rev) {
                    this.entries.compareAndSet(targetIdx, fresh, null);
                }
            }
        }
        return built;
    }

    public void invalidateKey(long key) {
        invalidateSet(setFor(key));
    }

    public void invalidateAll() {
        for (int set = 0; set <= this.setMask; set++) {
            invalidateSet(set);
        }
    }

    private void invalidateSet(int set) {
        this.revisions.incrementAndGet(set);
        int base = set * 2;
        this.entries.setRelease(base, null);
        this.entries.setRelease(base + 1, null);
    }

    private int setFor(long key) {
        long z = (key ^ (key >>> 33)) * 0xFF51AFD7ED558CCDL;
        z = (z ^ (z >>> 33)) * 0xC4CEB9FE1A85EC53L;
        return (int) (z ^ (z >>> 33)) & this.setMask;
    }

    private static final class Entry<K, V> extends WeakReference<K> {
        final long key;
        final long revision;
        final long epoch;
        final V value;

        Entry(K referent, long key, long revision, long epoch, V value) {
            super(referent);
            this.key = key;
            this.revision = revision;
            this.epoch = epoch;
            this.value = value;
        }

        boolean live(long rev, long ep) {
            return this.revision == rev && this.epoch == ep && !this.refersTo(null);
        }

        boolean matches(long k, long rev, long ep, K identity) {
            return this.key == k && this.revision == rev && this.epoch == ep && this.refersTo(identity);
        }
    }
}
