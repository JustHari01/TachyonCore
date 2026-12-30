package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonGoalMaskAccess;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zero-Iterator Flat-Array {@link GoalSelector} (MC 1.21.1, Standalone-only, yielded cleanly to
 * Lithium/Harium):
 *  1. Caches {@code availableGoals} in a dirty-invalidated flat {@code WrappedGoal[]} array.
 *  2. Tracks active flag locks in a 4-slot {@code WrappedGoal[4]} array synced with {@code lockedFlags}
 *     and tracks {@code disabledFlags} via a 4-bit bitmask.
 *  3. Eliminates ~6,000+ {@code ObjectLinkedOpenHashSet$SetIterator} &amp; {@code EnumMap} iterator
 *     allocations/tick in dense mob arenas while maintaining 100% Vanilla state visibility.
 */
@Mixin(GoalSelector.class)
public abstract class GoalSelectorMixin {
    @Unique
    private static final Goal.Flag[] TACHYON_FLAGS = Goal.Flag.values();

    @Unique
    private static final WrappedGoal[] TACHYON_EMPTY_GOALS = new WrappedGoal[0];

    @Shadow
    @Final
    private Map<Goal.Flag, WrappedGoal> lockedFlags;

    @Shadow
    @Final
    private Set<WrappedGoal> availableGoals;

    @Shadow
    @Final
    private Supplier<ProfilerFiller> profiler;

    @Shadow
    @Final
    private EnumSet<Goal.Flag> disabledFlags;

    @Unique
    private WrappedGoal[] tachyon$goals = TACHYON_EMPTY_GOALS;

    @Unique
    private boolean tachyon$goalsDirty = true;

    @Unique
    private final WrappedGoal[] tachyon$locked = new WrappedGoal[4];

    @Inject(method = "addGoal", at = @At("RETURN"))
    private void tachyon$onAddGoal(int priority, Goal goal, CallbackInfo ci) {
        this.tachyon$goalsDirty = true;
    }

    @Inject(method = "removeGoal", at = @At("RETURN"))
    private void tachyon$onRemoveGoal(Goal goal, CallbackInfo ci) {
        this.tachyon$goalsDirty = true;
    }

    @Inject(method = "removeAllGoals", at = @At("RETURN"))
    private void tachyon$onRemoveAllGoals(Predicate<Goal> filter, CallbackInfo ci) {
        this.tachyon$goalsDirty = true;
    }

    @Unique
    private WrappedGoal[] tachyon$getGoals() {
        WrappedGoal[] arr = this.tachyon$goals;
        int sz = this.availableGoals.size();
        if (this.tachyon$goalsDirty || arr.length != sz) {
            arr = sz == 0 ? TACHYON_EMPTY_GOALS : this.availableGoals.toArray(new WrappedGoal[sz]);
            this.tachyon$goals = arr;
            this.tachyon$goalsDirty = false;
        }
        return arr;
    }

