package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPaletteDataBridge;
import dev.tachyoncore.mc.TachyonPalettePackHelper;
import java.lang.invoke.MethodHandles;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.BitStorage;
import net.minecraft.util.ThreadingDetector;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PaletteResize;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.Strategy;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Zero-Corruption Lock-Free ThreadingDetector Bypass + Shared ThreadingDetector Singleton +
 * Lock-Free Zero-Bit/id0 Read Fast Path + Lazy 4-Way Direct-Mapped Palette Write Cache (MC 1.21.11).
 */
@Mixin(value = PalettedContainer.class, priority = 450)
public abstract class PalettedContainerMixin<T> {
    @Shadow
    @Final
    private Strategy<T> strategy;

    @Shadow
    @Final
    @Mutable
    private ThreadingDetector threadingDetector;

    @Shadow
    private T getAndSet(int index, T value) {
        throw new AssertionError();
    }

    @Shadow
    protected abstract T get(int index);

    @Shadow
    public abstract int onResize(int bits, T addedValue);

    @Shadow
    public abstract void read(FriendlyByteBuf buf);

    @Unique
    private static final ThreadLocal<Object> TACHYON_ACTIVE_RESIZE = new ThreadLocal<>();

    @Unique
    private static final ThreadLocal<Object> TACHYON_ACTIVE_READ = new ThreadLocal<>();

    @Unique
    private static final ThreadingDetector TACHYON_SHARED_DETECTOR = new ThreadingDetector("PalettedContainer");

    @Unique
    private byte tachyon$statesFlag;

    @Unique
    private volatile int tachyon$epoch;

    @Unique
    private int tachyon$mutationDepth;

    @Unique
    private volatile TachyonPaletteDataBridge.BoundData<T> tachyon$bound;

    @Unique
    private int tachyon$mruEpoch = -1;

    @Unique
    private Palette<T> tachyon$mruPalette;

    @Unique
    private BitStorage tachyon$mruStorage;

    @Unique
    private Object tachyon$lastWriteVal;

    @Unique
    private int tachyon$lastWriteId;

    @Unique
    private Object[] tachyon$slotVals;

    @Unique
    private int[] tachyon$slotIds;

    @Unique
    private Object tachyon$id0Val;

    @Inject(method = "<init>*", at = @At("RETURN"))
    private void tachyon$shareThreadingDetector(CallbackInfo ci) {
        this.threadingDetector = TACHYON_SHARED_DETECTOR;
        this.tachyon$statesFlag = (this.strategy != null && this.strategy.entryCount() == 4096) ? (byte) 1 : (byte) 2;
        if (!TachyonPaletteDataBridge.isAvailable()) {
            TachyonPaletteDataBridge.bootstrapFromMinecraftLookup(MethodHandles.lookup());
        }
    }

    /**
     * @author TachyonCore
     * @reason Compact C2-inlineable seqlock-guarded zero-bit/direct-array palette read path ({@code BL-74a}, {@code BL-77b}, {@code BL-79b}).
     */
    @Overwrite
    public T get(int x, int y, int z) {
        byte sf = this.tachyon$statesFlag;
        if (sf == 0) {
            sf = (this.strategy != null && this.strategy.entryCount() == 4096) ? (byte) 1 : (byte) 2;
            this.tachyon$statesFlag = sf;
        }
        int index = (sf == 1)
            ? ((((y << 4) | z) << 4) | x)
            : this.strategy.getIndex(x, y, z);
        TachyonPaletteDataBridge.BoundData<T> b = this.tachyon$bound;
        if (b == null || b.epoch != this.tachyon$epoch) {
            b = this.tachyon$bindSlow();
            if (b == null) {
                return this.get(index);
            }
        }
        return b.zeroBit ? b.id0 : b.getAt(index);
    }

