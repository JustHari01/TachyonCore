package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonChunkPumpAccessor;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Experimental: inject after the pinned main-thread identity jump, at the empty stack before supplier creation.
 * A miss always falls through, including create=false: a visible FULL chunk need not be ticking.
 */
@Mixin(value=ServerChunkCache.class,priority=1100)
public abstract class WorkerChunkBranchMixin {
    @Inject(method="getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
        slice=@Slice(from=@At(value="FIELD",target="Lnet/minecraft/server/level/ServerChunkCache;mainThread:Ljava/lang/Thread;",opcode=Opcodes.GETFIELD,ordinal=0),
            to=@At(value="RETURN",ordinal=0)),
        at=@At(value="JUMP",opcode=Opcodes.IF_ACMPEQ,ordinal=0,shift=At.Shift.AFTER),
        cancellable=true,require=1,allow=1)
    private void tachyon$workerBranch(int x,int z,ChunkStatus leastStatus,boolean create,CallbackInfoReturnable<ChunkAccess> ci) {
        ChunkAccess chunk=((TachyonChunkPumpAccessor)(Object)this).tachyon$residentWorkerChunk(x,z,leastStatus);
        if (chunk!=null) ci.setReturnValue(chunk);
    }
}
