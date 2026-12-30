package dev.tachyoncore.mc;

import dev.tachyoncore.engine.worldgen.WorldIntegrityVerifier;
import java.util.Locale;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

public final class TachyonWorldAuditor {
    public record WorldAuditSummary(
        boolean passed,
        boolean zeroUlpNoise,
        int noiseSamplesVerified,
        int chunksAudited,
        int sectionsAudited,
        int nonEmptySections,
        int corruptedSections,
        long worldFingerprint64,
        String summaryText
    ) {}

    private static final int[][] DEFAULT_ISLANDS = {
        {0, 0}, {96, 0}, {192, 0}, {288, 0},
        {0, 96}, {96, 96}, {192, 96}, {288, 96},
        {0, 192}, {96, 192}, {192, 192}, {288, 192},
        {0, 288}, {96, 288}, {192, 288}, {288, 288}
    };

    private TachyonWorldAuditor() {}

    public static int[][] getIslandOffsets() {
        return DEFAULT_ISLANDS;
    }

    public static WorldAuditSummary auditSpawnAndIslands(ServerLevel level) {
        return auditAroundOrigin(level, 0, 0, level.getMinY());
    }

    public static WorldAuditSummary auditAroundOrigin(ServerLevel level, int originX, int originZ, int minBuildY) {
        WorldIntegrityVerifier.ParityAuditResult noiseParity =
            WorldIntegrityVerifier.verifyBitExactMojangNoiseParity();

        int maxBuildY = minBuildY + level.getHeight();
        int chunksAudited = 0;
        int sectionsAudited = 0;
        int nonEmptySections = 0;
        int corrupted = 0;
        long fingerprint = 0xCBF29CE484222325L;

        for (int[] isl : DEFAULT_ISLANDS) {
            int cxBase = (originX + isl[0]) >> 4;
            int czBase = (originZ + isl[1]) >> 4;
            for (int dx = 0; dx <= 1; dx++) {
                for (int dz = 0; dz <= 1; dz++) {
                    int cx = cxBase + dx;
                    int cz = czBase + dz;
                    if (!level.hasChunk(cx, cz)) {
                        continue;
                    }
                    LevelChunk chunk = level.getChunk(cx, cz);
                    if (chunk == null) {
                        continue;
                    }
                    chunksAudited++;
                    fingerprint = mix64(fingerprint, ((long) cx << 32) ^ (cz & 0xFFFFFFFFL));

                    for (int lx = 0; lx < 16; lx += 2) {
                        for (int lz = 0; lz < 16; lz += 2) {
                            int h = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, lx, lz);
                            if (h < minBuildY - 1 || h > maxBuildY + 1) {
                                corrupted++;
                            }
                            fingerprint = mix64(fingerprint, h);
                        }
                    }

                    LevelChunkSection[] sections = chunk.getSections();
                    if (sections == null || sections.length == 0) {
                        corrupted++;
                        continue;
                    }
                    for (int sIdx = 0; sIdx < sections.length; sIdx++) {
                        LevelChunkSection sec = sections[sIdx];
                        sectionsAudited++;
                        if (sec == null || sec.getStates() == null) {
                            corrupted++;
                            continue;
                        }
                        sec.acquire();
                        try {
                            boolean onlyAir = sec.hasOnlyAir();
                            if (!onlyAir) {
                                nonEmptySections++;
                            }
                            for (int by = 0; by < 16; by += 4) {
                                for (int bz = 0; bz < 16; bz += 4) {
                                    for (int bx = 0; bx < 16; bx += 4) {
                                        BlockState st = sec.getBlockState(bx, by, bz);
                                        if (st == null) {
                                            corrupted++;
                                        } else {
                                            if (onlyAir && !st.isAir()) {
                                                corrupted++;
                                            }
                                            fingerprint = mix64(fingerprint, Block.getId(st));
                                        }
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            corrupted++;
                        } finally {
                            sec.release();
                        }
                    }
                }
            }
        }

        boolean ok = noiseParity.passedZeroUlp() && chunksAudited > 0 && sectionsAudited > 0 && corrupted == 0;
        String msg = String.format(
            Locale.ROOT,
            "WorldIntegrity[PASSED=%s | %s | Chunks=%d, Sections=%d (TerrainFilled=%d), Corrupted=%d, Hash64=0x%016X]",
            ok, noiseParity.describe(), chunksAudited, sectionsAudited, nonEmptySections, corrupted, fingerprint
        );
        return new WorldAuditSummary(
            ok,
            noiseParity.passedZeroUlp(),
            noiseParity.samplesTested(),
            chunksAudited,
            sectionsAudited,
            nonEmptySections,
            corrupted,
            fingerprint,
            msg
        );
    }

    private static long mix64(long h, long val) {
        h ^= val + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
        return h * 0xBF58476D1CE4E5B9L;
    }
}
