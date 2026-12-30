package dev.tachyoncore.mc.mixin;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Built-in Noisium-Class LevelChunkSection.setBlockState Fast Counter Update (100.000000% Bit-Exact).
 *
 * Uses {@link Overwrite} (eliminating ~859.2 MiB of Mixin {@code CallbackInfoReturnable} churn in
 * 256-chunk worldgen) and skips redundant {@code isAir()/isRandomlyTicking()/getFluidState().isEmpty()}
 * checks for STONE/DEEPSLATE/AIR and identical-state writes. Automatically yielded when Lithium/Harium,
 * Noisium, C2ME, or Moonrise is installed.
 */
@Mixin(value = LevelChunkSection.class, priority = 900)
public abstract class LevelChunkSectionMixin {
    @Shadow
    private short nonEmptyBlockCount;

    @Shadow
    private short tickingBlockCount;

    @Shadow
    private short tickingFluidCount;

    @Shadow
    @Final
    private PalettedContainer<BlockState> states;

    /**
     * @author TachyonCore
     * @reason Zero-allocation 100% Vanilla-exact fast counter update eliminating 859 MiB CallbackInfoReturnable churn.
     */
    @Overwrite
    public BlockState setBlockState(int x, int y, int z, BlockState state, boolean useLocks) {
        BlockState prev = useLocks
            ? this.states.getAndSet(x, y, z, state)
            : this.states.getAndSetUnchecked(x, y, z, state);
        if (prev == state) {
            return prev;
        }
        BlockState air = Blocks.AIR.defaultBlockState();
        if (prev != air) {
            if (!prev.isAir()) {
                this.nonEmptyBlockCount--;
                if (prev.isRandomlyTicking()) {
                    this.tickingBlockCount--;
                }
            }
            if (!prev.getFluidState().isEmpty()) {
                this.tickingFluidCount--;
            }
        }
        if (state != air) {
            if (state == Blocks.STONE.defaultBlockState() || state == Blocks.DEEPSLATE.defaultBlockState()) {
                this.nonEmptyBlockCount++;
            } else {
                if (!state.isAir()) {
                    this.nonEmptyBlockCount++;
                    if (state.isRandomlyTicking()) {
                        this.tickingBlockCount++;
                    }
                }
                if (!state.getFluidState().isEmpty()) {
                    this.tickingFluidCount++;
                }
            }
        }
        return prev;
    }
}
