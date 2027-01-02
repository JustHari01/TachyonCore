package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonAsyncPlayerDataCache;
import java.io.File;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.players.NameAndId;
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
 * Consumes pre-read player .dat NBT from TachyonAsyncPlayerDataCache during PlayerDataStorage.load
 * and invalidates any stale prefetched entry immediately on PlayerDataStorage.save (`BL-26`, MC 1.21.11).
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
    private void tachyon$invalidatePrefetchOnSave(Player player, CallbackInfo ci) {
        if (player != null) {
            TachyonAsyncPlayerDataCache.invalidate(player.getUUID());
        }
    }

    @Inject(
        method = "load(Lnet/minecraft/server/players/NameAndId;Ljava/lang/String;)Ljava/util/Optional;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void tachyon$consumePrefetchedPlayerNbt(
        NameAndId nameAndId,
        String suffix,
        CallbackInfoReturnable<Optional<CompoundTag>> cir
    ) {
        if (!TachyonConfig.get().asyncPlayerDataPrefetchEnabled || nameAndId == null || !".dat".equals(suffix)) {
            return;
        }
        Optional<CompoundTag> prefetched = TachyonAsyncPlayerDataCache.consume(this.playerDir, nameAndId.id());
        if (prefetched != null) {
            cir.setReturnValue(prefetched);
        }
    }
}
