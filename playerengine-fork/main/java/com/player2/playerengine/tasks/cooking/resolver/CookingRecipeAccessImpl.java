package com.player2.playerengine.tasks.cooking.resolver;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;

public final class CookingRecipeAccessImpl implements CookingRecipeAccess {
   private static final Map<RecipeManager, CachedSmeltingResults> SMELT_RESULT_CACHE = new WeakHashMap<>();

   private static final class CachedSmeltingResults {
      final int holderCount;
      final RegistryAccess registries;
      final Set<Item> results;

      CachedSmeltingResults(int holderCount, RegistryAccess registries, Set<Item> results) {
         this.holderCount = holderCount;
         this.registries = registries;
         this.results = results;
      }
   }

   @Override
   public Optional<CookingRecipeAccess.CookResolution> resolve(RecipeManager mgr, Item input, CookingRecipeAccess.CookKind kind, RegistryAccess registries) {
      switch (kind) {
         case SMELTING:
            return this.resolveFrom(mgr.getAllRecipesFor(RecipeType.SMELTING), input, kind, registries);
         case BLASTING:
            return this.resolveFrom(mgr.getAllRecipesFor(RecipeType.BLASTING), input, kind, registries);
         case SMOKING:
            return this.resolveFrom(mgr.getAllRecipesFor(RecipeType.SMOKING), input, kind, registries);
         default:
            return Optional.empty();
      }
   }

   @Override
   public boolean isSmeltingResult(RecipeManager mgr, Item output, RegistryAccess registries) {
      if (mgr == null || output == null || output == Items.AIR) {
         return false;
      }
      List<RecipeHolder<SmeltingRecipe>> holders = mgr.getAllRecipesFor(RecipeType.SMELTING);
      if (registries == null) {
         for (RecipeHolder<SmeltingRecipe> holder : holders) {
            SmeltingRecipe recipe = (SmeltingRecipe)holder.value();
            if (recipe.getResultItem(registries).getItem() == output) {
               return true;
            }
         }
         return false;
      }
      synchronized (CookingRecipeAccessImpl.class) {
         CachedSmeltingResults cached = SMELT_RESULT_CACHE.get(mgr);
         if (cached != null && cached.holderCount == holders.size() && cached.registries == registries) {
            return cached.results.contains(output);
         }
         Set<Item> set = Collections.newSetFromMap(new IdentityHashMap<>(Math.max(32, holders.size())));
         for (RecipeHolder<SmeltingRecipe> holder : holders) {
            SmeltingRecipe recipe = holder.value();
            ItemStack out = recipe.getResultItem(registries);
            if (out != null && !out.isEmpty() && out.getItem() != Items.AIR) {
               set.add(out.getItem());
            }
         }
         SMELT_RESULT_CACHE.put(mgr, new CachedSmeltingResults(holders.size(), registries, set));
         return set.contains(output);
      }
   }

   private <R extends AbstractCookingRecipe> Optional<CookingRecipeAccess.CookResolution> resolveFrom(
      List<RecipeHolder<R>> recipes, Item input, CookingRecipeAccess.CookKind kind, RegistryAccess registries
   ) {
      ItemStack probe = new ItemStack(input);

      for (RecipeHolder<R> holder : recipes) {
         R recipe = (R)holder.value();
         if (!recipe.getIngredients().isEmpty() && ((Ingredient)recipe.getIngredients().get(0)).test(probe)) {
            ItemStack output = recipe.getResultItem(registries).copy();
            int cookTicks = recipe.getCookingTime();
            return Optional.of(new CookingRecipeAccess.CookResolution(output, cookTicks, kind));
         }
      }

      return Optional.empty();
   }
}
