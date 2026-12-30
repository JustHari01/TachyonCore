package dev.tachyoncore.engine.chunk;

import java.util.concurrent.ConcurrentHashMap;

/**
 * A negative lookup is only a hint. Every queued store takes precedence over
 * missing-file observations, even at capacity and before the first file write.
 * The fast path is lock-free; insertion and permanent saturation are serialized.
 */
public final class RegionPresenceIndex {
    private final ConcurrentHashMap<Long, Boolean> entries = new ConcurrentHashMap<>();
    private final int capacity;
    private volatile boolean saturated;

    public RegionPresenceIndex(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity");
        this.capacity = capacity;
    }

    /** null asks the caller to probe outside the lock. true means use vanilla. */
    public Boolean lookup(long key) {
        return saturated ? Boolean.TRUE : entries.get(key);
    }

    public synchronized boolean observe(long key, boolean possiblyPresent) {
        if (saturated) return true;
        Boolean known = entries.get(key);
        if (known == null && entries.size() >= capacity) {
            // Never forget a pending store while still trusting negative answers.
            // Fall back for this IOWorker; the next world gets a fresh index.
            saturated = true;
            entries.clear();
            return true;
        }
        if (possiblyPresent || known == null) entries.put(key, possiblyPresent);
        return possiblyPresent || Boolean.TRUE.equals(known);
    }

    public void markStore(long key) {
        if (!Boolean.TRUE.equals(lookup(key))) observe(key, true);
    }
}
