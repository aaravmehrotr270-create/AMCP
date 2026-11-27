package com.player2.playerengine.tasks.container;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.TaskCatalogue;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.construction.PlaceBlockNearbyTask;
import com.player2.playerengine.tasks.cooking.FuelPlanner;
import com.player2.playerengine.tasks.cooking.FurnaceStateReader;
import com.player2.playerengine.tasks.crafting.CraftingTableLocator;
import com.player2.playerengine.tasks.movement.GetCloseToBlockTask;
import com.player2.playerengine.tasks.movement.TimeoutWanderTask;
import com.player2.playerengine.util.Debug;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.SmeltTarget;
import com.player2.playerengine.util.time.TimerGame;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;

public class SmeltInFurnaceTask extends ResourceTask {
   private static final int FURNACE_COOK_TICKS = 200;
   private static final int FAST_FURNACE_COOK_TICKS = 100;
   private static final double FURNACE_SEARCH_RADIUS = 24.0;
   private static final FuelPlanner FUEL_PLANNER = new FuelPlanner();
   private final SmeltTarget[] targets;
   private final TimerGame smeltTimer = new TimerGame(10.0);
   private BlockPos furnacePos = null;
   private BlockPos selfPlacedFurnacePos = null;
   private boolean isSmelting = false;
   private boolean fuelGatherAttempted = false;
   private boolean fuelGatherRan = false;
   private boolean fuelGatherInProgress = false;
   private int refuelRetries = 0;
   private Task fuelGatherTask = null;
   private FuelPlanner.FuelPlan currentPlan = null;
   private PlaceBlockNearbyTask pendingFurnacePlaceTask = null;
   private int reclaimPickupTicks = 0;

   public SmeltInFurnaceTask(SmeltTarget... targets) {
      super(extractItemTargets(targets));
      this.targets = targets;
   }

   public SmeltInFurnaceTask(SmeltTarget target) {
      this(new SmeltTarget[]{target});
   }

   private static ItemTarget[] extractItemTargets(SmeltTarget[] recipeTargets) {
      List<ItemTarget> result = new ArrayList<>(recipeTargets.length);

      for (SmeltTarget target : recipeTargets) {
         result.add(target.getItem());
      }

      return result.toArray(ItemTarget[]::new);
   }

   @Override
   protected boolean shouldAvoidPickingUp(PlayerEngineController controller) {
      return false;
   }

   @Override
   protected void onResourceStart(PlayerEngineController controller) {
      this.reclaimPickupTicks = 0;
      controller.getBehaviour().push();
      controller.getBehaviour().addProtectedItems(Items.FURNACE);

      for (SmeltTarget target : this.targets) {
         controller.getBehaviour().addProtectedItems(target.getMaterial().getMatches());
      }
   }

   @Override
   public boolean isFinished() {
      return super.isFinished() && !CraftingTableLocator.hasPendingReclaim(this.controller, this.selfPlacedFurnacePos, Blocks.FURNACE, this.reclaimPickupTicks);
   }