    @Unique
    private synchronized TachyonPaletteDataBridge.BoundData<T> tachyon$bindSlow() {
        int ep = this.tachyon$epoch;
        if ((ep & 1) != 0) {
            return null;
        }
        TachyonPaletteDataBridge.BoundData<T> existing = this.tachyon$bound;
        if (existing != null && existing.epoch == ep) {
            return existing;
        }
        if (!TachyonPaletteDataBridge.isAvailable()) {
            TachyonPaletteDataBridge.bootstrapFromMinecraftLookup(MethodHandles.lookup());
            if (!TachyonPaletteDataBridge.isAvailable()) {
                return null;
            }
        }
        Object d = TachyonPaletteDataBridge.getData((PalettedContainer<?>) (Object) this);
        if (d == null || this.tachyon$epoch != ep) {
            return null;
        }
        TachyonPaletteDataBridge.BoundData<T> b = TachyonPaletteDataBridge.bind(d, ep);
        if (b != null && this.tachyon$epoch == ep) {
            this.tachyon$bound = b;
        }
        return b;
    }

    @Unique
    private void tachyon$clearWriteMru() {
        this.tachyon$mruEpoch = -1;
        this.tachyon$mruPalette = null;
        this.tachyon$mruStorage = null;
        this.tachyon$lastWriteVal = null;
        this.tachyon$lastWriteId = 0;
        Object[] vals = this.tachyon$slotVals;
        if (vals != null) {
            vals[0] = null;
            vals[1] = null;
            vals[2] = null;
            vals[3] = null;
        }
        this.tachyon$id0Val = null;
    }

    @Unique
    private void tachyon$clearSlotCache() {
        this.tachyon$bound = null;
        this.tachyon$clearWriteMru();
    }

    @Unique
    private synchronized void tachyon$beginMutation() {
        if (this.tachyon$mutationDepth++ == 0) {
            this.tachyon$epoch++;
        }
        this.tachyon$clearSlotCache();
    }

    @Unique
    private synchronized void tachyon$endMutation() {
        this.tachyon$clearSlotCache();
        if (--this.tachyon$mutationDepth <= 0) {
            this.tachyon$mutationDepth = 0;
            this.tachyon$epoch++;
        }
    }

    @Unique
    private boolean tachyon$bindData(Object d) {
        Palette<T> pal = TachyonPaletteDataBridge.getPalette(d);
        BitStorage stor = TachyonPaletteDataBridge.getStorage(d);
        this.tachyon$clearWriteMru();
        if (pal == null || stor == null) {
            return false;
        }
        this.tachyon$mruPalette = pal;
        this.tachyon$mruStorage = stor;
        this.tachyon$id0Val = pal.getSize() > 0 ? pal.valueFor(0) : null;
        return true;
    }

    /**
     * @author TachyonCore
     * @reason Lock-free no-op matching Lithium chunk.no_locking with zero CallbackInfo allocation.
     */
    @Overwrite
    public void acquire() {}

    /**
     * @author TachyonCore
     * @reason Lock-free no-op matching Lithium chunk.no_locking with zero CallbackInfo allocation.
     */
    @Overwrite
    public void release() {}

    @Inject(method = "onResize", at = @At("HEAD"), cancellable = true)
    private void tachyon$wrapResizeWithSeqlock(int bits, T addedValue, CallbackInfoReturnable<Integer> cir) {
        Object prev = TACHYON_ACTIVE_RESIZE.get();
        if (prev == this) {
            return;
        }
        TACHYON_ACTIVE_RESIZE.set(this);
        this.tachyon$beginMutation();
        try {
            cir.setReturnValue(this.onResize(bits, addedValue));
        } finally {
            this.tachyon$endMutation();
            if (prev == null) {
                TACHYON_ACTIVE_RESIZE.remove();
            } else {
                TACHYON_ACTIVE_RESIZE.set(prev);
            }
        }
    }

    @Inject(method = "read", at = @At("HEAD"), cancellable = true)
    private void tachyon$wrapReadWithSeqlock(FriendlyByteBuf buf, CallbackInfo ci) {
        // BL-55, BL-77b & BL-78c: try/finally guarantees epoch returns to even even on exception exit.
        Object prev = TACHYON_ACTIVE_READ.get();
        if (prev == this) {
            return;
        }
        TACHYON_ACTIVE_READ.set(this);
        this.tachyon$beginMutation();
        try {
            this.read(buf);
        } finally {
            this.tachyon$endMutation();
            if (prev == null) {
                TACHYON_ACTIVE_READ.remove();
            } else {
                TACHYON_ACTIVE_READ.set(prev);
            }
        }
        ci.cancel();
    }

