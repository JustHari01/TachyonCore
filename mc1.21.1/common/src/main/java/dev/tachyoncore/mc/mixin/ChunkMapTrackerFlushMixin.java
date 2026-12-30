package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonTrackerFlushScope;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Brackets {@link ChunkMap#tick()} with {@link TachyonTrackerFlushScope} so all entity-tracker
 * packets sent to each player in one tick coalesce into a single Netty event-loop wakeup &amp;
 * TCP flush ({@code BL-75d}).
 */
@Mixin(value = ChunkMap.class, priority = 900)
public abstract class ChunkMapTrackerFlushMixin {
    @Inject(method = "tick()V", at = @At("HEAD"))
    private void tachyon$beginTrackerFlushScope(CallbackInfo ci) {
        TachyonTrackerFlushScope.begin();
    }

    @Inject(method = "tick()V", at = @At("RETURN"))
    private void tachyon$endTrackerFlushScope(CallbackInfo ci) {
        TachyonTrackerFlushScope.endAndFlush();
    }
}