   @Override
   protected Task onResourceTick(PlayerEngineController controller) {
      boolean allDone = Arrays.stream(this.targets)
         .allMatch(target -> controller.getItemStorage().getItemCount(target.getItem()) >= target.getItem().getTargetCount());
      if (allDone) {
         this.emptySelfPlacedFurnaceIntoInventory(controller);
         if (CraftingTableLocator.hasPendingReclaim(controller, this.selfPlacedFurnacePos, Blocks.FURNACE, this.reclaimPickupTicks)) {
            if (CraftingTableLocator.hasTemporaryStation(controller, this.selfPlacedFurnacePos, Blocks.FURNACE)) {
               this.reclaimPickupTicks = 0;
            } else {
               this.reclaimPickupTicks++;
            }
            Task reclaim = CraftingTableLocator.reclaimTemporaryStationTask(controller, this.selfPlacedFurnacePos, Blocks.FURNACE);
            if (reclaim != null) {
               this.setDebugState("Reclaiming self-placed furnace...");
               return reclaim;
            }
         }
         this.selfPlacedFurnacePos = null;
         this.reclaimPickupTicks = 0;
         this.setDebugState("Done smelting.");
         return null;
      } else {
         SmeltTarget currentTarget = null;

         for (SmeltTarget target : this.targets) {
            if (controller.getItemStorage().getItemCount(target.getItem()) < target.getItem().getTargetCount()) {
               currentTarget = target;
               break;
            }
         }

         if (currentTarget == null) {
            Debug.logWarning("Smelting task is running, but all targets are met. This should not happen.");
            return null;
         }

         Task furnaceAcquire = this.findOrPlaceFurnace(controller, currentTarget);
         if (furnaceAcquire != null) {
            return furnaceAcquire;
         }

         if (!(controller.getWorld().getBlockEntity(this.furnacePos) instanceof AbstractFurnaceBlockEntity furnace)) {
            Debug.logWarning("Block at furnace position is not a furnace BE. Resetting.");
            this.furnacePos = null;
            return new TimeoutWanderTask(1.0F);
         }

         int cookTicksPerItem = cookTicksForFurnace(furnace);
         ItemStack outSlot = furnace.getItem(2);
         ItemStack inSlot = furnace.getItem(0);
         ItemStack fuelSlot = furnace.getItem(1);

         int invOutCount = controller.getItemStorage().getItemCount(currentTarget.getItem());
         int neededFromWorld = Math.max(0, currentTarget.getItem().getTargetCount() - invOutCount);
         int matchingOutInFurnace = !outSlot.isEmpty() && currentTarget.getItem().matches(outSlot.getItem()) ? outSlot.getCount() : 0;
         int matchingInInFurnace = !inSlot.isEmpty() && currentTarget.getMaterial().matches(inSlot.getItem()) ? inSlot.getCount() : 0;
         int remainingMaterialsNeeded = Math.max(0, neededFromWorld - matchingOutInFurnace - matchingInInFurnace);
         int remainingItemsToCook = Math.max(0, neededFromWorld - matchingOutInFurnace);
         this.smeltTimer.setInterval((double)Math.max(1, remainingItemsToCook) * ((double)cookTicksPerItem / 20.0));

         if (!this.isSmelting && remainingMaterialsNeeded > 0) {
            int heldMaterials = controller.getItemStorage().getItemCount(currentTarget.getMaterial());
            if (heldMaterials < remainingMaterialsNeeded) {
               this.setDebugState("Collecting materials for smelting: " + currentTarget.getMaterial());
               return TaskCatalogue.getItemTask(new ItemTarget(currentTarget.getMaterial(), remainingMaterialsNeeded));
            }
         }

         if (!this.isSmelting && remainingItemsToCook > 0) {
            FurnaceStateReader.FurnaceState state = new FurnaceStateReader(controller).read(this.furnacePos);
            int availableBurnTicks = state.litTime() + availableFuelBurnTicks(fuelSlot);
            int totalNeededCookTicks = remainingItemsToCook * cookTicksPerItem;
            int missingCookTicks = Math.max(0, totalNeededCookTicks - availableBurnTicks);

            if (missingCookTicks > 0) {
               int fuelItemsNeeded = (missingCookTicks + cookTicksPerItem - 1) / cookTicksPerItem;
               boolean planResolved = false;
               Optional<FuelPlanner.FuelPlan> plan = FUEL_PLANNER.plan(fuelItemsNeeded, cookTicksPerItem, controller, null);
               if (plan.isPresent()) {
                  this.currentPlan = plan.get();
                  planResolved = true;
               } else if (this.fuelGatherInProgress) {
                  if (this.fuelGatherTask != null && this.fuelGatherTask.isFinished()) {
                     this.fuelGatherInProgress = false;
                     this.fuelGatherTask = null;
                     Optional<FuelPlanner.FuelPlan> rePlan = FUEL_PLANNER.plan(fuelItemsNeeded, cookTicksPerItem, controller, null);
                     if (rePlan.isPresent()) {
                        this.currentPlan = rePlan.get();
                        planResolved = true;
                     }
                  } else if (this.fuelGatherTask == null || !this.fuelGatherTask.stopped()) {
                     this.setDebugState("Collecting fuel...");
                     return this.fuelGatherTask;
                  } else {
                     this.fuelGatherInProgress = false;
                     this.fuelGatherTask = null;
                  }
               }

               if (!planResolved) {
                  if (!this.fuelGatherAttempted) {
                     this.fuelGatherAttempted = true;
                     Optional<FuelPlanner.DeficitCandidate> deficit = FUEL_PLANNER.deficitFor(fuelItemsNeeded, cookTicksPerItem, controller, null);
                     if (deficit.isPresent()) {
                        FuelPlanner.DeficitCandidate cand = deficit.get();
                        Task gather = FuelPlanner.gatherTaskFor(cand);
                        if (gather != null) {
                           this.fuelGatherRan = true;
                           this.fuelGatherInProgress = true;
                           this.fuelGatherTask = gather;
                           this.setDebugState("Collecting fuel: " + cand.item());
                           return gather;
                        }
                     }
                  }

                  if (matchingOutInFurnace == 0) {
                     int smelted = controller.getItemStorage().getItemCount(currentTarget.getItem());
                     String itemName = currentTarget.getItem().getMatches()[0].getDescription().getString();
                     Component playerTailComp = this.fuelGatherRan
                        ? Component.translatable("message.playerengine.furnace.partial_tail_gathered")
                        : Component.translatable("message.playerengine.furnace.partial_tail_nofuel");
                     String modelTail = this.fuelGatherRan
                        ? ", gathered fuel but still short"
                        : ", no acquirable fuel type (coal needs a pickaxe; no logs/planks reachable)";
                     controller.reportAgenticProgress(
                        Component.translatable("message.playerengine.furnace.partial", new Object[]{smelted, currentTarget.getItem().getTargetCount(), itemName, playerTailComp}),
                        true
                     );
                     this.recordFailureReason("smelt incomplete: smelted " + smelted + "/" + currentTarget.getItem().getTargetCount() + " " + itemName + modelTail);
                     this.stop(this);
                     return null;
                  }
               }
            } else {
               this.currentPlan = null;
            }
         }

         if (!this.furnacePos
            .closerThan(
               new Vec3i((int)controller.getEntity().position().x, (int)controller.getEntity().position().y, (int)controller.getEntity().position().z), 4.5
            )) {
            this.setDebugState("Going to furnace.");
            return new GetCloseToBlockTask(this.furnacePos);
         }

         if (!outSlot.isEmpty()) {
            this.setDebugState("Taking smelted items.");
            LivingEntityInventory playerInv = ((IInventoryProvider)controller.getEntity()).getLivingInventory();
            int beforeCount = outSlot.getCount();
            ItemStack copy = outSlot.copy();
            boolean anyInserted = playerInv.insertStack(copy);
            if (!copy.isEmpty()) {
               furnace.setItem(2, copy);
            } else {
               furnace.setItem(2, ItemStack.EMPTY);
            }
            furnace.setChanged();
            syncPlayerInventory(controller);
            controller.getItemStorage().registerSlotAction();
            if (!copy.isEmpty()) {
               if (!anyInserted) {
                  this.recordFailureReason(
                     "inventory_full: cannot take smelted " + outSlot.getItem().getDescription().getString() + " x" + beforeCount
                  );
                  this.setDebugState("Inventory is full, cannot take smelted items.");
                  this.stop(this);
               }
               return null;
            }
            if (controller.getItemStorage().getItemCount(currentTarget.getItem()) >= currentTarget.getItem().getTargetCount()) {
               this.isSmelting = false;
               return null;
            }
         }

         ItemStack freshIn = furnace.getItem(0);
         if (!freshIn.isEmpty() && !currentTarget.getMaterial().matches(freshIn.getItem())) {
            Debug.logWarning("Furnace input slot occupied by unrelated item; resetting furnacePos.");
            this.furnacePos = null;
            this.isSmelting = false;
            return new TimeoutWanderTask(1.0F);
         }

         FurnaceStateReader.FurnaceState furnaceState = new FurnaceStateReader(controller).read(this.furnacePos);
         if (this.isSmelting) {
            this.setDebugState("Waiting for items to smelt...");
            boolean activeBurn = furnaceState.litTime() > 0 || !furnace.getItem(1).isEmpty();
            if (!activeBurn && !freshIn.isEmpty() && this.smeltTimer.elapsed()) {
               this.isSmelting = false;
               if (this.refuelRetries < 2) {
                  this.refuelRetries++;
                  this.fuelGatherAttempted = false;
               }
            } else if (freshIn.isEmpty() && this.smeltTimer.elapsed()) {
               this.isSmelting = false;
            }
            return null;
         }

         LivingEntityInventory playerInv = ((IInventoryProvider)controller.getEntity()).getLivingInventory();
         ItemStack freshFuel = furnace.getItem(1);
         if (this.currentPlan != null && (freshFuel.isEmpty() || freshFuel.is(this.currentPlan.fuelItem()))) {
            int maxAdd = freshFuel.isEmpty() ? 64 : freshFuel.getMaxStackSize() - freshFuel.getCount();
            int want = Math.min(this.currentPlan.fuelCount(), Math.max(0, maxAdd));
            if (want > 0) {
               this.setDebugState("Adding fuel: " + this.currentPlan.fuelItem());
               Item fuelItem = this.currentPlan.fuelItem();
               int loadedCount = 0;

               while (want > 0) {
                  int fuelSlotIndex = playerInv.getSlotWithStack(new ItemStack(fuelItem));
                  if (fuelSlotIndex == -1) {
                     break;
                  }

                  ItemStack pulled = playerInv.removeItem(fuelSlotIndex, want);
                  if (pulled.isEmpty()) {
                     break;
                  }

                  loadedCount += pulled.getCount();
                  want -= pulled.getCount();
               }

               if (loadedCount > 0) {
                  if (freshFuel.isEmpty()) {
                     furnace.setItem(1, new ItemStack(fuelItem, loadedCount));
                  } else {
                     ItemStack combined = freshFuel.copy();
                     combined.grow(loadedCount);
                     furnace.setItem(1, combined);
                  }
                  furnace.setChanged();
                  syncPlayerInventory(controller);
                  controller.getItemStorage().registerSlotAction();
               }
            }
            this.currentPlan = null;
         }

         freshIn = furnace.getItem(0);
         int nowInvOut = controller.getItemStorage().getItemCount(currentTarget.getItem());
         int nowOutSlot = !furnace.getItem(2).isEmpty() && currentTarget.getItem().matches(furnace.getItem(2).getItem())
            ? furnace.getItem(2).getCount()
            : 0;
         int nowInSlot = !freshIn.isEmpty() && currentTarget.getMaterial().matches(freshIn.getItem()) ? freshIn.getCount() : 0;
         int needToInsert = Math.max(0, currentTarget.getItem().getTargetCount() - nowInvOut - nowOutSlot - nowInSlot);
         int spaceInSlot = freshIn.isEmpty() ? 64 : Math.max(0, freshIn.getMaxStackSize() - freshIn.getCount());
         int toLoad = Math.min(needToInsert, spaceInSlot);
         if (toLoad > 0) {
            this.setDebugState("Adding material.");
            Item preferredMat = !freshIn.isEmpty() ? freshIn.getItem() : null;
            int added = 0;
            for (Item candidate : currentTarget.getMaterial().getMatches()) {
               if (preferredMat != null && candidate != preferredMat) {
                  continue;
               }
               while (added < toLoad) {
                  int matIdx = playerInv.getSlotWithStack(new ItemStack(candidate));
                  if (matIdx == -1) {
                     break;
                  }
                  ItemStack pulled = playerInv.removeItem(matIdx, toLoad - added);
                  if (pulled.isEmpty()) {
                     break;
                  }
                  if (freshIn.isEmpty()) {
                     freshIn = pulled.copy();
                  } else {
                     freshIn = freshIn.copy();
                     freshIn.grow(pulled.getCount());
                  }
                  furnace.setItem(0, freshIn);
                  added += pulled.getCount();
               }
               if (!freshIn.isEmpty() && preferredMat == null) {
                  preferredMat = freshIn.getItem();
               }
               if (added >= toLoad) {
                  break;
               }
            }
            if (added > 0) {
               furnace.setChanged();
               syncPlayerInventory(controller);
               controller.getItemStorage().registerSlotAction();
            }
         }

         this.isSmelting = true;
         this.smeltTimer.reset();
         this.setDebugState("Waiting for furnace...");
         return null;
      }
   }

