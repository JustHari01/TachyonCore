package dev.tachyoncore.mc.mixin;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Built-in Noisium-Class {@link NoiseBasedChunkGenerator#doFill} Accelerator (MC 1.21.11, 100.000000% Bit-Exact):
 *  1. Hoists invariant {@code defaultBlock}, {@code defaultBlockNoFluid}, {@code voidTerrain},
 *     and {@code debugAquifers} out of the 98,304-voxel inner loop.
 *  2. Maintains two 256-bit local register bitmasks ({@code ws0..ws3} and {@code of0..of3})
 *     across the strictly top-down Y scan so once a column locks its highest surface/ocean-floor
 *     height, all lower solid blocks skip {@code Heightmap.update} completely.
 *  3. Keeps bytecode compact (~540 bytes, 0 exception handlers) for peak HotSpot C2 inner-loop inlining ({@code BL-71}).
 */
@Mixin(value = NoiseBasedChunkGenerator.class, priority = 900)
public abstract class NoiseBasedChunkGeneratorMixin {
    @Shadow
    @Final
    private static BlockState AIR;

    @Shadow
    @Final
    private Holder<NoiseGeneratorSettings> settings;

    @Shadow
    private NoiseChunk createNoiseChunk(
        ChunkAccess chunk,
        StructureManager structureManager,
        Blender blender,
        RandomState randomState
    ) {
        throw new AssertionError();
    }

    @Shadow
    private BlockState debugPreliminarySurfaceLevel(
        NoiseChunk noiseChunk,
        int x,
        int y,
        int z,
        BlockState state
    ) {
        throw new AssertionError();
    }

    /**
     * @author TachyonCore
     * @reason Compact hoisted top-down 256-bit Heightmap short-circuit fill preserving C2 inlining (0-diff, BL-71).
     */
    @Overwrite
    private ChunkAccess doFill(
        Blender blender,
        StructureManager structureManager,
        RandomState randomState,
        ChunkAccess chunk,
        int minCellY,
        int cellCountY
    ) {
        NoiseChunk noiseChunk = chunk.getOrCreateNoiseChunk(
            c -> this.createNoiseChunk(c, structureManager, blender, randomState)
        );
        NoiseChunkAccessor ncAcc = (NoiseChunkAccessor) (Object) noiseChunk;
        Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        ChunkPos chunkPos = chunk.getPos();
        int minBlockX = chunkPos.getMinBlockX();
        int minBlockZ = chunkPos.getMinBlockZ();
        boolean voidTerrain = SharedConstants.debugVoidTerrain(chunkPos);
        boolean debugAquifers = SharedConstants.DEBUG_AQUIFERS;
        BlockState defaultBlock = this.settings.value().defaultBlock();
        boolean defaultBlockNoFluid = defaultBlock.getFluidState().isEmpty();
        BlockState air = AIR;

        Aquifer aquifer = noiseChunk.aquifer();
        noiseChunk.initializeForFirstCellX();
        BlockPos.MutableBlockPos mutablePos = null;
        int cellWidth = ncAcc.tachyon$cellWidth();
        int cellHeight = ncAcc.tachyon$cellHeight();
        int cellCountX = 16 / cellWidth;
        int cellCountZ = 16 / cellWidth;
        int sectionsCount = chunk.getSectionsCount();

        // 256-bit local register completion masks for strictly top-down (lx << 4 | lz) columns
        long of0 = 0L, of1 = 0L, of2 = 0L, of3 = 0L;
        long ws0 = 0L, ws1 = 0L, ws2 = 0L, ws3 = 0L;

        for (int cellX = 0; cellX < cellCountX; cellX++) {
            noiseChunk.advanceCellX(cellX);
            int cellBaseBlockX = minBlockX + cellX * cellWidth;

            for (int cellZ = 0; cellZ < cellCountZ; cellZ++) {
                int cellBaseBlockZ = minBlockZ + cellZ * cellWidth;
                int sectionIdx = sectionsCount - 1;
                LevelChunkSection section = chunk.getSection(sectionIdx);

                for (int cellY = cellCountY - 1; cellY >= 0; cellY--) {
                    noiseChunk.selectCellYZ(cellY, cellZ);
                    int cellBaseY = (minCellY + cellY) * cellHeight;

                    for (int inY = cellHeight - 1; inY >= 0; inY--) {
                        int y = cellBaseY + inY;
                        int localY = y & 15;
                        int targetSectionIdx = chunk.getSectionIndex(y);
                        if (sectionIdx != targetSectionIdx) {
                            sectionIdx = targetSectionIdx;
                            section = chunk.getSection(targetSectionIdx);
                        }
                        noiseChunk.updateForY(y, (double) inY / (double) cellHeight);

                        for (int inX = 0; inX < cellWidth; inX++) {
                            int x = cellBaseBlockX + inX;
                            int localX = x & 15;
                            noiseChunk.updateForX(x, (double) inX / (double) cellWidth);

                            for (int inZ = 0; inZ < cellWidth; inZ++) {
                                int z = cellBaseBlockZ + inZ;
                                int localZ = z & 15;
                                noiseChunk.updateForZ(z, (double) inZ / (double) cellWidth);

                                BlockState state = ncAcc.tachyon$getInterpolatedState();
                                boolean isDefaultBlock = false;
                                if (state == null) {
                                    state = defaultBlock;
                                    isDefaultBlock = true;
                                }
                                if (debugAquifers) {
                                    state = this.debugPreliminarySurfaceLevel(noiseChunk, x, y, z, state);
                                    isDefaultBlock = (state == defaultBlock);
                                }
                                if (state == air || voidTerrain) {
                                    continue;
                                }

                                section.setBlockState(localX, localY, localZ, state, false);

                                int col = (localX << 4) | localZ;
                                int word = col >>> 6;
                                long bit = 1L << (col & 63);

                                long ofMask = (word == 0) ? of0 : (word == 1 ? of1 : (word == 2 ? of2 : of3));
                                if ((ofMask & bit) == 0L) {
                                    if (oceanFloor.update(localX, y, localZ, state)
                                        && oceanFloor.getFirstAvailable(localX, localZ) > y) {
                                        if (word == 0) of0 |= bit;
                                        else if (word == 1) of1 |= bit;
                                        else if (word == 2) of2 |= bit;
                                        else of3 |= bit;
                                    }
                                }

                                long wsMask = (word == 0) ? ws0 : (word == 1 ? ws1 : (word == 2 ? ws2 : ws3));
                                if ((wsMask & bit) == 0L) {
                                    if (worldSurface.update(localX, y, localZ, state)
                                        && worldSurface.getFirstAvailable(localX, localZ) > y) {
                                        if (word == 0) ws0 |= bit;
                                        else if (word == 1) ws1 |= bit;
                                        else if (word == 2) ws2 |= bit;
                                        else ws3 |= bit;
                                    }
                                }

                                if (!(isDefaultBlock && defaultBlockNoFluid)
                                    && aquifer.shouldScheduleFluidUpdate()
                                    && !state.getFluidState().isEmpty()) {
                                    if (mutablePos == null) {
                                        mutablePos = new BlockPos.MutableBlockPos();
                                    }
                                    mutablePos.set(x, y, z);
                                    chunk.markPosForPostprocessing(mutablePos);
                                }
                            }
                        }
                    }
                }
            }

            noiseChunk.swapSlices();
        }

        noiseChunk.stopInterpolation();
        return chunk;
    }
}
