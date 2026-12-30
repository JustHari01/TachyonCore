package dev.tachyoncore.mc;

/**
 * Exposes a precomputed 4-bit Goal.Flag bitmask on WrappedGoal so GoalSelector avoids
 * allocating EnumSet$EnumSetIterator objects on every mob AI tick.
 */
public interface TachyonGoalMaskAccess {
    int tachyon$getFlagMask();
}
