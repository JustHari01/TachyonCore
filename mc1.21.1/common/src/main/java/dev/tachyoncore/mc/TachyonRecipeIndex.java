package dev.tachyoncore.mc;

import com.google.common.collect.Multimap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleItemRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;

/**
 * Exact-precedence, reference-identity-keyed {@code Item -> RecipeHolder[]} index for stock
 * Vanilla single-item recipes (lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>NEVER memoizes match results: every candidate still executes {@code recipe.matches(input, level)}
 * in exact {@code byType} registration order. Only the contiguous prefix of stock Vanilla
 * {@code SmeltingRecipe / BlastingRecipe / SmokingRecipe / CampfireCookingRecipe / StonecutterRecipe}
 * entries with non-custom {@code Ingredient.class} is indexed by {@code Item}; any custom recipe
 * (and everything after it) lives in {@code tail} so precedence is 100% identical to linear scan.
 * Built lazily per {@code RecipeType} on first lookup (after tags bind) and invalidated whenever
 * {@code byType} reference changes or {@link #invalidateGlobal()} is called.
 */
public final class TachyonRecipeIndex {
    private static final AtomicLong GLOBAL_EPOCH = new AtomicLong(1L);
    private static volatile Predicate<Ingredient> customIngredientPredicate = ing -> false;

    private final Multimap<RecipeType<?>, RecipeHolder<?>> sourceMap;
    private final long epoch;
    private final ConcurrentHashMap<RecipeType<?>, TypeIndex> byType = new ConcurrentHashMap<>(8);

    private static final TypeIndex UNINDEXED = new TypeIndex(null, null);

    private static final class TypeIndex {
        /** Values are either a single RecipeHolder<?> or a RecipeHolder<?>[] in exact byType order. */
        final IdentityHashMap<Item, Object> prefixByItem;
        final RecipeHolder<?>[] tail;

        TypeIndex(IdentityHashMap<Item, Object> prefixByItem, RecipeHolder<?>[] tail) {
            this.prefixByItem = prefixByItem;
            this.tail = tail;
        }
    }

    public TachyonRecipeIndex(Multimap<RecipeType<?>, RecipeHolder<?>> sourceMap) {
        this.sourceMap = sourceMap;
        this.epoch = GLOBAL_EPOCH.get();
    }

    public static void registerCustomIngredientPredicate(Predicate<Ingredient> predicate) {
        if (predicate != null) {
            customIngredientPredicate = predicate;
        }
    }

    public static void invalidateGlobal() {
        GLOBAL_EPOCH.incrementAndGet();
    }

    public boolean matches(Multimap<RecipeType<?>, RecipeHolder<?>> liveMap) {
        return this.sourceMap == liveMap && this.epoch == GLOBAL_EPOCH.get();
    }

    @SuppressWarnings("unchecked")
    public <I extends RecipeInput, T extends Recipe<I>> Optional<RecipeHolder<T>> lookupSingleItem(
        RecipeType<T> type,
        SingleRecipeInput input,
        Level level,
        Collection<RecipeHolder<T>> liveRecipes
    ) {
        TypeIndex idx = this.byType.get(type);
        if (idx == null) {
            idx = buildTypeIndex(liveRecipes);
            this.byType.putIfAbsent(type, idx);
        }
        if (idx == UNINDEXED) {
            return null; // Caller falls back to ordered linear scan
        }
        Item item = input.item().getItem();
        Object entry = idx.prefixByItem.get(item);
        if (entry != null) {
            if (entry instanceof RecipeHolder<?> single) {
                RecipeHolder<T> holder = (RecipeHolder<T>) single;
                if (holder.value().matches((I) input, level)) {
                    return Optional.of(holder);
                }
            } else {
                RecipeHolder<?>[] arr = (RecipeHolder<?>[]) entry;
                for (int i = 0, n = arr.length; i < n; i++) {
                    RecipeHolder<T> holder = (RecipeHolder<T>) arr[i];
                    if (holder.value().matches((I) input, level)) {
                        return Optional.of(holder);
                    }
                }
            }
        }
        RecipeHolder<?>[] tail = idx.tail;
        for (int i = 0, n = tail.length; i < n; i++) {
            RecipeHolder<T> holder = (RecipeHolder<T>) tail[i];
            if (holder.value().matches((I) input, level)) {
                return Optional.of(holder);
            }
        }
        return Optional.empty();
    }

    private static <T extends Recipe<?>> TypeIndex buildTypeIndex(Collection<RecipeHolder<T>> recipes) {
        if (recipes == null || recipes.isEmpty()) {
            return UNINDEXED;
        }
        IdentityHashMap<Item, Object> map = new IdentityHashMap<>(Math.max(32, recipes.size()));
        ArrayList<RecipeHolder<?>> tailList = null;
        int indexedCount = 0;

        for (RecipeHolder<T> holder : recipes) {
            if (tailList != null) {
                tailList.add(holder);
                continue;
            }
            Ingredient ing = extractStockSingleIngredient(holder.value());
            if (ing == null) {
                tailList = new ArrayList<>();
                tailList.add(holder);
                continue;
            }
            ItemStack[] stacks = ing.getItems();
            if (stacks == null || stacks.length == 0) {
                // Empty or not-yet-bound tag ingredient: stop prefix here so future tag binds stay exact
                tailList = new ArrayList<>();
                tailList.add(holder);
                continue;
            }
            indexedCount++;
            for (int i = 0, n = stacks.length; i < n; i++) {
                ItemStack stack = stacks[i];
                if (stack == null || stack.isEmpty()) {
                    continue;
                }
                addCandidate(map, stack.getItem(), holder);
            }
        }

        if (indexedCount == 0) {
            return UNINDEXED;
        }
        RecipeHolder<?>[] tail = tailList == null ? new RecipeHolder<?>[0] : tailList.toArray(new RecipeHolder<?>[0]);
        return new TypeIndex(map, tail);
    }

    private static Ingredient extractStockSingleIngredient(Recipe<?> recipe) {
        if (recipe == null) {
            return null;
        }
        Class<?> cls = recipe.getClass();
        Ingredient ing = null;
        if (cls == SmeltingRecipe.class
            || cls == BlastingRecipe.class
            || cls == SmokingRecipe.class
            || cls == CampfireCookingRecipe.class) {
            var list = ((AbstractCookingRecipe) recipe).getIngredients();
            if (list.size() == 1) {
                ing = list.get(0);
            }
        } else if (cls == StonecutterRecipe.class) {
            var list = ((SingleItemRecipe) recipe).getIngredients();
            if (list.size() == 1) {
                ing = list.get(0);
            }
        }
        if (ing == null || ing.getClass() != Ingredient.class || ing.isEmpty() || customIngredientPredicate.test(ing)) {
            return null;
        }
        return ing;
    }

    private static void addCandidate(IdentityHashMap<Item, Object> map, Item item, RecipeHolder<?> holder) {
        Object existing = map.get(item);
        if (existing == null) {
            map.put(item, holder);
            return;
        }
        if (existing == holder) {
            return;
        }
        if (existing instanceof RecipeHolder<?> prev) {
            map.put(item, new RecipeHolder<?>[]{prev, holder});
            return;
        }
        RecipeHolder<?>[] arr = (RecipeHolder<?>[]) existing;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == holder) {
                return;
            }
        }
        RecipeHolder<?>[] grown = new RecipeHolder<?>[arr.length + 1];
        System.arraycopy(arr, 0, grown, 0, arr.length);
        grown[arr.length] = holder;
        map.put(item, grown);
    }
}
