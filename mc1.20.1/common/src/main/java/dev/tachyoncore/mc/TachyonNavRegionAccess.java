package dev.tachyoncore.mc;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;

public interface TachyonNavRegionAccess {
    int tachyon$getCenterX();
    int tachyon$getCenterZ();
    ChunkAccess[][] tachyon$getChunks();
    Level tachyon$getLevel();
}
