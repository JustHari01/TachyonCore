package dev.tachyoncore.mc.mixin;

import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Diagnostic only: bind exactly the owner-thread native enqueue, not its public blocking wrapper. */
@Mixin(ServerChunkCache.class)
public interface FullFutureProbeAccessor {
    @Invoker("getChunkFutureMainThread")
    CompletableFuture<ChunkResult<ChunkAccess>> tachyon$enqueueNativeFullFuture(
        int x,int z,ChunkStatus status,boolean create);
}
