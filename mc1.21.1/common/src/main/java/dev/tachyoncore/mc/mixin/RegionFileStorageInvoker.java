package dev.tachyoncore.mc.mixin;

import java.io.IOException;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Invoker for {@link RegionFileStorage#getRegionFile(ChunkPos)} (separate from
 * {@link RegionFileStorageAccessor} so {@code bench/correctness/check.py} minimal stubs remain intact).
 */
@Mixin(RegionFileStorage.class)
public interface RegionFileStorageInvoker {
    @Invoker("getRegionFile")
    RegionFile tachyon$invokeGetRegionFile(ChunkPos pos) throws IOException;
}