   private static int cookTicksForFurnace(AbstractFurnaceBlockEntity furnace) {
      return !(furnace instanceof BlastFurnaceBlockEntity) && !(furnace instanceof SmokerBlockEntity)
         ? FURNACE_COOK_TICKS
         : FAST_FURNACE_COOK_TICKS;
   }

   private static int availableFuelBurnTicks(ItemStack fuelSlot) {
      if (fuelSlot.isEmpty()) {
         return 0;
      }
      Map<Item, Integer> fuelMap = AbstractFurnaceBlockEntity.getFuel();
      Integer burn = fuelMap.get(fuelSlot.getItem());
      return burn != null && burn > 0 ? burn * fuelSlot.getCount() : 0;
   }

   private static void syncPlayerInventory(PlayerEngineController controller) {
      if (controller != null && controller.getEntity() instanceof ServerPlayer sp) {
         sp.getInventory().setChanged();
         sp.containerMenu.broadcastChanges();
      }
   }

   private static boolean isFurnaceFamily(Block block) {
      return block instanceof AbstractFurnaceBlock;
   }

   private static boolean supportsTarget(Level world, BlockPos pos, SmeltTarget target) {
      if (world == null || pos == null || target == null) {
         return false;
      }
      if (!(world.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace)) {
         return false;
      }
      ItemStack out = furnace.getItem(2);
      if (!out.isEmpty() && target.getItem().matches(out.getItem())) {
         return true;
      }
      ItemStack in = furnace.getItem(0);
      if (!in.isEmpty() && !target.getMaterial().matches(in.getItem())) {
         return false;
      }
      if (furnace instanceof BlastFurnaceBlockEntity) {
         return hasCookingRecipe(world, RecipeType.BLASTING, target);
      }
      if (furnace instanceof SmokerBlockEntity) {
         return hasCookingRecipe(world, RecipeType.SMOKING, target);
      }
      return true;
   }

