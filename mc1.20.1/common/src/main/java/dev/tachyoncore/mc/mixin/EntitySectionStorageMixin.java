package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonConcurrentLong2ObjectMap;
import dev.tachyoncore.mc.TachyonConcurrentLongSortedSet;
import dev.tachyoncore.mc.TachyonEntitySectionStorageAccess;
import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.Visibility;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces EntitySectionStorage's backing maps with wait-free {@link TachyonConcurrentLong2ObjectMap}
 * ({@code BL-30}) and lock-free CoW {@link TachyonConcurrentLongSortedSet} ({@code BL-13}, {@code BL-29}).
 * Active in BOTH Standalone and +Lithium/+Harium modes; zero @Overwrite/@Redirect.
 */
@Mixin(EntitySectionStorage.class)
public abstract class EntitySectionStorageMixin<T extends EntityAccess> implements TachyonEntitySectionStorageAccess {
    @Shadow
    @Final
    @Mutable
    private Long2ObjectFunction<Visibility> intialSectionVisibility;

    @Shadow
    @Final
    @Mutable
    private Long2ObjectMap<EntitySection<T>> sections;

    @Shadow
    @Final
    @Mutable
    private LongSortedSet sectionIds;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$upgradeConcurrentSectionStorage(
        Class<T> entityClass,
        Long2ObjectFunction<Visibility> initialVisibility,
        CallbackInfo ci
    ) {
        this.sections = new TachyonConcurrentLong2ObjectMap<>();
        this.sectionIds = new TachyonConcurrentLongSortedSet();
    }

    @Override
    public Long2ObjectMap<?> tachyon$getRawSectionsMap() {
        return this.sections;
    }

    @Override
    public void tachyon$setInitialSectionVisibility(Long2ObjectFunction<Visibility> visibilityMap) {
        this.intialSectionVisibility = visibilityMap;
    }
}
