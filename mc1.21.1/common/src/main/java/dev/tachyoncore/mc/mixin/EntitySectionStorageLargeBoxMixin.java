package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonEntitySectionQueryHelper;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Cooperative {@code +Lithium}/{@code +Harium} large-box fallback ({@code BL-76b}):
 * fires ONLY when Lithium's {@code entity.fast_retrieval} ({@code dx < 4 && dz < 4}) aborts
 * and falls through to Vanilla's {@code SectionPos.asLong} / {@code sectionIds.subSet} loop
 * (e.g., 32x32 Villager sensors and 70x70 Zombie target scans), executing zero-allocation wait-free
 * probes and {@code CowLongArrayIndex} binary search with zero overhead on small boxes.
 */
@Mixin(value = EntitySectionStorage.class, priority = 1100)
public abstract class EntitySectionStorageLargeBoxMixin<T extends EntityAccess> {
    @Shadow
    @Final
    private Long2ObjectMap<EntitySection<T>> sections;

    @Shadow
    @Final
    private LongSortedSet sectionIds;

    @Inject(
        method = "forEachAccessibleNonEmptySection",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/core/SectionPos;asLong(III)J", ordinal = 0),
        cancellable = true
    )
    private void tachyon$fastLargeBoxFallback(
        AABB box,
        AbortableIterationConsumer<EntitySection<T>> consumer,
        CallbackInfo ci
    ) {
        TachyonEntitySectionQueryHelper.forEachAccessibleNonEmptySection(box, consumer, this.sections, this.sectionIds);
        ci.cancel();
    }
}
