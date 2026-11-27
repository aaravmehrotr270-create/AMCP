package com.player2.playerengine.tasks.crafting.resolver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;

public final class RecipeAccessImpl implements RecipeAccess {
   private static final Map<RecipeManager, CachedCraftingIndex> INDEX_CACHE = new WeakHashMap<>();

   private static final class CachedCraftingIndex {
      final int holderCount;
      final RegistryAccess registries;
      final Map<Item, List<CraftingRecipe>> rawByResult;
      final Map<Item, List<CraftingRecipe>> validatedByResult = new IdentityHashMap<>();
      List<CraftingRecipe> allValid;

      CachedCraftingIndex(int holderCount, RegistryAccess registries, Map<Item, List<CraftingRecipe>> rawByResult) {
         this.holderCount = holderCount;
         this.registries = registries;
         this.rawByResult = rawByResult;
      }
   }

   private static synchronized CachedCraftingIndex getIndex(RecipeManager mgr, RegistryAccess registries) {
      List<RecipeHolder<CraftingRecipe>> holders = mgr.getAllRecipesFor(RecipeType.CRAFTING);
      int count = holders.size();
      CachedCraftingIndex cached = INDEX_CACHE.get(mgr);
      if (cached != null && cached.holderCount == count && (registries == null || cached.registries == registries)) {
         return cached;
      }
      Map<Item, List<CraftingRecipe>> byResult = new HashMap<>(Math.max(64, count / 2));
      if (registries != null) {
         for (RecipeHolder<CraftingRecipe> holder : holders) {
            CraftingRecipe recipe = holder.value();
            if (isSupportedCraftingRecipe(recipe)) {
               ItemStack resultStack = recipe.getResultItem(registries);
               if (resultStack != null && !resultStack.isEmpty()) {
                  Item outItem = resultStack.getItem();
                  if (outItem != null && outItem != Items.AIR) {
                     byResult.computeIfAbsent(outItem, k -> new ArrayList<>(4)).add(recipe);
                  }
               }
            }
         }
      }
      CachedCraftingIndex built = new CachedCraftingIndex(count, registries, byResult);
      INDEX_CACHE.put(mgr, built);
      return built;
   }

   @Override
   public List<CraftingRecipe> getCraftingRecipes(RecipeManager mgr) {
      List<RecipeHolder<CraftingRecipe>> holders = mgr.getAllRecipesFor(RecipeType.CRAFTING);
      synchronized (RecipeAccessImpl.class) {
         CachedCraftingIndex cached = INDEX_CACHE.get(mgr);
         if (cached != null && cached.holderCount == holders.size() && cached.allValid != null) {
            return cached.allValid;
         }
      }
      List<CraftingRecipe> result = new ArrayList<>(holders.size());
      for (RecipeHolder<CraftingRecipe> holder : holders) {
         CraftingRecipe recipe = (CraftingRecipe)holder.value();
         if (isSupportedCraftingRecipe(recipe) && !recipe.isIncomplete()) {
            result.add(recipe);
         }
      }
      List<CraftingRecipe> immutable = Collections.unmodifiableList(result);
      synchronized (RecipeAccessImpl.class) {
         CachedCraftingIndex cached = INDEX_CACHE.get(mgr);
         if (cached != null && cached.holderCount == holders.size()) {
            cached.allValid = immutable;
         }
      }
      return immutable;
   }

   @Override
   public Optional<CraftingRecipe> selectRecipeForResult(RecipeManager mgr, Item target, RegistryAccess registries) {
      CraftingRecipe firstMatch = null;

      for (CraftingRecipe recipe : this.recipesForResult(mgr, target, registries)) {
         if (recipe.canCraftInDimensions(2, 2)) {
            return Optional.of(recipe);
         }

         if (firstMatch == null) {
            firstMatch = recipe;
         }
      }

      return Optional.ofNullable(firstMatch);
   }

   @Override
   public List<CraftingRecipe> recipesForResult(RecipeManager mgr, Item target, RegistryAccess registries) {
      if (mgr == null || target == null || target == Items.AIR) {
         return List.of();
      }
      if (registries == null) {
         List<CraftingRecipe> out = new ArrayList<>();
         for (CraftingRecipe recipe : this.getCraftingRecipes(mgr)) {
            if (recipe.getResultItem(registries).getItem() == target) {
               out.add(recipe);
            }
         }
         return out;
      }
      CachedCraftingIndex index = getIndex(mgr, registries);
      synchronized (index) {
         List<CraftingRecipe> validated = index.validatedByResult.get(target);
         if (validated != null) {
            return validated;
         }
         List<CraftingRecipe> raw = index.rawByResult.get(target);
         if (raw == null || raw.isEmpty()) {
            index.validatedByResult.put(target, List.of());
            return List.of();
         }
         List<CraftingRecipe> out = new ArrayList<>(raw.size());
         for (CraftingRecipe recipe : raw) {
            if (!recipe.isIncomplete()) {
               out.add(recipe);
            }
         }
         List<CraftingRecipe> immutable = out.isEmpty() ? List.of() : Collections.unmodifiableList(out);
         index.validatedByResult.put(target, immutable);
         return immutable;
      }
   }

   @Override
   public int outputCountOf(CraftingRecipe recipe, RegistryAccess registries) {
      return recipe.getResultItem(registries).getCount();
   }

   @Override
   public NonNullList<ItemStack> getRemainingItems(CraftingRecipe recipe, List<ItemStack> slotContents, int width, int height, RegistryAccess registries) {
      CraftingInput input = CraftingInput.of(width, height, slotContents);
      return recipe.getRemainingItems(input);
   }

   /**
    * Accepts regular recipes plus concrete Shaped/Shapeless recipes that override
    * {@link CraftingRecipe#isSpecial()} only to copy NBT/components on upgrade (e.g. Sophisticated Backpacks).
    */
   public static boolean isSupportedCraftingRecipe(CraftingRecipe recipe) {
      if (recipe == null) {
         return false;
      }
      if (!recipe.isSpecial()) {
         return true;
      }
      if (!(recipe instanceof net.minecraft.world.item.crafting.ShapedRecipe)
            && !(recipe instanceof net.minecraft.world.item.crafting.ShapelessRecipe)) {
         return false;
      }
      NonNullList<net.minecraft.world.item.crafting.Ingredient> ings = recipe.getIngredients();
      if (ings == null || ings.isEmpty()) {
         return false;
      }
      boolean hasNonEmpty = false;
      for (var ing : ings) {
         if (ing == null || ing.isEmpty()) {
            continue;
         }
         if (ing.getItems().length == 0) {
            return false;
         }
         hasNonEmpty = true;
      }
      return hasNonEmpty;
   }
}
