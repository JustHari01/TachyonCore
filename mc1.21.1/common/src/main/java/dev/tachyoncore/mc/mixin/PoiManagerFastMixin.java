package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonConcurrentLong2ObjectMap;
import dev.tachyoncore.mc.TachyonSectionStorageColumnAccess;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Standalone 64-bit Column-Bitmask {@link PoiManager#getInChunk} Fast Path ({@code BL-74b}):
 * eliminates {@code IntStream.range().boxed()} + 24× {@code SectionPos} + 24× {@code SectionStorage.getOrLoad}
 * probes per chunk on loaded columns, returning {@link Stream#empty()} in O(1) when zero POI sections
 * are present while visiting non-empty sections in exact ascending Y order. Yields cleanly to Lithium/Harium.
 */
@Mixin(value = PoiManager.class, priority = 900)
public abstract class PoiManagerFastMixin {
    @Inject(method = "getInChunk", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastGetInChunk(
        Predicate<Holder<PoiType>> typePredicate,
        ChunkPos chunkPos,
        PoiManager.Occupancy occupancy,
        CallbackInfoReturnable<Stream<PoiRecord>> cir
    ) {
        TachyonSectionStorageColumnAccess access = (TachyonSectionStorageColumnAccess) this;
        int minSec = access.tachyon$getMinPoiSectionInclusive();
        int maxSecExcl = access.tachyon$getMaxPoiSectionExclusive();
        int count = maxSecExcl - minSec;
        if (minSec < -32 || maxSecExcl > 32 || count <= 0) {
            return;
        }
        TachyonConcurrentLong2ObjectMap.SectionColumnState col = access.tachyon$getPoiColumnState(chunkPos.toLong());
        if (col == null || col.outOfBitRange) {
            return;
        }
        long rangeMask = (count == 64) ? -1L : (((1L << count) - 1L) << (minSec + 32));
        if ((col.loadedMask & rangeMask) != rangeMask) {
            return;
        }
        long present = col.presentMask & rangeMask;
        if (present == 0L) {
            cir.setReturnValue(Stream.empty());
            return;
        }
        SectionStorageInvoker inv = (SectionStorageInvoker) this;
        Predicate<? super PoiRecord> occTest = occupancy.getTest();
        int cx = chunkPos.x;
        int cz = chunkPos.z;
        ArrayList<PoiRecord> out = null;
        while (present != 0L) {
            int bit = Long.numberOfTrailingZeros(present);
            present &= present - 1L;
            int sy = bit - 32;
            Optional<?> opt = inv.tachyon$invokeGetOrLoad(SectionPos.asLong(cx, sy, cz));
            if (opt != null && opt.isPresent() && opt.get() instanceof PoiSection sec) {
                Map<Holder<PoiType>, Set<PoiRecord>> byType = ((PoiSectionAccessor) sec).tachyon$getByType();
                if (!byType.isEmpty()) {
                    for (Map.Entry<Holder<PoiType>, Set<PoiRecord>> entry : byType.entrySet()) {
                        if (typePredicate.test(entry.getKey())) {
                            for (PoiRecord rec : entry.getValue()) {
                                if (occTest.test(rec)) {
                                    if (out == null) {
                                        out = new ArrayList<>(4);
                                    }
                                    out.add(rec);
                                }
                            }
                        }
                    }
                }
            }
        }
        cir.setReturnValue(out == null ? Stream.empty() : out.stream());
    }
}
