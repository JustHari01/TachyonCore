package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonChunkPumpAccessor;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.SectionPos;
import net.minecraft.server.commands.ForceLoadCommand;
import net.minecraft.server.level.ColumnPos;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Parallel Batch Wavefront Pre-Scheduler for {@link ForceLoadCommand#changeForceLoad} (MC 1.21.11, {@code BL-72}).
 *
 * <p>Pre-registers temporary {@code TicketType.UNKNOWN} tickets and kicks off all requested
 * {@code ChunkStatus.FULL} generation pyramids in a single {@code DistanceManager} sweep before
 * Vanilla's per-chunk {@code setChunkForced} loop runs — saturating all background worker threads
 * instead of stalling 1 chunk at a time while keeping {@code ForcedChunksSavedData}, errors,
 * {@code LevelChunk} post-conditions, and chat output 100.000000% identical to Vanilla.
 * Flat mixin (zero inner classes/lambdas per {@code BL-07}/{@code BL-35}).
 */
@Mixin(value = ForceLoadCommand.class, priority = 900)
public abstract class ForceLoadCommandBatchMixin {
    @Inject(method = "changeForceLoad", at = @At("HEAD"))
    private static void tachyon$preScheduleBatchForceLoad(
        CommandSourceStack source,
        ColumnPos from,
        ColumnPos to,
        boolean add,
        CallbackInfoReturnable<Integer> cir
    ) {
        if (!add || source == null || from == null || to == null) {
            return;
        }
        TachyonConfig cfg = TachyonConfig.get();
        if (!cfg.parallelWorldgenStagesEnabled && !cfg.chunkStageBoosterEnabled) {
            return;
        }
        int minX = Math.min(from.x(), to.x());
        int minZ = Math.min(from.z(), to.z());
        int maxX = Math.max(from.x(), to.x());
        int maxZ = Math.max(from.z(), to.z());
        if (minX < -30000000 || minZ < -30000000 || maxX >= 30000000 || maxZ >= 30000000) {
            return;
        }
        int minCx = SectionPos.blockToSectionCoord(minX);
        int minCz = SectionPos.blockToSectionCoord(minZ);
        int maxCx = SectionPos.blockToSectionCoord(maxX);
        int maxCz = SectionPos.blockToSectionCoord(maxZ);
        long total = ((long) maxCx - (long) minCx + 1L) * ((long) maxCz - (long) minCz + 1L);
        if (total <= 1L || total > 256L) {
            return;
        }
        ServerLevel level = source.getLevel();
        if (level == null || !level.getServer().isSameThread()) {
            return;
        }
        if (level.getChunkSource() instanceof TachyonChunkPumpAccessor pump) {
            pump.tachyon$batchPreScheduleFullChunks(minCx, minCz, maxCx, maxCz);
        }
    }
}
