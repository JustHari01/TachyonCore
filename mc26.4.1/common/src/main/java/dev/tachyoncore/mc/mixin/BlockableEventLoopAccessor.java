package dev.tachyoncore.mc.mixin;

import java.util.Queue;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(BlockableEventLoop.class)
public interface BlockableEventLoopAccessor<R extends Runnable> {
    @Accessor("pendingRunnables")
    Queue<R> tachyon$getPendingRunnables();

    @Invoker("doRunTask")
    void tachyon$doRunTask(R task);

    @Invoker("pollTask")
    boolean tachyon$pollTask();
}
