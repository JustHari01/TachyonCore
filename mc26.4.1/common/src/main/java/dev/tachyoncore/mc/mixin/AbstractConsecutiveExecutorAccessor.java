package dev.tachyoncore.mc.mixin;

import java.util.concurrent.Executor;
import net.minecraft.util.thread.AbstractConsecutiveExecutor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Rebinds {@code ThreadedLevelLightEngine}'s {@code ConsecutiveExecutor} to a dedicated
 * single-thread {@code Tachyon-Light-Worker} so lighting never queues behind 100% busy worldgen workers (TRIZ #4).
 */
@Mixin(AbstractConsecutiveExecutor.class)
public interface AbstractConsecutiveExecutorAccessor {
    @Accessor("executor")
    @Mutable
    void tachyon$setExecutor(Executor executor);
}
