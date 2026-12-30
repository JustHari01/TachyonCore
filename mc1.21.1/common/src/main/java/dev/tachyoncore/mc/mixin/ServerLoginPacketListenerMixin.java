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
 * Off-Thread Pre-Login playerdata/<uuid>.dat Prefetcher & Smooth Login Pacer (MC 1.21.1).
 * Starts background GZip NBT decompression as soon as a player profile is verified and
 * paces mass-login bursts smoothly across ticks so 100+ simultaneous joins hold 20.0 TPS.
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginPacketListenerMixin {
    @Shadow @Final MinecraftServer server;
    @Shadow @Nullable private GameProfile authenticatedProfile;
    @Shadow private int tick;

    @Inject(method = "startClientVerification", at = @At("HEAD"))
    private void tachyon$prefetchPlayerDataEarly(GameProfile profile, CallbackInfo ci) {
        if (TachyonConfig.get().asyncPlayerDataPrefetchEnabled && profile != null && profile.getId() != null) {
            // BL-64c: Only read PlayerList.playersByUUID on the main server thread; on online-mode
            // "User Authenticator #N" threads, defer prefetch to main-thread verifyLoginAndFinishConnectionSetup.
            if (this.server == null || !this.server.isSameThread()
                || this.server.getPlayerList().getPlayer(profile.getId()) != null) {
                return;
            }
            TachyonAsyncPlayerDataCache.prefetch(profile.getId());
        }
    }

    @Inject(method = "verifyLoginAndFinishConnectionSetup", at = @At("HEAD"), cancellable = true)
    private void tachyon$paceMassLoginBurst(GameProfile profile, CallbackInfo ci) {
        TachyonConfig cfg = TachyonConfig.get();
        if (!cfg.asyncPlayerDataPrefetchEnabled || profile == null || profile.getId() == null) {
            return;
        }
        UUID id = profile.getId();
        if (this.server == null || this.server.getPlayerList().getPlayer(id) == null) {
            TachyonAsyncPlayerDataCache.prefetch(id);
        }
        if (this.tick >= 400) {
            return; // Never delay long enough to trigger 600-tick slow_login timeout
        }
        if (TachyonAsyncPlayerDataCache.isPrefetchPending(id)
            || !TachyonAsyncPlayerDataCache.tryAcquireLoginSlot(TickTelemetry.get().getTickEpoch(), cfg.maxLoginsPerTick)) {
            ci.cancel();
        }
    }
}