    @SuppressWarnings("unchecked")
    @Inject(method = "pack", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastPack(
        Strategy<T> packStrategy,
        CallbackInfoReturnable<PalettedContainerRO.PackedData<T>> cir
    ) {
        if (!TachyonPaletteDataBridge.isAvailable()) {
            return;
        }
        PalettedContainerRO.PackedData<T> fast = TachyonPalettePackHelper.packFast(
            (PalettedContainer<T>) (Object) this,
            packStrategy
        );
        if (fast != null) {
            cir.setReturnValue(fast);
        }
    }

    @Unique
    private boolean tachyon$rebindWriteSlow() {
        int ep = this.tachyon$epoch;
        if ((ep & 1) != 0) {
            return false;
        }
        if (!TachyonPaletteDataBridge.isAvailable()) {
            TachyonPaletteDataBridge.bootstrapFromMinecraftLookup(MethodHandles.lookup());
            if (!TachyonPaletteDataBridge.isAvailable()) {
                return false;
            }
        }
        Object d = TachyonPaletteDataBridge.getData((PalettedContainer<?>) (Object) this);
        if (d == null || this.tachyon$epoch != ep || !this.tachyon$bindData(d) || this.tachyon$epoch != ep) {
            this.tachyon$clearWriteMru();
            return false;
        }
        this.tachyon$mruEpoch = ep;
        return true;
    }

    @Unique
    @SuppressWarnings("unchecked")
    private int tachyon$resolveWriteIdSlow(T value) {
        Object[] vals = this.tachyon$slotVals;
        int[] ids = this.tachyon$slotIds;
        if (vals == null || ids == null) {
            vals = new Object[4];
            ids = new int[4];
            this.tachyon$slotVals = vals;
            this.tachyon$slotIds = ids;
        }
        int slot = (System.identityHashCode(value) >>> 3) & 3;
        int id;
        if (vals[slot] == value) {
            id = ids[slot];
        } else {
            Palette<T> pal = this.tachyon$mruPalette;
            if (pal == null) {
                return -1;
            }
            int epBefore = this.tachyon$epoch;
            id = pal.idFor(value, (PaletteResize<T>) (Object) this);
            if (this.tachyon$epoch != epBefore || this.tachyon$mruStorage == null) {
                if (!this.tachyon$rebindWriteSlow()) {
                    return -1;
                }
            }
            if (id == 0 && this.tachyon$id0Val == null) {
                this.tachyon$id0Val = value;
            }
            vals[slot] = value;
            ids[slot] = id;
        }
        this.tachyon$lastWriteVal = value;
        this.tachyon$lastWriteId = id;
        return id;
    }

    /**
     * @author TachyonCore
     * @reason Compact C2-inlineable epoch-guarded 1-slot + 4-way MRU palette write path ({@code BL-81c}).
     */
    @Overwrite
    @SuppressWarnings("unchecked")
    public T getAndSetUnchecked(int x, int y, int z, T value) {
        byte sf = this.tachyon$statesFlag;
        if (sf == 0) {
            sf = (this.strategy != null && this.strategy.entryCount() == 4096) ? (byte) 1 : (byte) 2;
            this.tachyon$statesFlag = sf;
        }
        int index = (sf == 1)
            ? ((((y << 4) | z) << 4) | x)
            : this.strategy.getIndex(x, y, z);
        if (value == null) {
            return this.getAndSet(index, null);
        }
        int ep = this.tachyon$epoch;
        if ((ep & 1) != 0 || ep != this.tachyon$mruEpoch || this.tachyon$mruStorage == null) {
            if (!this.tachyon$rebindWriteSlow()) {
                return this.getAndSet(index, value);
            }
        }
        int id;
        if (value == this.tachyon$lastWriteVal) {
            id = this.tachyon$lastWriteId;
        } else {
            id = this.tachyon$resolveWriteIdSlow(value);
            if (id < 0) {
                return this.getAndSet(index, value);
            }
        }
        int prevId = this.tachyon$mruStorage.getAndSet(index, id);
        if (prevId == 0 && this.tachyon$id0Val != null) {
            return (T) this.tachyon$id0Val;
        }
        return this.tachyon$mruPalette.valueFor(prevId);
    }
}
