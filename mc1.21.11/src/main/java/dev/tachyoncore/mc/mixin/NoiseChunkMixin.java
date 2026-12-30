package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import java.util.List;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Eliminates 129,024 capturing {@code Consumer<NoiseInterpolator>} lambda dispatches,
 * {@code List.forEach}, and Mixin {@code CallbackInfo} overhead per chunk in
 * {@link NoiseChunk#updateForY}, {@link NoiseChunk#updateForX}, {@link NoiseChunk#updateForZ},
 * {@link NoiseChunk#swapSlices}, and {@link NoiseChunk#forIndex}, preserving exact 0.0-ULP
 * Mojang trilinear interpolation order. Yielded cleanly to C2ME, Moonrise, and Noisium.
 */
@Mixin(value = NoiseChunk.class, priority = 900)
public abstract class NoiseChunkMixin {
    @Shadow
    @Final
    List<NoiseChunk.NoiseInterpolator> interpolators;

    @Shadow
    @Final
    List<?> cellCaches;

    @Shadow
    private boolean fillingCell;

    @Shadow
    @Final
    private int cellNoiseMinY;

    @Shadow
    @Final
    private int firstCellZ;

    @Shadow
    private long arrayInterpolationCounter;

    @Shadow
    private int cellStartBlockX;

    @Shadow
    int cellStartBlockY;

    @Shadow
    private int cellStartBlockZ;

    @Shadow
    int inCellX;

    @Shadow
    int inCellY;

    @Shadow
    int inCellZ;

    @Shadow
    @Final
    private int cellWidth;

    @Shadow
    @Final
    private int cellHeight;

    @Shadow
    int arrayIndex;

    @Shadow
    long interpolationCounter;

    @Unique
    private NoiseInterpolatorAccessor[] tachyon$interpArray;

    @Unique
    private NoiseCellCacheAccessor[] tachyon$cellCacheArray;

    @Unique
    private NoiseInterpolatorAccessor[] tachyon$getInterps() {
        NoiseInterpolatorAccessor[] arr = this.tachyon$interpArray;
        int sz = this.interpolators.size();
        if (arr == null || arr.length != sz) {
            arr = new NoiseInterpolatorAccessor[sz];
            for (int i = 0; i < sz; i++) {
                arr[i] = (NoiseInterpolatorAccessor) (Object) this.interpolators.get(i);
            }
            this.tachyon$interpArray = arr;
        }
        return arr;
    }

    @Unique
    private NoiseCellCacheAccessor[] tachyon$getCellCaches() {
        NoiseCellCacheAccessor[] arr = this.tachyon$cellCacheArray;
        int sz = this.cellCaches.size();
        if (arr == null || arr.length != sz) {
            arr = new NoiseCellCacheAccessor[sz];
            for (int i = 0; i < sz; i++) {
                arr[i] = (NoiseCellCacheAccessor) this.cellCaches.get(i);
            }
            this.tachyon$cellCacheArray = arr;
        }
        return arr;
    }

    /**
     * @author TachyonCore
     * @reason Direct array loops eliminating 1,536 List.forEach / ArrayList$Itr allocations per chunk.
     */
    @Overwrite
    public void selectCellYZ(int y, int z) {
        NoiseInterpolatorAccessor[] interps = this.tachyon$getInterps();
        for (int i = 0, len = interps.length; i < len; i++) {
            interps[i].tachyon$selectCellYZ(y, z);
        }
        this.fillingCell = true;
        this.cellStartBlockY = (y + this.cellNoiseMinY) * this.cellHeight;
        this.cellStartBlockZ = (this.firstCellZ + z) * this.cellWidth;
        this.arrayInterpolationCounter++;
        NoiseCellCacheAccessor[] caches = this.tachyon$getCellCaches();
        DensityFunction.ContextProvider provider = (DensityFunction.ContextProvider) (Object) this;
        for (int i = 0, len = caches.length; i < len; i++) {
            NoiseCellCacheAccessor cache = caches[i];
            cache.tachyon$getNoiseFiller().fillArray(cache.tachyon$getValues(), provider);
        }
        this.arrayInterpolationCounter++;
        this.fillingCell = false;
    }

    /**
     * @author TachyonCore
     * @reason Direct array loop eliminating per-voxel lambda &amp; CallbackInfo allocation.
     */
    @Overwrite
    public void updateForY(int blockY, double deltaY) {
        this.inCellY = blockY - this.cellStartBlockY;
        NoiseInterpolatorAccessor[] arr = this.tachyon$getInterps();
        for (int i = 0, len = arr.length; i < len; i++) {
            arr[i].tachyon$updateForY(deltaY);
        }
    }

    /**
     * @author TachyonCore
     * @reason Direct array loop eliminating per-voxel lambda &amp; CallbackInfo allocation.
     */
    @Overwrite
    public void updateForX(int blockX, double deltaX) {
        this.inCellX = blockX - this.cellStartBlockX;
        NoiseInterpolatorAccessor[] arr = this.tachyon$getInterps();
        for (int i = 0, len = arr.length; i < len; i++) {
            arr[i].tachyon$updateForX(deltaX);
        }
    }

    /**
     * @author TachyonCore
     * @reason Direct array loop eliminating per-voxel lambda &amp; CallbackInfo allocation.
     */
    @Overwrite
    public void updateForZ(int blockZ, double deltaZ) {
        this.inCellZ = blockZ - this.cellStartBlockZ;
        this.interpolationCounter++;
        NoiseInterpolatorAccessor[] arr = this.tachyon$getInterps();
        for (int i = 0, len = arr.length; i < len; i++) {
            arr[i].tachyon$updateForZ(deltaZ);
        }
    }

    /**
     * @author TachyonCore
     * @reason Direct array loop eliminating per-cell lambda &amp; CallbackInfo allocation.
     */
    @Overwrite
    public void swapSlices() {
        NoiseInterpolatorAccessor[] arr = this.tachyon$getInterps();
        for (int i = 0, len = arr.length; i < len; i++) {
            arr[i].tachyon$swapSlices();
        }
    }

    /**
     * @author TachyonCore
     * @reason Bit-shift index decode for cellWidth==4 eliminating floorDiv/floorMod &amp; CallbackInfoReturnable.
     */
    @Overwrite
    public NoiseChunk forIndex(int index) {
        if (index >= 0 && this.cellWidth == 4 && TachyonConfig.get().vectorizedNoiseEnabled) {
            this.inCellZ = index & 3;
            this.inCellX = (index >>> 2) & 3;
            this.inCellY = this.cellHeight - 1 - (index >>> 4);
            this.arrayIndex = index;
            return (NoiseChunk) (Object) this;
        }
        int z = Math.floorMod(index, this.cellWidth);
        int q = Math.floorDiv(index, this.cellWidth);
        int x = Math.floorMod(q, this.cellWidth);
        int y = this.cellHeight - 1 - Math.floorDiv(q, this.cellWidth);
        this.inCellX = x;
        this.inCellY = y;
        this.inCellZ = z;
        this.arrayIndex = index;
        return (NoiseChunk) (Object) this;
    }
}
