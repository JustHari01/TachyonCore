package dev.tachyoncore.engine.scheduler;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 3-State Lossless Dijkstra Wakeup Coalescer ({@code 0=IDLE, 1=QUEUED, 2=DIRTY}).
 *
 * <p>Eliminates BOTH the classic 2-state {@code AtomicBoolean} FIFO lost-wakeup race ({@code BL-15})
 * AND the naive {@code state.set(2)} preemption deadlock ({@code BL-32}):
 * <ul>
 *   <li>Producers call {@link #onProduce()} AFTER enqueuing their work item:
 *       strict CAS loop transitions {@code 0 -> 1} (caller enqueues wakeup) or {@code 1 -> 2} (dirty mark)
 *       or observes {@code 2} (already dirty) — NEVER blindly overwrites {@code 0} with {@code 2}!</li>
 *   <li>Consumer runs {@link #onConsume(Runnable, Runnable)}: atomically reads &amp; resets
 *       {@code prev = state.getAndSet(0)}, runs {@code work}, and in {@code finally} checks
 *       {@code prev == 2 && state.compareAndSet(0, 1)} to append at most ONE tail wakeup behind
 *       concurrently-enqueued work.</li>
 * </ul>
 */
public final class LosslessWakeupCoalescer {
    public static final int IDLE = 0;
    public static final int QUEUED = 1;
    public static final int DIRTY = 2;

    private final AtomicInteger state = new AtomicInteger(IDLE);

    /**
     * Signals that a producer has published work to the target queue.
     *
     * @return {@code true} iff the caller transitioned {@code IDLE -> QUEUED} and MUST enqueue a wakeup
     */
    public boolean onProduce() {
        while (true) {
            int s = state.get();
            if (s == IDLE) {
                if (state.compareAndSet(IDLE, QUEUED)) {
                    return true;
                }
            } else if (s == QUEUED) {
                if (state.compareAndSet(QUEUED, DIRTY)) {
                    return false;
                }
            } else {
                return false;
            }
        }
    }

    /**
     * Executes inside the wakeup task on the actor/consumer thread.
     * Always re-enqueues a tail wakeup inside {@code finally} if producers arrived while {@code QUEUED}.
     */
    public void onConsume(Runnable work, Runnable reEnqueueTail) {
        int prev = state.getAndSet(IDLE);
        try {
            work.run();
        } finally {
            if (prev == DIRTY && state.compareAndSet(IDLE, QUEUED)) {
                reEnqueueTail.run();
            }
        }
    }

    public int getState() {
        return state.get();
    }

    public void reset() {
        state.set(IDLE);
    }
}
