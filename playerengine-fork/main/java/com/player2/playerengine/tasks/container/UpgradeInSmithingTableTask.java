package com.player2.playerengine.tasks.container;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.TaskCatalogue;
import com.player2.playerengine.agentic.MaterialReservationService;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.construction.PlaceBlockNearbyTask;
import com.player2.playerengine.tasks.misc.EquipArmorTask;
import com.player2.playerengine.tasks.movement.GetToBlockTask;
import com.player2.playerengine.tasks.squashed.CataloguedResourceTask;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.helpers.StorageHelper;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Map.Entry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.SmithingMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public class UpgradeInSmithingTableTask extends ResourceTask {
   private final ItemTarget tool;
   private final ItemTarget template;
   private final ItemTarget material;
   private final ItemTarget output;
   private BlockPos tablePos = null;
   @Nullable
   private final MaterialReservationService ledger;
   private boolean reservedRoles = false;
   private final Map<Item, Integer> grantedReservations = new HashMap<>();
   private UpgradeInSmithingTableTask.SmithStepResult stepResult = UpgradeInSmithingTableTask.SmithStepResult.IN_PROGRESS;

   public UpgradeInSmithingTableTask(ItemTarget tool, ItemTarget material, ItemTarget output) {
      super(output);
      this.tool = new ItemTarget(tool, output.getTargetCount());
      this.material = new ItemTarget(material, output.getTargetCount());
      this.template = new ItemTarget(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, output.getTargetCount());
      this.output = output;
      this.ledger = null;
   }

   public UpgradeInSmithingTableTask(ItemTarget tool, ItemTarget material, ItemTarget templateTarget, ItemTarget output) {
      this(tool, material, templateTarget, output, null);
   }

   public UpgradeInSmithingTableTask(
      ItemTarget tool, ItemTarget material, ItemTarget templateTarget, ItemTarget output, @Nullable MaterialReservationService ledger
   ) {
      super(output);
      this.tool = new ItemTarget(tool, output.getTargetCount());
      this.material = new ItemTarget(material, output.getTargetCount());
      this.template = new ItemTarget(templateTarget, output.getTargetCount());
      this.output = output;
      this.ledger = ledger;
   }

   @Override
   protected boolean shouldAvoidPickingUp(PlayerEngineController controller) {
      return false;
   }

   @Override
   protected void onResourceStart(PlayerEngineController controller) {
      controller.getBehaviour().addProtectedItems(this.tool.getMatches());
      controller.getBehaviour().addProtectedItems(this.material.getMatches());
      controller.getBehaviour().addProtectedItems(this.template.getMatches());
      controller.getBehaviour().addProtectedItems(Items.SMITHING_TABLE);
   }

   public UpgradeInSmithingTableTask.SmithStepResult getStepResult() {
      return this.stepResult;
   }

   @Override
   protected Task onResourceTick(PlayerEngineController controller) {
      int desiredOutputCount = this.output.getTargetCount();
      int currentOutputCount = controller.getItemStorage().getItemCount(this.output);
      if (currentOutputCount >= desiredOutputCount) {
         this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.UPGRADED;
         return null;
      } else {
         int needed = desiredOutputCount - currentOutputCount;
         if (this.effectiveFree(controller, this.tool) < needed
            || this.effectiveFree(controller, this.material) < needed
            || this.effectiveFree(controller, this.template) < needed) {
            this.setDebugState("Getting materials for upgrade");
            this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.NEEDS_GATHER;
            return new CataloguedResourceTask(new ItemTarget(this.tool, needed), new ItemTarget(this.material, needed), new ItemTarget(this.template, needed));
         } else if (StorageHelper.isArmorEquipped(controller, this.tool.getMatches())) {
            this.setDebugState("Unequipping armor before upgrading.");
            this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.IN_PROGRESS;
            return new EquipArmorTask(new ItemTarget[0]);
         } else {
            if (this.tablePos == null || !controller.getWorld().getBlockState(this.tablePos).is(Blocks.SMITHING_TABLE)) {
               Optional<BlockPos> nearestTable = com.player2.playerengine.tasks.crafting.CraftingTableLocator.findStationNearby(controller, Blocks.SMITHING_TABLE, 24.0);
               if (!nearestTable.isPresent()) {
                  if (controller.getItemStorage().hasItem(Items.SMITHING_TABLE)) {
                     this.setDebugState("Placing smithing table.");
                     this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.IN_PROGRESS;
                     return new PlaceBlockNearbyTask(Blocks.SMITHING_TABLE);
                  }

                  Task obtain = TaskCatalogue.getItemTask(Items.SMITHING_TABLE, 1);
                  if (obtain == null) {
                     this.recordFailureReason("no_smithing_table_available: no smithing_table nearby or in inventory");
                     this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.NO_TABLE;
                     this.stop(this);
                     return null;
                  }
                  this.setDebugState("Obtaining smithing table.");
                  this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.NO_TABLE;
                  return obtain;
               }

               this.tablePos = nearestTable.get();
            }

            if (this.tablePos == null) {
               this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.NO_TABLE;
               this.stop(this);
               return null;
            }

            if (!this.tablePos
               .closerThan(
                  new Vec3i((int)controller.getEntity().position().x, (int)controller.getEntity().position().y, (int)controller.getEntity().position().z), 4.5
               )) {
               this.setDebugState("Going to smithing table.");
               this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.IN_PROGRESS;
               return new GetToBlockTask(this.tablePos);
            } else {
               this.setDebugState("Upgrading item...");
               if (this.ledger != null && !this.reservedRoles) {
                  this.reserveRole(controller, this.template);
                  this.reserveRole(controller, this.tool);
                  this.reserveRole(controller, this.material);
                  this.reservedRoles = true;
               }

               if (!this.performSmithingUpgrade(controller)) {
                  return null;
               }

               controller.getItemStorage().registerSlotAction();
               this.stepResult = UpgradeInSmithingTableTask.SmithStepResult.UPGRADED;
               return null;
            }
         }
      }
   }

   private boolean performSmithingUpgrade(PlayerEngineController controller) {
      if (controller.getEntity() instanceof ServerPlayer sp && controller.getWorld() instanceof ServerLevel serverLevel) {
         BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(this.tablePos), Direction.UP, this.tablePos, false);
         InteractionResult openResult = sp.gameMode.useItemOn(sp, serverLevel, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
         if (openResult.consumesAction() && sp.containerMenu instanceof SmithingMenu menu) {
            try {
               ItemStack templateOne = takeOneFromMenuInventory(menu, sp, this.template);
               ItemStack baseOne = takeOneFromMenuInventory(menu, sp, this.tool);
               ItemStack addOne = takeOneFromMenuInventory(menu, sp, this.material);
               if (templateOne.isEmpty() || baseOne.isEmpty() || addOne.isEmpty()) {
                  returnFalseToInventory(sp, templateOne, baseOne, addOne);
                  this.recordFailureReason("smithing_missing_ingredients");
                  this.stepResult = SmithStepResult.NEEDS_GATHER;
                  this.stop(this);
                  return false;
               }
               menu.getSlot(SmithingMenu.TEMPLATE_SLOT).setByPlayer(templateOne);
               menu.getSlot(SmithingMenu.BASE_SLOT).setByPlayer(baseOne);
               menu.getSlot(SmithingMenu.ADDITIONAL_SLOT).setByPlayer(addOne);
               menu.createResult();
               ItemStack preview = menu.getSlot(SmithingMenu.RESULT_SLOT).getItem();
               if (preview.isEmpty() || !this.output.matches(preview.getItem())) {
                  this.recordFailureReason("smithing_no_matching_recipe");
                  this.stop(this);
                  return false;
               }
               int beforeOut = controller.getItemStorage().getItemCount(this.output);
               menu.clicked(SmithingMenu.RESULT_SLOT, 0, ClickType.QUICK_MOVE, sp);
               int afterOut = sp.getInventory().countItem(preview.getItem());
               if (afterOut <= beforeOut && menu.getSlot(SmithingMenu.RESULT_SLOT).hasItem()) {
                  this.recordFailureReason("inventory_full: smithing output did not move to inventory");
                  this.stop(this);
                  return false;
               }
               return true;
            } finally {
               sp.closeContainer();
               sp.getInventory().setChanged();
               sp.containerMenu.broadcastChanges();
            }
         }
      }

      LivingEntityInventory inventory = ((IInventoryProvider)controller.getEntity()).getLivingInventory();
      ItemStack templateOne = removeOneMatching(inventory, this.template);
      ItemStack baseOne = removeOneMatching(inventory, this.tool);
      ItemStack addOne = removeOneMatching(inventory, this.material);
      if (templateOne.isEmpty() || baseOne.isEmpty() || addOne.isEmpty()) {
         insertAllNonEmpty(inventory, templateOne, baseOne, addOne);
         this.recordFailureReason("smithing_missing_ingredients");
         this.stepResult = SmithStepResult.NEEDS_GATHER;
         this.stop(this);
         return false;
      }
      SmithingRecipeInput recipeInput = new SmithingRecipeInput(templateOne, baseOne, addOne);
      Optional<RecipeHolder<SmithingRecipe>> recipe = controller.getWorld()
         .getRecipeManager()
         .getRecipeFor(RecipeType.SMITHING, recipeInput, controller.getWorld());
      if (recipe.isEmpty()) {
         insertAllNonEmpty(inventory, templateOne, baseOne, addOne);
         this.recordFailureReason("smithing_no_matching_recipe");
         this.stop(this);
         return false;
      }
      ItemStack assembled = recipe.get().value().assemble(recipeInput, controller.getWorld().registryAccess());
      if (assembled.isEmpty() || !inventory.insertStack(assembled)) {
         insertAllNonEmpty(inventory, templateOne, baseOne, addOne);
         this.recordFailureReason("inventory_full: cannot insert smithing result");
         this.stop(this);
         return false;
      }
      return true;
   }

   private static ItemStack takeOneFromMenuInventory(SmithingMenu menu, ServerPlayer sp, ItemTarget target) {
      for (Slot slot : menu.slots) {
         if (slot.container == sp.getInventory() && slot.hasItem() && target.matches(slot.getItem().getItem())) {
            ItemStack taken = slot.safeTake(1, 1, sp);
            if (!taken.isEmpty()) {
               return taken;
            }
         }
      }
      return ItemStack.EMPTY;
   }

   private static void returnFalseToInventory(ServerPlayer sp, ItemStack... stacks) {
      for (ItemStack s : stacks) {
         if (!s.isEmpty()) {
            sp.getInventory().add(s);
         }
      }
   }

   private static ItemStack removeOneMatching(LivingEntityInventory inventory, ItemTarget target) {
      for (int i = 0; i < inventory.getContainerSize(); i++) {
         ItemStack stack = inventory.getItem(i);
         if (!stack.isEmpty() && target.matches(stack.getItem())) {
            return inventory.removeItem(i, 1);
         }
      }
      return ItemStack.EMPTY;
   }

   private static void insertAllNonEmpty(LivingEntityInventory inventory, ItemStack... stacks) {
      for (ItemStack s : stacks) {
         if (!s.isEmpty()) {
            inventory.insertStack(s);
         }
      }
   }

   @Override
   protected void onResourceStop(PlayerEngineController controller, Task interruptTask) {
      controller.getBehaviour().pop();
   }

   @Override
   protected boolean isEqualResource(ResourceTask other) {
      return other instanceof UpgradeInSmithingTableTask task
         ? task.tool.equals(this.tool) && task.output.equals(this.output) && task.material.equals(this.material) && task.template.equals(this.template)
         : false;
   }

   @Override
   protected String toDebugStringName() {
      return "Upgrading in Smithing Table";
   }

   public ItemTarget getMaterials() {
      return this.material;
   }

   public ItemTarget getTools() {
      return this.tool;
   }

   public ItemTarget getTemplate() {
      return this.template;
   }

   @Nullable
   private Item resolveSpecies(PlayerEngineController controller, ItemTarget role) {
      Item[] matches = role.getMatches();
      if (matches != null && matches.length != 0) {
         if (matches.length == 1) {
            return matches[0];
         } else {
            Item best = null;
            int bestCount = 0;

            for (Item candidate : matches) {
               if (candidate != null && candidate != Items.AIR) {
                  int count = controller.getItemStorage().getItemCount(candidate);
                  if (count > bestCount) {
                     bestCount = count;
                     best = candidate;
                  }
               }
            }

            return best;
         }
      } else {
         return null;
      }
   }

   private int effectiveFree(PlayerEngineController controller, ItemTarget role) {
      int raw = controller.getItemStorage().getItemCount(role);
      if (this.ledger == null) {
         return raw;
      } else {
         Item species = this.resolveSpecies(controller, role);
         return species == null ? raw : this.ledger.free(controller, species);
      }
   }

   private void reserveRole(PlayerEngineController controller, ItemTarget role) {
      if (this.ledger != null) {
         Item species = this.resolveSpecies(controller, role);
         if (species != null) {
            int granted = this.ledger.reserve(controller, species, 1);
            if (granted > 0) {
               this.grantedReservations.merge(species, granted, Integer::sum);
            }
         }
      }
   }

   public void releaseReservations() {
      if (this.ledger != null && !this.grantedReservations.isEmpty()) {
         for (Entry<Item, Integer> e : this.grantedReservations.entrySet()) {
            this.ledger.release(e.getKey(), e.getValue());
         }

         this.grantedReservations.clear();
      }
   }

   public static enum SmithStepResult {
      IN_PROGRESS,
      NEEDS_GATHER,
      NO_TABLE,
      UPGRADED;
   }
}
