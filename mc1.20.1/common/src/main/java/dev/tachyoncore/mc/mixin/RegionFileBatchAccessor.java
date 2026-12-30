package dev.tachyoncore.mc.mixin;

import java.io.IOException;
import java.nio.ByteBuffer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accessor/Invoker for {@link RegionFile} batch pre-compressed writes (MC 1.20.1; no RegionStorageInfo).
 */
@Mixin(RegionFile.class)
public interface RegionFileBatchAccessor {
    @Accessor("version")
    RegionFileVersion tachyon$getVersion();

    @Invoker("write")
    void tachyon$invokeWrite(ChunkPos pos, ByteBuffer data) throws IOException;
}
