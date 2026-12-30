package dev.tachyoncore.mc;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BulkSectionAccess;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;

/**
 * 0.0-ULP Bit-Exact Zero-Allocation {@link OreFeature#doPlace} Accelerator (MC 1.21.1; {@code BL-81d}).
 * Active in both Standalone and {@code +Lithium} (lives outside {@code .mixin} per {@code BL-07},
 * zero lambdas per {@code BL-35}).
 */
public final class TachyonOreHelper {
    private static final int MAX_BITSET_BITS = 262_144;
    private static final int MAX_SPHERE_DOUBLES = 4096;

    private static final ThreadLocal<OreScratch> SCRATCH = new ThreadLocal<>() {
        @Override
        protected OreScratch initialValue() {
            return new OreScratch();
        }
    };

    private TachyonOreHelper() {}

    /**
     * Returns {@code >= 0} (exact placed-block count) on success, or {@code -1} to delegate to Vanilla.
     */
    public static int tryDoPlace(
        WorldGenLevel level,
        RandomSource random,
        OreConfiguration config,
        double minX,
        double maxX,
        double minZ,
        double maxZ,
        double minY,
        double maxY,
        int x,
        int y,
        int z,
        int width,
        int height
    ) {
        if (level == null || random == null || config == null || width <= 0 || height <= 0) {
            return -1;
        }
        int size = config.size;
        if (size <= 0 || size * 4 > MAX_SPHERE_DOUBLES) {
            return -1;
        }
        long totalBitsLong = (long) width * (long) height * (long) width;
        if (totalBitsLong <= 0L || totalBitsLong > MAX_BITSET_BITS) {
            return -1;
        }
        OreScratch s = SCRATCH.get();
        if (s.inUse) {
            return -1;
        }
        s.inUse = true;
        try {
            double[] spheres = s.ensureSpheres(size * 4);
            for (int i = 0; i < size; i++) {
                float f = (float) i / (float) size;
                double d0 = Mth.lerp((double) f, minX, maxX);
                double d1 = Mth.lerp((double) f, minY, maxY);
                double d2 = Mth.lerp((double) f, minZ, maxZ);
                double d3 = random.nextDouble() * (double) size / 16.0D;
                double d4 = ((double) (Mth.sin((float) Math.PI * f) + 1.0F) * d3 + 1.0D) / 2.0D;
                int base = i << 2;
                spheres[base] = d0;
                spheres[base + 1] = d1;
                spheres[base + 2] = d2;
                spheres[base + 3] = d4;
            }

            List<OreConfiguration.TargetBlockState> targets = config.targetStates;
            int targetCount = targets.size();
            if (targetCount == 0) {
                return 0;
            }

            for (int l = 0; l < size - 1; l++) {
                int lBase = l << 2;
                if (spheres[lBase + 3] <= 0.0D) {
                    continue;
                }
                for (int m = l + 1; m < size; m++) {
                    int mBase = m << 2;
                    if (spheres[mBase + 3] <= 0.0D) {
                        continue;
                    }
                    double d4 = spheres[lBase] - spheres[mBase];
                    double d5 = spheres[lBase + 1] - spheres[mBase + 1];
                    double d6 = spheres[lBase + 2] - spheres[mBase + 2];
                    double d7 = spheres[lBase + 3] - spheres[mBase + 3];
                    if (d7 * d7 > d4 * d4 + d5 * d5 + d6 * d6) {
                        if (d7 > 0.0D) {
                            spheres[mBase + 3] = -1.0D;
                        } else {
                            spheres[lBase + 3] = -1.0D;
                        }
                    }
                }
            }

            int initWordCount = (((int) totalBitsLong) + 63) >>> 6;
            long[] bitWords = s.ensureClearBitWords(initWordCount);
            int maxClearedWord = initWordCount;
            BlockPos.MutableBlockPos pos = s.pos;
            int minBuildY = level.getMinBuildHeight();
            int maxBuildY = level.getMaxBuildHeight();
            int strideZ = width * height;
            boolean cacheWgr = false;
            if (level.getClass() == WorldGenRegion.class) {
                WorldGenRegion wgr = (WorldGenRegion) level;
                ChunkPos centerPos = wgr.getCenter();
                ChunkAccess centerChunk = centerPos != null ? wgr.getChunk(centerPos.x, centerPos.z) : null;
                cacheWgr = (centerChunk != null && !centerChunk.isUpgrading());
            }
            int allowedCx = Integer.MIN_VALUE;
            int allowedCz = Integer.MIN_VALUE;
            int cachedSx = Integer.MIN_VALUE;
            int cachedSy = Integer.MIN_VALUE;
            int cachedSz = Integer.MIN_VALUE;
            LevelChunkSection cachedSec = null;
            int placed = 0;

            try (BulkSectionAccess bulk = new BulkSectionAccess(level)) {
                s.sectionGetter.access = bulk;
                for (int k = 0; k < size; k++) {
                    int kBase = k << 2;
                    double radius = spheres[kBase + 3];
                    if (radius < 0.0D) {
                        continue;
                    }
                    double cxSphere = spheres[kBase];
                    double cySphere = spheres[kBase + 1];
                    double czSphere = spheres[kBase + 2];
                    int x0 = Math.max(Mth.floor(cxSphere - radius), x);
                    int y0 = Math.max(Mth.floor(cySphere - radius), y);
                    int z0 = Math.max(Mth.floor(czSphere - radius), z);
                    int x1 = Math.max(Mth.floor(cxSphere + radius), x0);
                    int y1 = Math.max(Mth.floor(cySphere + radius), y0);
                    int z1 = Math.max(Mth.floor(czSphere + radius), z0);

                    int yStart = Math.max(y0, minBuildY);
                    int yEnd = Math.min(y1, maxBuildY - 1);
                    if (yStart > yEnd) {
                        continue;
                    }

                    for (int bx = x0; bx <= x1; bx++) {
                        double dxNorm = ((double) bx + 0.5D - cxSphere) / radius;
                        double dxSq = dxNorm * dxNorm;
                        if (!(dxSq < 1.0D)) {
                            continue;
                        }
                        int cx = bx >> 4;
                        int lx = bx & 15;
                        int bitBaseX = bx - x;

                        for (int by = yStart; by <= yEnd; by++) {
                            double dyNorm = ((double) by + 0.5D - cySphere) / radius;
                            double dxySq = dxSq + dyNorm * dyNorm;
                            if (!(dxySq < 1.0D)) {
                                continue;
                            }
                            int sy = by >> 4;
                            int ly = by & 15;
                            int bitBaseXY = bitBaseX + (by - y) * width;

                            for (int bz = z0; bz <= z1; bz++) {
                                double dzNorm = ((double) bz + 0.5D - czSphere) / radius;
                                if (!(dxySq + dzNorm * dzNorm < 1.0D)) {
                                    continue;
                                }
                                int bitIdx = bitBaseXY + (bz - z) * strideZ;
                                if (bitIdx < 0) {
                                    continue;
                                }
                                int wIdx = bitIdx >>> 6;
                                if (wIdx >= maxClearedWord) {
                                    bitWords = s.growBitWords(wIdx + 1, maxClearedWord);
                                    maxClearedWord = wIdx + 1;
                                }
                                long bMask = 1L << (bitIdx & 63);
                                if ((bitWords[wIdx] & bMask) != 0L) {
                                    continue;
                                }
                                bitWords[wIdx] |= bMask;

                                pos.set(bx, by, bz);
                                int cz = bz >> 4;
                                if (!(cacheWgr && cx == allowedCx && cz == allowedCz)) {
                                    if (!level.ensureCanWrite(pos)) {
                                        continue;
                                    }
                                    if (cacheWgr) {
                                        allowedCx = cx;
                                        allowedCz = cz;
                                    }
                                }
                                LevelChunkSection sec;
                                if (cx == cachedSx && sy == cachedSy && cz == cachedSz) {
                                    sec = cachedSec;
                                } else {
                                    sec = bulk.getSection(pos);
                                    cachedSx = cx;
                                    cachedSy = sy;
                                    cachedSz = cz;
                                    cachedSec = sec;
                                }
                                if (sec == null) {
                                    continue;
                                }
                                int lz = bz & 15;
                                BlockState cur = sec.getBlockState(lx, ly, lz);
                                for (int t = 0; t < targetCount; t++) {
                                    OreConfiguration.TargetBlockState tbs = targets.get(t);
                                    if (OreFeature.canPlaceOre(cur, s.sectionGetter, random, config, tbs, pos)) {
                                        sec.setBlockState(lx, ly, lz, tbs.state, false);
                                        placed++;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return placed;
        } finally {
            s.sectionGetter.access = null;
            s.releaseIfOversized();
            s.inUse = false;
        }
    }

    private static final class SectionBlockGetter implements Function<BlockPos, BlockState> {
        BulkSectionAccess access;

        @Override
        public BlockState apply(BlockPos pos) {
            return this.access.getBlockState(pos);
        }
    }

    private static final class OreScratch {
        boolean inUse;
        double[] spheres = new double[256];
        long[] bitWords = new long[64];
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final SectionBlockGetter sectionGetter = new SectionBlockGetter();

        double[] ensureSpheres(int needed) {
            if (this.spheres.length < needed) {
                this.spheres = new double[Math.max(needed, this.spheres.length << 1)];
            }
            return this.spheres;
        }

        long[] ensureClearBitWords(int wordCount) {
            if (this.bitWords.length < wordCount) {
                this.bitWords = new long[Math.max(wordCount, this.bitWords.length << 1)];
            } else {
                Arrays.fill(this.bitWords, 0, wordCount, 0L);
            }
            return this.bitWords;
        }

        long[] growBitWords(int neededWords, int prevClearedWords) {
            if (this.bitWords.length < neededWords) {
                int newLen = Math.max(neededWords, this.bitWords.length << 1);
                this.bitWords = Arrays.copyOf(this.bitWords, newLen);
            }
            if (neededWords > prevClearedWords) {
                Arrays.fill(this.bitWords, prevClearedWords, neededWords, 0L);
            }
            return this.bitWords;
        }

        void releaseIfOversized() {
            if (this.bitWords.length > 1024) {
                this.bitWords = new long[64];
            }
            if (this.spheres.length > 1024) {
                this.spheres = new double[256];
            }
        }
    }
}
