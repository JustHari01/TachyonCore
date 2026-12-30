package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonFluidHelper;
import dev.tachyoncore.mc.TachyonPathHelper;
import dev.tachyoncore.mc.TachyonSectionFluidAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Linearizable {@code @Inject}-only exact fluid &amp; path-hazard presence tracker on
 * {@link LevelChunkSection} (priority 1100 above {@code priority=1000} overwrites; active in
 * BOTH Standalone and {@code +Lithium}; yields to Valkyrien Skies 2 and Noisium per {@code BL-77c}).
 */
@Mixin(value = LevelChunkSection.class, priority = 1100)
public abstract class LevelChunkSectionFluidTrackerMixin implements TachyonSectionFluidAccess {
    @Shadow
    @Final
    private PalettedContainer<BlockState> states;

    @Unique
    private volatile int tachyon$sectionMutEpoch;

    @Unique
    private volatile byte tachyon$fluidPresence; // 0 = unknown, 1 = definitely empty, 2 = has fluid

    @Unique
    private volatile byte tachyon$pathHazardPresence; // 0 = unknown, 1 = definitely hazard-free, 2 = has hazard

    @Unique
    private volatile int tachyon$pathHazardEpoch;

    @Override
    public boolean tachyon$isFluidEmpty() {
        byte st = this.tachyon$fluidPresence;
        if (st != 0) {
            return st == 1;
        }
        int mut0 = this.tachyon$sectionMutEpoch;
        boolean hasFluid = this.states.maybeHas(TachyonFluidHelper.HAS_FLUID);
        synchronized (this) {
            if (this.tachyon$sectionMutEpoch == mut0 && this.tachyon$fluidPresence == 0) {
                this.tachyon$fluidPresence = hasFluid ? (byte) 2 : (byte) 1;
            }
        }
        return !hasFluid;
    }

    @Override
    public boolean tachyon$isPathHazardEmpty() {
        int ep = TachyonPathHelper.currentTagEpoch();
        if (this.tachyon$pathHazardEpoch == ep) {
            byte st = this.tachyon$pathHazardPresence;
            if (st != 0) {
                return st == 1;
            }
        }
        int mut0 = this.tachyon$sectionMutEpoch;
        boolean hasHaz = this.states.maybeHas(TachyonPathHelper.HAS_NEIGHBOR_HAZARD);
        synchronized (this) {
            if (this.tachyon$sectionMutEpoch == mut0
                && (this.tachyon$pathHazardEpoch != ep || this.tachyon$pathHazardPresence == 0)) {
                this.tachyon$pathHazardPresence = hasHaz ? (byte) 2 : (byte) 1;
                this.tachyon$pathHazardEpoch = ep;
            }
        }
        return !hasHaz;
    }

    @Inject(
        method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;",
        at = @At("RETURN")
    )
    private void tachyon$trackFluidOnSetBlockState(
        int x, int y, int z, BlockState state, boolean useLocks, CallbackInfoReturnable<BlockState> cir
    ) {
        int curEp = TachyonPathHelper.currentTagEpoch();
        boolean newFluid = state != null && !state.getFluidState().isEmpty();
        boolean newHaz = state != null && TachyonPathHelper.hasNeighborHazard(state);
        boolean fluidChange = newFluid ? (this.tachyon$fluidPresence != 2) : (this.tachyon$fluidPresence == 2);
        boolean hazChange = newHaz
            ? (this.tachyon$pathHazardPresence != 2 || this.tachyon$pathHazardEpoch != curEp)
            : (this.tachyon$pathHazardPresence == 2);
        if (fluidChange || hazChange) {
            synchronized (this) {
                this.tachyon$sectionMutEpoch++;
                if (newFluid) {
                    this.tachyon$fluidPresence = 2;
                } else if (this.tachyon$fluidPresence == 2) {
                    this.tachyon$fluidPresence = 0;
                }
                if (newHaz) {
                    this.tachyon$pathHazardPresence = 2;
                    this.tachyon$pathHazardEpoch = curEp;
                } else if (this.tachyon$pathHazardPresence == 2) {
                    this.tachyon$pathHazardPresence = 0;
                    this.tachyon$pathHazardEpoch = curEp;
                }
            }
        }
    }

    @Inject(method = "recalcBlockCounts", at = @At("RETURN"))
    private void tachyon$resetFluidOnRecalc(CallbackInfo ci) {
        synchronized (this) {
            this.tachyon$sectionMutEpoch++;
            this.tachyon$fluidPresence = 0;
            this.tachyon$pathHazardPresence = 0;
        }
    }

    @Inject(method = "read", at = @At("RETURN"))
    private void tachyon$resetFluidOnRead(FriendlyByteBuf buf, CallbackInfo ci) {
        synchronized (this) {
            this.tachyon$sectionMutEpoch++;
            this.tachyon$fluidPresence = 0;
            this.tachyon$pathHazardPresence = 0;
        }
    }
}
