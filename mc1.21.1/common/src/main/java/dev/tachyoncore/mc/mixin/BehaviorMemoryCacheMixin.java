package dev.tachyoncore.mc.mixin;

import java.util.Map;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Flattens {@code Behavior.entryCondition} into immutable parallel arrays during {@code <init>}
 * for vanilla {@code net.minecraft.*} behaviors so {@code hasRequiredMemories} avoids
 * {@code entrySet()} iterator allocation while remaining 100% thread-safe across parallel waves
 * (no mutable per-behavior cache fields — see BL-45).
 */
@Mixin(Behavior.class)
public abstract class BehaviorMemoryCacheMixin<E extends LivingEntity> {
    @Shadow @Final protected Map<MemoryModuleType<?>, MemoryStatus> entryCondition;

    @Unique private boolean tachyon$vanillaBehavior;
    @Unique private MemoryModuleType<?>[] tachyon$condTypes;
    @Unique private MemoryStatus[] tachyon$condStatuses;

    @Inject(method = "<init>(Ljava/util/Map;II)V", at = @At("RETURN"))
    private void tachyon$initEntryConditionCache(
        Map<MemoryModuleType<?>, MemoryStatus> entryCondition,
        int minDuration,
        int maxDuration,
        CallbackInfo ci
    ) {
        if (entryCondition == null || !((Object) this).getClass().getName().startsWith("net.minecraft.")) {
            return;
        }
        this.tachyon$vanillaBehavior = true;
        int size = entryCondition.size();
        if (size == 0) {
            return;
        }
        MemoryModuleType<?>[] types = new MemoryModuleType<?>[size];
        MemoryStatus[] statuses = new MemoryStatus[size];
        int i = 0;
        for (Map.Entry<MemoryModuleType<?>, MemoryStatus> entry : entryCondition.entrySet()) {
            types[i] = entry.getKey();
            statuses[i] = entry.getValue();
            i++;
        }
        this.tachyon$condTypes = types;
        this.tachyon$condStatuses = statuses;
    }

    @Inject(method = "hasRequiredMemories", at = @At("HEAD"), cancellable = true)
    private void tachyon$fastHasRequiredMemories(E owner, CallbackInfoReturnable<Boolean> cir) {
        if (!this.tachyon$vanillaBehavior) {
            if (this.entryCondition.isEmpty()) {
                cir.setReturnValue(true);
            }
            return;
        }
        MemoryModuleType<?>[] types = this.tachyon$condTypes;
        if (types == null) {
            cir.setReturnValue(true);
            return;
        }
        Brain<?> brain = owner.getBrain();
        MemoryStatus[] statuses = this.tachyon$condStatuses;
        for (int i = 0, n = types.length; i < n; i++) {
            if (!brain.checkMemory(types[i], statuses[i])) {
                cir.setReturnValue(false);
                return;
            }
        }
        cir.setReturnValue(true);
    }
}
