package dev.tachyoncore.mc.mixin;

import com.mojang.datafixers.DataFixer;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonAsyncPlayerDataCache;
import java.io.File;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerDataStorage.class)
public abstract class PlayerDataStorageMixin {
    @Shadow @Final private File playerDir;
    @Shadow @Final protected DataFixer fixerUpper;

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

    @Inject(method = "load", at = @At("HEAD"), cancellable = true)
    private void tachyon$consumePrefetchedPlayerData(
        Player player,
        CallbackInfoReturnable<CompoundTag> cir
    ) {
        if (!TachyonConfig.get().asyncPlayerDataPrefetchEnabled || player == null) {
            return;
        }
        Optional<CompoundTag> prefetched = TachyonAsyncPlayerDataCache.consume(this.playerDir, player.getUUID());
        if (prefetched == null || prefetched.isEmpty()) {
            return;
        }
        CompoundTag tag = prefetched.get();
        int dataVer = NbtUtils.getDataVersion(tag, -1);
        CompoundTag updated = DataFixTypes.PLAYER.updateToCurrentVersion(this.fixerUpper, tag, dataVer);
        player.load(updated);
        // BL-58: Fire Forge PlayerEvent.LoadFromFile on cache hit (no-op on Fabric)
        TachyonAsyncPlayerDataCache.firePostPlayerLoadHook(player, this.playerDir, player.getUUID().toString());
        cir.setReturnValue(updated);
    }
}
