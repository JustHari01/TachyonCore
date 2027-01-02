package dev.tachyoncore.mc.mixin;

import com.mojang.authlib.GameProfile;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonAsyncPlayerDataCache;
import java.io.File;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.world.level.storage.LevelResource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Triggers asynchronous off-thread playerdata/<uuid>.dat prefetch as soon as client login
 * verification starts AND paces mass-login bursts per tick (`BL-26`, MC 1.21.11 AuthLib 7 `GameProfile.id()`).
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginPacketListenerMixin {
    @Shadow @Final MinecraftServer server;
    @Shadow private int tick;

    @Inject(method = "startOfflineClientVerification", at = @At("HEAD"))
    private void tachyon$prefetchPlayerNbtOnLogin(GameProfile authenticatedProfile, CallbackInfo ci) {
        if (!TachyonConfig.get().asyncPlayerDataPrefetchEnabled
            || authenticatedProfile == null
            || authenticatedProfile.id() == null
            || this.server == null) {
            return;
        }
        // BL-64c: Only read PlayerList.playersByUUID on the main server thread; on online-mode
        // "User Authenticator #N" threads, defer prefetch to main-thread verifyLoginAndFinishConnectionSetup.
        if (!this.server.isSameThread() || this.server.getPlayerList().getPlayer(authenticatedProfile.id()) != null) {
            return;
        }
        File playerDir = this.server.getWorldPath(LevelResource.PLAYER_DATA_DIR).toFile();
        TachyonAsyncPlayerDataCache.prefetch(playerDir, authenticatedProfile.id());
    }

    @Inject(method = "verifyLoginAndFinishConnectionSetup", at = @At("HEAD"), cancellable = true)
    private void tachyon$paceMassLoginBurst(GameProfile profile, CallbackInfo ci) {
        TachyonConfig cfg = TachyonConfig.get();
        if (!cfg.asyncPlayerDataPrefetchEnabled || profile == null || profile.id() == null) {
            return;
        }
        UUID id = profile.id();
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
