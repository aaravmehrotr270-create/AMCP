package com.player2.playerengine.tasks.container;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.TaskCatalogue;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.construction.PlaceBlockNearbyTask;
import com.player2.playerengine.tasks.cooking.FuelPlanner;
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
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;

public class SmeltInSmokerTask extends ResourceTask {
   private static final int SMOKER_COOK_TICKS = 100;
   private static final FuelPlanner FUEL_PLANNER = new FuelPlanner();
   private final SmeltTarget[] targets;
   private final TimerGame smeltTimer = new TimerGame(5.0);
   private BlockPos smokerPos = null;
   private BlockPos selfPlacedSmokerPos = null;
   private PlaceBlockNearbyTask pendingSmokerPlaceTask = null;
   private boolean isSmelting = false;
   private SmeltInSmokerTask.SmokerCache cache;
   private boolean fuelGatherAttempted = false;
   private boolean fuelGatherRan = false;
   private FuelPlanner.FuelPlan currentPlan = null;

   public SmeltInSmokerTask(SmeltTarget... targets) {
      super(extractItemTargets(targets));
      this.targets = targets;
   }

   public SmeltInSmokerTask(SmeltTarget target) {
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
      controller.getBehaviour().push();
      controller.getBehaviour().addProtectedItems(Items.SMOKER);

      for (SmeltTarget target : this.targets) {
         controller.getBehaviour().addProtectedItems(target.getMaterial().getMatches());
      }
   }

   @Override
   public boolean isFinished() {
      return super.isFinished() && !CraftingTableLocator.hasTemporaryStation(this.controller, this.selfPlacedSmokerPos, Blocks.SMOKER);
   }

