package dev.tachyoncore.mc.mixin;

import java.io.IOException;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Invoker for {@link RegionFileStorage#getRegionFile(ChunkPos)} (MC 1.20.1).
 */
@Mixin(RegionFileStorage.class)
public interface RegionFileStorageInvoker {
    @Invoker("getRegionFile")
    RegionFile tachyon$invokeGetRegionFile(ChunkPos pos) throws IOException;
}
