package dev.tachyoncore.mc.mixin;

import java.util.concurrent.Executor;
import net.minecraft.util.thread.ProcessorMailbox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * TRIZ #4: Exposes {@code ProcessorMailbox.dispatcher} so {@code ThreadedLevelLightEngine}'s
 * serial {@code taskMailbox} binds to a dedicated single-thread daemon executor instead of
 * competing with parallel worldgen tasks on {@code Util.backgroundExecutor()}.
 */
@Mixin(ProcessorMailbox.class)
public interface ProcessorMailboxAccessor {
    @Accessor("dispatcher")
    @Mutable
    void tachyon$setDispatcher(Executor executor);
}
