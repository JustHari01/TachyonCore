package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.chunk.AsyncRegionIoCache;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import java.io.DataInputStream;
import java.nio.ByteBuffer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Crash-Consistent Regional Storage Deduplication & I/O Telemetry.
 * Skips redundant disk sector rewrites ONLY when `hasChunk(pos)` is already true on disk AND
 * hardware SSE4.2 CRC32C + byte-for-byte `Arrays.equals` match a previously committed write.
 * Stores snapshots strictly at `@At("RETURN")` after `FileChannel.write` succeeds without IOException.
 */
@Mixin(value = RegionFile.class, priority = 900)
public abstract class RegionFileMixin {
    @Shadow
    public abstract boolean hasChunk(ChunkPos pos);

    @Unique
    private final Object tachyon$regionToken = new Object();

    @Unique
    private boolean tachyon$shouldCacheAfterWrite;

    @Unique
    private int tachyon$writeOffset;

    @Unique
    private int tachyon$writeLen;

    @Inject(method = "write", at = @At("HEAD"), cancellable = true)
    private void tachyon$dedupUnchangedRegionWriteHead(ChunkPos pos, ByteBuffer data, CallbackInfo ci) {
        this.tachyon$shouldCacheAfterWrite = false;
        if (pos == null) return;
        int regId = System.identityHashCode(this);
        if (data == null || !data.hasArray()) {
            AsyncRegionIoCache.get().invalidate(regId, pos.toLong());
            return;
        }
        int off = data.arrayOffset() + data.position();
        int len = data.remaining();
        if (len <= 0) {
            AsyncRegionIoCache.get().invalidate(regId, pos.toLong());
            return;
        }
        if (TachyonConfig.get().regionWriteDedupEnabled
            && this.hasChunk(pos)
            && AsyncRegionIoCache.get().matchesExactCached(regId, this.tachyon$regionToken, pos.toLong(), data.array(), off, len)) {
            CpsTelemetry.get().recordRegionWriteSkipped(len);
            ci.cancel();
            return;
        }
        // Do not trust an old snapshot after a failed or partially completed rewrite.
        AsyncRegionIoCache.get().invalidate(regId, pos.toLong());
        this.tachyon$writeOffset = off;
        this.tachyon$writeLen = len;
        this.tachyon$shouldCacheAfterWrite = true;
    }

    @Inject(method = "write", at = @At("RETURN"))
    private void tachyon$commitRegionWriteCache(ChunkPos pos, ByteBuffer data, CallbackInfo ci) {
        if (!this.tachyon$shouldCacheAfterWrite) {
            return;
        }
        this.tachyon$shouldCacheAfterWrite = false;
        if (pos != null && data != null && data.hasArray() && this.tachyon$writeLen > 0) {
            if (TachyonConfig.get().regionWriteDedupEnabled) {
                AsyncRegionIoCache.get().storeCommitted(
                    System.identityHashCode(this),
                    this.tachyon$regionToken,
                    pos.toLong(),
                    data.array(),
                    this.tachyon$writeOffset,
                    this.tachyon$writeLen
                );
            }
            CpsTelemetry.get().recordRegionBytesWritten(this.tachyon$writeLen);
        }
    }

    @Inject(method = "clear", at = @At("HEAD"))
    private void tachyon$invalidateClearedChunk(ChunkPos pos, CallbackInfo ci) {
        if (pos != null) {
            AsyncRegionIoCache.get().invalidate(System.identityHashCode(this), pos.toLong());
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void tachyon$invalidateClosedRegion(CallbackInfo ci) {
        AsyncRegionIoCache.get().invalidateRegion(System.identityHashCode(this));
    }

    @Inject(method = "getChunkDataInputStream", at = @At("RETURN"))
    private void tachyon$recordRegionRead(ChunkPos pos, CallbackInfoReturnable<DataInputStream> cir) {
        if (cir.getReturnValue() != null) {
            CpsTelemetry.get().recordRegionChunkRead();
        }
    }
}
