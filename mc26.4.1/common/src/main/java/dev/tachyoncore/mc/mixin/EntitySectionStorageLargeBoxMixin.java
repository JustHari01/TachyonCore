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
