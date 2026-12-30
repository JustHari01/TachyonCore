package dev.tachyoncore.mc.mixin;

import com.google.common.collect.Multimap;
import com.google.gson.JsonElement;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.mc.TachyonRecipeIndex;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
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
 * Exact-precedence recipe lookup: uses a lazily-built, reference-identity-keyed
 * {@link TachyonRecipeIndex} for stock Vanilla single-item recipes ({@code SingleRecipeInput})
 * and zero-stream ordered linear iteration for all other recipe types. Never memoizes match
 * outcomes and always verifies {@code recipe.matches(input, level)} live.
 */
@Mixin(RecipeManager.class)
public abstract class RecipeManagerMixin {
    @Shadow
    private Multimap<RecipeType<?>, RecipeHolder<?>> byType;

    @Shadow
    private <I extends RecipeInput,T extends Recipe<I>> Collection<RecipeHolder<T>> byType(RecipeType<T> type) {
        throw new AssertionError();
    }

    @Unique
    private volatile TachyonRecipeIndex tachyon$index;

    @Inject(method = "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V", at = @At("RETURN"))
    private void tachyon$invalidateIndexOnReload(
        Map<ResourceLocation, JsonElement> map,
        ResourceManager resourceManager,
        ProfilerFiller profiler,
        CallbackInfo ci
    ) {
        this.tachyon$index = null;
    }

    @Inject(method = "replaceRecipes", at = @At("RETURN"))
    private void tachyon$invalidateIndexOnReplace(Iterable<RecipeHolder<?>> recipes, CallbackInfo ci) {
        this.tachyon$index = null;
    }

    @Inject(
        method = "getRecipeFor(Lnet/minecraft/world/item/crafting/RecipeType;Lnet/minecraft/world/item/crafting/RecipeInput;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/crafting/RecipeHolder;)Ljava/util/Optional;",
        at = @At("HEAD"), cancellable = true
    )
    private <I extends RecipeInput, T extends Recipe<I>> void tachyon$orderedRecipeLookup(
        RecipeType<T> type, I input, Level level, @Nullable RecipeHolder<T> hint,
        CallbackInfoReturnable<Optional<RecipeHolder<T>>> result
    ) {
        if (!TachyonConfig.get().fastRecipeCacheEnabled || type==null || input==null || level==null) return;
        if (input.isEmpty()) {
            result.setReturnValue(Optional.empty());
            return;
        }
        if (hint!=null && hint.value().matches(input,level)) {
            result.setReturnValue(Optional.of(hint));
            return;
        }
        Collection<RecipeHolder<T>> live = this.<I,T>byType(type);
        if (input instanceof SingleRecipeInput single && !single.item().isEmpty()) {
            Multimap<RecipeType<?>, RecipeHolder<?>> mapRef = this.byType;
            TachyonRecipeIndex idx = this.tachyon$index;
            if (idx == null || !idx.matches(mapRef)) {
                idx = new TachyonRecipeIndex(mapRef);
                this.tachyon$index = idx;
            }
            Optional<RecipeHolder<T>> fast = idx.lookupSingleItem(type, single, level, live);
            if (fast != null) {
                result.setReturnValue(fast);
                return;
            }
        }
        for (RecipeHolder<T> recipe : live) {
            if (recipe.value().matches(input,level)) {
                result.setReturnValue(Optional.of(recipe));
                return;
            }
        }
        result.setReturnValue(Optional.empty());
    }
}