    @Unique
    private int tachyon$disabledMask() {
        EnumSet<Goal.Flag> df = this.disabledFlags;
        if (df.isEmpty()) {
            return 0;
        }
        int mask = 0;
        if (df.contains(Goal.Flag.MOVE)) mask |= 1;
        if (df.contains(Goal.Flag.LOOK)) mask |= 2;
        if (df.contains(Goal.Flag.JUMP)) mask |= 4;
        if (df.contains(Goal.Flag.TARGET)) mask |= 8;
        return mask;
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 4-bit Goal.Flag mask check (yielded cleanly to Lithium/Harium).
     */
    @Overwrite
    private static boolean goalContainsAnyFlags(
        WrappedGoal goal,
        EnumSet<Goal.Flag> disabledFlags
    ) {
        if (disabledFlags.isEmpty()) {
            return false;
        }
        if (!TachyonConfig.get().fastGoalBitmaskEnabled) {
            for (Goal.Flag flag : goal.getFlags()) {
                if (disabledFlags.contains(flag)) {
                    return true;
                }
            }
            return false;
        }
        int gMask = ((TachyonGoalMaskAccess) goal).tachyon$getFlagMask();
        if (gMask == 0) {
            return false;
        }
        return ((gMask & 1) != 0 && disabledFlags.contains(Goal.Flag.MOVE))
            || ((gMask & 2) != 0 && disabledFlags.contains(Goal.Flag.LOOK))
            || ((gMask & 4) != 0 && disabledFlags.contains(Goal.Flag.JUMP))
            || ((gMask & 8) != 0 && disabledFlags.contains(Goal.Flag.TARGET));
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation 4-bit Goal.Flag replacement check (yielded cleanly to Lithium/Harium).
     */
    @Overwrite
    private static boolean goalCanBeReplacedForAllFlags(
        WrappedGoal goal,
        Map<Goal.Flag, WrappedGoal> lockedFlags
    ) {
        if (lockedFlags.isEmpty()) {
            return true;
        }
        if (!TachyonConfig.get().fastGoalBitmaskEnabled) {
            for (Goal.Flag flag : goal.getFlags()) {
                WrappedGoal cur = lockedFlags.get(flag);
                if (cur != null && !cur.canBeReplacedBy(goal)) {
                    return false;
                }
            }
            return true;
        }
        int gMask = ((TachyonGoalMaskAccess) goal).tachyon$getFlagMask();
        if (gMask == 0) {
            return true;
        }
        if ((gMask & 1) != 0) {
            WrappedGoal cur = lockedFlags.get(Goal.Flag.MOVE);
            if (cur != null && !cur.canBeReplacedBy(goal)) {
                return false;
            }
        }
        if ((gMask & 2) != 0) {
            WrappedGoal cur = lockedFlags.get(Goal.Flag.LOOK);
            if (cur != null && !cur.canBeReplacedBy(goal)) {
                return false;
            }
        }
        if ((gMask & 4) != 0) {
            WrappedGoal cur = lockedFlags.get(Goal.Flag.JUMP);
            if (cur != null && !cur.canBeReplacedBy(goal)) {
                return false;
            }
        }
        if ((gMask & 8) != 0) {
            WrappedGoal cur = lockedFlags.get(Goal.Flag.TARGET);
            if (cur != null && !cur.canBeReplacedBy(goal)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @author TachyonCore
     * @reason Zero-iterator flat-array tick() eliminating 5+ iterator allocations per mob selector.
     */
    @Overwrite
    public void tick() {
        ProfilerFiller prof = this.profiler.get();
        prof.push("goalCleanup");
        WrappedGoal[] goals = this.tachyon$getGoals();
        int len = goals.length;
        int disMask = this.tachyon$disabledMask();
        for (int i = 0; i < len; i++) {
            WrappedGoal g = goals[i];
            if (g.isRunning()) {
                int gm = ((TachyonGoalMaskAccess) g).tachyon$getFlagMask();
                if ((gm & disMask) != 0 || !g.canContinueToUse()) {
                    g.stop();
                }
            }
        }
        WrappedGoal[] locked = this.tachyon$locked;
        if (!this.lockedFlags.isEmpty()) {
            for (int f = 0; f < 4; f++) {
                Goal.Flag flag = TACHYON_FLAGS[f];
                WrappedGoal cur = this.lockedFlags.get(flag);
                if (cur != null && !cur.isRunning()) {
                    this.lockedFlags.remove(flag);
                    locked[f] = null;
                } else {
                    locked[f] = cur;
                }
            }
        } else {
            locked[0] = null;
            locked[1] = null;
            locked[2] = null;
            locked[3] = null;
        }
        prof.pop();

        prof.push("goalUpdate");
        // Re-fetch in case stop() mutated goals or disabledFlags
        goals = this.tachyon$getGoals();
        len = goals.length;
        disMask = this.tachyon$disabledMask();
        for (int i = 0; i < len; i++) {
            WrappedGoal g = goals[i];
            if (g.isRunning()) {
                continue;
            }
            int gm = ((TachyonGoalMaskAccess) g).tachyon$getFlagMask();
            if ((gm & disMask) != 0) {
                continue;
            }
            if (gm != 0) {
                if ((gm & 1) != 0 && locked[0] != null && !locked[0].canBeReplacedBy(g)) continue;
                if ((gm & 2) != 0 && locked[1] != null && !locked[1].canBeReplacedBy(g)) continue;
                if ((gm & 4) != 0 && locked[2] != null && !locked[2].canBeReplacedBy(g)) continue;
                if ((gm & 8) != 0 && locked[3] != null && !locked[3].canBeReplacedBy(g)) continue;
            }
            if (!g.canUse()) {
                continue;
            }
            if (gm != 0) {
                for (int f = 0; f < 4; f++) {
                    if ((gm & (1 << f)) != 0) {
                        WrappedGoal prev = locked[f];
                        if (prev != null) {
                            prev.stop();
                        }
                        locked[f] = g;
                        this.lockedFlags.put(TACHYON_FLAGS[f], g);
                    }
                }
            }
            g.start();
        }
        prof.pop();
        this.tickRunningGoals(true);
    }

    /**
     * @author TachyonCore
     * @reason Zero-iterator flat-array tickRunningGoals().
     */
    @Overwrite
    public void tickRunningGoals(boolean tickAll) {
        ProfilerFiller prof = this.profiler.get();
        prof.push("goalTick");
        WrappedGoal[] goals = this.tachyon$getGoals();
        for (int i = 0, len = goals.length; i < len; i++) {
            WrappedGoal g = goals[i];
            if (g.isRunning() && (tickAll || g.requiresUpdateEveryTick())) {
                g.tick();
            }
        }
        prof.pop();
    }
}
