package dev.tachyoncore.mc.mixin;

import com.google.common.collect.ImmutableSet;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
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
 * Equivalent empty-result branch of the vanilla secondary job site search. The Sensor still
 * runs on the original cadence and erases its memory on the due tick, even if it held stale data.
 */
@Mixin(SecondaryPoiSensor.class)
public abstract class SecondaryPoiSensorMixin {
    @Unique
    private static final AtomicBoolean TACHYON_EMPTY_SECONDARY_POI_RECEIPT =
        Boolean.getBoolean("tachyon.mmo.bench") && Boolean.getBoolean("tachyon.mmo.interactions")
            ? new AtomicBoolean() : null;

    @Inject(
        method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/Villager;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void tachyon$emptySecondaryPoiSearch(ServerLevel level, Villager villager, CallbackInfo ci) {
        if (level.getClass() != ServerLevel.class || villager.getClass() != Villager.class
                || ((Object) this).getClass() != SecondaryPoiSensor.class || !level.getServer().isSameThread()) {
            return;
        }
        VillagerProfession profession = villager.getVillagerData().getProfession();
        if (!tachyon$isVanillaProfession(profession)
                || level.getProfiler() != InactiveProfiler.INSTANCE
                || !tachyon$touchReadyChunks(level, villager.blockPosition())) {
            return;
        }
        ImmutableSet<Block> secondaryPoi = profession.secondaryPoi();
        if (secondaryPoi.isEmpty()) {
            var brain = villager.getBrain();
            boolean record = TACHYON_EMPTY_SECONDARY_POI_RECEIPT != null
                && TACHYON_EMPTY_SECONDARY_POI_RECEIPT.compareAndSet(false, true);
            boolean memoryWasPresent = record && brain.hasMemoryValue(MemoryModuleType.SECONDARY_JOB_SITE);
            brain.eraseMemory(MemoryModuleType.SECONDARY_JOB_SITE);
            if (record) {
                System.out.println("[TachyonSecondaryPoiCanary] reached=1 memoryWasPresent=" + memoryWasPresent
                    + " memoryNowAbsent=" + !brain.hasMemoryValue(MemoryModuleType.SECONDARY_JOB_SITE));
            }
            ci.cancel();
            return;
        }

        // BL-49d: Zero-BlockPos cached chunk-section scan for FARMER (and any non-empty secondaryPoi)
        // preserving exact Vanilla (dx: -4..4, dy: -2..2, dz: -4..4) GlobalPos order.
        BlockPos center = villager.blockPosition();
        int cx0 = center.getX();
        int cy0 = center.getY();
        int cz0 = center.getZ();
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight();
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
                boolean inBounds = by >= minY && by < maxY;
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
    private static boolean tachyon$isVanillaProfession(VillagerProfession profession) {
        return profession == VillagerProfession.NONE || profession == VillagerProfession.ARMORER
            || profession == VillagerProfession.BUTCHER || profession == VillagerProfession.CARTOGRAPHER
            || profession == VillagerProfession.CLERIC || profession == VillagerProfession.FARMER
            || profession == VillagerProfession.FISHERMAN || profession == VillagerProfession.FLETCHER
            || profession == VillagerProfession.LEATHERWORKER || profession == VillagerProfession.LIBRARIAN
            || profession == VillagerProfession.MASON || profession == VillagerProfession.NITWIT
            || profession == VillagerProfession.SHEPHERD || profession == VillagerProfession.TOOLSMITH
            || profession == VillagerProfession.WEAPONSMITH;
    }

    /**
     * A cold vanilla getBlockState may load a chunk and reenter server work. Do not shortcut it.
     * For the ready case, preserve the ordinary first getChunk on each column in native X/Z
     * order: even a ready chunk may receive a vanilla ticket on that lookup. The 9x9 footprint
     * spans at most four chunk columns, so ensuing block reads only repeat those lookups.
     */
    @Unique
    private static boolean tachyon$touchReadyChunks(ServerLevel level, BlockPos center) {
        if (center.getY() + 2 < level.getMinBuildHeight() || center.getY() - 2 >= level.getMaxBuildHeight()) {
            return true; // The entire native height range is outside build bounds; no chunk reads.
        }
        int xMin = (center.getX() - 4) >> 4;
        int xMax = (center.getX() + 4) >> 4;
        int zMin = (center.getZ() - 4) >> 4;
        int zMax = (center.getZ() + 4) >> 4;
        ServerChunkCache chunks = level.getChunkSource();
        for (int x = xMin; x <= xMax; x++) {
            for (int z = zMin; z <= zMax; z++) {
                if (!chunks.isPositionTicking(ChunkPos.asLong(x, z))) return false;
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
