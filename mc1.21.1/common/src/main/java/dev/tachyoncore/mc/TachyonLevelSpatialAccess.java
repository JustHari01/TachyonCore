package dev.tachyoncore.mc;

import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntitySectionStorage;

/**
 * Implemented by ServerLevelMixin to provide lock-free O(1) access to the tick's
 * PlayerSpatialIndex snapshot and underlying EntitySectionStorage.
 */
public interface TachyonLevelSpatialAccess {
    PlayerSpatialIndex.Snapshot tachyon$getPlayerSpatialSnapshot();

    EntitySectionStorage<Entity> tachyon$getEntitySectionStorage();
}
