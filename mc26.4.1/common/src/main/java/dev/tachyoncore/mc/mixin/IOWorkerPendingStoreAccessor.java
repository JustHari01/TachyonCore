package dev.tachyoncore.mc.mixin;

import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accessor for package-private {@code IOWorker$PendingStore} fields (MC 1.21.11).
 */
@Mixin(targets = "net.minecraft.world.level.chunk.storage.IOWorker$PendingStore")
public interface IOWorkerPendingStoreAccessor {
    @Accessor("data")
    CompoundTag tachyon$getData();

    @Accessor("result")
    CompletableFuture<Void> tachyon$getResult();
}
