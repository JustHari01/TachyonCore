package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import java.util.Collection;
import java.util.Optional;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Exact-precedence zero-stream recipe lookup on MC 1.21.11: eliminates {@code RecipeMap.getRecipesFor}
 * {@code Stream}/{@code filter}/{@code findFirst} allocations while preserving 100% Vanilla registration
 * order and always verifying {@code recipe.matches(input, level)} live (never memoizes match results).
 */
@Mixin(RecipeManager.class)
public abstract class RecipeManagerMixin {
    @Shadow
    private RecipeMap recipes;

    @Inject(
        method = "getRecipeFor(Lnet/minecraft/world/item/crafting/RecipeType;Lnet/minecraft/world/item/crafting/RecipeInput;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/crafting/RecipeHolder;)Ljava/util/Optional;",
        at = @At("HEAD"),
        cancellable = true
    )
    private <I extends RecipeInput, T extends Recipe<I>> void tachyon$orderedRecipeLookup(
        RecipeType<T> recipeType,
        I input,
        Level level,
        @Nullable RecipeHolder<T> lastRecipe,
        CallbackInfoReturnable<Optional<RecipeHolder<T>>> cir
    ) {
        if (!TachyonConfig.get().fastRecipeCacheEnabled || recipeType == null || input == null || level == null) {
            return;
        }
        if (input.isEmpty()) {
            cir.setReturnValue(Optional.empty());
            return;
        }
        if (lastRecipe != null && lastRecipe.value().matches(input, level)) {
            cir.setReturnValue(Optional.of(lastRecipe));
            return;
        }
        Collection<RecipeHolder<T>> live = this.recipes.byType(recipeType);
        for (RecipeHolder<T> holder : live) {
            if (holder.value().matches(input, level)) {
                cir.setReturnValue(Optional.of(holder));
                return;
            }
        }
        cir.setReturnValue(Optional.empty());
    }
}
