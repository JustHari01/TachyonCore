package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonNavRegionAccess;
import dev.tachyoncore.mc.TachyonSectionFluidAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Zero-CallbackInfo direct {@code LevelChunkSection.hasOnlyAir()} / dry-fluid {@code getBlockState}
 * and {@code getFluidState} plus {@link TachyonNavRegionAccess} bridge on {@link PathNavigationRegion}
 * (MC 1.21.1; {@code BL-79c}; active in Standalone and NeoForge {@code +Lithium} where Lithium's
 * {@code ai.pathing} is disabled; yielded automatically when Fabric Lithium or Harium enables
 * {@code ai.pathing}).
 */
@Mixin(value = PathNavigationRegion.class, priority = 900)
public abstract class PathNavigationRegionFastMixin implements TachyonNavRegionAccess {
    @Shadow @Final protected int centerX;
    @Shadow @Final protected int centerZ;
    @Shadow @Final protected ChunkAccess[][] chunks;
    @Shadow @Final protected Level level;

    @Shadow public abstract int getMinBuildHeight();
    @Shadow public abstract int getHeight();

    @Override
    public int tachyon$getCenterX() {
        return this.centerX;
    }

    @Override
    public int tachyon$getCenterZ() {
        return this.centerZ;
    }

    @Override
    public ChunkAccess[][] tachyon$getChunks() {
        return this.chunks;
    }

    @Override
    public Level tachyon$getLevel() {
        return this.level;
    }

    /**
     * @author TachyonCore
     * @reason Zero-CallbackInfo direct section lookup for pathfinding ({@code BL-79c}, {@code BL-80a}; yielded when Lithium/Harium ai.pathing, VS2, Moonrise, or IP is active).
     */
    @Overwrite
    public BlockState getBlockState(BlockPos pos) {
        int y = pos.getY();
        int minY = this.getMinBuildHeight();
        if (y < minY || y >= minY + this.getHeight()) {
            return Blocks.AIR.defaultBlockState();
        }
        int ix = (pos.getX() >> 4) - this.centerX;
        ChunkAccess[][] grid = this.chunks;
        if (ix < 0 || ix >= grid.length) {
            return Blocks.VOID_AIR.defaultBlockState();
        }
        ChunkAccess[] col = grid[ix];
        int iz = (pos.getZ() >> 4) - this.centerZ;
        if (iz < 0 || iz >= col.length) {
            return Blocks.VOID_AIR.defaultBlockState();
        }
        ChunkAccess chunk = col[iz];
        if (chunk == null) {
            return Blocks.VOID_AIR.defaultBlockState();
        }
        if (chunk.getClass() == LevelChunk.class && (this.level == null || !this.level.isDebug())) {
            LevelChunk lc = (LevelChunk) chunk;
            int sIdx = lc.getSectionIndex(y);
            LevelChunkSection[] secs = lc.getSections();
            LevelChunkSection sec = (sIdx >= 0 && sIdx < secs.length) ? secs[sIdx] : null;
            return (sec == null || sec.hasOnlyAir())
                ? Blocks.AIR.defaultBlockState()
                : sec.getBlockState(pos.getX() & 15, y & 15, pos.getZ() & 15);
        }
        return chunk.getBlockState(pos);
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation dry-section short-circuit for pathfinding fluid queries ({@code BL-79c}, {@code BL-80a}; yielded when Lithium/Harium ai.pathing, VS2, Moonrise, or IP is active).
     */
    @Overwrite
    public FluidState getFluidState(BlockPos pos) {
        int y = pos.getY();
        int minY = this.getMinBuildHeight();
        if (y < minY || y >= minY + this.getHeight()) {
            return Fluids.EMPTY.defaultFluidState();
        }
        int ix = (pos.getX() >> 4) - this.centerX;
        ChunkAccess[][] grid = this.chunks;
        if (ix < 0 || ix >= grid.length) {
            return Fluids.EMPTY.defaultFluidState();
        }
        ChunkAccess[] col = grid[ix];
        int iz = (pos.getZ() >> 4) - this.centerZ;
        if (iz < 0 || iz >= col.length) {
            return Fluids.EMPTY.defaultFluidState();
        }
        ChunkAccess chunk = col[iz];
        if (chunk == null) {
            return Fluids.EMPTY.defaultFluidState();
        }
        if (chunk.getClass() == LevelChunk.class && (this.level == null || !this.level.isDebug())) {
            LevelChunk lc = (LevelChunk) chunk;
            int sIdx = lc.getSectionIndex(y);
            LevelChunkSection[] secs = lc.getSections();
            LevelChunkSection sec = (sIdx >= 0 && sIdx < secs.length) ? secs[sIdx] : null;
            if (sec == null || sec.hasOnlyAir()
                || (sec instanceof TachyonSectionFluidAccess fa && fa.tachyon$isFluidEmpty())) {
                return Fluids.EMPTY.defaultFluidState();
            }
            return sec.getBlockState(pos.getX() & 15, y & 15, pos.getZ() & 15).getFluidState();
        }
        return chunk.getFluidState(pos);
    }
}
