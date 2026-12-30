package dev.tachyoncore.mc;

/**
 * Duck interface on {@code SectionStorage} exposing 64-bit column loaded/present section bitmasks
 * and vertical section bounds for O(1) empty-column POI query skips ({@code BL-74b}).
 */
public interface TachyonSectionStorageColumnAccess {
    TachyonConcurrentLong2ObjectMap.SectionColumnState tachyon$getPoiColumnState(long chunkPosLong);
    int tachyon$getMinPoiSectionInclusive();
    int tachyon$getMaxPoiSectionExclusive();
}
