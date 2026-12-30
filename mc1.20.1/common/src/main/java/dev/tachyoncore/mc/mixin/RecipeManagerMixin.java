package dev.tachyoncore.mc.mixin;

import com.google.gson.JsonElement;
import com.mojang.datafixers.util.Pair;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonRecipeIndex;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.Container;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Exact-precedence recipe lookup for MC 1.20.1: uses a lazily-built, reference-identity-keyed
 * {@link TachyonRecipeIndex} for stock Vanilla single-item recipes and zero-stream ordered
 * linear iteration for all other recipe types. Never memoizes match outcomes and always verifies
 * {@code recipe.matches(container, level)} live.
 */
@Mixin(RecipeManager.class)
public abstract class RecipeManagerMixin {
    @Shadow
    private Map<RecipeType<?>, Map<ResourceLocation, Recipe<?>>> recipes;

    @Shadow
    private <C extends Container, T extends Recipe<C>> Map<ResourceLocation, T> byType(RecipeType<T> type) {
        throw new AssertionError();
    }

    @Unique
    private volatile TachyonRecipeIndex tachyon$index;

    @Inject(
        method = "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
        at = @At("RETURN")
    )
    private void tachyon$invalidateIndexOnReload(
        Map<ResourceLocation, JsonElement> map,
        ResourceManager resourceManager,
        ProfilerFiller profiler,
        CallbackInfo ci
    ) {
        this.tachyon$index = null;
    }

    @Inject(method = "replaceRecipes", at = @At("RETURN"))
    private void tachyon$invalidateIndexOnReplace(Iterable<Recipe<?>> recipes, CallbackInfo ci) {
        this.tachyon$index = null;
    }

    @Inject(
        method = "getRecipeFor(Lnet/minecraft/world/item/crafting/RecipeType;Lnet/minecraft/world/Container;Lnet/minecraft/world/level/Level;)Ljava/util/Optional;",
        at = @At("HEAD"),
        cancellable = true
    )
    private <C extends Container, T extends Recipe<C>> void tachyon$orderedRecipeLookup(
        RecipeType<T> type,
        C container,
        Level level,
        CallbackInfoReturnable<Optional<T>> cir
    ) {
        if (!TachyonConfig.get().fastRecipeCacheEnabled || type == null || container == null || level == null) {
            return;
        }
        Map<ResourceLocation, T> live = this.byType(type);
        if (live.isEmpty()) {
            cir.setReturnValue(Optional.empty());
            return;
        }
        Map<RecipeType<?>, Map<ResourceLocation, Recipe<?>>> mapRef = this.recipes;
        TachyonRecipeIndex idx = this.tachyon$index;
        if (idx == null || !idx.matches(mapRef)) {
            idx = new TachyonRecipeIndex(mapRef);
            this.tachyon$index = idx;
        }
        Optional<T> fast = idx.lookupSingleItem(type, container, level, live);
        if (fast != null) {
            cir.setReturnValue(fast);
            return;
        }
        for (T recipe : live.values()) {
            if (recipe.matches(container, level)) {
                cir.setReturnValue(Optional.of(recipe));
                return;
            }
        }
        cir.setReturnValue(Optional.empty());
    }

    @Inject(
        method = "getRecipeFor(Lnet/minecraft/world/item/crafting/RecipeType;Lnet/minecraft/world/Container;Lnet/minecraft/world/level/Level;Lnet/minecraft/resources/ResourceLocation;)Ljava/util/Optional;",
        at = @At("HEAD"),
        cancellable = true
    )
    private <C extends Container, T extends Recipe<C>> void tachyon$orderedRecipeLookupWithHint(
        RecipeType<T> type,
        C container,
        Level level,
        @Nullable ResourceLocation lastRecipe,
        CallbackInfoReturnable<Optional<Pair<ResourceLocation, T>>> cir
    ) {
        if (!TachyonConfig.get().fastRecipeCacheEnabled || type == null || container == null || level == null) {
            return;
        }
        Map<ResourceLocation, T> live = this.byType(type);
        if (lastRecipe != null) {
            T hint = live.get(lastRecipe);
            if (hint != null && hint.matches(container, level)) {
                cir.setReturnValue(Optional.of(Pair.of(lastRecipe, hint)));
                return;
            }
        }
        if (live.isEmpty()) {
            cir.setReturnValue(Optional.empty());
            return;
        }
        Map<RecipeType<?>, Map<ResourceLocation, Recipe<?>>> mapRef = this.recipes;
        TachyonRecipeIndex idx = this.tachyon$index;
        if (idx == null || !idx.matches(mapRef)) {
            idx = new TachyonRecipeIndex(mapRef);
            this.tachyon$index = idx;
        }
        Optional<Pair<ResourceLocation, T>> fast = idx.lookupSingleItemPair(type, container, level, live);
        if (fast != null) {
            cir.setReturnValue(fast);
            return;
        }
        for (Map.Entry<ResourceLocation, T> entry : live.entrySet()) {
            if (entry.getValue().matches(container, level)) {
                cir.setReturnValue(Optional.of(Pair.of(entry.getKey(), entry.getValue())));
                return;
            }
        }
        cir.setReturnValue(Optional.empty());
    }
}
