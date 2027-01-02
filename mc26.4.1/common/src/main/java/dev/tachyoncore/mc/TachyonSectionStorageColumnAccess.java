package dev.tachyoncore.mc;

public interface TachyonSectionStorageColumnAccess {
    TachyonConcurrentLong2ObjectMap.SectionColumnState tachyon$getPoiColumnState(long chunkPosLong);
    int tachyon$getMinPoiSectionInclusive();
    int tachyon$getMaxPoiSectionExclusive();
}
