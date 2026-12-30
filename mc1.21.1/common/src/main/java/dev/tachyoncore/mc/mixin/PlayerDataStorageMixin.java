package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonAsyncPlayerDataCache;
import java.io.File;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Serves off-thread prefetched playerdata/<uuid>.dat CompoundTags in ~50ns on Main Thread
 * while preserving vanilla DataFixTypes.PLAYER updates, .dat_old backups, and save invalidation.
 */
@Mixin(PlayerDataStorage.class)
public abstract class PlayerDataStorageMixin {
    @Shadow @Final private File playerDir;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tachyon$registerPlayerDir(CallbackInfo ci) {
        TachyonAsyncPlayerDataCache.registerPlayerDir(this.playerDir);
    }

    // Invalidate reads started before the save AND reads racing its file replacement.
    @Inject(method = "save", at = {@At("HEAD"), @At("RETURN")})
    private void tachyon$invalidateOnSave(Player player, CallbackInfo ci) {
        if (player != null) {
            TachyonAsyncPlayerDataCache.invalidate(player.getUUID());
        }
    }

    @Inject(
        method = "load(Lnet/minecraft/world/entity/player/Player;Ljava/lang/String;)Ljava/util/Optional;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void tachyon$consumePrefetchedPlayerData(
        Player player,
        String suffix,
        CallbackInfoReturnable<Optional<CompoundTag>> cir
    ) {
        if (!TachyonConfig.get().asyncPlayerDataPrefetchEnabled || player == null || !".dat".equals(suffix)) {
            return;
        }
        Optional<CompoundTag> prefetched = TachyonAsyncPlayerDataCache.consume(this.playerDir, player.getUUID());
        if (prefetched != null) {
            cir.setReturnValue(prefetched);
        }
    }
}
