package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonChunkPumpAccessor;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Compatibility path for loaders/plugins with a different main-thread handoff.
 * A miss always falls through, including create=false: a visible FULL chunk need not be ticking.
 */
@Mixin(value=ServerChunkCache.class,priority=450)
public abstract class WorkerChunkHeadMixin {
    @Inject(method="getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
        at=@At("HEAD"),
        cancellable=true,require=1,allow=1)
    private void tachyon$workerHead(int x,int z,ChunkStatus leastStatus,boolean create,CallbackInfoReturnable<ChunkAccess> ci) {
        if (!(Thread.currentThread() instanceof dev.tachyoncore.engine.scheduler.TachyonWorkerThread)) return;
        ChunkAccess chunk=((TachyonChunkPumpAccessor)(Object)this).tachyon$residentWorkerChunk(x,z,leastStatus);
        if (chunk!=null) ci.setReturnValue(chunk);
    }
}
