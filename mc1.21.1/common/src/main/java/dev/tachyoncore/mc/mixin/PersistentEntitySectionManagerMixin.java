package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonConcurrentLong2ObjectMap;
import dev.tachyoncore.mc.TachyonEntitySectionStorageAccess;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.entity.Visibility;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces {@code PersistentEntitySectionManager.chunkVisibility} and propagates it into
 * {@code EntitySectionStorage.intialSectionVisibility} ({@code BL-62a}) so mid-wave
 * {@code tachyon$pollQueueOnlyTask()} chunk-status updates never race worker
 * {@code EntitySectionStorage.getOrCreateSection()} lookups.
 */
@Mixin(value = PersistentEntitySectionManager.class, priority = 1500)
public abstract class PersistentEntitySectionManagerMixin<T extends EntityAccess> {
    @Shadow
    @Final
    @Mutable
    private Long2ObjectMap<Visibility> chunkVisibility;

    @Shadow
    @Final
    EntitySectionStorage<T> sectionStorage;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$upgradeConcurrentChunkVisibility(CallbackInfo ci) {
        // BL-64a: Fail-fast BEFORE mutating chunkVisibility if EntitySectionStorageMixin was yielded
        if (!((Object) this.sectionStorage instanceof TachyonEntitySectionStorageAccess access)) {
            return;
        }
        Long2ObjectMap<Visibility> cur = this.chunkVisibility;
        if (cur == null) {
            return;
        }
        Long2ObjectMap<Visibility> safe;
        if (cur.getClass() == Long2ObjectOpenHashMap.class) {
            TachyonConcurrentLong2ObjectMap<Visibility> concurrent = new TachyonConcurrentLong2ObjectMap<>();
            concurrent.defaultReturnValue(cur.defaultReturnValue());
            if (!cur.isEmpty()) {
                concurrent.putAll(cur);
            }
            safe = concurrent;
        } else {
            safe = Long2ObjectMaps.synchronize(cur);
        }
        this.chunkVisibility = safe;
        access.tachyon$setInitialSectionVisibility(safe);
    }
}
