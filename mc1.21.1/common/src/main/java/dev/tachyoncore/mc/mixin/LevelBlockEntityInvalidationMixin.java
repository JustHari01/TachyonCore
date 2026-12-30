package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonSharedChunkPacketCache;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * BL-34: Invalidates cached chunk packets immediately when a BlockEntity mutates NBT
 * via {@code Level.blockEntityChanged(BlockPos)} without triggering {@code blockChanged}.
 */
@Mixin(Level.class)
public abstract class LevelBlockEntityInvalidationMixin {
    @Inject(method = "blockEntityChanged", at = @At("HEAD"))
    private void tachyon$invalidateChunkPacketOnBlockEntityChanged(BlockPos pos, CallbackInfo ci) {
        if (pos != null && ((Object) this) instanceof ServerLevel sl) {
            TachyonSharedChunkPacketCache.invalidateChunk(sl, pos.getX() >> 4, pos.getZ() >> 4);
        }
    }
}
