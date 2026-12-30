package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Ready-First Overlap Pre-Pass for {@link ChunkMap#saveAllChunks(boolean)} (MC 1.20.1).
 *
 * <p>Eliminates Vanilla head-of-line {@code holder[0]} stalling during {@code /save-all flush} by
 * draining {@link ServerChunkCache#pollTask()} and immediately serializing/submitting every
 * already-ready {@link ImposterProtoChunk}/{@link LevelChunk} in parallel with remaining background
 * worldgen tasks, before falling through untouched into Vanilla {@code saveAllChunks(true)} to
 * refresh accessibility, catch any last-microsecond dirty chunk, process unloads, and flush I/O.
 * Flat mixin (zero inner classes/lambdas per {@code BL-07}/{@code BL-35}).
 */
@Mixin(value = ChunkMap.class, priority = 900)
public abstract class ChunkMapSaveFlushMixin {
    @Shadow
    @Final
    ServerLevel level;

    @Shadow
    private volatile Long2ObjectLinkedOpenHashMap<ChunkHolder> visibleChunkMap;

    @Shadow
    private boolean save(ChunkAccess chunk) {
        throw new AssertionError();
    }

    @Inject(method = "saveAllChunks", at = @At("HEAD"))
    private void tachyon$readyFirstPreSaveFlush(boolean flush, CallbackInfo ci) {
        if (!flush || !this.level.getServer().isSameThread()) {
            return;
        }
        TachyonConfig cfg = TachyonConfig.get();
        if (!cfg.parallelWorldgenStagesEnabled && !cfg.chunkStageBoosterEnabled) {
            return;
        }
        Long2ObjectLinkedOpenHashMap<ChunkHolder> map = this.visibleChunkMap;
        if (map == null || map.isEmpty()) {
            return;
        }
        ChunkHolder[] pending = new ChunkHolder[map.size()];
        int count = 0;
        for (ChunkHolder h : map.values()) {
            if (h != null && h.wasAccessibleSinceLastSave()) {
                pending[count++] = h;
            }
        }
        if (count == 0) {
            return;
        }

        ServerChunkCache chunkSource = this.level.getChunkSource();
        long deadline = System.nanoTime() + 15_000_000_000L;
        int idleSpins = 0;
        while (count > 0 && System.nanoTime() - deadline < 0L) {
            boolean polled = false;
            while (chunkSource.pollTask()) {
                polled = true;
            }
            boolean savedAny = false;
            int write = 0;
            for (int i = 0; i < count; i++) {
                ChunkHolder holder = pending[i];
                CompletableFuture<ChunkAccess> fut = holder.getChunkToSave();
                if (fut != null && fut.isDone()) {
                    ChunkAccess chunk = fut.getNow(null);
                    if ((chunk instanceof ImposterProtoChunk || chunk instanceof LevelChunk) && chunk.isUnsaved()) {
                        this.save(chunk);
                        savedAny = true;
                    }
                } else {
                    pending[write++] = holder;
                }
            }
            count = write;
            if (count == 0) {
                break;
            }
            if (!polled && !savedAny) {
                if (idleSpins < 32) {
                    idleSpins++;
                    Thread.onSpinWait();
                } else {
                    LockSupport.parkNanos(50_000L);
                }
            } else {
                idleSpins = 0;
            }
        }
    }
}
