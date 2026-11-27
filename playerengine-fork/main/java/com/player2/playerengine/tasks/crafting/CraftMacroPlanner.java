package com.player2.playerengine.tasks.crafting;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.TaskCatalogue;
import com.player2.playerengine.tasks.crafting.resolver.IngredientInspector;
import com.player2.playerengine.tasks.crafting.resolver.IngredientInspectorImpl;
import com.player2.playerengine.tasks.crafting.resolver.MaterialResolver;
import com.player2.playerengine.tasks.crafting.resolver.RecipeAccess;
import com.player2.playerengine.tasks.crafting.resolver.RecipeAccessImpl;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.RecipeTarget;
import com.player2.playerengine.util.WoodType;
import com.player2.playerengine.util.helpers.ItemHelper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

public final class CraftMacroPlanner {
   private static final RecipeAccess RECIPE_ACCESS = new RecipeAccessImpl();
   private static final IngredientInspector INGREDIENT_INSPECTOR = new IngredientInspectorImpl();

   private CraftMacroPlanner() {
   }

   public static Optional<CraftMacroPlan> plan(PlayerEngineController mod, ItemTarget requested) {
      Optional<Item> outputOpt = CraftMacroSupport.resolveSingleOutputItem(mod, requested);
      if (outputOpt.isEmpty()) {
         return Optional.empty();
      } else {
         Item outputItem = outputOpt.get();
         int targetCount = requested.getTargetCount();
         int have = mod.getItemStorage().getItemCount(outputItem);
         if (have >= targetCount) {
            return Optional.of(new CraftMacroPlan(requested, outputItem, targetCount, List.of(), List.of(), false, null, null));
         } else if (outputItem == Items.CHEST) {
            return Optional.of(seed(requested, outputItem, targetCount, true, anyPlankChestRecipe()));
         } else if (Arrays.asList(ItemHelper.WOOD_SIGN).contains(outputItem)) {
            ItemHelper.WoodItems wood = findWoodForItem(outputItem);
            if (wood == null) {
               wood = ItemHelper.getWoodItems(WoodType.OAK);
            }

            return Optional.of(seed(requested, outputItem, targetCount, true, signRecipe(wood)));
         } else if (outputItem == Items.CRAFTING_TABLE) {
            return Optional.of(seed(requested, outputItem, targetCount, false, null));
         } else if (outputItem == Items.STICK) {
            return Optional.of(seed(requested, outputItem, targetCount, false, null));
         } else if (Arrays.asList(ItemHelper.PLANKS).contains(outputItem)) {
            return findWoodForItem(outputItem) == null ? Optional.empty() : Optional.of(seed(requested, outputItem, targetCount, false, null));
         } else if (outputItem != null && outputItem.builtInRegistryHolder().is(net.minecraft.tags.ItemTags.PLANKS)) {
            return Optional.of(seed(requested, outputItem, targetCount, false, null));
         } else {
            MinecraftServer server = mod.getPlayer() != null ? mod.getPlayer().getServer() : null;
            if (server == null) {
               return Optional.empty();
            } else {
               RecipeManager mgr = server.getRecipeManager();
               RegistryAccess registries = server.registryAccess();
               List<CraftingRecipe> candidates = RECIPE_ACCESS.recipesForResult(mgr, outputItem, registries);
               if (candidates.isEmpty()) {
                  return Optional.empty();
               } else {
                  CraftingRecipe mcRecipe = selectBestRecipe(mod, outputItem, candidates);
                  int yield = Math.max(1, RECIPE_ACCESS.outputCountOf(mcRecipe, registries));
                  boolean requiresCraftingTable = !mcRecipe.canCraftInDimensions(2, 2);
                  NonNullList<Ingredient> ingredients = mcRecipe.getIngredients();
                  List<ItemTarget> slotTargets = new ArrayList<>(ingredients.size());

                  for (Ingredient ing : ingredients) {
                     if (ing != null && !ing.isEmpty()) {
                        Set<Item> accepted = INGREDIENT_INSPECTOR.acceptedItems(ing);
                        if (accepted.isEmpty()) {
                           slotTargets.add(ItemTarget.EMPTY);
                        } else {
                           Item[] matchSet = accepted.toArray(new Item[0]);
                           slotTargets.add(new ItemTarget(matchSet, 1));
                        }
                     } else {
                        slotTargets.add(ItemTarget.EMPTY);
                     }
                  }

                  RecipeTarget finalTableRecipe = MaterialResolver.toRecipeTarget(outputItem, targetCount, yield, slotTargets, mcRecipe, registries);
                  return Optional.of(seed(requested, outputItem, targetCount, requiresCraftingTable, finalTableRecipe));
               }
            }
         }
      }
   }

