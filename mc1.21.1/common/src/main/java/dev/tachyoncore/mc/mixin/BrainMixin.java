package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.npc.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stationary 1x1 Enclosed Trading-Hall Villager Sensor Coalescer (MC 1.21.1).
 *
 * Cuts ~75% of Brain.tickSensors CPU overhead ONLY for unhurt, non-panicking adult Villagers
 * physically boxed in on all 4 horizontal faces (1x1 trading stalls). Open-air Iron Farms,
 * Villager Breeders, restocking behaviors, and player trades continue at full 20 TPS.
 */
@Mixin(Brain.class)
public abstract class BrainMixin<E extends LivingEntity> {
    @Shadow
    public abstract boolean hasMemoryValue(MemoryModuleType<?> type);

    @Unique
    private long tachyon$lastEnclosureCheckTick = -1000L;

    @Unique
    private boolean tachyon$cachedEnclosed = false;

    @Inject(method = "tickSensors", at = @At("HEAD"), cancellable = true)
    private void tachyon$coalesceEnclosedVillagerSensors(ServerLevel level, E owner, CallbackInfo ci) {
        if (!TachyonConfig.get().villagerSensorCoalescingEnabled || !(owner instanceof Villager villager)) {
            return;
        }
        if (villager.hurtTime > 0
            || villager.isBaby()
            || villager.isSleeping()
            || villager.isTrading()
            || villager.getDeltaMovement().horizontalDistanceSqr() >= 1.0e-6D
            || this.hasMemoryValue(MemoryModuleType.HURT_BY)
            || this.hasMemoryValue(MemoryModuleType.NEAREST_HOSTILE)) {
            this.tachyon$cachedEnclosed = false;
            return;
        }

        long tickNow = Math.max(level.getGameTime(), (long) villager.tickCount);
        if (this.tachyon$lastEnclosureCheckTick < 0L || (tickNow - this.tachyon$lastEnclosureCheckTick) >= 32L) {
            this.tachyon$lastEnclosureCheckTick = tickNow;
            this.tachyon$cachedEnclosed = tachyon$isBoxedIn1x1(level, villager.blockPosition());
        }
        if (!this.tachyon$cachedEnclosed) {
            return;
        }
        // Run sensors every 4th tick staggered by entity ID (cuts 75% of sensor CPU cleanly)
        if (((villager.tickCount + villager.getId()) & 3) != 0) {
            TickTelemetry.get().recordVillagerSensorSkip();
            ci.cancel();
        }
    }

    @Unique
    private static boolean tachyon$isBoxedIn1x1(ServerLevel level, BlockPos feetPos) {
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        int x = feetPos.getX();
        int y = feetPos.getY();
        int z = feetPos.getZ();
        return tachyon$isSideBlocked(level, probe, x + 1, y, z)
            && tachyon$isSideBlocked(level, probe, x - 1, y, z)
            && tachyon$isSideBlocked(level, probe, x, y, z + 1)
            && tachyon$isSideBlocked(level, probe, x, y, z - 1);
    }

    @Unique
    private static boolean tachyon$isSideBlocked(
        ServerLevel level,
        BlockPos.MutableBlockPos probe,
        int x,
        int y,
        int z
    ) {
        probe.set(x, y, z);
        if (!level.getBlockState(probe).getCollisionShape(level, probe).isEmpty()) {
            return true;
        }
        probe.set(x, y + 1, z);
        return !level.getBlockState(probe).getCollisionShape(level, probe).isEmpty();
    }
}
