package dev.tachyoncore.mc;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Duck interface on {@code HopperBlockEntity} caching the chunk section directly above the hopper
 * and the proven-empty {@code WaitFreeLongObjectTable.putVersion} for 0.5 ns uncovered-hopper checks.
 */
public interface TachyonHopperCacheAccess {
    Level tachyon$getCachedLevel();
    void tachyon$setCachedLevel(Level level);
    LevelChunkSection tachyon$getAboveSection();
    void tachyon$setAboveSection(LevelChunkSection section);
    Object tachyon$getCachedSectionsMap();
    void tachyon$setCachedSectionsMap(Object map);
    long tachyon$getCachedEmptyPutVersion();
    void tachyon$setCachedEmptyPutVersion(long version);
}