   private static CraftingRecipe selectBestRecipe(PlayerEngineController mod, Item outputItem, List<CraftingRecipe> candidates) {
      CraftingRecipe best = candidates.get(0);
      int bestMissing = Integer.MAX_VALUE;
      double bestRatio = -1.0;
      boolean bestRecolor = true;
      boolean best2x2 = false;
      boolean bestVanilla = false;
      for (CraftingRecipe recipe : candidates) {
         NonNullList<Ingredient> ingredients = recipe.getIngredients();
         int total = 0;
         int matched = 0;
         boolean recolor = isRecolorRecipe(outputItem, ingredients);
         boolean allVanilla = totalSlotsSupportVanilla(ingredients);
         Map<Item, Integer> simUsed = new HashMap<>();
         for (Ingredient ing : ingredients) {
            if (ing == null || ing.isEmpty()) continue;
            total++;
            Set<Item> accepted = INGREDIENT_INSPECTOR.acceptedItems(ing);
            for (Item cand : accepted) {
               int avail = mod.getItemStorage().getItemCount(cand) - simUsed.getOrDefault(cand, 0);
               if (avail > 0) {
                  simUsed.merge(cand, 1, Integer::sum);
                  matched++;
                  break;
               }
            }
         }
         int missing = total - matched;
         double ratio = total == 0 ? 0.0 : (double) matched / (double) total;
         boolean fits2x2 = recipe.canCraftInDimensions(2, 2);
         boolean better = (missing == 0 && bestMissing > 0)
                 || ((missing == 0) == (bestMissing == 0) && (
                         ratio > bestRatio + 1.0e-6
                         || (Math.abs(ratio - bestRatio) <= 1.0e-6 && (
                                 missing < bestMissing
                                 || (missing == bestMissing && (
                                         (!recolor && bestRecolor)
                                         || (recolor == bestRecolor && (
                                                 fits2x2 != best2x2 ? fits2x2 : (allVanilla && !bestVanilla)))))))));
         if (better) {
            best = recipe;
            bestMissing = missing;
            bestRatio = ratio;
            bestRecolor = recolor;
            best2x2 = fits2x2;
            bestVanilla = allVanilla;
         }
      }
      return best;
   }

   private static boolean totalSlotsSupportVanilla(NonNullList<Ingredient> ingredients) {
      boolean saw = false;
      for (Ingredient ing : ingredients) {
         if (ing == null || ing.isEmpty()) continue;
         saw = true;
         boolean hasVanilla = false;
         for (Item item : INGREDIENT_INSPECTOR.acceptedItems(ing)) {
            if ("minecraft".equals(BuiltInRegistries.ITEM.getKey(item).getNamespace())) {
               hasVanilla = true;
               break;
            }
         }
         if (!hasVanilla) return false;
      }
      return saw;
   }

   private static boolean isRecolorRecipe(Item outputItem, NonNullList<Ingredient> ingredients) {
      if (!(outputItem instanceof BlockItem outBi)) return false;
      Class<?> outBlockClass = outBi.getBlock().getClass();
      if (outBlockClass == Block.class || outBlockClass == Blocks.AIR.getClass()) return false;
      boolean hasSameBlockClass = false;
      boolean hasDye = false;
      for (Ingredient ing : ingredients) {
         if (ing == null || ing.isEmpty()) continue;
         for (Item accepted : INGREDIENT_INSPECTOR.acceptedItems(ing)) {
            if (accepted instanceof BlockItem inBi && inBi.getBlock().getClass() == outBlockClass) {
               hasSameBlockClass = true;
            }
            if (accepted instanceof net.minecraft.world.item.DyeItem
                  || accepted.builtInRegistryHolder().is(net.neoforged.neoforge.common.Tags.Items.DYES)) {
               hasDye = true;
            }
         }
      }
      return hasSameBlockClass && hasDye;
   }

   private static CraftMacroPlan seed(ItemTarget requested, Item outputItem, int targetCount, boolean requiresTable, RecipeTarget finalRecipe) {
      return new CraftMacroPlan(requested, outputItem, targetCount, List.of(), List.of(), requiresTable, null, finalRecipe);
   }

   private static ItemHelper.WoodItems findWoodForItem(Item item) {
      for (ItemHelper.WoodItems wood : ItemHelper.getWoodItems()) {
         if (wood.planks == item || wood.sign == item || wood.log == item) {
            return wood;
         }
      }

      return null;
   }

   private static RecipeTarget anyPlankChestRecipe() {
      ItemTarget p = new ItemTarget(ItemHelper.PLANKS, 1);
      return new RecipeTarget(
         Items.CHEST, 1, com.player2.playerengine.util.CraftingRecipe.newShapedRecipe(new ItemTarget[]{p, p, p, p, ItemTarget.EMPTY, p, p, p, p}, 1)
      );
   }

   private static RecipeTarget signRecipe(ItemHelper.WoodItems wood) {
      ItemTarget planks = new ItemTarget(wood.planks, 1);
      ItemTarget stick = TaskCatalogue.getItemTarget("stick", 1);
      return new RecipeTarget(
         wood.sign,
         3,
         com.player2.playerengine.util.CraftingRecipe.newShapedRecipe(new ItemTarget[]{planks, planks, planks, planks, planks, planks, null, stick, null}, 3)
      );
   }
}
