package dev.tachyoncore.mc;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * Duck interface on {@code PathNavigationRegion} exposing direct chunk-array access
 * for zero-allocation pathfinder collision &amp; neighbor sweeps ({@code BL-73}).
 */
public interface TachyonNavRegionAccess {
    int tachyon$getCenterX();
    int tachyon$getCenterZ();
    ChunkAccess[][] tachyon$getChunks();
    Level tachyon$getLevel();
}
