package com.player2.playerengine.tasks.crafting;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.TaskCatalogue;
import com.player2.playerengine.agentic.MaterialReservationService;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.construction.PlaceBlockNearbyTask;
import com.player2.playerengine.tasks.cooking.resolver.CookingRecipeAccessImpl;
import com.player2.playerengine.tasks.crafting.resolver.IngredientInspectorImpl;
import com.player2.playerengine.tasks.crafting.resolver.MaterialResolver;
import com.player2.playerengine.tasks.crafting.resolver.RecipeAccessImpl;
import com.player2.playerengine.tasks.crafting.resolver.ResolverResult;
import com.player2.playerengine.tasks.movement.GetWithinRangeOfBlockTask;
import com.player2.playerengine.tasks.resources.MineAndCollectTask;
import com.player2.playerengine.util.Debug;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.RecipeTarget;
import com.player2.playerengine.util.helpers.ItemHelper;
import com.player2.playerengine.util.helpers.LookHelper;
import com.player2.playerengine.util.helpers.MaterialAvailability;
import com.player2.playerengine.util.time.TimerGame;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public class CraftMacroResourceTask extends ResourceTask implements DescribesProgress {
   private CraftMacroPlan plan;
   private CraftMacroPhase phase = CraftMacroPhase.PLAN;
   private BlockPos craftingTablePos;
   private BlockPos selfPlacedTablePos;
   private boolean tablePlacedByTask;
   private PlaceBlockNearbyTask pendingTablePlaceTask;
   private int reclaimPickupTicks = 0;
   private final TimerGame craftDelay = new TimerGame(0.5);
   private final TimerGame lookHold = new TimerGame(0.25);
   private boolean delayActive;
   private int inventoryStepIndex;
   private int tableCraftsRemaining;
   private String failureReason;
   private final MaterialResolver resolver = new MaterialResolver(new IngredientInspectorImpl(), new RecipeAccessImpl(), new CookingRecipeAccessImpl());
   private ResolverResult lastResult;
   private final List<MaterialResolver.BudgetTarget> requirements = new ArrayList<>();
   private int tableRequirementAdds = 0;
   private static final int MAX_TABLE_REQUIREMENT_ADDS = 3;
   private String dispatchPinKey;
   private int dispatchPinAbsolute;
   private int heldAtPin;
   private String lastDispatchDiag = "";
   private int lastDeficit = Integer.MAX_VALUE;
   private int noProgressCount = 0;
   private int resolveAttempts = 0;
   private static final int MAX_NO_PROGRESS_RESOLVES = 3;
   private static final int MAX_RESOLVE_ATTEMPTS = 64;
   private int collectStallTicks = 0;
   private int lastCollectHeld = -1;
   private static final int MAX_COLLECT_STALL_TICKS = 300;
   private int collectNoGainTicks = 0;
   private static final int MAX_COLLECT_NO_GAIN_TICKS = 1200;
   private final TimerGame collectSettleTimer = new TimerGame(1.0);
   private String invStallStepSig = null;
   private int invStallOutputHeld = -1;
   private int invStallTicks = 0;
   private static final int MAX_INV_STALL_TICKS = 60;
   private String craftFailStepSig = null;
   private int craftFailOutputHeld = -1;
   private int craftFailAttempts = 0;
   private static final int MAX_CRAFT_FAIL_ATTEMPTS = 4;
   private int tableApproachStallTicks = 0;
   private static final int MAX_TABLE_APPROACH_STALL_TICKS = 300;
   private boolean adoptedForeignTable;
   private final Item pinnedOutputItem;
   private String creationNote;
   private boolean allowExternalCollect = true;
   @Nullable
   private String partialShortfallNote = null;
   private int tablePlaceTicks = 0;
   private static final int MAX_TABLE_PLACE_TICKS = 100;
   private int ingredientRecoveryCount = 0;
   private int lastRecoveryOutputHeld = -1;
   private static final int MAX_INGREDIENT_RECOVERY_ATTEMPTS = 4;

   public CraftMacroResourceTask(CraftMacroPlan initialPlan) {
      this(initialPlan, null);
   }

   public CraftMacroResourceTask(CraftMacroPlan initialPlan, @Nullable MaterialReservationService ledger) {
      super(initialPlan.requestedOutput());
      this.plan = initialPlan;
      this.pinnedOutputItem = initialPlan.outputItem();
      this.resolver.setLedger(ledger);
   }

   @Override
   public boolean isFinished() {
      return this.controller != null
         && this.phase == CraftMacroPhase.DONE
         && this.controller.getItemStorage().getItemCount(this.plan.outputItem()) >= this.plan.targetCount()
         && this.ownPlacedTableBlock(this.controller) == null;
   }

   @Override
   protected boolean shouldAvoidPickingUp(PlayerEngineController mod) {
      return false;
   }

   @Override
   protected void onResourceStart(PlayerEngineController mod) {
      this.phase = CraftMacroPhase.PLAN;
      this.tableApproachStallTicks = 0;
      this.adoptedForeignTable = false;
      this.selfPlacedTablePos = null;
      this.reclaimPickupTicks = 0;
      this.partialShortfallNote = null;
      this.tablePlaceTicks = 0;
      this.ingredientRecoveryCount = 0;
      this.lastRecoveryOutputHeld = -1;
      this.replan(mod);
      this.requirements.clear();
      this.requirements.add(new MaterialResolver.BudgetTarget(this.plan.outputItem(), this.plan.targetCount()));
      this.tableRequirementAdds = 0;
      this.dispatchPinKey = null;
      this.dispatchPinAbsolute = 0;
      this.heldAtPin = 0;
      this.lastDispatchDiag = "";
   }

   @Override
   protected Task onResourceTick(PlayerEngineController mod) {
      if (this.failureReason != null) {
         this.setDebugState(this.failureReason);
         return null;
      } else if (mod.getItemStorage().getItemCount(this.plan.outputItem()) >= this.plan.targetCount()) {
         this.phase = CraftMacroPhase.DONE;
         return this.reclaimOwnPlacedTable(mod);
      } else {
         switch (this.phase) {
            case PLAN:
               this.replan(mod);
               if (this.resolveNow(mod)) {
                  return null;
               }

               if (this.lastResult.status() == ResolverResult.Status.READY) {
                  this.phase = CraftMacroPhase.DONE;
                  return this.reclaimOwnPlacedTable(mod);
               }

               if (this.resolvedExternals().isEmpty()) {
                  this.phase = CraftMacroPhase.CRAFT_2X2_INTERMEDIATES;
                  this.inventoryStepIndex = 0;
               } else {
                  this.enterCollectPhase(mod);
               }
               break;
            case COLLECT_MISSING_MATERIALS:
               Task collect = this.tickCollectMissingMaterials(mod);
               if (collect != null) {
                  return collect;
               }
               break;
            case CRAFT_2X2_INTERMEDIATES:
               if (this.resolveNow(mod)) {
                  return null;
               }

               if (!this.resolvedExternals().isEmpty() && !this.externalMaterialsMet(mod)) {
                  this.enterCollectPhase(mod);
                  return null;
               }

               Task t = this.runNextInventoryStep(mod);
               if (t != null) {
                  return t;
               }

               if (!this.isInventoryPhaseComplete(mod)) {
                  return null;
               }

               if (this.activeRequiresCraftingTable() && !this.craftMacroTableReachable(mod)) {
                  this.phase = CraftMacroPhase.FIND_OR_PLACE_TABLE;
               } else if (this.activeTableRecipe() != null) {
                  this.syncCraftingTablePos(mod);
                  this.tableCraftsRemaining = this.tableCraftsStillNeeded(mod);
                  this.phase = this.craftMacroTableReachable(mod) ? CraftMacroPhase.MOVE_TO_TABLE : CraftMacroPhase.FIND_OR_PLACE_TABLE;
               } else {
                  this.phase = CraftMacroPhase.VERIFY_OUTPUT;
               }
               break;
            case FIND_OR_PLACE_TABLE:
               this.adoptPlacedTable(mod);
               this.syncCraftingTablePos(mod);
               if (this.craftMacroTableReachable(mod)) {
                  if (this.requirementsContainTable()) {
                     this.collapseTableRequirement("reachable table adopted");
                  }

                  this.phase = CraftMacroPhase.MOVE_TO_TABLE;
                  return null;
               }

               BlockPos ownPlaced = this.ownPlacedTableBlock(mod);
               if (ownPlaced != null) {
                  this.craftingTablePos = ownPlaced;
                  this.adoptedForeignTable = false;
                  this.setDebugState("Walking to placed crafting table " + ownPlaced.toShortString());
                  Debug.logInternal(
                     "[[CRAFT-RESOLVER-DIAG]] FIND_OR_PLACE_TABLE: reusing own placed table at " + ownPlaced.toShortString() + " (walk, do not place another)"
                  );
                  this.phase = CraftMacroPhase.MOVE_TO_TABLE;
                  return null;
               }

               BlockPos reusable = CraftingTableLocator.findReusableNearby(mod, mod.getModSettings().getCraftingTableReuseRadius()).orElse(null);
               if (reusable != null) {
                  this.craftingTablePos = reusable;
                  this.tablePlacedByTask = false;
                  this.adoptedForeignTable = true;
                  this.tableApproachStallTicks = 0;
                  this.setDebugState("Walking to existing crafting table " + reusable.toShortString());
                  Debug.logInternal(
                     "[[CRAFT-RESOLVER-DIAG]] FIND_OR_PLACE_TABLE: reusing pre-existing table at "
                        + reusable.toShortString()
                        + " within "
                        + mod.getModSettings().getCraftingTableReuseRadius()
                        + " blocks (walk, do not place another)"
                  );
                  this.phase = CraftMacroPhase.MOVE_TO_TABLE;
                  return null;
               }

               if (mod.getItemStorage().hasItem(Items.CRAFTING_TABLE)) {
                  this.tablePlaceTicks++;
                  if (this.tablePlaceTicks > MAX_TABLE_PLACE_TICKS) {
                     this.pendingTablePlaceTask = null;
                     this.tablePlaceTicks = 0;
                     this.terminateMacro("Cannot finish crafting " + this.outputName() + ": timed out placing crafting table nearby.");
                     return null;
                  }
                  this.setDebugState("Placing crafting table");
                  this.tablePlacedByTask = true;
                  this.adoptedForeignTable = false;
                  Debug.logInternal("[[CRAFT-RESOLVER-DIAG]] FIND_OR_PLACE_TABLE: placing crafting table from inventory");
                  if (this.pendingTablePlaceTask == null) {
                     this.pendingTablePlaceTask = new PlaceBlockNearbyTask(Blocks.CRAFTING_TABLE);
                  }

                  return this.pendingTablePlaceTask;
               }
               this.tablePlaceTicks = 0;

               if (!this.requirementsContainTable()) {
                  if (this.tableRequirementAdds >= 3) {
                     this.terminateMacro(
                        "Cannot finish crafting "
                           + this.outputName()
                           + ": the crafting table was lost repeatedly (placed "
                           + this.tableRequirementAdds
                           + " times); giving up."
                     );
                     return null;
                  }

                  this.tableRequirementAdds++;
                  this.requirements.add(new MaterialResolver.BudgetTarget(Items.CRAFTING_TABLE, 1));
                  Debug.logInternal(
                     "[[CRAFT-RESOLVER-DIAG]] REQUIREMENT-ADD crafting_table (add #"
                        + this.tableRequirementAdds
                        + ") requirements="
                        + this.describeRequirements()
                        + " sig="
                        + this.requirementSetSig()
                  );
               }

               this.beginIngredientRecovery(mod);
               break;
            case MOVE_TO_TABLE:
               if (!this.ensureCraftingTablePos(mod)) {
                  this.phase = CraftMacroPhase.FIND_OR_PLACE_TABLE;
                  return null;
               }

               if (!CraftingTableLocator.isReachable(mod, this.craftingTablePos)) {
                  this.tableApproachStallTicks++;
                  if (this.tableApproachStallTicks >= 300) {
                     if (this.adoptedForeignTable && this.craftingTablePos != null) {
                        Debug.logInternal(
                           "[[CRAFT-RESOLVER-DIAG]] MOVE_TO_TABLE: adopted pre-existing table "
                              + this.craftingTablePos.toShortString()
                              + " unreachable within approach bound -> place own table instead"
                        );
                        mod.getBlockScanner().requestBlockUnreachable(this.craftingTablePos, 0);
                        this.craftingTablePos = null;
                        this.adoptedForeignTable = false;
                        this.tableApproachStallTicks = 0;
                        this.phase = CraftMacroPhase.FIND_OR_PLACE_TABLE;
                        return null;
                     }

                     this.terminateMacro("Cannot finish crafting " + this.outputName() + ": the crafting table is unreachable (approach stalled).");
                     return null;
                  }

                  this.setDebugState("Moving to table " + this.craftingTablePos.toShortString());
                  return new GetWithinRangeOfBlockTask(this.craftingTablePos, 3);
               }

               this.tableApproachStallTicks = 0;
               this.lookHold.setInterval(mod.getModSettings().getCraftTableLookHoldSeconds());
               this.lookHold.reset();
               this.tableCraftsRemaining = this.tableCraftsStillNeeded(mod);
               this.phase = CraftMacroPhase.LOOK_AT_TABLE;
               break;
            case LOOK_AT_TABLE:
               this.lookAtTable(mod);
               if (this.lookHold.elapsed()) {
                  this.phase = CraftMacroPhase.CRAFT_3X3_OUTPUT;
                  this.delayActive = false;
               }
               break;
            case CRAFT_3X3_OUTPUT:
               if (mod.getItemStorage().getItemCount(this.plan.outputItem()) >= this.plan.targetCount()) {
                  this.phase = CraftMacroPhase.VERIFY_OUTPUT;
                  return null;
               }

               RecipeTarget tableRecipe = this.activeTableRecipe();
               if (tableRecipe == null) {
                  this.phase = CraftMacroPhase.VERIFY_OUTPUT;
                  return null;
               }

               if (!this.ensureCraftingTablePos(mod)) {
                  this.phase = CraftMacroPhase.FIND_OR_PLACE_TABLE;
                  return null;
               }

               if (!CraftingTableLocator.isReachable(mod, this.craftingTablePos)) {
                  this.phase = CraftMacroPhase.MOVE_TO_TABLE;
                  return null;
               }

               if (!CraftingInventoryOps.hasMaterials(mod, tableRecipe)) {
                  this.setDebugState("Missing ingredients for the table craft of " + this.outputName() + "; recovering");
                  this.beginIngredientRecovery(mod);
                  return null;
               }

               if (this.tableCraftsRemaining <= 0) {
                  this.tableCraftsRemaining = this.tableCraftsStillNeeded(mod);
               }

               if (this.tableCraftsRemaining <= 0) {
                  this.phase = CraftMacroPhase.VERIFY_OUTPUT;
                  return null;
               }

               this.setDebugState("Table crafting " + this.plan.outputItem().getDescription().getString());
               if (!this.delayActive) {
                  this.lookAtTable(mod);
                  this.craftDelay.setInterval(mod.getModSettings().getCraftDelaySeconds());
                  this.craftDelay.reset();
                  this.delayActive = true;
                  return null;
               }

               if (!this.craftDelay.elapsed()) {
                  this.lookAtTable(mod);
                  return null;
               }

               this.delayActive = false;
               this.lookAtTable(mod);
               RecipeTarget single = new RecipeTarget(
                  tableRecipe.getOutputItem(),
                  tableRecipe.getRecipe().outputCount(),
                  tableRecipe.getRecipe(),
                  tableRecipe.getMcRecipe(),
                  tableRecipe.getMcResultStack(),
                  tableRecipe.getRegistries()
               );
               if (CraftingInventoryOps.performSingleCraft(mod, single)) {
                  this.tableCraftsRemaining--;
               } else if (!CraftingInventoryOps.hasRoomForOutput(mod, single)) {
                  this.terminateMacro("inventory_full: cannot craft " + this.outputName() + " (no free inventory slot for output)");
                  return null;
               } else {
                  this.beginIngredientRecovery(mod);
               }
               break;
            case VERIFY_OUTPUT:
               if (mod.getItemStorage().getItemCount(this.plan.outputItem()) >= this.plan.targetCount()) {
                  this.phase = CraftMacroPhase.DONE;
               } else {
                  this.resumeAfterIncompleteOutput(mod);
               }
               break;
            case DONE:
               return this.reclaimOwnPlacedTable(mod);
         }

         return null;
      }
   }

   private void enterCollectPhase(PlayerEngineController mod) {
      if (!this.allowExternalCollect) {
         List<ItemTarget> owed = this.resolvedExternals();
         String shortfall = this.collectShortfallReason(mod, owed);
         int heldNow = mod.getItemStorage().getItemCount(this.plan.outputItem());
         boolean needTableBudget = this.plan.requiresCraftingTable()
            && !this.craftMacroTableReachable(mod)
            && !mod.getItemStorage().hasItem(Items.CRAFTING_TABLE)
            && this.plan.outputItem() != Items.CRAFTING_TABLE;
         int lo = heldNow + 1;
         int hi = this.plan.targetCount() - 1;
         int bestTarget = -1;
         while (lo <= hi) {
            int mid = lo + ((hi - lo) >>> 1);
            List<MaterialResolver.BudgetTarget> probe = needTableBudget
               ? List.of(new MaterialResolver.BudgetTarget(this.plan.outputItem(), mid),
                         new MaterialResolver.BudgetTarget(Items.CRAFTING_TABLE, 1))
               : List.of(new MaterialResolver.BudgetTarget(this.plan.outputItem(), mid));
            ResolverResult sub = this.resolver.resolveBudget(mod, probe);
            boolean craftableFromInventory = sub.status() == ResolverResult.Status.NEEDS_WORK
               && sub.externalNeeded().isEmpty()
               && !sub.remainingSteps().isEmpty();
            if (craftableFromInventory) {
               bestTarget = mid;
               lo = mid + 1;
            } else {
               hi = mid - 1;
            }
         }
         if (bestTarget > heldNow) {
            java.util.Optional<CraftMacroPlan> reduced = CraftMacroPlanner.plan(
               mod, new ItemTarget(this.plan.outputItem(), bestTarget));
            if (reduced.isPresent()) {
               this.partialShortfallNote = shortfall;
               this.plan = reduced.get();
               this.requirements.clear();
               this.requirements.add(new MaterialResolver.BudgetTarget(this.plan.outputItem(), bestTarget));
               if (needTableBudget) {
                  this.requirements.add(new MaterialResolver.BudgetTarget(Items.CRAFTING_TABLE, 1));
               }
               this.collapseSatisfiedRequirements(mod);
               this.lastResult = this.resolver.resolveBudget(mod, this.requirements);
               this.lastDeficit = Integer.MAX_VALUE;
               this.noProgressCount = 0;
               this.resolveAttempts = 0;
               this.phase = CraftMacroPhase.CRAFT_2X2_INTERMEDIATES;
               this.inventoryStepIndex = 0;
               Debug.logInternal(
                  "[[CRAFT-RESOLVER-DIAG]] enterCollectPhase: external collect disabled -> reduced target to "
                     + bestTarget + " (" + shortfall + ")"
               );
               return;
            }
         }
         this.terminateMacro(shortfall);
         return;
      }
      this.phase = CraftMacroPhase.COLLECT_MISSING_MATERIALS;
      this.collectStallTicks = 0;
      this.collectNoGainTicks = 0;
      this.lastCollectHeld = -1;
      Debug.logInternal(
         "[[CRAFT-RESOLVER-DIAG]] enterCollectPhase: requirements="
            + this.describeRequirements()
            + " sig="
            + this.requirementSetSig()
            + " externals="
            + this.resolvedExternals()
            + " pin="
            + (this.dispatchPinKey == null ? "none" : this.dispatchPinKey + "@" + this.dispatchPinAbsolute)
      );
      this.collectSettleTimer.setInterval(mod.getModSettings().getMineCollectSettleSeconds());
      this.collectSettleTimer.forceElapse();
   }

   private Task tickCollectMissingMaterials(PlayerEngineController mod) {
      if (this.resolveNow(mod)) {
         return null;
      } else {
         List<ItemTarget> externals = this.resolvedExternals();
         String toolReason = this.dispatchedGatherToolFailureReason();
         if (toolReason != null) {
            this.terminateMacro(toolReason);
            return null;
         } else {
            int held = this.totalExternalHeld(mod, externals);
            boolean progressing = held > this.lastCollectHeld || this.matchingDropsInFlight(mod) || this.reachableSourceForAnyExternal(mod, externals);
            if (progressing) {
               this.collectStallTicks = 0;
            } else {
               this.collectStallTicks++;
            }

            boolean strictGain = held > this.lastCollectHeld;
            if (!strictGain && !this.matchingDropsInFlight(mod)) {
               this.collectNoGainTicks++;
            } else {
               this.collectNoGainTicks = 0;
            }

            this.lastCollectHeld = held;
            Debug.logInternal(
               "[[CRAFT-RESOLVER-DIAG]] COLLECT stall: held="
                  + held
                  + " progressing="
                  + progressing
                  + " collectStallTicks="
                  + this.collectStallTicks
                  + " collectNoGainTicks="
                  + this.collectNoGainTicks
            );
            if (!externals.isEmpty()) {
               ItemTarget target = externals.get(0);
               if (this.collectStallTicks < 300 && this.collectNoGainTicks < 1200) {
                  int heldMatching = mod.getItemStorage().getItemCount(target.getMatches());
                  int recomputed = heldMatching + target.getTargetCount();
                  String key = externalKeyOf(target) + "|" + this.requirementSetSig();
                  String pinEvent;
                  if (!key.equals(this.dispatchPinKey)) {
                     this.dispatchPinKey = key;
                     this.dispatchPinAbsolute = recomputed;
                     this.heldAtPin = heldMatching;
                     pinEvent = "NEW";
                  } else if (heldMatching < this.heldAtPin) {
                     this.dispatchPinAbsolute = recomputed;
                     this.heldAtPin = heldMatching;
                     pinEvent = "REPIN(inventory shrank)";
                  } else if (recomputed > this.dispatchPinAbsolute) {
                     pinEvent = "CLAMPED(DISPATCH-DRIFT)";
                  } else {
                     if (recomputed < this.dispatchPinAbsolute) {
                        this.dispatchPinAbsolute = recomputed;
                        this.heldAtPin = heldMatching;
                     }

                     pinEvent = "HELD";
                  }

                  ItemTarget absoluteTarget = new ItemTarget(target, this.dispatchPinAbsolute);
                  String dispatchDiag = "[[CRAFT-RESOLVER-DIAG]] DISPATCH external="
                     + target
                     + " net="
                     + target.getTargetCount()
                     + " heldMatching="
                     + heldMatching
                     + " absolute="
                     + this.dispatchPinAbsolute
                     + " pin="
                     + pinEvent
                     + " requirements="
                     + this.describeRequirements();
                  if (!dispatchDiag.equals(this.lastDispatchDiag)) {
                     this.lastDispatchDiag = dispatchDiag;
                     Debug.logInternal(dispatchDiag);
                  }

                  this.setDebugState("Collecting " + absoluteTarget);
                  ResourceTask gather = TaskCatalogue.getItemTask(absoluteTarget);
                  if (gather == null) {
                     return this.advanceAfterCollectFail(target);
                  } else {
                     this.collectSettleTimer.reset();
                     return gather;
                  }
               } else if (this.matchingDropsInFlight(mod)) {
                  this.setDebugState("Waiting for just-mined drop before deciding materials unreachable");
                  return null;
               } else {
                  this.terminateMacro(this.collectShortfallReason(mod, externals));
                  return null;
               }
            } else if (!this.collectSettleTimer.elapsed() && this.matchingDropsInFlight(mod)) {
               this.setDebugState("Waiting for just-mined drop to be picked up before crafting");
               return null;
            } else {
               this.phase = CraftMacroPhase.CRAFT_2X2_INTERMEDIATES;
               this.inventoryStepIndex = this.findFirstOpenInventoryStep(mod);
               return null;
            }
         }
      }
   }

   private boolean matchingDropsInFlight(PlayerEngineController mod) {
      Vec3 origin = mod.getPlayer().position();
      double dropRadius = mod.getModSettings().getAggregateCountDropRadius();
      ItemTarget outputTarget = new ItemTarget(this.plan.outputItem(), 1);
      if (!MaterialAvailability.targetsMetSufficiency(mod, origin, dropRadius, outputTarget) && mod.getEntityTracker().itemDropped(outputTarget)) {
         return true;
      } else {
         for (ItemTarget ext : this.resolvedExternals()) {
            if (!ItemTarget.nullOrEmpty(ext) && mod.getEntityTracker().itemDropped(ext)) {
               return true;
            }
         }

         return false;
      }
   }

   private boolean reachableSourceForAnyExternal(PlayerEngineController mod, List<ItemTarget> externals) {
      Vec3 origin = mod.getPlayer().position();
      double dropRadius = mod.getModSettings().getAggregateCountDropRadius();
      double localSourceBlockRadius = Math.min(mod.getModSettings().getAggregateLocalSourceBlockRadius(), mod.getModSettings().getAgenticMaxTravelRadius());

      for (ItemTarget target : externals) {
         if (!ItemTarget.nullOrEmpty(target)
            && target.getTargetCount() > 0
            && MaterialAvailability.reachableLocalSourceCoversNetDemand(mod, target, origin, dropRadius, localSourceBlockRadius)) {
            return true;
         }
      }

      return false;
   }

   private int totalExternalHeld(PlayerEngineController mod, List<ItemTarget> externals) {
      int sum = 0;

      for (ItemTarget target : externals) {
         sum += mod.getItemStorage().getItemCount(target.getMatches());
      }

      return sum;
   }

   private void terminateMacro(String reason) {
      this.failureReason = reason;
      this.setDebugState(reason);
      this.phase = CraftMacroPhase.DONE;
      this.stop();
   }

   private boolean requirementsContainTable() {
      for (MaterialResolver.BudgetTarget bt : this.requirements) {
         if (bt.item() == Items.CRAFTING_TABLE) {
            return true;
         }
      }

      return false;
   }

   private void collapseSatisfiedRequirements(PlayerEngineController mod) {
      if (this.requirementsContainTable()) {
         if (mod.getItemStorage().hasItem(Items.CRAFTING_TABLE)) {
            this.collapseTableRequirement("table item held");
         } else if (this.ownPlacedTableBlock(mod) != null) {
            this.collapseTableRequirement("own placed table standing");
         }
      }
   }

   private void collapseTableRequirement(String why) {
      this.requirements.removeIf(bt -> bt.item() == Items.CRAFTING_TABLE);
      Debug.logInternal(
         "[[CRAFT-RESOLVER-DIAG]] REQUIREMENT-COLLAPSE crafting_table ("
            + why
            + ") -> requirements="
            + this.describeRequirements()
            + " sig="
            + this.requirementSetSig()
      );
   }

   private String requirementSetSig() {
      StringBuilder sb = new StringBuilder();

      for (MaterialResolver.BudgetTarget bt : this.requirements) {
         if (sb.length() > 0) {
            sb.append(',');
         }

         sb.append(ItemHelper.stripItemName(bt.item())).append(':').append(bt.count());
      }

      return sb.toString();
   }

   private String describeRequirements() {
      StringBuilder sb = new StringBuilder("[");

      for (MaterialResolver.BudgetTarget bt : this.requirements) {
         if (sb.length() > 1) {
            sb.append(", ");
         }

         sb.append(ItemHelper.stripItemName(bt.item())).append(" x").append(bt.count());
      }

      return sb.append(']').toString();
   }

   private static String externalKeyOf(ItemTarget target) {
      if (target.isCatalogueItem()) {
         return target.getCatalogueName();
      } else {
         Item[] matches = target.getMatches();
         String[] names = new String[matches.length];

         for (int i = 0; i < matches.length; i++) {
            names[i] = matches[i] == null ? "null" : ItemHelper.stripItemName(matches[i]);
         }

         Arrays.sort((Object[])names);
         return String.join(",", names);
      }
   }

   private static String describeTarget(ItemTarget target) {
      return describeTarget(null, target);
   }

   private static String describeTarget(PlayerEngineController mod, ItemTarget target) {
      if (target.isCatalogueItem() && target.getCatalogueName() != null) {
         return target.getCatalogueName();
      } else {
         Item[] m = target.getMatches();
         if (m.length == 0 || m[0] == null) {
            return "unknown";
         }
         Item chosen = m[0];
         int bestScore = Integer.MIN_VALUE;
         for (Item cand : m) {
            if (cand == null) continue;
            String ns = BuiltInRegistries.ITEM.getKey(cand).getNamespace();
            int score = switch (ns) {
               case "minecraft" -> 500;
               case "alltheores" -> 260;
               case "mekanism", "create", "immersiveengineering" -> 220;
               case "thermal", "ae2", "powah", "enderio" -> 180;
               case "ad_astra", "mffs", "everythingcopper", "modern_industrialization" -> -120;
               default -> 40;
            };
            if (mod != null && mod.getItemStorage().getItemCount(cand) > 0) {
               score += 1000;
            }
            if (score > bestScore) {
               bestScore = score;
               chosen = cand;
            }
         }
         return ItemHelper.stripItemName(chosen);
      }
   }

   private String outputName() {
      String raw = this.plan.outputItem().getDescription().getString();
      if (raw != null && (raw.contains("%") || raw.startsWith("item.") || raw.startsWith("block."))) {
         String cleaned = raw.replaceAll("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]", "").replaceAll("\\s+", " ").trim();
         if (!cleaned.isEmpty() && !cleaned.startsWith("item.") && !cleaned.startsWith("block.")) {
            return cleaned;
         }
         return BuiltInRegistries.ITEM.getKey(this.plan.outputItem()).toString();
      }
      return raw == null || raw.isBlank() ? BuiltInRegistries.ITEM.getKey(this.plan.outputItem()).toString() : raw;
   }

   private String collectShortfallReason(PlayerEngineController mod, List<ItemTarget> externals) {
      StringBuilder owed = new StringBuilder();

      for (ItemTarget t : externals) {
         if (!ItemTarget.nullOrEmpty(t) && t.getTargetCount() > 0) {
            if (owed.length() > 0) {
               owed.append(", ");
            }

            owed.append(t.getTargetCount()).append(' ').append(describeTarget(mod, t));
         }
      }

      String subject = this.outputName() + (this.requirementsContainTable() ? " and its crafting table" : "");
      return "Cannot finish crafting "
         + subject
         + ": still need "
         + (owed.length() == 0 ? "materials" : owed)
         + " and no reachable source (holding "
         + heldWoodSummary(mod)
         + ").";
   }

   private static String heldWoodSummary(PlayerEngineController mod) {
      StringBuilder sb = new StringBuilder();
      appendHeldCounts(mod, sb, ItemHelper.LOG);
      appendHeldCounts(mod, sb, ItemHelper.PLANKS);
      return sb.length() == 0 ? "nothing" : sb.toString();
   }

   private static void appendHeldCounts(PlayerEngineController mod, StringBuilder sb, Item[] family) {
      for (Item it : family) {
         if (it != null) {
            int held = mod.getItemStorage().getItemCount(it);
            if (held > 0) {
               if (sb.length() > 0) {
                  sb.append(", ");
               }

               sb.append(ItemHelper.stripItemName(it)).append('=').append(held);
            }
         }
      }
   }

   private void beginIngredientRecovery(PlayerEngineController mod) {
      int heldOut = mod.getItemStorage().getItemCount(this.plan.outputItem());
      if (heldOut > this.lastRecoveryOutputHeld) {
         this.lastRecoveryOutputHeld = heldOut;
         this.ingredientRecoveryCount = 1;
      } else {
         this.ingredientRecoveryCount++;
         if (this.ingredientRecoveryCount > MAX_INGREDIENT_RECOVERY_ATTEMPTS) {
            this.terminateMacro("Cannot finish crafting " + this.outputName() + ": repeated ingredient recovery made no progress.");
            return;
         }
      }
      this.replan(mod);
      this.delayActive = false;
      if (!this.resolveNow(mod)) {
         if (!this.resolvedExternals().isEmpty() && !this.externalMaterialsMet(mod)) {
            this.enterCollectPhase(mod);
         } else {
            this.inventoryStepIndex = this.findFirstOpenInventoryStep(mod);
            if (this.inventoryStepIndex < this.inventorySteps(mod).size()) {
               this.phase = CraftMacroPhase.CRAFT_2X2_INTERMEDIATES;
            } else if (!this.resolvedExternals().isEmpty()) {
               this.enterCollectPhase(mod);
            } else if (this.finalTableCraftPending(mod)) {
               this.advanceToFinalTableCraft(mod);
            } else {
               this.terminateMacro("Cannot finish crafting " + this.outputName() + ": no remaining craft step or gatherable material can produce it.");
            }
         }
      }
   }

   private void adoptPlacedTable(PlayerEngineController mod) {
      if (this.pendingTablePlaceTask != null) {
         BlockPos placed = this.pendingTablePlaceTask.getPlaced();
         if (placed != null && CraftingTableLocator.isCraftingTableBlock(mod.getWorld().getBlockState(placed))) {
            this.craftingTablePos = placed;
            this.selfPlacedTablePos = placed;
            this.tablePlacedByTask = true;
            this.adoptedForeignTable = false;
            this.pendingTablePlaceTask = null;
            this.tablePlaceTicks = 0;
            Debug.logInternal("[[CRAFT-RESOLVER-DIAG]] adopted just-placed crafting table at " + placed.toShortString());
         }
      }
   }

   private RecipeTarget activeTableRecipe() {
      for (CraftMacroStep step : this.resolvedSteps()) {
         if (step.kind() == CraftMacroStepKind.CRAFT_OUTPUT_IN_TABLE && step.recipeTarget() != null) {
            return step.recipeTarget();
         }
      }
      return this.plan == null ? null : this.plan.finalTableRecipe();
   }

   private boolean activeRequiresCraftingTable() {
      for (CraftMacroStep step : this.resolvedSteps()) {
         if (step.kind() == CraftMacroStepKind.CRAFT_OUTPUT_IN_TABLE && step.recipeTarget() != null) {
            return true;
         }
      }
      return this.plan != null && this.plan.requiresCraftingTable();
   }

   private boolean finalTableCraftPending(PlayerEngineController mod) {
      if (this.activeTableRecipe() == null) {
         return false;
      } else if (mod.getItemStorage().getItemCount(this.plan.outputItem()) >= this.plan.targetCount()) {
         return false;
      } else {
         boolean tableStepRemains = this.resolvedSteps().stream().anyMatch(s -> s.kind() == CraftMacroStepKind.CRAFT_OUTPUT_IN_TABLE);
         return !tableStepRemains ? false : this.findFirstOpenInventoryStep(mod) >= this.inventorySteps(mod).size() && this.externalMaterialsMet(mod);
      }
   }

   private void advanceToFinalTableCraft(PlayerEngineController mod) {
      this.adoptPlacedTable(mod);
      this.syncCraftingTablePos(mod);
      this.tableCraftsRemaining = this.tableCraftsStillNeeded(mod);
      boolean reachable = this.craftMacroTableReachable(mod);
      this.phase = reachable ? CraftMacroPhase.MOVE_TO_TABLE : CraftMacroPhase.FIND_OR_PLACE_TABLE;
      Debug.logInternal(
         "[[CRAFT-RESOLVER-DIAG]] advanceToFinalTableCraft: output="
            + this.plan.outputItem().getDescription().getString()
            + " tableReachable="
            + reachable
            + " -> phase="
            + this.phase
            + " craftsRemaining="
            + this.tableCraftsRemaining
      );
   }

   private boolean tableCraftInProgress() {
      boolean tablePhase = this.phase == CraftMacroPhase.FIND_OR_PLACE_TABLE
         || this.phase == CraftMacroPhase.MOVE_TO_TABLE
         || this.phase == CraftMacroPhase.LOOK_AT_TABLE
         || this.phase == CraftMacroPhase.CRAFT_3X3_OUTPUT;
      if (!tablePhase) {
         return false;
      } else {
         boolean tableStepRemains = this.resolvedSteps().stream().anyMatch(s -> s.kind() == CraftMacroStepKind.CRAFT_OUTPUT_IN_TABLE);
         if (!tableStepRemains) {
            return false;
         } else {
            return this.delayActive ? true : this.tableApproachStallTicks < 300;
         }
      }
   }

   private void syncCraftingTablePos(PlayerEngineController mod) {
      if (this.craftingTablePos == null
         || !CraftingTableLocator.isCraftingTableBlock(mod.getWorld().getBlockState(this.craftingTablePos))
         || !CraftingTableLocator.isReachable(mod, this.craftingTablePos)) {
         CraftingTableLocator.findReachable(mod, this.craftingTablePos).filter(t -> CraftingTableLocator.isReachable(mod, t.pos())).ifPresent(t -> {
            boolean keepSelfPlaced = t.pos().equals(this.selfPlacedTablePos)
               || (this.tablePlacedByTask && t.pos().equals(this.craftingTablePos));
            this.craftingTablePos = t.pos();
            this.tablePlacedByTask = keepSelfPlaced || t.placedByThisTask();
         });
      }
   }

   private boolean ensureCraftingTablePos(PlayerEngineController mod) {
      this.syncCraftingTablePos(mod);
      return this.craftingTablePos != null && CraftingTableLocator.isCraftingTableBlock(mod.getWorld().getBlockState(this.craftingTablePos));
   }

   private void lookAtTable(PlayerEngineController mod) {
      if (this.craftingTablePos != null) {
         LookHelper.lookAt(mod, this.craftingTablePos.getCenter());
      }
   }

   private int tableCraftsStillNeeded(PlayerEngineController mod) {
      RecipeTarget tableRecipe = this.activeTableRecipe();
      if (tableRecipe == null) {
         return 0;
      } else {
         int outHave = mod.getItemStorage().getItemCount(this.plan.outputItem());
         int outNeed = this.plan.targetCount() - outHave;
         return outNeed <= 0 ? 0 : (int)Math.ceil((double)outNeed / (double)tableRecipe.getRecipe().outputCount());
      }
   }

   private void resumeAfterIncompleteOutput(PlayerEngineController mod) {
      this.beginIngredientRecovery(mod);
   }

   private boolean externalMaterialsMet(PlayerEngineController mod) {
      return this.resolvedExternals().isEmpty();
   }

   private List<CraftMacroStep> inventorySteps(PlayerEngineController mod) {
      return this.resolvedSteps()
         .stream()
         .filter(s -> s.kind() != CraftMacroStepKind.CRAFT_OUTPUT_IN_TABLE)
         .filter(s -> !this.shouldSkipInventoryStep(mod, s))
         .toList();
   }

   private int findFirstOpenInventoryStep(PlayerEngineController mod) {
      List<CraftMacroStep> steps = this.inventorySteps(mod);

      for (int i = 0; i < steps.size(); i++) {
         if (!this.inventoryStepSatisfied(mod, steps.get(i))) {
            return i;
         }
      }

      return steps.size();
   }

   private boolean needsMoreInventorySteps(PlayerEngineController mod) {
      return this.findFirstOpenInventoryStep(mod) < this.inventorySteps(mod).size();
   }

   private boolean inventoryStepStuck(PlayerEngineController mod, boolean acquisitionInFlight) {
      List<CraftMacroStep> steps = this.inventorySteps(mod);
      int open = this.findFirstOpenInventoryStep(mod);
      if (open >= steps.size()) {
         this.invStallStepSig = null;
         this.invStallOutputHeld = -1;
         this.invStallTicks = 0;
         return false;
      } else {
         CraftMacroStep step = steps.get(open);
         String sig = step.kind() + ":" + step.recipeTarget().getOutputItem().getDescriptionId();
         int held = this.inventoryStepOutputHeld(mod, step);
         if (this.delayActive || acquisitionInFlight) {
            this.invStallStepSig = sig;
            this.invStallOutputHeld = held;
            this.invStallTicks = 0;
            return false;
         } else if (sig.equals(this.invStallStepSig) && held <= this.invStallOutputHeld) {
            this.invStallTicks++;
            return this.invStallTicks >= 60;
         } else {
            this.invStallStepSig = sig;
            this.invStallOutputHeld = held;
            this.invStallTicks = 0;
            return false;
         }
      }
   }

   private int inventoryStepOutputHeld(PlayerEngineController mod, CraftMacroStep step) {
      return step.outputMatches() != null && step.outputMatches().length > 0
         ? mod.getItemStorage().getItemCount(step.outputMatches())
         : mod.getItemStorage().getItemCount(step.recipeTarget().getOutputItem());
   }

   private boolean isInventoryPhaseComplete(PlayerEngineController mod) {
      return this.delayActive ? false : !this.needsMoreInventorySteps(mod);
   }

   private boolean craftMacroTableReachable(PlayerEngineController mod) {
      return this.craftingTablePos != null && CraftingTableLocator.isReachable(mod, this.craftingTablePos)
         ? true
         : CraftingTableLocator.findReachable(mod, this.craftingTablePos).filter(t -> CraftingTableLocator.isReachable(mod, t.pos())).isPresent();
   }

   private BlockPos ownPlacedTableBlock(PlayerEngineController mod) {
      BlockPos pos = this.selfPlacedTablePos != null
         ? this.selfPlacedTablePos
         : (this.tablePlacedByTask ? this.craftingTablePos : null);
      return CraftingTableLocator.hasPendingReclaim(mod, pos, Blocks.CRAFTING_TABLE, this.reclaimPickupTicks) ? pos : null;
   }

   private Task reclaimOwnPlacedTable(PlayerEngineController mod) {
      BlockPos ownTable = this.ownPlacedTableBlock(mod);
      if (ownTable == null) {
         this.selfPlacedTablePos = null;
         this.tablePlacedByTask = false;
         this.reclaimPickupTicks = 0;
         return null;
      }
      if (CraftingTableLocator.hasTemporaryStation(mod, ownTable, Blocks.CRAFTING_TABLE)) {
         this.reclaimPickupTicks = 0;
      } else {
         this.reclaimPickupTicks++;
      }
      Task reclaim = CraftingTableLocator.reclaimTemporaryStationTask(mod, ownTable, Blocks.CRAFTING_TABLE);
      if (reclaim != null) {
         this.setDebugState("Reclaiming self-placed crafting table...");
         return reclaim;
      }
      this.selfPlacedTablePos = null;
      this.tablePlacedByTask = false;
      this.reclaimPickupTicks = 0;
      return null;
   }

   private boolean shouldSkipInventoryStep(PlayerEngineController mod, CraftMacroStep step) {
      return step.kind() == CraftMacroStepKind.CRAFT_CRAFTING_TABLE_IN_INVENTORY
         && this.plan.outputItem() != Items.CRAFTING_TABLE
         && this.craftMacroTableReachable(mod);
   }

   private Task advanceAfterCollectFail(ItemTarget undispatchable) {
      this.terminateMacro(
         "Cannot finish crafting "
            + this.outputName()
            + ": no gather task can obtain "
            + undispatchable.getTargetCount()
            + " "
            + describeTarget(undispatchable)
            + "."
      );
      return null;
   }

   private Task runNextInventoryStep(PlayerEngineController mod) {
      List<CraftMacroStep> steps = this.inventorySteps(mod);

      for (this.inventoryStepIndex = 0; this.inventoryStepIndex < steps.size(); this.delayActive = false) {
         CraftMacroStep step = steps.get(this.inventoryStepIndex);
         if (!this.inventoryStepSatisfied(mod, step)) {
            this.setDebugState("Crafting " + step.debugLabel());
            if (!this.delayActive) {
               this.craftDelay.setInterval(mod.getModSettings().getCraftDelaySeconds());
               this.craftDelay.reset();
               this.delayActive = true;
               return null;
            }

            if (!this.craftDelay.elapsed()) {
               return null;
            }

            this.delayActive = false;
            int completed = CraftingInventoryOps.performCrafts(mod, step.recipeTarget(), step.craftsNeeded());
            if (completed > 0 || this.inventoryStepSatisfied(mod, step)) {
               this.resetCraftFailTracker();
               this.inventoryStepIndex++;
            } else if (!CraftingInventoryOps.hasRoomForOutput(mod, step.recipeTarget())) {
               this.terminateMacro("inventory_full: cannot craft " + this.outputName() + " (no free inventory slot for output)");
            } else if (this.recordCraftFailAndShouldTerminate(mod, step)) {
               this.terminateMacro(this.unsatisfiableStepReason(step));
            } else {
               this.beginIngredientRecovery(mod);
            }

            return null;
         }

         this.inventoryStepIndex++;
      }

      return null;
   }

   private boolean recordCraftFailAndShouldTerminate(PlayerEngineController mod, CraftMacroStep step) {
      String sig = step.kind() + ":" + step.recipeTarget().getOutputItem().getDescriptionId();
      int held = this.inventoryStepOutputHeld(mod, step);
      if (sig.equals(this.craftFailStepSig) && held <= this.craftFailOutputHeld) {
         this.craftFailAttempts++;
         return this.craftFailAttempts >= 4;
      } else {
         this.craftFailStepSig = sig;
         this.craftFailOutputHeld = held;
         this.craftFailAttempts = 1;
         return false;
      }
   }

   private void resetCraftFailTracker() {
      this.craftFailStepSig = null;
      this.craftFailOutputHeld = -1;
      this.craftFailAttempts = 0;
   }

   private String unsatisfiableStepReason(CraftMacroStep step) {
      String output = step.recipeTarget().getOutputItem().getDescription().getString();
      return "Cannot finish crafting " + this.outputName() + ": unable to craft " + output + " (required ingredients are not obtainable).";
   }

   private boolean inventoryStepSatisfied(PlayerEngineController mod, CraftMacroStep step) {
      if (step.kind() == CraftMacroStepKind.CRAFT_CRAFTING_TABLE_IN_INVENTORY
            && this.plan.outputItem() != Items.CRAFTING_TABLE) {
         if (this.craftMacroTableReachable(mod)) {
            return true;
         }

         if (mod.getItemStorage().getItemCount(Items.CRAFTING_TABLE) >= 1) {
            return true;
         }
      }

      int need = step.recipeTarget().getTargetCount();
      if (step.outputMatches() != null && step.outputMatches().length > 0) {
         return mod.getItemStorage().getItemCount(step.outputMatches()) >= need;
      } else {
         Item output = step.recipeTarget().getOutputItem();
         return mod.getItemStorage().getItemCount(output) >= need;
      }
   }

   private void replan(PlayerEngineController mod) {
      ItemTarget request = this.plan.requestedOutput();
      if (this.pinnedOutputItem != null && request.getMatches().length != 1) {
         request = new ItemTarget(this.pinnedOutputItem, request.getTargetCount());
      }

      CraftMacroPlanner.plan(mod, request).ifPresent(p -> this.plan = p);
   }

   private boolean resolveNow(PlayerEngineController mod) {
      this.collapseSatisfiedRequirements(mod);
      this.lastResult = this.resolver.resolveBudget(mod, this.requirements);
      this.resolveAttempts++;
      if (this.lastResult.status() == ResolverResult.Status.UNOBTAINABLE) {
         this.terminateMacro(this.meaningfulReason(this.lastResult));
         return true;
      } else {
         int deficit = this.lastResult.remainingDeficit();
         boolean acquisitionInFlight = this.phase == CraftMacroPhase.COLLECT_MISSING_MATERIALS && !this.resolvedExternals().isEmpty();
         List<ItemTarget> owedExternals = this.resolvedExternals();
         boolean obtainableGatherOwed = !owedExternals.isEmpty() && (this.reachableSourceForAnyExternal(mod, owedExternals) || this.matchingDropsInFlight(mod));
         boolean invStuck = this.inventoryStepStuck(mod, acquisitionInFlight);
         boolean tableCraftInProgress = this.tableCraftInProgress();
         boolean craftOrGatherPending = this.delayActive
            || acquisitionInFlight
            || obtainableGatherOwed
            || tableCraftInProgress
            || this.needsMoreInventorySteps(mod) && !invStuck;
         if (deficit < this.lastDeficit) {
            this.noProgressCount = 0;
         } else if (deficit == this.lastDeficit && !craftOrGatherPending) {
            this.noProgressCount++;
         }

         this.lastDeficit = deficit;
         if (this.noProgressCount >= 3 && !craftOrGatherPending) {
            this.terminateMacro(this.meaningfulReason(this.lastResult));
            return true;
         } else if (this.resolveAttempts >= 64 && this.noProgressCount > 0 && !craftOrGatherPending) {
            this.terminateMacro(this.meaningfulReason(this.lastResult));
            return true;
         } else {
            return false;
         }
      }
   }

   private String meaningfulReason(ResolverResult result) {
      return result != null && result.failureReason() != null && !result.failureReason().isBlank()
         ? result.failureReason()
         : "Cannot finish crafting " + this.outputName() + ": no further progress toward the craft from current materials.";
   }

   private List<CraftMacroStep> resolvedSteps() {
      return this.lastResult == null ? List.of() : this.lastResult.remainingSteps();
   }

   private List<ItemTarget> resolvedExternals() {
      return this.lastResult == null ? List.of() : this.lastResult.externalNeeded();
   }

   private String dispatchedGatherToolFailureReason() {
      String[] holder = new String[1];
      this.thisOrChildSatisfies(t -> {
         if (t instanceof MineAndCollectTask gather && gather.toolAcquisitionFailed()) {
            holder[0] = gather.toolAcquisitionMachineReason().orElse("could_not_acquire_tool");
            return true;
         }

         return false;
      });
      return holder[0];
   }

   @Override
   protected void onResourceStop(PlayerEngineController mod, Task interruptTask) {
      this.craftingTablePos = null;
      this.selfPlacedTablePos = null;
      this.pendingTablePlaceTask = null;
      this.tablePlacedByTask = false;
      this.tableApproachStallTicks = 0;
      this.reclaimPickupTicks = 0;
      this.tablePlaceTicks = 0;
      this.ingredientRecoveryCount = 0;
      this.lastRecoveryOutputHeld = -1;
   }

   @Override
   protected boolean isEqualResource(ResourceTask other) {
      if (other instanceof CraftMacroResourceTask task && task.plan.outputItem().equals(this.plan.outputItem())) {
         return true;
      }

      return false;
   }

   @Override
   protected String toDebugStringName() {
      return "CraftMacro: " + this.plan.outputItem().getDescription().getString() + " (" + this.phase + ")";
   }

   @Override
   public String describeProgress() {
      String table = this.craftingTablePos != null ? this.craftingTablePos.toShortString() : "none";
      return "phase=" + this.phase + " target=" + ItemHelper.stripItemName(this.plan.outputItem()) + " table=" + table;
   }

   public CraftMacroPhase getPhase() {
      return this.phase;
   }

   public String getFailureReason() {
      return this.failureReason != null ? this.failureReason : this.partialShortfallNote;
   }

   public void setAllowExternalCollect(boolean allowExternalCollect) {
      this.allowExternalCollect = allowExternalCollect;
   }

   public void setCreationNote(String note) {
      this.creationNote = note;
   }

   public String getCreationNote() {
      return this.creationNote;
   }

   public BlockPos getCraftingTablePos() {
      return this.craftingTablePos;
   }
}
