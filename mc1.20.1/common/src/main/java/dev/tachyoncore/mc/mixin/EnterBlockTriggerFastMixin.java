package dev.tachyoncore.mc.mixin;

import java.util.Set;
import net.minecraft.advancements.CriterionTrigger;
import net.minecraft.advancements.critereon.EnterBlockTrigger;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zero-allocation pre-filter for {@link EnterBlockTrigger#trigger} (MC 1.20.1):
 * skips {@code EntityPredicate.createContext} ({@code LootParams$Builder} + {@code IdentityHashMap(64)})
 * when none of the player's active advancement listeners match {@code state} (e.g., {@code Blocks.AIR}).
 */
@Mixin(value = EnterBlockTrigger.class, priority = 900)
public abstract class EnterBlockTriggerFastMixin {
    @Inject(
        method = "trigger(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/block/state/BlockState;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    @SuppressWarnings("unchecked")
    private void tachyon$preFilterEnterBlockListeners(ServerPlayer player, BlockState state, CallbackInfo ci) {
        if (player == null || state == null) {
            return;
        }
        Set<?> listeners = ((SimpleCriterionTriggerAccessor) this).tachyon$getPlayers().get(player.getAdvancements());
        if (listeners == null || listeners.isEmpty()) {
            ci.cancel();
            return;
        }
        for (Object obj : listeners) {
            CriterionTrigger.Listener<EnterBlockTrigger.TriggerInstance> listener =
                (CriterionTrigger.Listener<EnterBlockTrigger.TriggerInstance>) obj;
            if (listener.getTriggerInstance().matches(state)) {
                return;
            }
        }
        ci.cancel();
    }
}
