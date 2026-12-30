package dev.tachyoncore.mc.mixin;

import net.minecraft.util.SimpleBitStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Standalone-only zero-validation {@link SimpleBitStorage#get(int)}, {@link SimpleBitStorage#getAndSet(int, int)},
 * and {@link SimpleBitStorage#set(int, int)} fast paths ({@code BL-75c}, {@code BL-81c}):
 * removes {@code org.apache.commons.lang3.Validate.inclusiveBetween} from hot bit-packed reads &amp; writes
 * (matching Lithium's {@code chunk.no_validation}). Yields cleanly to Lithium/Harium, C2ME, Moonrise, and FerriteCore.
 */
@Mixin(value = SimpleBitStorage.class, priority = 450)
public abstract class SimpleBitStorageFastMixin {
    @Shadow @Final private long[] data;
    @Shadow @Final private int bits;
    @Shadow @Final private long mask;
    @Shadow @Final private int valuesPerLong;

    @Shadow
    private int cellIndex(int index) {
        throw new AssertionError();
    }

    /**
     * @author TachyonCore
     * @reason Eliminate Validate.inclusiveBetween overhead on hot bit-packed chunk/heightmap reads.
     */
    @Overwrite
    public int get(int index) {
        int cell = this.cellIndex(index);
        long word = this.data[cell];
        return (int) ((word >>> ((index - cell * this.valuesPerLong) * this.bits)) & this.mask);
    }

    /**
     * @author TachyonCore
     * @reason Eliminate dual Validate.inclusiveBetween overhead on hot bit-packed chunk writes (BL-81c).
     */
    @Overwrite
    public int getAndSet(int index, int value) {
        int cell = this.cellIndex(index);
        long word = this.data[cell];
        int shift = (index - cell * this.valuesPerLong) * this.bits;
        int prev = (int) ((word >>> shift) & this.mask);
        this.data[cell] = (word & ~(this.mask << shift)) | (((long) value & this.mask) << shift);
        return prev;
    }

    /**
     * @author TachyonCore
     * @reason Eliminate dual Validate.inclusiveBetween overhead on hot bit-packed chunk/heightmap sets (BL-81c).
     */
    @Overwrite
    public void set(int index, int value) {
        int cell = this.cellIndex(index);
        long word = this.data[cell];
        int shift = (index - cell * this.valuesPerLong) * this.bits;
        this.data[cell] = (word & ~(this.mask << shift)) | (((long) value & this.mask) << shift);
    }
}
