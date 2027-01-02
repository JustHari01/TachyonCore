package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.mc.TachyonConcurrentLong2ObjectMap;
import dev.tachyoncore.mc.TachyonSectionStorageColumnAccess;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Optional;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SectionStorage.class, priority = 1500)
public abstract class SectionStorageMixin<R> implements TachyonSectionStorageColumnAccess {
    @Shadow
    @Final
    @Mutable
    private Long2ObjectMap<Optional<R>> storage;

    @Shadow
    @Final
    protected LevelHeightAccessor levelHeightAccessor;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$synchronizePoiSectionMap(CallbackInfo ci) {
        if (this.storage == null) {
            return;
        }
        if (this.storage.getClass() == Long2ObjectOpenHashMap.class
            && !EcosystemCompatController.get().getMatrix().isLithiumOrHariumPresent()) {
            this.storage = new TachyonConcurrentLong2ObjectMap<>(32, true);
        } else {
            this.storage = Long2ObjectMaps.synchronize(this.storage);
        }
    }

    @Override
    public TachyonConcurrentLong2ObjectMap.SectionColumnState tachyon$getPoiColumnState(long chunkPosLong) {
        if (this.storage instanceof TachyonConcurrentLong2ObjectMap<?> fastMap) {
            return fastMap.getSectionColumnState(chunkPosLong);
        }
        return null;
    }

    @Override
    public int tachyon$getMinPoiSectionInclusive() {
        return this.levelHeightAccessor.getMinSectionY();
    }

    @Override
    public int tachyon$getMaxPoiSectionExclusive() {
        return this.levelHeightAccessor.getMaxSectionY() + 1;
    }
}
