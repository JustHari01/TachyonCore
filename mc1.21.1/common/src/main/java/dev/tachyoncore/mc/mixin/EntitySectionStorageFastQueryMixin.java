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
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Standalone-only zero-{@code CallbackInfo} wait-free probe ({@code <= 128} sections) +
 * zero-allocation {@code CowLongArrayIndex} snapshot binary search ({@code BL-76b}).
 * Yields cleanly to Lithium/Harium (where {@link EntitySectionStorageLargeBoxMixin} handles large boxes).
 */
@Mixin(value = EntitySectionStorage.class, priority = 900)
public abstract class EntitySectionStorageFastQueryMixin<T extends EntityAccess> {
    @Shadow
    @Final
    private Long2ObjectMap<EntitySection<T>> sections;

    @Shadow
    @Final
    private LongSortedSet sectionIds;

    /**
     * @author TachyonCore
     * @reason Zero-CallbackInfo direct wait-free probe and snapshot binary search with exact zero-crossing order.
     */
    @Overwrite
    public void forEachAccessibleNonEmptySection(AABB box, AbortableIterationConsumer<EntitySection<T>> consumer) {
        TachyonEntitySectionQueryHelper.forEachAccessibleNonEmptySection(box, consumer, this.sections, this.sectionIds);
    }
}