   private static boolean hasExistingTargetContents(Level world, BlockPos pos, SmeltTarget target) {
      if (world == null || pos == null || target == null) {
         return false;
      }
      if (!(world.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace)) {
         return false;
      }
      ItemStack out = furnace.getItem(2);
      if (!out.isEmpty() && target.getItem().matches(out.getItem())) {
         return true;
      }
      ItemStack in = furnace.getItem(0);
      return !in.isEmpty() && target.getMaterial().matches(in.getItem()) && supportsTarget(world, pos, target);
   }

   private static <C extends AbstractCookingRecipe> boolean hasCookingRecipe(Level world, RecipeType<C> type, SmeltTarget target) {
      for (Item mat : target.getMaterial().getMatches()) {
         Optional<RecipeHolder<C>> match = world.getRecipeManager().getRecipeFor(type, new SingleRecipeInput(new ItemStack(mat)), world);
         if (match.isPresent() && target.getItem().matches(match.get().value().getResultItem(world.registryAccess()).getItem())) {
            return true;
         }
      }
      return false;
   }

   private Task findOrPlaceFurnace(PlayerEngineController controller, SmeltTarget target) {
      if (this.pendingFurnacePlaceTask != null) {
         BlockPos placed = this.pendingFurnacePlaceTask.getPlaced();
         if (placed != null) {
            if (isFurnaceFamily(controller.getWorld().getBlockState(placed).getBlock())) {
               this.furnacePos = placed;
               this.selfPlacedFurnacePos = placed;
            }

            this.pendingFurnacePlaceTask = null;
         }
      }

      if (this.furnacePos != null && supportsTarget(controller.getWorld(), this.furnacePos, target)) {
         return null;
      } else {
         Vec3i playerPos = new Vec3i((int)controller.getEntity().position().x, (int)controller.getEntity().position().y, (int)controller.getEntity().position().z);
         Optional<BlockPos> prioritizedFurnace = controller.getBlockScanner()
            .getNearestBlock(
               pos -> pos.closerThan(playerPos, FURNACE_SEARCH_RADIUS) && hasExistingTargetContents(controller.getWorld(), pos, target),
               Blocks.FURNACE,
               Blocks.BLAST_FURNACE,
               Blocks.SMOKER
            );
         Optional<BlockPos> nearestFurnace = prioritizedFurnace.isPresent()
            ? prioritizedFurnace
            : controller.getBlockScanner()
               .getNearestBlock(
                  pos -> pos.closerThan(playerPos, FURNACE_SEARCH_RADIUS) && supportsTarget(controller.getWorld(), pos, target),
                  Blocks.FURNACE,
                  Blocks.BLAST_FURNACE,
                  Blocks.SMOKER
               );

         if (!nearestFurnace.isPresent()) {
            this.furnacePos = null;
            if (controller.getItemStorage().hasItem(Items.FURNACE)) {
               this.setDebugState("Placing furnace.");
               if (this.pendingFurnacePlaceTask == null) {
                  this.pendingFurnacePlaceTask = new PlaceBlockNearbyTask(Blocks.FURNACE);
               }

               return this.pendingFurnacePlaceTask;
            } else {
               this.setDebugState("Obtaining furnace.");
               return TaskCatalogue.getItemTask(Items.FURNACE, 1);
            }
         } else {
            this.furnacePos = nearestFurnace.get();
            return null;
         }
      }
   }

