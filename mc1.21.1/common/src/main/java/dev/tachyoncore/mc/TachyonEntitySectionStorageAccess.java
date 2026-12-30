package dev.tachyoncore.mc;

import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.world.level.entity.Visibility;

/**
 * Duck interface implemented by {@code EntitySectionStorageMixin} exposing direct access to
 * the wait-free {@code TachyonConcurrentLong2ObjectMap} backing {@code EntitySectionStorage.sections}
 * and permitting safe {@code intialSectionVisibility} publication ({@code BL-62a}).
 */
public interface TachyonEntitySectionStorageAccess {
    Long2ObjectMap<?> tachyon$getRawSectionsMap();

    void tachyon$setInitialSectionVisibility(Long2ObjectFunction<Visibility> visibilityMap);
}
