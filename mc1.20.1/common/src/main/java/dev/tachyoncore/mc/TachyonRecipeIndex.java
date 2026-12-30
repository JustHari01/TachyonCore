package dev.tachyoncore.mc;

import com.mojang.datafixers.util.Pair;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CampfireCookingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleItemRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;

/**
 * Exact-precedence, reference-identity-keyed {@code Item -> Entry[]} index for stock Vanilla
 * single-item recipes on MC 1.20.1 (lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>NEVER memoizes match results: every candidate still executes {@code recipe.matches(container, level)}
 * in exact {@code byType} registration order.
 */
public final class TachyonRecipeIndex {
    private static final AtomicLong GLOBAL_EPOCH = new AtomicLong(1L);
    private static volatile Predicate<Ingredient> customIngredientPredicate = ing -> false;

    private final Map<RecipeType<?>, Map<ResourceLocation, Recipe<?>>> sourceMap;
    private final long epoch;
    private final ConcurrentHashMap<RecipeType<?>, TypeIndex> byType = new ConcurrentHashMap<>(8);

    private static final TypeIndex UNINDEXED = new TypeIndex(null, null);

    private static final class Entry {
        final ResourceLocation id;
        final Recipe<?> recipe;

        Entry(ResourceLocation id, Recipe<?> recipe) {
            this.id = id;
            this.recipe = recipe;
        }
    }

    private static final class TypeIndex {
        /** Values are either a single Entry or an Entry[] in exact byType order. */
        final IdentityHashMap<Item, Object> prefixByItem;
        final Entry[] tail;

        TypeIndex(IdentityHashMap<Item, Object> prefixByItem, Entry[] tail) {
            this.prefixByItem = prefixByItem;
            this.tail = tail;
        }
    }

    public TachyonRecipeIndex(Map<RecipeType<?>, Map<ResourceLocation, Recipe<?>>> sourceMap) {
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

    public boolean matches(Map<RecipeType<?>, Map<ResourceLocation, Recipe<?>>> liveMap) {
        return this.sourceMap == liveMap && this.epoch == GLOBAL_EPOCH.get();
    }

    @SuppressWarnings("unchecked")
    public <C extends Container, T extends Recipe<C>> Optional<T> lookupSingleItem(
        RecipeType<T> type,
        C container,
        Level level,
        Map<ResourceLocation, T> liveMap
    ) {
        Entry matched = findEntry(type, container, level, liveMap);
        if (matched == UNINDEXED_SENTINEL) {
            return null;
        }
        return matched == null ? Optional.empty() : Optional.of((T) matched.recipe);
    }

    @SuppressWarnings("unchecked")
    public <C extends Container, T extends Recipe<C>> Optional<Pair<ResourceLocation, T>> lookupSingleItemPair(
        RecipeType<T> type,
        C container,
        Level level,
        Map<ResourceLocation, T> liveMap
    ) {
        Entry matched = findEntry(type, container, level, liveMap);
        if (matched == UNINDEXED_SENTINEL) {
            return null;
        }
        return matched == null ? Optional.empty() : Optional.of(Pair.of(matched.id, (T) matched.recipe));
    }

    private static final Entry UNINDEXED_SENTINEL = new Entry(null, null);

    @SuppressWarnings("unchecked")
    private <C extends Container, T extends Recipe<C>> Entry findEntry(
        RecipeType<T> type,
        C container,
        Level level,
        Map<ResourceLocation, T> liveMap
    ) {
        if (container.getContainerSize() < 1) {
            return UNINDEXED_SENTINEL;
        }
        ItemStack slot0 = container.getItem(0);
        if (slot0 == null || slot0.isEmpty()) {
            return UNINDEXED_SENTINEL;
        }
        TypeIndex idx = this.byType.get(type);
        if (idx == null) {
            idx = buildTypeIndex(liveMap);
            this.byType.putIfAbsent(type, idx);
        }
        if (idx == UNINDEXED) {
            return UNINDEXED_SENTINEL;
        }
        Item item = slot0.getItem();
        Object entry = idx.prefixByItem.get(item);
        if (entry != null) {
            if (entry instanceof Entry single) {
                if (((T) single.recipe).matches(container, level)) {
                    return single;
                }
            } else {
                Entry[] arr = (Entry[]) entry;
                for (int i = 0, n = arr.length; i < n; i++) {
                    Entry e = arr[i];
                    if (((T) e.recipe).matches(container, level)) {
                        return e;
                    }
                }
            }
        }
        Entry[] tail = idx.tail;
        for (int i = 0, n = tail.length; i < n; i++) {
            Entry e = tail[i];
            if (((T) e.recipe).matches(container, level)) {
                return e;
            }
        }
        return null;
    }

    private static <T extends Recipe<?>> TypeIndex buildTypeIndex(Map<ResourceLocation, T> liveMap) {
        if (liveMap == null || liveMap.isEmpty()) {
            return UNINDEXED;
        }
        IdentityHashMap<Item, Object> map = new IdentityHashMap<>(Math.max(32, liveMap.size()));
        ArrayList<Entry> tailList = null;
        int indexedCount = 0;

        for (Map.Entry<ResourceLocation, T> me : liveMap.entrySet()) {
            Entry entry = new Entry(me.getKey(), me.getValue());
            if (tailList != null) {
                tailList.add(entry);
                continue;
            }
            Ingredient ing = extractStockSingleIngredient(me.getValue());
            if (ing == null) {
                tailList = new ArrayList<>();
                tailList.add(entry);
                continue;
            }
            ItemStack[] stacks = ing.getItems();
            if (stacks == null || stacks.length == 0) {
                tailList = new ArrayList<>();
                tailList.add(entry);
                continue;
            }
            indexedCount++;
            for (int i = 0, n = stacks.length; i < n; i++) {
                ItemStack stack = stacks[i];
                if (stack == null || stack.isEmpty()) {
                    continue;
                }
                addCandidate(map, stack.getItem(), entry);
            }
        }

        if (indexedCount == 0) {
            return UNINDEXED;
        }
        Entry[] tail = tailList == null ? new Entry[0] : tailList.toArray(new Entry[0]);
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

    private static void addCandidate(IdentityHashMap<Item, Object> map, Item item, Entry entry) {
        Object existing = map.get(item);
        if (existing == null) {
            map.put(item, entry);
            return;
        }
        if (existing == entry) {
            return;
        }
        if (existing instanceof Entry prev) {
            map.put(item, new Entry[]{prev, entry});
            return;
        }
        Entry[] arr = (Entry[]) existing;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == entry) {
                return;
            }
        }
        Entry[] grown = new Entry[arr.length + 1];
        System.arraycopy(arr, 0, grown, 0, arr.length);
        grown[arr.length] = entry;
        map.put(item, grown);
    }
}
