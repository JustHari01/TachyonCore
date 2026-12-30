package dev.tachyoncore.mc.mixin;

import com.mojang.authlib.GameProfile;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonAsyncPlayerDataCache;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Off-Thread Pre-Login playerdata/<uuid>.dat Prefetcher & Smooth Login Pacer (MC 1.20.1).
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginPacketListenerMixin {
    @Shadow @Final MinecraftServer server;
    @Shadow @Nullable GameProfile gameProfile;
    @Shadow private int tick;

    @Inject(method = "handleAcceptedLogin", at = @At("HEAD"), cancellable = true)
    private void tachyon$prefetchAndPaceLogin(CallbackInfo ci) {
        TachyonConfig cfg = TachyonConfig.get();
        if (!cfg.asyncPlayerDataPrefetchEnabled || this.gameProfile == null || this.gameProfile.getId() == null) {
            return;
        }
        UUID id = this.gameProfile.getId();
        if (this.server == null || this.server.getPlayerList().getPlayer(id) == null) {
            TachyonAsyncPlayerDataCache.prefetch(id);
        }
        if (this.tick >= 400) {
            return;
        }
        if (TachyonAsyncPlayerDataCache.isPrefetchPending(id)
            || !TachyonAsyncPlayerDataCache.tryAcquireLoginSlot(TickTelemetry.get().getTickEpoch(), cfg.maxLoginsPerTick)) {
            ci.cancel();
        }
    }
}
