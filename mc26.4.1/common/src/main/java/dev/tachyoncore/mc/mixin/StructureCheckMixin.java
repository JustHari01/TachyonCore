package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import it.unimi.dsi.fastutil.longs.Long2BooleanMap;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.Map;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Thread-safe, lock-free-compute {@link StructureCheck} cache guard enabling full parallel
 * {@code STRUCTURE_STARTS} execution on MC 1.21.11+.
 */
@Mixin(value = StructureCheck.class, priority = 900)
public abstract class StructureCheckMixin {
    @Shadow
    @Final
    private long seed;

    @Shadow
    @Final
    private Long2ObjectMap<Object2IntMap<Structure>> loadedChunks;

    @Shadow
    @Final
    private Map<Structure, Long2BooleanMap> featureChecks;

    @Shadow
    private StructureCheckResult checkStructureInfo(
        Object2IntMap<Structure> info,
        Structure structure,
        boolean skipKnownStructures
    ) {
        throw new AssertionError();
    }

    @Shadow
    private StructureCheckResult tryLoadFromStorage(
        ChunkPos pos,
        Structure structure,
        boolean skipKnownStructures
    ) {
        throw new AssertionError();
    }

    @Shadow
    private boolean canCreateStructure(ChunkPos pos, Structure structure) {
        throw new AssertionError();
    }

    @Shadow
    private void storeFullResults(long posLong, Object2IntMap<Structure> results) {
        throw new AssertionError();
    }

    @Shadow
    public abstract void incrementReference(ChunkPos pos, Structure structure);

    @Unique
    private final Object tachyon$lock = new Object();

    @Unique
    private final ThreadLocal<Boolean> tachyon$reentrant = new ThreadLocal<>();

    @Inject(method = "storeFullResults", at = @At("HEAD"), cancellable = true)
    private void tachyon$syncStoreFullResults(long posLong, Object2IntMap<Structure> results, CallbackInfo ci) {
        if (!TachyonConfig.get().parallelWorldgenStagesEnabled || Boolean.TRUE.equals(this.tachyon$reentrant.get())) {
            return;
        }
        synchronized (this.tachyon$lock) {
            this.tachyon$reentrant.set(Boolean.TRUE);
            try {
                this.storeFullResults(posLong, results);
            } finally {
                this.tachyon$reentrant.remove();
            }
        }
        ci.cancel();
    }

    @Inject(method = "incrementReference", at = @At("HEAD"), cancellable = true)
    private void tachyon$syncIncrementReference(ChunkPos pos, Structure structure, CallbackInfo ci) {
        if (!TachyonConfig.get().parallelWorldgenStagesEnabled || Boolean.TRUE.equals(this.tachyon$reentrant.get())) {
            return;
        }
        synchronized (this.tachyon$lock) {
            this.tachyon$reentrant.set(Boolean.TRUE);
            try {
                this.incrementReference(pos, structure);
            } finally {
                this.tachyon$reentrant.remove();
            }
        }
        ci.cancel();
    }

    @Inject(method = "checkStructureInfo", at = @At("HEAD"), cancellable = true)
    private void tachyon$syncCheckStructureInfo(
        Object2IntMap<Structure> info,
        Structure structure,
        boolean skipKnownStructures,
        CallbackInfoReturnable<StructureCheckResult> cir
    ) {
        if (!TachyonConfig.get().parallelWorldgenStagesEnabled || Boolean.TRUE.equals(this.tachyon$reentrant.get())) {
            return;
        }
        synchronized (this.tachyon$lock) {
            this.tachyon$reentrant.set(Boolean.TRUE);
            try {
                cir.setReturnValue(this.checkStructureInfo(info, structure, skipKnownStructures));
            } finally {
                this.tachyon$reentrant.remove();
            }
        }
    }

    @Inject(method = "checkStart", at = @At("HEAD"), cancellable = true)
    private void tachyon$concurrentCheckStart(
        ChunkPos pos,
        Structure structure,
        StructurePlacement placement,
        boolean skipKnownStructures,
        CallbackInfoReturnable<StructureCheckResult> cir
    ) {
        if (!TachyonConfig.get().parallelWorldgenStagesEnabled) {
            return;
        }
        long posLong = pos.pack();
        StructureCheckResult loadedResult = null;
        synchronized (this.tachyon$lock) {
            Object2IntMap<Structure> loaded = this.loadedChunks.get(posLong);
            if (loaded != null) {
                this.tachyon$reentrant.set(Boolean.TRUE);
                try {
                    loadedResult = this.checkStructureInfo(loaded, structure, skipKnownStructures);
                } finally {
                    this.tachyon$reentrant.remove();
                }
            }
        }
        if (loadedResult != null) {
            cir.setReturnValue(loadedResult);
            return;
        }
        StructureCheckResult fromStorage = this.tryLoadFromStorage(pos, structure, skipKnownStructures);
        if (fromStorage != null) {
            cir.setReturnValue(fromStorage);
            return;
        }
        if (!placement.applyAdditionalChunkRestrictions(pos.x(), pos.z(), this.seed)) {
            cir.setReturnValue(StructureCheckResult.START_NOT_PRESENT);
            return;
        }
        boolean canCreate = false;
        boolean cached = false;
        synchronized (this.tachyon$lock) {
            Long2BooleanMap map = this.featureChecks.get(structure);
            if (map != null && map.containsKey(posLong)) {
                canCreate = map.get(posLong);
                cached = true;
            }
        }
        if (!cached) {
            boolean computed = this.canCreateStructure(pos, structure);
            synchronized (this.tachyon$lock) {
                Long2BooleanMap map = this.featureChecks.get(structure);
                if (map == null) {
                    map = new Long2BooleanOpenHashMap();
                    this.featureChecks.put(structure, map);
                }
                if (map.containsKey(posLong)) {
                    canCreate = map.get(posLong);
                } else {
                    map.put(posLong, computed);
                    canCreate = computed;
                }
            }
        }
        cir.setReturnValue(canCreate ? StructureCheckResult.CHUNK_LOAD_NEEDED : StructureCheckResult.START_NOT_PRESENT);
    }
}