   private void emptySelfPlacedFurnaceIntoInventory(PlayerEngineController controller) {
      if (this.selfPlacedFurnacePos == null || controller.getWorld() == null) {
         return;
      }
      if (!(controller.getWorld().getBlockEntity(this.selfPlacedFurnacePos) instanceof AbstractFurnaceBlockEntity furnace)) {
         return;
      }
      LivingEntityInventory playerInv = ((IInventoryProvider)controller.getEntity()).getLivingInventory();
      boolean changed = false;
      for (int slot = 2; slot >= 0; slot--) {
         ItemStack stack = furnace.getItem(slot);
         if (!stack.isEmpty()) {
            ItemStack copy = stack.copy();
            if (playerInv.insertStack(copy)) {
               furnace.setItem(slot, copy.isEmpty() ? ItemStack.EMPTY : copy);
               changed = true;
            }
         }
      }
      if (changed) {
         furnace.setChanged();
         syncPlayerInventory(controller);
         controller.getItemStorage().registerSlotAction();
      }
   }

   @Override
   protected void onResourceStop(PlayerEngineController controller, Task interruptTask) {
      controller.getBehaviour().pop();
      this.fuelGatherAttempted = false;
      this.fuelGatherRan = false;
      this.fuelGatherInProgress = false;
      this.refuelRetries = 0;
      this.fuelGatherTask = null;
      this.currentPlan = null;
      this.pendingFurnacePlaceTask = null;
      this.furnacePos = null;
      this.selfPlacedFurnacePos = null;
      this.isSmelting = false;
      this.reclaimPickupTicks = 0;
   }

   @Override
   protected boolean isEqualResource(ResourceTask other) {
      return other instanceof SmeltInFurnaceTask task ? Arrays.equals(task.targets, this.targets) : false;
   }

   @Override
   protected String toDebugStringName() {
      return "Smelting in Furnace";
   }
}
