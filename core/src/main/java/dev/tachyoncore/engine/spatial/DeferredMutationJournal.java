package dev.tachyoncore.engine.spatial;

import java.util.Arrays;
import java.util.Comparator;

/**
 * Per-worker zero-contention mutation journal inspired by Software Transactional Memory.
 * Captures deferred world/entity mutations tagged with (entityId, taskOrdinal, sequence) so parallel
 * wave commits replay deterministically in canonical order on the main server thread.
 */
public final class DeferredMutationJournal {
    public record Entry(int entityId, int taskOrdinal, int sequence, Runnable action) {
        public Entry(int entityId, int sequence, Runnable action) {
            this(entityId, 0, sequence, action);
        }
    }

    private static final Comparator<Entry> CANONICAL_ORDER = (a, b) -> {
        int cmp = Integer.compare(a.entityId, b.entityId);
        if (cmp == 0) cmp = Integer.compare(a.taskOrdinal, b.taskOrdinal);
        return cmp != 0 ? cmp : Integer.compare(a.sequence, b.sequence);
    };

    private Entry[] buffer = new Entry[64];
    private int size = 0;
    private int taskOrdinal;

    /** Stable input ordinal, independent of which worker steals this task. */
    public void beginTask(int ordinal) {
        taskOrdinal = ordinal;
    }

    /** Called only after all callbacks have quiesced, never racing a worker. */
    public void discard() {
        Arrays.fill(buffer, 0, size, null);
        size = 0;
        taskOrdinal = 0;
    }

    public void record(int entityId, Runnable action) {
        if (action == null) {
            return;
        }
        int s = size;
        if (s == buffer.length) {
            buffer = Arrays.copyOf(buffer, buffer.length << 1);
        }
        buffer[s] = new Entry(entityId, taskOrdinal, s, action);
        size = s + 1;
    }

    public int size() {
        return size;
    }

    public int drainInto(Entry[] dst, int offset) {
        int count = size;
        if (count == 0) {
            return 0;
        }
        System.arraycopy(buffer, 0, dst, offset, count);
        discard();
        return count;
    }

    public static void replayDeterministically(DeferredMutationJournal[] journals) {
        int total = 0;
        for (DeferredMutationJournal j : journals) {
            if (j != null) {
                total += j.size();
            }
        }
        if (total == 0) {
            return;
        }
        Entry[] merged = new Entry[total];
        int pos = 0;
        for (DeferredMutationJournal j : journals) {
            if (j != null && j.size() > 0) {
                pos += j.drainInto(merged, pos);
            }
        }
        if (pos > 1) {
            Arrays.sort(merged, 0, pos, CANONICAL_ORDER);
        }
        for (int i = 0; i < pos; i++) {
            merged[i].action().run();
        }
    }
}
