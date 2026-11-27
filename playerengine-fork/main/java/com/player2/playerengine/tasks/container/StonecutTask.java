package com.player2.playerengine.tasks.container;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.TaskCatalogue;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.construction.PlaceBlockNearbyTask;
import com.player2.playerengine.tasks.crafting.CraftingTableLocator;
import com.player2.playerengine.tasks.movement.GetCloseToBlockTask;
import com.player2.playerengine.util.ItemTarget;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public class StonecutTask extends ResourceTask {
   private static final double STONECUTTER_SEARCH_RADIUS = 24.0;
   private final Item outputItem;
   private final int targetCount;
   @Nullable
   private final Item preferredInput;
   @Nullable
   private BlockPos stonecutterPos = null;
   @Nullable
   private BlockPos selfPlacedPos = null;
   @Nullable
   private PlaceBlockNearbyTask pendingPlaceTask = null;
   private int reclaimPickupTicks = 0;

   public StonecutTask(Item outputItem, int targetCount, @Nullable Item preferredInput) {
      super(new ItemTarget(outputItem, Math.max(1, targetCount)));
      this.outputItem = outputItem;
      this.targetCount = Math.max(1, targetCount);
      this.preferredInput = preferredInput;
   }

   public StonecutTask(Item outputItem, int targetCount) {
      this(outputItem, targetCount, null);
   }

   @Override
   protected boolean shouldAvoidPickingUp(PlayerEngineController controller) {
      return false;
   }

   @Override
   protected void onResourceStart(PlayerEngineController controller) {
      controller.getBehaviour().push();
      controller.getBehaviour().addProtectedItems(Items.STONECUTTER, this.outputItem);
      if (this.preferredInput != null) {
         controller.getBehaviour().addProtectedItems(this.preferredInput);
      }
   }

   @Override
   public boolean isFinished() {
      return super.isFinished()
         && !CraftingTableLocator.hasPendingReclaim(this.controller, this.selfPlacedPos, Blocks.STONECUTTER, this.reclaimPickupTicks);
   }

   @Override
   protected Task onResourceTick(PlayerEngineController controller) {
      int heldOutput = controller.getItemStorage().getItemCount(this.outputItem);
      if (heldOutput >= this.targetCount) {
         if (CraftingTableLocator.hasPendingReclaim(controller, this.selfPlacedPos, Blocks.STONECUTTER, this.reclaimPickupTicks)) {
            if (CraftingTableLocator.hasTemporaryStation(controller, this.selfPlacedPos, Blocks.STONECUTTER)) {
               this.reclaimPickupTicks = 0;
            } else {
               this.reclaimPickupTicks++;
            }
            Task reclaim = CraftingTableLocator.reclaimTemporaryStationTask(controller, this.selfPlacedPos, Blocks.STONECUTTER);
            if (reclaim != null) {
               this.setDebugState("Reclaiming self-placed stonecutter...");
               return reclaim;
            }
         }
         this.selfPlacedPos = null;
         this.reclaimPickupTicks = 0;
         this.setDebugState("Done stonecutting.");
         return null;
      }

      Level world = controller.getWorld();
      if (world == null) {
         return null;
      }

      StonecutChoice choice = selectRecipe(controller, world);
      if (choice == null) {
         this.recordFailureReason("stonecut_no_recipe: no stonecutter recipe produces " + this.outputItem.getDescription().getString());
         this.stop(this);
         return null;
      }

      int missingOut = Math.max(0, this.targetCount - heldOutput);
      int cutsNeeded = Math.max(1, (missingOut + choice.resultCount() - 1) / choice.resultCount());
      ItemTarget inputTarget = new ItemTarget(choice.inputItems(), cutsNeeded);
      int heldInput = controller.getItemStorage().getItemCount(inputTarget);
      if (heldInput < cutsNeeded) {
         this.setDebugState("Collecting stonecutting input: " + choice.primaryInput());
         return TaskCatalogue.getItemTask(new ItemTarget(choice.primaryInput(), cutsNeeded));
      }

      Task locateTask = findOrPlaceStonecutter(controller);
      if (locateTask != null) {
         return locateTask;
      }

      if (this.stonecutterPos == null) {
         if (!this.isFinished()) {
            this.recordFailureReason("no_stonecutter_available: no stonecutter block within 24 blocks and no stonecutter in inventory");
            this.stop(this);
         }
         return null;
      }

      if (!this.stonecutterPos.closerThan(
            new Vec3i((int)controller.getEntity().position().x, (int)controller.getEntity().position().y, (int)controller.getEntity().position().z), 4.5
         )) {
         this.setDebugState("Going to stonecutter.");
         return new GetCloseToBlockTask(this.stonecutterPos);
      }

      performStonecut(controller, choice, cutsNeeded);
      return null;
   }

   private boolean performStonecut(PlayerEngineController controller, StonecutChoice choice, int cutsNeeded) {
      if (controller.getEntity() instanceof ServerPlayer sp && controller.getWorld() instanceof ServerLevel serverLevel) {
         BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(this.stonecutterPos), Direction.UP, this.stonecutterPos, false);
         InteractionResult openResult = sp.gameMode.useItemOn(sp, serverLevel, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
         if (openResult.consumesAction() && sp.containerMenu instanceof StonecutterMenu menu) {
            try {
               int remaining = cutsNeeded;
               while (remaining > 0 && sp.getInventory().countItem(this.outputItem) < this.targetCount) {
                  ItemStack batch = takeMatchingFromMenuInventory(menu, sp, choice.inputItems(), Math.min(remaining, 64));
                  if (batch.isEmpty()) {
                     break;
                  }
                  int batchSize = batch.getCount();
                  menu.getSlot(StonecutterMenu.INPUT_SLOT).setByPlayer(batch);
                  menu.slotsChanged(menu.container);

                  int recipeIdx = findRecipeIndex(menu, choice.holder(), serverLevel.registryAccess());
                  if (recipeIdx < 0 || !menu.clickMenuButton(sp, recipeIdx)) {
                     this.recordFailureReason("stonecut_menu_select_failed: recipe button index=" + recipeIdx);
                     this.stop(this);
                     return false;
                  }

                  int guard = 0;
                  while (remaining > 0
                     && menu.getSlot(StonecutterMenu.INPUT_SLOT).hasItem()
                     && menu.getSlot(StonecutterMenu.RESULT_SLOT).hasItem()
                     && guard++ < 64) {
                     int before = sp.getInventory().countItem(this.outputItem);
                     menu.clicked(StonecutterMenu.RESULT_SLOT, 0, ClickType.QUICK_MOVE, sp);
                     int after = sp.getInventory().countItem(this.outputItem);
                     if (after <= before && menu.getSlot(StonecutterMenu.RESULT_SLOT).hasItem()) {
                        this.recordFailureReason("inventory_full: cannot take stonecut " + this.outputItem.getDescription().getString());
                        this.stop(this);
                        return false;
                     }
                     remaining -= Math.max(1, (after - before) / Math.max(1, choice.resultCount()));
                     if (menu.getSlot(StonecutterMenu.INPUT_SLOT).hasItem() && !menu.getSlot(StonecutterMenu.RESULT_SLOT).hasItem()) {
                        int reIdx = findRecipeIndex(menu, choice.holder(), serverLevel.registryAccess());
                        if (reIdx >= 0) {
                           menu.clickMenuButton(sp, reIdx);
                        }
                     }
                  }
                  if (batchSize <= 0) {
                     break;
                  }
               }
               return true;
            } finally {
               sp.closeContainer();
               sp.getInventory().setChanged();
               sp.containerMenu.broadcastChanges();
               controller.getItemStorage().registerSlotAction();
            }
         }
      }

      LivingEntityInventory inventory = ((IInventoryProvider)controller.getEntity()).getLivingInventory();
      RegistryAccess registries = controller.getWorld().registryAccess();
      for (int i = 0; i < cutsNeeded; i++) {
         ItemStack one = removeOneMatching(inventory, choice.inputItems());
         if (one.isEmpty()) {
            this.recordFailureReason("stonecut_missing_input");
            this.stop(this);
            return false;
         }
         ItemStack out = choice.holder().value().assemble(new SingleRecipeInput(one), registries);
         if (out.isEmpty() || !inventory.insertStack(out)) {
            inventory.insertStack(one);
            this.recordFailureReason("inventory_full: cannot insert stonecut output");
            this.stop(this);
            return false;
         }
      }
      controller.getItemStorage().registerSlotAction();
      return true;
   }

   @Nullable
   private StonecutChoice selectRecipe(PlayerEngineController controller, Level world) {
      RegistryAccess registries = world.registryAccess();
      StonecutChoice fallback = null;
      for (RecipeHolder<StonecutterRecipe> holder : world.getRecipeManager().getAllRecipesFor(RecipeType.STONECUTTING)) {
         ItemStack result = holder.value().getResultItem(registries);
         if (result.isEmpty() || result.getItem() != this.outputItem) {
            continue;
         }
         List<Item> candidates = new ArrayList<>();
         for (Ingredient ing : holder.value().getIngredients()) {
            for (ItemStack s : ing.getItems()) {
               if (!s.isEmpty() && !candidates.contains(s.getItem())) {
                  candidates.add(s.getItem());
               }
            }
         }
         if (candidates.isEmpty()) {
            continue;
         }
         Item[] arr = candidates.toArray(Item[]::new);
         Item primary = candidates.get(0);
         if (this.preferredInput != null && candidates.contains(this.preferredInput)) {
            return new StonecutChoice(holder, arr, this.preferredInput, Math.max(1, result.getCount()));
         }
         for (Item item : candidates) {
            if (controller.getItemStorage().getItemCount(item) > 0) {
               return new StonecutChoice(holder, arr, item, Math.max(1, result.getCount()));
            }
         }
         for (Item item : candidates) {
            if (TaskCatalogue.taskExists(item)) {
               primary = item;
               break;
            }
         }
         if (fallback == null) {
            fallback = new StonecutChoice(holder, arr, primary, Math.max(1, result.getCount()));
         }
      }
      return fallback;
   }

   private Task findOrPlaceStonecutter(PlayerEngineController controller) {
      if (this.pendingPlaceTask != null) {
         BlockPos placed = this.pendingPlaceTask.getPlaced();
         if (placed != null) {
            if (controller.getWorld().getBlockState(placed).is(Blocks.STONECUTTER)) {
               this.stonecutterPos = placed;
               this.selfPlacedPos = placed;
            }
            this.pendingPlaceTask = null;
         }
      }

      if (this.stonecutterPos != null && controller.getWorld().getBlockState(this.stonecutterPos).is(Blocks.STONECUTTER)) {
         return null;
      }

      Optional<BlockPos> nearest = CraftingTableLocator.findStationNearby(controller, Blocks.STONECUTTER, STONECUTTER_SEARCH_RADIUS);
      if (nearest.isPresent()) {
         this.stonecutterPos = nearest.get();
         return null;
      }

      this.stonecutterPos = null;
      if (controller.getItemStorage().hasItem(Items.STONECUTTER)) {
         this.setDebugState("Placing stonecutter.");
         if (this.pendingPlaceTask == null) {
            this.pendingPlaceTask = new PlaceBlockNearbyTask(Blocks.STONECUTTER);
         }
         return this.pendingPlaceTask;
      }
      if (controller.getItemStorage().hasItem(Items.IRON_INGOT)
         && controller.getItemStorage().getItemCount(Items.STONE) >= 3) {
         Task craftTable = com.player2.playerengine.tasks.crafting.CraftMacroTasks.tryCreateMacroTask(
            controller, new ItemTarget(Items.STONECUTTER, 1));
         if (craftTable instanceof com.player2.playerengine.tasks.crafting.CraftMacroResourceTask macro) {
            macro.setAllowExternalCollect(false);
            this.setDebugState("Crafting stonecutter.");
            return macro;
         }
      }
      this.recordFailureReason("no_stonecutter_available: no stonecutter block within 24 blocks and no stonecutter in inventory (use craft tool for 3x3 wall/stairs/slab recipes)");
      this.stop(this);
      return null;
   }

   private static ItemStack takeMatchingFromMenuInventory(StonecutterMenu menu, ServerPlayer sp, Item[] allowed, int maxAmount) {
      for (Slot slot : menu.slots) {
         if (slot.container == sp.getInventory() && slot.hasItem() && matchesAny(slot.getItem().getItem(), allowed)) {
            int take = Math.min(maxAmount, slot.getItem().getCount());
            ItemStack taken = slot.safeTake(take, take, sp);
            if (!taken.isEmpty()) {
               return taken;
            }
         }
      }
      return ItemStack.EMPTY;
   }

   private static int findRecipeIndex(StonecutterMenu menu, RecipeHolder<StonecutterRecipe> target, RegistryAccess registries) {
      List<RecipeHolder<StonecutterRecipe>> recipes = menu.getRecipes();
      for (int i = 0; i < recipes.size(); i++) {
         if (recipes.get(i).id().equals(target.id())) {
            return i;
         }
      }
      Item targetItem = target.value().getResultItem(registries).getItem();
      for (int i = 0; i < recipes.size(); i++) {
         if (recipes.get(i).value().getResultItem(registries).getItem() == targetItem) {
            return i;
         }
      }
      return -1;
   }

   private static ItemStack removeOneMatching(LivingEntityInventory inventory, Item[] allowed) {
      for (int i = 0; i < inventory.getContainerSize(); i++) {
         ItemStack stack = inventory.getItem(i);
         if (!stack.isEmpty() && matchesAny(stack.getItem(), allowed)) {
            return inventory.removeItem(i, 1);
         }
      }
      return ItemStack.EMPTY;
   }

   private static boolean matchesAny(Item item, Item[] allowed) {
      for (Item candidate : allowed) {
         if (candidate == item) {
            return true;
         }
      }
      return false;
   }

   @Override
   protected void onResourceStop(PlayerEngineController controller, Task interruptTask) {
      controller.getBehaviour().pop();
      this.stonecutterPos = null;
      this.selfPlacedPos = null;
      this.pendingPlaceTask = null;
      this.reclaimPickupTicks = 0;
   }

   @Override
   protected boolean isEqualResource(ResourceTask other) {
      return other instanceof StonecutTask task
         && this.outputItem == task.outputItem
         && this.targetCount == task.targetCount
         && Objects.equals(this.preferredInput, task.preferredInput);
   }

   @Override
   protected String toDebugStringName() {
      return "Stonecutting: " + this.outputItem.getDescription().getString() + " x" + this.targetCount;
   }

   private record StonecutChoice(RecipeHolder<StonecutterRecipe> holder, Item[] inputItems, Item primaryInput, int resultCount) {
   }
}
