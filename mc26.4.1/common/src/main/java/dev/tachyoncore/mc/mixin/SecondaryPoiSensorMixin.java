package dev.tachyoncore.mc.mixin;

import com.google.common.collect.ImmutableSet;
import java.util.ArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zero-BlockPos cached chunk-section &amp; empty-POI fast path for {@link SecondaryPoiSensor} (MC 1.21.11).
 */
@Mixin(SecondaryPoiSensor.class)
public abstract class SecondaryPoiSensorMixin {
    @Inject(
        method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/villager/Villager;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void tachyon$fastSecondaryPoiSearch(ServerLevel level, Villager villager, CallbackInfo ci) {
        if (level.getClass() != ServerLevel.class || villager.getClass() != Villager.class
            || ((Object) this).getClass() != SecondaryPoiSensor.class || !level.getServer().isSameThread()) {
            return;
        }
        Holder<VillagerProfession> profHolder = villager.getVillagerData().profession();
        if (profHolder == null || !profHolder.isBound()
            || Profiler.get() != InactiveProfiler.INSTANCE
            || !tachyon$touchReadyChunks(level, villager.blockPosition())) {
            return;
        }
        ImmutableSet<Block> secondaryPoi = profHolder.value().secondaryPoi();
        if (secondaryPoi.isEmpty()) {
            villager.getBrain().eraseMemory(MemoryModuleType.SECONDARY_JOB_SITE);
            ci.cancel();
            return;
        }

        BlockPos center = villager.blockPosition();
        int cx0 = center.getX();
        int cy0 = center.getY();
        int cz0 = center.getZ();
        int minY = level.getMinY();
        int maxY = level.getMaxY();
        ResourceKey<Level> dim = level.dimension();
        boolean singleMode = secondaryPoi.size() == 1;
        Block singleTarget = singleMode ? secondaryPoi.iterator().next() : null;
        boolean skipAirSection = singleMode
            ? (singleTarget != Blocks.AIR && singleTarget != Blocks.CAVE_AIR && singleTarget != Blocks.VOID_AIR)
            : (!secondaryPoi.contains(Blocks.AIR) && !secondaryPoi.contains(Blocks.CAVE_AIR) && !secondaryPoi.contains(Blocks.VOID_AIR));

        ArrayList<GlobalPos> found = null;
        LevelChunk cachedChunk = null;
        int cachedChunkX = Integer.MIN_VALUE;
        int cachedChunkZ = Integer.MIN_VALUE;
        LevelChunkSection cachedSection = null;
        int cachedSecIdx = Integer.MIN_VALUE;

        for (int dx = -4; dx <= 4; dx++) {
            int bx = cx0 + dx;
            int chX = bx >> 4;
            int lx = bx & 15;
            for (int dy = -2; dy <= 2; dy++) {
                int by = cy0 + dy;
                boolean inBounds = by >= minY && by <= maxY; // BL-54: MC 1.21.11 getMaxY() is inclusive!
                int secIdx = inBounds ? level.getSectionIndex(by) : -1;
                int ly = by & 15;
                for (int dz = -4; dz <= 4; dz++) {
                    int bz = cz0 + dz;
                    Block block;
                    if (!inBounds) {
                        block = Blocks.VOID_AIR;
                    } else {
                        int chZ = bz >> 4;
                        if (chX != cachedChunkX || chZ != cachedChunkZ) {
                            cachedChunk = level.getChunk(chX, chZ);
                            cachedChunkX = chX;
                            cachedChunkZ = chZ;
                            cachedSecIdx = Integer.MIN_VALUE;
                            cachedSection = null;
                        }
                        if (secIdx != cachedSecIdx) {
                            LevelChunkSection[] sections = cachedChunk.getSections();
                            cachedSection = (secIdx >= 0 && secIdx < sections.length) ? sections[secIdx] : null;
                            cachedSecIdx = secIdx;
                        }
                        if (cachedSection == null || (skipAirSection && cachedSection.hasOnlyAir())) {
                            continue;
                        }
                        block = cachedSection.getBlockState(lx, ly, bz & 15).getBlock();
                    }
                    if (singleMode ? (block == singleTarget) : secondaryPoi.contains(block)) {
                        if (found == null) {
                            found = new ArrayList<>();
                        }
                        found.add(GlobalPos.of(dim, new BlockPos(bx, by, bz)));
                    }
                }
            }
        }
        var brain = villager.getBrain();
        if (found != null) {
            brain.setMemory(MemoryModuleType.SECONDARY_JOB_SITE, found);
        } else {
            brain.eraseMemory(MemoryModuleType.SECONDARY_JOB_SITE);
        }
        ci.cancel();
    }

    @Unique
    private static boolean tachyon$touchReadyChunks(ServerLevel level, BlockPos center) {
        if (center.getY() + 2 < level.getMinY() || center.getY() - 2 > level.getMaxY()) {
            return true;
        }
        int xMin = (center.getX() - 4) >> 4;
        int xMax = (center.getX() + 4) >> 4;
        int zMin = (center.getZ() - 4) >> 4;
        int zMax = (center.getZ() + 4) >> 4;
        ServerChunkCache chunks = level.getChunkSource();
        for (int x = xMin; x <= xMax; x++) {
            for (int z = zMin; z <= zMax; z++) {
                if (!chunks.isPositionTicking(ChunkPos.pack(x, z))) return false;
            }
        }
        for (int x = xMin; x <= xMax; x++) {
            for (int z = zMin; z <= zMax; z++) {
                level.getChunk(x, z);
            }
        }
        return true;
    }
}
