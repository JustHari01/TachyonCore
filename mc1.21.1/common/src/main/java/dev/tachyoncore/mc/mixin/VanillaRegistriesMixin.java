package dev.tachyoncore.mc.mixin;

import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Memoizes {@link VanillaRegistries#createLookup()} once constructed.
 *
 * <p>The built {@link HolderLookup.Provider} is immutable and derived solely from
 * {@code BuiltInRegistries.REGISTRY} and the static {@code VanillaRegistries.BUILDER}.
 * NeoForge's {@code VanillaConnectionNetworkFilter.filterCommandList} invokes
 * {@code createLookup()} on every vanilla player join (~46 ms and ~55 MiB each);
 * caching the immutable provider eliminates repeated reconstruction across concurrent logins.
 */
@Mixin(value = VanillaRegistries.class, priority = 450)
public abstract class VanillaRegistriesMixin {
    @Unique
    private static volatile HolderLookup.Provider tachyon$cachedProvider;

    @Inject(
        method = "createLookup()Lnet/minecraft/core/HolderLookup$Provider;",
        at = @At("HEAD"),
        cancellable = true,
        require = 1
    )
    private static void tachyon$getCachedLookup(CallbackInfoReturnable<HolderLookup.Provider> cir) {
        HolderLookup.Provider cached = tachyon$cachedProvider;
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(
        method = "createLookup()Lnet/minecraft/core/HolderLookup$Provider;",
        at = @At("RETURN"),
        cancellable = true,
        require = 1
    )
    private static void tachyon$cacheCreatedLookup(CallbackInfoReturnable<HolderLookup.Provider> cir) {
        HolderLookup.Provider built = cir.getReturnValue();
        if (built == null) {
            return;
        }
        HolderLookup.Provider existing = tachyon$cachedProvider;
        if (existing == null) {
            synchronized (VanillaRegistriesMixin.class) {
                existing = tachyon$cachedProvider;
                if (existing == null) {
                    tachyon$cachedProvider = built;
                    return;
                }
            }
        }
        if (existing != built) {
            cir.setReturnValue(existing);
        }
    }
}
