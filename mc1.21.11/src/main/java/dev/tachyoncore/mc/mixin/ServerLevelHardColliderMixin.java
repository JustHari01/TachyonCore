package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonConcurrentLong2ObjectMap;
import dev.tachyoncore.mc.TachyonEntitySectionAccess;
import dev.tachyoncore.mc.TachyonEntitySectionStorageAccess;
import dev.tachyoncore.mc.TachyonLevelSpatialAccess;
import java.util.Collections;
import java.util.List;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.happyghast.HappyGhast;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;

/**
 * TRIZ #2 (Standalone-only, yielded to Lithium/Harium, Moonrise, &amp; Valkyrien Skies 2):
 * O(1) zero-allocation {@code EntityGetter.getEntityCollisions} fast-path when every overlapping
 * {@code EntitySection} contains ZERO immutable-class potential hard colliders (Boats, Shulkers,
 * or modded entities). Eliminates millions of redundant entity scans during Item/XP Storms &amp; mob crowds.
 */
@Mixin(value = ServerLevel.class, priority = 900)
public abstract class ServerLevelHardColliderMixin extends Level {
    private ServerLevelHardColliderMixin() {
        super(null, null, null, null, false, false, 0L, 0);
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<VoxelShape> getEntityCollisions(@Nullable Entity entity, AABB collisionBox) {
        if (collisionBox.getSize() < 1.0E-7D) {
            return Collections.emptyList();
        }
        // Only fast-path entities whose canCollideWith(other) strictly requires other.canBeCollidedWith()
        // (explicitly excludes Boats, Minecarts, Shulkers, and modded entities!).
        boolean standardCollider = (entity == null)
            || (entity.getClass() == ItemEntity.class)
            || (entity.getClass() == ExperienceOrb.class)
            || (entity instanceof LivingEntity && !(entity instanceof Shulker) && !(entity instanceof HappyGhast)
                && entity.getClass().getName().startsWith("net.minecraft."));
        if (standardCollider && ((Object) this) instanceof TachyonLevelSpatialAccess levelAccess) {
            EntitySectionStorage<Entity> storage = levelAccess.tachyon$getEntitySectionStorage();
            if (storage instanceof TachyonEntitySectionStorageAccess storageAccess
                && storageAccess.tachyon$getRawSectionsMap() instanceof TachyonConcurrentLong2ObjectMap<?> fastMap) {
                int minSx = SectionPos.posToSectionCoord(collisionBox.minX - 2.0001D);
                int minSy = SectionPos.posToSectionCoord(collisionBox.minY - 4.0001D);
                int minSz = SectionPos.posToSectionCoord(collisionBox.minZ - 2.0001D);
                int maxSx = SectionPos.posToSectionCoord(collisionBox.maxX + 2.0001D);
                int maxSy = SectionPos.posToSectionCoord(collisionBox.maxY + 0.0001D);
                int maxSz = SectionPos.posToSectionCoord(collisionBox.maxZ + 2.0001D);

                long dx = (long) maxSx - (long) minSx + 1L;
                long dy = (long) maxSy - (long) minSy + 1L;
                long dz = (long) maxSz - (long) minSz + 1L;
                if (dx > 0L && dx <= 27L && dy > 0L && dy <= 27L && dz > 0L && dz <= 27L
                    && (dx * dy * dz) <= 27L) {
                    boolean anyHardCollider = false;
                    outer:
                    for (int sx = minSx; sx <= maxSx; sx++) {
                        for (int sz = minSz; sz <= maxSz; sz++) {
                            for (int sy = minSy; sy <= maxSy; sy++) {
                                Object raw = fastMap.get(SectionPos.asLong(sx, sy, sz));
                                if (raw instanceof EntitySection<?> sec && !sec.isEmpty() && sec.getStatus().isAccessible()) {
                                    if (!(raw instanceof TachyonEntitySectionAccess acc)
                                        || acc.tachyon$getPotentialHardColliders() > 0) {
                                        anyHardCollider = true;
                                        break outer;
                                    }
                                }
                            }
                        }
                    }
                    if (!anyHardCollider) {
                        return Collections.emptyList();
                    }
                }
            }
        }
        return super.getEntityCollisions(entity, collisionBox);
    }
}