   @Override
   protected Task onResourceTick(PlayerEngineController controller) {
      boolean allDone = Arrays.stream(this.targets)
         .allMatch(target -> controller.getItemStorage().getItemCount(target.getItem()) >= target.getItem().getTargetCount());
      if (allDone) {
         Task reclaim = CraftingTableLocator.reclaimTemporaryStationTask(controller, this.selfPlacedSmokerPos, Blocks.SMOKER);
         if (reclaim != null) {
            this.setDebugState("Reclaiming self-placed smoker...");
            return reclaim;
         }
         this.selfPlacedSmokerPos = null;
         this.setDebugState("Done smoking.");
         return null;
      } else {
         SmeltTarget currentTarget = Arrays.stream(this.targets)
            .filter(t -> controller.getItemStorage().getItemCount(t.getItem()) < t.getItem().getTargetCount())
            .findFirst()
            .orElse(null);
         if (currentTarget == null) {
            return null;
         } else {
            this.smeltTimer.setInterval((double)(10 * currentTarget.getItem().getTargetCount()));
            int batchCount = currentTarget.getItem().getTargetCount();
            if (!this.isSmelting) {
               if (!controller.getItemStorage().hasItem(currentTarget.getMaterial())) {
                  this.setDebugState("Collecting raw food: " + currentTarget.getMaterial());
                  return TaskCatalogue.getItemTask(currentTarget.getMaterial());
               }

               Optional<FuelPlanner.FuelPlan> plan = FUEL_PLANNER.plan(batchCount, 100, controller, null);
               if (!plan.isPresent()) {
                  if (!this.fuelGatherAttempted) {
                     this.fuelGatherAttempted = true;
                     Optional<FuelPlanner.DeficitCandidate> deficit = FUEL_PLANNER.deficitFor(batchCount, 100, controller, null);
                     if (deficit.isPresent()) {
                        FuelPlanner.DeficitCandidate cand = deficit.get();
                        Task gather = FuelPlanner.gatherTaskFor(cand);
                        if (gather != null) {
                           this.fuelGatherRan = true;
                           this.setDebugState("Collecting fuel: " + cand.item());
                           return gather;
                        }
                     }
                  }

                  int smelted = controller.getItemStorage().getItemCount(currentTarget.getItem());
                  String itemName = currentTarget.getItem().getMatches()[0].getDescription().getString();
                  Component playerTailComp = this.fuelGatherRan
                     ? Component.translatable("message.playerengine.smoker.partial_tail_gathered")
                     : Component.translatable("message.playerengine.smoker.partial_tail_nofuel");
                  String modelTail = this.fuelGatherRan
                     ? ", gathered fuel but still short"
                     : ", no acquirable fuel type (coal needs a pickaxe; no logs/planks reachable)";
                  controller.reportAgenticProgress(
                     Component.translatable("message.playerengine.smoker.partial", new Object[]{smelted, batchCount, itemName, playerTailComp}), true
                  );
                  this.recordFailureReason("smoke incomplete: cooked " + smelted + "/" + batchCount + " " + itemName + modelTail);
                  this.stop(this);
                  return null;
               }

               this.currentPlan = plan.get();
            }

            if (this.pendingSmokerPlaceTask != null) {
               BlockPos placed = this.pendingSmokerPlaceTask.getPlaced();
               if (placed != null) {
                  if (controller.getWorld().getBlockState(placed).is(Blocks.SMOKER)) {
                     this.smokerPos = placed;
                     this.selfPlacedSmokerPos = placed;
                  }

                  this.pendingSmokerPlaceTask = null;
               }
            }

            if (this.smokerPos == null || !controller.getWorld().getBlockState(this.smokerPos).is(Blocks.SMOKER)) {
               Optional<BlockPos> nearestSmoker = controller.getBlockScanner().getNearestBlock(Blocks.SMOKER);
               if (nearestSmoker.isPresent()
                  && !nearestSmoker.get().closerThan(
                     new Vec3i((int)controller.getEntity().position().x, (int)controller.getEntity().position().y, (int)controller.getEntity().position().z),
                     24.0)) {
                  nearestSmoker = Optional.empty();
               }
               if (!nearestSmoker.isPresent()) {
                  this.smokerPos = null;
                  if (controller.getItemStorage().hasItem(Items.SMOKER)) {
                     this.setDebugState("Placing smoker.");
                     if (this.pendingSmokerPlaceTask == null) {
                        this.pendingSmokerPlaceTask = new PlaceBlockNearbyTask(Blocks.SMOKER);
                     }
                     return this.pendingSmokerPlaceTask;
                  }

                  this.setDebugState("Obtaining smoker.");
                  return TaskCatalogue.getItemTask(Items.SMOKER, 1);
               }

               this.smokerPos = nearestSmoker.get();
            }

            if (!this.smokerPos
               .closerThan(
                  new Vec3i((int)controller.getEntity().position().x, (int)controller.getEntity().position().y, (int)controller.getEntity().position().z), 4.5
               )) {
               this.setDebugState("Going to smoker.");
               return new GetCloseToBlockTask(this.smokerPos);
            } else if (!(controller.getWorld().getBlockEntity(this.smokerPos) instanceof AbstractFurnaceBlockEntity smoker)) {
               Debug.logWarning("Block at smoker position is not a smoker BE. Resetting.");
               this.smokerPos = null;
               return new TimeoutWanderTask(1.0F);
            } else {
               ItemStack outputStack = smoker.getItem(2);
               if (!outputStack.isEmpty()) {
                  this.setDebugState("Taking smoked items.");
                  LivingEntityInventory playerInv = ((IInventoryProvider)controller.getEntity()).getLivingInventory();
                  if (!playerInv.insertStack(outputStack)) {
                     this.setDebugState("Inventory full.");
                     return null;
                  }

                  smoker.setItem(2, ItemStack.EMPTY);
                  smoker.setChanged();
               }

               if (this.isSmelting) {
                  this.setDebugState("Waiting for items to smoke...");
                  if (this.smeltTimer.elapsed()) {
                     this.isSmelting = false;
                  }

                  return null;
               } else {
                  LivingEntityInventory playerInv = ((IInventoryProvider)controller.getEntity()).getLivingInventory();
                  if (smoker.getItem(1).isEmpty() && this.currentPlan != null) {
                     this.setDebugState("Adding fuel: " + this.currentPlan.fuelItem());
                     Item fuelItem = this.currentPlan.fuelItem();
                     int want = Math.min(this.currentPlan.fuelCount(), 64);
                     ItemStack loaded = ItemStack.EMPTY;

                     while (want > 0) {
                        int fuelSlotIndex = playerInv.getSlotWithStack(new ItemStack(fuelItem));
                        if (fuelSlotIndex == -1) {
                           break;
                        }

                        ItemStack pulled = playerInv.removeItem(fuelSlotIndex, want);
                        if (pulled.isEmpty()) {
                           break;
                        }

                        if (loaded.isEmpty()) {
                           loaded = pulled;
                        } else {
                           loaded.grow(pulled.getCount());
                        }

                        want -= pulled.getCount();
                     }

                     if (!loaded.isEmpty()) {
                        smoker.setItem(1, loaded);
                        smoker.setChanged();
                     }
                  }

                  if (smoker.getItem(0).isEmpty()) {
                     this.setDebugState("Adding raw food.");
                     Item materialItem = currentTarget.getMaterial().getMatches()[0];
                     int materialSlotIndex = playerInv.getSlotWithStack(new ItemStack(materialItem));
                     if (materialSlotIndex != -1) {
                        smoker.setItem(0, playerInv.removeItem(materialSlotIndex, currentTarget.getMaterial().getTargetCount()));
                        this.isSmelting = true;
                        this.smeltTimer.reset();
                        smoker.setChanged();
                        return null;
                     }
                  }

                  this.isSmelting = true;
                  this.smeltTimer.reset();
                  this.setDebugState("Waiting for smoker...");
                  return null;
               }
            }
         }
      }
   }

   @Override
   protected void onResourceStop(PlayerEngineController controller, Task interruptTask) {
      controller.getBehaviour().pop();
      this.smokerPos = null;
      this.selfPlacedSmokerPos = null;
      this.pendingSmokerPlaceTask = null;
      this.isSmelting = false;
   }

   @Override
   protected boolean isEqualResource(ResourceTask other) {
      return other instanceof SmeltInSmokerTask task ? Arrays.equals(task.targets, this.targets) : false;
   }

   @Override
   protected String toDebugStringName() {
      return "Smelting in Smoker";
   }

   static class SmokerCache {
      public ItemStack materialSlot = ItemStack.EMPTY;
      public ItemStack fuelSlot = ItemStack.EMPTY;
      public ItemStack outputSlot = ItemStack.EMPTY;
      public double burningFuelCount;
      public double burnPercentage;
   }
}
