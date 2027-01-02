package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.chunk.RegionPresenceIndex;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonRegionPresenceAccess;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Zero-Hop Negative Region Presence Cache (MC 1.21.11+).
 */
@Mixin(value = IOWorker.class, priority = 900)
public abstract class IOWorkerMixin implements TachyonRegionPresenceAccess {
    @Shadow
    @Final
    private RegionFileStorage storage;

    @Unique
    private static final CompletableFuture<Optional<CompoundTag>> TACHYON_EMPTY_CHUNK_TAG =
        CompletableFuture.completedFuture(Optional.empty());

    @Unique
    private static final CompletableFuture<Void> TACHYON_EMPTY_SCAN =
        CompletableFuture.completedFuture(null);

    @Unique
    private static final int MAX_REGION_PRESENCE_CACHE = 16_384;

    @Unique
    private final RegionPresenceIndex tachyon$regionPresence = new RegionPresenceIndex(MAX_REGION_PRESENCE_CACHE);

    @Override
    public boolean tachyon$mightRegionHaveSavedChunks(int regionX, int regionZ) {
        long key = ChunkPos.pack(regionX, regionZ);
        Boolean cached = this.tachyon$regionPresence.lookup(key);
        if (cached != null) {
            return cached.booleanValue();
        }
        RegionFileStorage st = this.storage;
        if (st == null) {
            return true;
        }
        Path folder = ((RegionFileStorageAccessor) (Object) st).tachyon$getFolder();
        if (folder == null) {
            return true;
        }
        // An indeterminate stat (e.g., permission failure) must use vanilla I/O.
        boolean possiblyPresent = !Files.notExists(folder.resolve("r." + regionX + "." + regionZ + ".mca"));
        return this.tachyon$regionPresence.observe(key, possiblyPresent);
    }

    @Inject(
        method = "store(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/nbt/CompoundTag;)Ljava/util/concurrent/CompletableFuture;",
        at = @At("HEAD")
    )
    private void tachyon$markRegionPresentOnStoreTag(
        ChunkPos pos,
        CompoundTag data,
        CallbackInfoReturnable<CompletableFuture<Void>> cir
    ) {
        if (pos != null) {
            this.tachyon$regionPresence.markStore(ChunkPos.pack(pos.getRegionX(), pos.getRegionZ()));
        }
    }

    @Inject(
        method = "store(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;",
        at = @At("HEAD")
    )
    private void tachyon$markRegionPresentOnStoreSupplier(
        ChunkPos pos,
        Supplier<CompoundTag> supplier,
        CallbackInfoReturnable<CompletableFuture<Void>> cir
    ) {
        if (pos != null) {
            this.tachyon$regionPresence.markStore(ChunkPos.pack(pos.getRegionX(), pos.getRegionZ()));
        }
    }

    @Inject(method = "createOldDataForRegion", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastSkipAbsentBlenderRegionScan(
        int rx,
        int rz,
        CallbackInfoReturnable<CompletableFuture<BitSet>> cir
    ) {
        TachyonConfig cfg = TachyonConfig.get();
        if ((cfg.parallelWorldgenStagesEnabled || cfg.chunkStageBoosterEnabled)
            && !this.tachyon$mightRegionHaveSavedChunks(rx, rz)) {
            cir.setReturnValue(CompletableFuture.completedFuture(new BitSet()));
        }
    }

    @Inject(method = "loadAsync", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastSkipAbsentRegionLoad(
        ChunkPos pos,
        CallbackInfoReturnable<CompletableFuture<Optional<CompoundTag>>> cir
    ) {
        if (pos == null) {
            return;
        }
        TachyonConfig cfg = TachyonConfig.get();
        if ((cfg.parallelWorldgenStagesEnabled || cfg.chunkStageBoosterEnabled)
            && !this.tachyon$mightRegionHaveSavedChunks(pos.getRegionX(), pos.getRegionZ())) {
            cir.setReturnValue(TACHYON_EMPTY_CHUNK_TAG);
        }
    }

    @Inject(method = "scanChunk", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastSkipAbsentRegionScanChunk(
        ChunkPos pos,
        StreamTagVisitor visitor,
        CallbackInfoReturnable<CompletableFuture<Void>> cir
    ) {
        if (pos == null) {
            return;
        }
        TachyonConfig cfg = TachyonConfig.get();
        if ((cfg.parallelWorldgenStagesEnabled || cfg.chunkStageBoosterEnabled)
            && !this.tachyon$mightRegionHaveSavedChunks(pos.getRegionX(), pos.getRegionZ())) {
            cir.setReturnValue(TACHYON_EMPTY_SCAN);
        }
    }
}
