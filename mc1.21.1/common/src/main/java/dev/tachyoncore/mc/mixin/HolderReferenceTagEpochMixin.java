package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPathHelper;
import java.util.Collection;
import net.minecraft.core.Holder;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Invalidates tag-epoch pathfinding metadata on {@code BlockBehaviour.BlockStateBase} whenever
 * server or datapack tags bind/reload ({@code BL-73}).
 */
@Mixin(Holder.Reference.class)
public abstract class HolderReferenceTagEpochMixin<T> {
    @Inject(method = "bindTags", at = {@At("HEAD"), @At("RETURN")})
    private void tachyon$onBindTags(Collection<TagKey<T>> tags, CallbackInfo ci) {
        TachyonPathHelper.bumpTagEpoch();
    }
}
