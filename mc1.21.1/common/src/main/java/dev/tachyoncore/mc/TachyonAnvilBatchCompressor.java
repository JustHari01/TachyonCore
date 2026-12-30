package dev.tachyoncore.mc;

import dev.tachyoncore.mc.mixin.IOWorkerPendingStoreAccessor;
import dev.tachyoncore.mc.mixin.RegionFileBatchAccessor;
import dev.tachyoncore.mc.mixin.RegionFileStorageInvoker;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.Util;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.profiling.jfr.JvmProfiler;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Multi-Core Parallel Anvil NBT + Zlib Batch Compressor for {@code IOWorker} (MC 1.21.1, lives
 * outside {@code .mixin} per {@code BL-07}).
 *
 * <p>Eliminates the single-threaded {@code Deflater} serialization bottleneck during mass chunk
 * flushes ({@code save-all flush}, world unload, shutdown) while strictly preserving:
 *  - Exact {@code RegionFile$ChunkBuffer} wire format ({@code [be32(len+1), versionId, compressedNbt]}).
 *  - {@code ByteBuffer.wrap(buf, 0, count)} with {@code hasArray() == true} so {@code RegionFileMixin}
 *    {@code E3 RegionDedup} and external {@code .mcc} chunk handling operate identically.
 *  - {@code LAB-007}: entries remain visible in {@code pendingWrites} until AFTER sequential disk write
 *    completes on the owning {@code IOWorker} mailbox thread.
 */
public final class TachyonAnvilBatchCompressor {
    private static final Logger LOGGER = LoggerFactory.getLogger("TachyonCore/AnvilBatch");
    public static final int MAX_BATCH_SIZE = 64;

    private TachyonAnvilBatchCompressor() {}

    public static void compressAndWriteBatch(
        Map<ChunkPos, ?> pendingWrites,
        RegionFileStorage storage
    ) {
        int batchCap = Math.min(MAX_BATCH_SIZE, pendingWrites.size());
        if (batchCap < 2) {
            return;
        }

        ChunkPos[] positions = new ChunkPos[batchCap];
        Object[] stores = new Object[batchCap];
        CompoundTag[] tags = new CompoundTag[batchCap];
        RegionFile[] regionFiles = new RegionFile[batchCap];
        RegionFileVersion[] versions = new RegionFileVersion[batchCap];
        Exception[] openErrors = new Exception[batchCap];

        RegionFileStorageInvoker storageInvoker = (RegionFileStorageInvoker) (Object) storage;
        int n = 0;
        Iterator<? extends Map.Entry<ChunkPos, ?>> it = pendingWrites.entrySet().iterator();
        while (it.hasNext() && n < batchCap) {
            Map.Entry<ChunkPos, ?> entry = it.next();
            ChunkPos pos = entry.getKey();
            Object storeObj = entry.getValue();
            if (pos == null || storeObj == null) {
                continue;
            }
            positions[n] = pos;
            stores[n] = storeObj;
            tags[n] = ((IOWorkerPendingStoreAccessor) storeObj).tachyon$getData();
            try {
                RegionFile rf = storageInvoker.tachyon$invokeGetRegionFile(pos);
                regionFiles[n] = rf;
                versions[n] = ((RegionFileBatchAccessor) (Object) rf).tachyon$getVersion();
            } catch (Exception ex) {
                openErrors[n] = ex;
            }
            n++;
        }
        if (n == 0) {
            return;
        }

        ByteBuffer[] encoded = new ByteBuffer[n];
        Exception[] encodeErrors = new Exception[n];
        CompletableFuture<?>[] tasks = new CompletableFuture<?>[n];
        Executor bg = Util.backgroundExecutor();

        // Fan out indices 1..n-1 onto background workers while index 0 compresses inline on this I/O thread
        for (int i = 1; i < n; i++) {
            if (openErrors[i] != null || tags[i] == null || versions[i] == null) {
                continue;
            }
            final int idx = i;
            final CompoundTag tag = tags[idx];
            final RegionFileVersion version = versions[idx];
            tasks[idx] = CompletableFuture.runAsync(() -> {
                try {
                    encoded[idx] = encodeAnvilChunk(tag, version);
                } catch (Exception ex) {
                    encodeErrors[idx] = ex;
                }
            }, bg);
        }

        if (openErrors[0] == null && tags[0] != null && versions[0] != null) {
            try {
                encoded[0] = encodeAnvilChunk(tags[0], versions[0]);
            } catch (Exception ex) {
                encodeErrors[0] = ex;
            }
        }

        // Write sequentially in exact LinkedHashMap order on the owning IOWorker mailbox thread
        for (int i = 0; i < n; i++) {
            CompletableFuture<?> task = tasks[i];
            if (task != null) {
                task.join();
            }
            ChunkPos pos = positions[i];
            Object storeObj = stores[i];
            CompletableFuture<Void> resultFuture = ((IOWorkerPendingStoreAccessor) storeObj).tachyon$getResult();
            try {
                if (openErrors[i] != null) {
                    throw openErrors[i];
                }
                if (encodeErrors[i] != null) {
                    throw encodeErrors[i];
                }
                RegionFile rf = regionFiles[i];
                if (tags[i] == null) {
                    rf.clear(pos);
                } else {
                    ByteBuffer buf = encoded[i];
                    RegionFileBatchAccessor rfAcc = (RegionFileBatchAccessor) (Object) rf;
                    JvmProfiler.INSTANCE.onRegionFileWrite(
                        rfAcc.tachyon$getInfo(),
                        pos,
                        versions[i],
                        buf.remaining() - 4
                    );
                    rfAcc.tachyon$invokeWrite(pos, buf);
                }
                // LAB-007: remove strictly AFTER disk write succeeds, using exact value identity
                pendingWrites.remove(pos, storeObj);
                resultFuture.complete(null);
            } catch (Exception ex) {
                LOGGER.error("Failed to store chunk {}", pos, ex);
                pendingWrites.remove(pos, storeObj);
                resultFuture.completeExceptionally(ex);
            }
        }
    }

    public static ByteBuffer encodeAnvilChunk(CompoundTag data, RegionFileVersion version) throws IOException {
        ExposedBaos baos = new ExposedBaos(8096);
        baos.write(0);
        baos.write(0);
        baos.write(0);
        baos.write(0);
        baos.write(version.getId());
        try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(version.wrap(baos)))) {
            NbtIo.write(data, dos);
        }
        int totalBytes = baos.size();
        ByteBuffer buf = ByteBuffer.wrap(baos.rawBuffer(), 0, totalBytes);
        buf.putInt(0, totalBytes - 4);
        return buf;
    }

    private static final class ExposedBaos extends ByteArrayOutputStream {
        ExposedBaos(int initialCapacity) {
            super(initialCapacity);
        }

        byte[] rawBuffer() {
            return this.buf;
        }
    }
}
