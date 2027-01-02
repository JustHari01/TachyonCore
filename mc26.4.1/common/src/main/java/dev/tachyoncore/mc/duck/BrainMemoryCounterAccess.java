package dev.tachyoncore.mc.duck;

/**
 * Duck interface implemented by {@code Brain} via {@code BrainFastTaskMixin} to expose a
 * monotonic modification counter for memory registration/presence state transitions.
 */
public interface BrainMemoryCounterAccess {
    long tachyon$getMemoryModCount();
}
