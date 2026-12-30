package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonGoalMaskAccess;
import java.util.EnumSet;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Caches a 4-bit integer bitmask of Goal.Flag values on WrappedGoal so GoalSelector
 * avoids allocating EnumSet$EnumSetIterator objects ~96,000 times per tick.
 */
@Mixin(WrappedGoal.class)
public abstract class WrappedGoalMixin implements TachyonGoalMaskAccess {
    @Shadow
    public abstract EnumSet<Goal.Flag> getFlags();

    @Unique
    private int tachyon$flagMask = -1;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$cacheInitialFlags(int priority, Goal goal, CallbackInfo ci) {
        this.tachyon$flagMask = tachyon$computeMask(this.getFlags());
    }

    @Inject(method = "setFlags", at = @At("RETURN"))
    private void tachyon$refreshFlags(EnumSet<Goal.Flag> flags, CallbackInfo ci) {
        this.tachyon$flagMask = tachyon$computeMask(flags);
    }

    @Override
    public int tachyon$getFlagMask() {
        int cached = this.tachyon$flagMask;
        if (cached >= 0) {
            return cached;
        }
        int computed = tachyon$computeMask(this.getFlags());
        this.tachyon$flagMask = computed;
        return computed;
    }

    @Unique
    private static int tachyon$computeMask(EnumSet<Goal.Flag> flags) {
        if (flags == null || flags.isEmpty()) {
            return 0;
        }
        int mask = 0;
        if (flags.contains(Goal.Flag.MOVE)) mask |= 1;
        if (flags.contains(Goal.Flag.LOOK)) mask |= 2;
        if (flags.contains(Goal.Flag.JUMP)) mask |= 4;
        if (flags.contains(Goal.Flag.TARGET)) mask |= 8;
        return mask;
    }
}
