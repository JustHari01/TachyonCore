package dev.tachyoncore.mc;

import dev.tachyoncore.engine.spatial.PlayerSpatialIndex;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntitySectionStorage;

public interface TachyonLevelSpatialAccess {
    PlayerSpatialIndex.Snapshot tachyon$getPlayerSpatialSnapshot();

    EntitySectionStorage<Entity> tachyon$getEntitySectionStorage();
}
