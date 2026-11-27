package com.player2.playerengine.tasks.crafting;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.tasks.crafting.resolver.RecipeAccess;
import com.player2.playerengine.tasks.crafting.resolver.RecipeAccessImpl;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.RecipeTarget;
import com.player2.playerengine.util.helpers.StorageHelper;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

public final class CraftingInventoryOps {
   private static final RecipeAccess RECIPE_ACCESS = new RecipeAccessImpl();

   private CraftingInventoryOps() {
   }

   public static boolean hasMaterials(PlayerEngineController mod, RecipeTarget target) {
      return StorageHelper.hasRecipeMaterialsOrTarget(mod, new RecipeTarget(target.getOutputItem(), target.getRecipe().outputCount(), target.getRecipe()));
   }

   public static boolean performSingleCraft(PlayerEngineController mod, RecipeTarget oneCraft) {
      if (!hasMaterials(mod, oneCraft)) {
         return false;
      } else {
         LivingEntityInventory inventory = ((IInventoryProvider)mod.getEntity()).getLivingInventory();
         List<ItemStack> slotContents = null;
         if (oneCraft.hasMcRecipe()) {
            int slotCount = oneCraft.getRecipe().getSlotCount();
            slotContents = new ArrayList<>(slotCount);

            for (ItemTarget ingredient : oneCraft.getRecipe().getSlots()) {
               if (ingredient != null && !ingredient.isEmpty() && ingredient.getMatches().length > 0) {
                  slotContents.add(new ItemStack(ingredient.getMatches()[0], 1));
               } else {
                  slotContents.add(ItemStack.EMPTY);
               }
            }
         }

         List<RemovedSlice> removedSlices = new ArrayList<>();
         boolean allRemoved = true;
         for (ItemTarget ingredientx : oneCraft.getRecipe().getSlots()) {
            if (ingredientx != null && !ingredientx.isEmpty()) {
               int remaining = ingredientx.getTargetCount();
               remaining = removeMatchingFromList(inventory.main, ingredientx, remaining, removedSlices);
               if (remaining > 0) {
                  remaining = removeMatchingFromList(inventory.offHand, ingredientx, remaining, removedSlices);
               }
               if (remaining > 0) {
                  allRemoved = false;
                  break;
               }
            }
         }
         if (!allRemoved) {
            restoreSlices(removedSlices);
            return false;
         }

         ItemStack result = buildResultStack(oneCraft);
         if (!canFitStack(inventory, result)) {
            restoreSlices(removedSlices);
            return false;
         }

         boolean inserted = inventory.insertStack(result);
         if ((!inserted || !result.isEmpty()) && !result.isEmpty() && mod.getEntity() instanceof ServerPlayer sp) {
            sp.drop(result.copyAndClear(), false, true);
         }
         if (oneCraft.hasMcRecipe() && slotContents != null) {
            int width = oneCraft.getRecipe().getWidth();
            int height = oneCraft.getRecipe().getHeight();

            for (ItemStack remainder : RECIPE_ACCESS.getRemainingItems(oneCraft.getMcRecipe(), slotContents, width, height, oneCraft.getRegistries())) {
               if (!remainder.isEmpty() && !inventory.insertStack(remainder.copy()) && mod.getEntity() instanceof ServerPlayer sp) {
                  sp.drop(remainder.copy(), false, true);
               }
            }
         }

         if (mod.getEntity() instanceof ServerPlayer sp) {
            sp.getInventory().setChanged();
            sp.containerMenu.broadcastChanges();
         }
         mod.getItemStorage().registerSlotAction();
         mod.getEntity().swing(InteractionHand.MAIN_HAND);
         return true;
      }
   }

   public static boolean hasRoomForOutput(PlayerEngineController mod, RecipeTarget oneCraft) {
      if (mod == null || oneCraft == null || !(mod.getEntity() instanceof IInventoryProvider provider)) {
         return false;
      }
      LivingEntityInventory inventory = provider.getLivingInventory();
      if (inventory.getEmptySlot() != -1) {
         return true;
      }
      return canFitStack(inventory, buildResultStack(oneCraft));
   }

   private static ItemStack buildResultStack(RecipeTarget oneCraft) {
      int yield = oneCraft.getRecipe().outputCount();
      if (oneCraft.hasMcRecipe() && oneCraft.getMcResultStack() != null && !oneCraft.getMcResultStack().isEmpty()) {
         return oneCraft.getMcResultStack().copyWithCount(yield);
      }
      return new ItemStack(oneCraft.getOutputItem(), yield);
   }

   private static boolean canFitStack(LivingEntityInventory inventory, ItemStack stack) {
      if (stack.isEmpty()) {
         return true;
      }
      int maxStack = Math.max(1, Math.min(stack.getMaxStackSize(), inventory.getMaxStackSize()));
      int capacity = 0;
      for (ItemStack existing : inventory.main) {
         if (existing.isEmpty()) {
            capacity += maxStack;
         } else if (ItemStack.isSameItemSameComponents(existing, stack) && existing.isStackable()) {
            capacity += Math.max(0, maxStack - existing.getCount());
         }
         if (capacity >= stack.getCount()) {
            return true;
         }
      }
      for (ItemStack off : inventory.offHand) {
         if (!off.isEmpty() && ItemStack.isSameItemSameComponents(off, stack) && off.isStackable()) {
            capacity += Math.max(0, maxStack - off.getCount());
         }
         if (capacity >= stack.getCount()) {
            return true;
         }
      }
      return false;
   }

   private static int removeMatchingFromList(
         NonNullList<ItemStack> list, ItemTarget target, int needed, List<RemovedSlice> removedSlices) {
      for (int i = 0; i < list.size() && needed > 0; i++) {
         ItemStack stack = list.get(i);
         if (!stack.isEmpty() && target.matches(stack.getItem())) {
            int take = Math.min(needed, stack.getCount());
            ItemStack taken = stack.split(take);
            if (!taken.isEmpty()) {
               removedSlices.add(new RemovedSlice(list, i, taken));
               needed -= taken.getCount();
            }
         }
      }
      return needed;
   }

   private static void restoreSlices(List<RemovedSlice> slices) {
      for (int i = slices.size() - 1; i >= 0; i--) {
         RemovedSlice slice = slices.get(i);
         ItemStack current = slice.list().get(slice.slot());
         if (current.isEmpty()) {
            slice.list().set(slice.slot(), slice.stack().copy());
         } else if (ItemStack.isSameItemSameComponents(current, slice.stack())) {
            current.grow(slice.stack().getCount());
         }
      }
   }

   private record RemovedSlice(NonNullList<ItemStack> list, int slot, ItemStack stack) {
   }

   public static int performCrafts(PlayerEngineController mod, RecipeTarget target, int craftsNeeded) {
      int completed = 0;
      RecipeTarget single = new RecipeTarget(
         target.getOutputItem(), target.getRecipe().outputCount(), target.getRecipe(), target.getMcRecipe(), target.getMcResultStack(), target.getRegistries()
      );

      for (int i = 0; i < craftsNeeded && performSingleCraft(mod, single); i++) {
         completed++;
      }

      return completed;
   }

   public static int countItem(PlayerEngineController mod, Item item) {
      return mod.getItemStorage().getItemCount(item);
   }
}
