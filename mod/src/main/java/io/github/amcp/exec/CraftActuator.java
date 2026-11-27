package io.github.amcp.exec;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.tasks.base.Task;
import io.github.amcp.AMCP;
import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;
import io.github.amcp.InventoryPolicy;
import io.github.amcp.ModpackPlayerBridge;
import io.github.amcp.PuppetDriver;
import io.github.amcp.SafetyGovernor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Kind.CRAFT: drives crafting, smelting/blast/smoking, stonecutting, and
 * smithing tasks cleanly without blocking MINE/resource collection semantics.
 */
public final class CraftActuator implements Actuator {
    private final CharacterContext owner;

    private Intent current;
    private Task task;
    private String item;
    private int target;
    private int postTargetReclaimTicks;
    private boolean stationSweep;
    private int stationSweepTicks;
    private final int[] sweepState = new int[]{-1, 0};
    private Item temporarilyUnequippedItem;
    private String temporarilyUnequippedSlot;
    private IntentResult result;

    public CraftActuator(CharacterContext owner) {
        this.owner = owner;
    }

    private String prepareUpgradeIngredientsAndUnequipWornGear(
            ServerPlayer bot,
            PlayerEngineController controller,
            String intentSource,
            Item targetItem,
            int wantCount,
            String materialHint) {
        if (bot == null || controller == null || targetItem == null) return null;
        Level world = bot.level();
        if (world == null) return null;

        var inv = bot.getInventory();
        int moved = 0;
        var mgr = world.getRecipeManager();
        var access = world.registryAccess();

        if ("mind.stonecut".equals(intentSource)) {
            moved += pullStonecutIngredientsFromBags(bot, mgr, access, targetItem, wantCount, materialHint);
            if (moved > 0) {
                inv.setChanged();
                controller.getItemStorage().registerSlotAction();
                AMCP.LOG.info("[AMCP] withdrew {} stonecut ingredient(s) from portable bags for {}", moved, item);
            }
            return null;
        }

        List<ItemStack> wornGear = new ArrayList<>(ModpackPlayerBridge.equippedAccessoryStacks(bot));
        ItemStack chest = bot.getItemBySlot(EquipmentSlot.CHEST);
        if (!chest.isEmpty()) wornGear.add(chest);

        Set<Item> wornItems = new LinkedHashSet<>();
        for (ItemStack st : wornGear) {
            if (!st.isEmpty()) wornItems.add(st.getItem());
        }
        boolean targetIsBackpack = ModpackPlayerBridge.isBackpackItem(targetItem);

        // 1. Collect all candidate crafting recipes for targetItem, ranking non-recolor recipes with
        // fewest missing ingredients (across main inv + portable bags + worn gear) first.
        record CraftCandidate(
                Map<Ingredient, Integer> grouped,
                int yieldCount,
                boolean requiresTable,
                boolean mentionsWorn,
                Set<Item> wornDeps,
                boolean recolor,
                int missingScore) {}

        List<CraftCandidate> candidates = new ArrayList<>();
        for (var holder : mgr.getAllRecipesFor(RecipeType.CRAFTING)) {
            var recipe = holder.value();
            ItemStack out = recipe.getResultItem(access);
            if (out.getItem() != targetItem) continue;
            Map<Ingredient, Integer> grouped = new LinkedHashMap<>();
            boolean mentionsWorn = false;
            Set<Item> wornDeps = new LinkedHashSet<>();
            for (Ingredient ing : recipe.getIngredients()) {
                if (ing == null || ing.isEmpty()) continue;
                grouped.merge(ing, 1, Integer::sum);
                for (ItemStack cand : ing.getItems()) {
                    if (wornItems.contains(cand.getItem())) {
                        mentionsWorn = true;
                        wornDeps.add(cand.getItem());
                    }
                }
            }
            if (grouped.isEmpty()) continue;
            int yieldCount = Math.max(1, out.getCount());
            int craftsNeeded = Math.max(1, (int) Math.ceil((double) Math.max(1, wantCount) / yieldCount));
            boolean recolor = isRecolorRecipe(targetItem, recipe.getIngredients());
            int missing = 0;
            for (var entry : grouped.entrySet()) {
                int need = entry.getValue() * craftsNeeded;
                ItemStack[] stacks = entry.getKey().getItems();
                if (stacks.length == 0) continue;
                Set<Item> acc = new LinkedHashSet<>();
                int haveTotal = 0;
                for (ItemStack cand : stacks) {
                    acc.add(cand.getItem());
                    haveTotal += inv.countItem(cand.getItem());
                    if (wornItems.contains(cand.getItem())) haveTotal++;
                }
                haveTotal += ModpackPlayerBridge.countMatchingInPortableBags(
                        bot, st -> !st.isEmpty() && !ModpackPlayerBridge.isPortableStorage(st)
                                && acc.contains(st.getItem()));
                if (haveTotal < need) {
                    missing += (need - haveTotal);
                }
            }
            boolean requiresTable = !recipe.canCraftInDimensions(2, 2);
            candidates.add(new CraftCandidate(
                    grouped, yieldCount, requiresTable, mentionsWorn, wornDeps, recolor, missing));
        }

        if (candidates.isEmpty() && !"mind.smith".equals(intentSource)) {
            return null;
        }

        candidates.sort((a, b) -> {
            if (a.recolor() != b.recolor()) return a.recolor() ? 1 : -1;
            if (a.missingScore() != b.missingScore()) return Integer.compare(a.missingScore(), b.missingScore());
            return Boolean.compare(b.mentionsWorn(), a.mentionsWorn());
        });

        // 2. Pull missing non-portable ingredients for the best matching recipe (and a crafting table if needed).
        Set<Item> upgradeIngredientsNeededFromWorn = new LinkedHashSet<>();
        boolean chosenRequiresTable = false;
        for (CraftCandidate cand : candidates) {
            boolean portableDepSatisfied = true;
            for (var entry : cand.grouped().entrySet()) {
                ItemStack[] stacks = entry.getKey().getItems();
                boolean isPortableGroup = false;
                boolean haveAny = false;
                for (ItemStack st : stacks) {
                    if (ModpackPlayerBridge.isBackpackItem(st.getItem())) {
                        isPortableGroup = true;
                    }
                    if (inv.countItem(st.getItem()) > 0 || wornItems.contains(st.getItem())) {
                        haveAny = true;
                    }
                }
                if (isPortableGroup && !haveAny) {
                    portableDepSatisfied = false;
                    break;
                }
            }
            if (!portableDepSatisfied) continue;

            int craftsNeeded = Math.max(1, (int) Math.ceil((double) Math.max(1, wantCount) / cand.yieldCount()));
            for (var entry : cand.grouped().entrySet()) {
                int need = entry.getValue() * craftsNeeded;
                ItemStack[] stacks = entry.getKey().getItems();
                if (stacks.length == 0) continue;
                int have = 0;
                boolean containsPortable = false;
                for (ItemStack st : stacks) {
                    if (ModpackPlayerBridge.isBackpackItem(st.getItem())) {
                        containsPortable = true;
                    }
                    have += inv.countItem(st.getItem());
                }
                if (containsPortable || have >= need) continue;
                Set<Item> acceptable = new LinkedHashSet<>();
                for (ItemStack st : stacks) {
                    acceptable.add(st.getItem());
                }
                moved += ModpackPlayerBridge.tryWithdrawMatchingFromPortableBags(
                        bot,
                        st -> !st.isEmpty() && !ModpackPlayerBridge.isPortableStorage(st)
                                && acceptable.contains(st.getItem()),
                        need - have);
            }
            upgradeIngredientsNeededFromWorn.addAll(cand.wornDeps());
            chosenRequiresTable = cand.requiresTable();
            break;
        }

        if (chosenRequiresTable && inv.countItem(net.minecraft.world.item.Items.CRAFTING_TABLE) == 0) {
            moved += ModpackPlayerBridge.tryWithdrawMatchingFromPortableBags(
                    bot, st -> !st.isEmpty() && st.is(net.minecraft.world.item.Items.CRAFTING_TABLE), 1);
        }

        // 3. If a recipe requires a currently worn item (like a worn backpack or smithing gear)
        // that isn't already in main inventory, safely unequip it into main inventory so the grid can consume it.
        if ((targetIsBackpack || "mind.smith".equals(intentSource) || !upgradeIngredientsNeededFromWorn.isEmpty())
                && !wornItems.isEmpty()) {
            Set<Item> missingWornNeeds = new LinkedHashSet<>();
            for (Item w : upgradeIngredientsNeededFromWorn) {
                if (inv.countItem(w) == 0) {
                    missingWornNeeds.add(w);
                }
            }
            if (!missingWornNeeds.isEmpty()) {
                var unequippedOpt = ModpackPlayerBridge.unequipFirstWornMatching(
                        bot, st -> !st.isEmpty() && missingWornNeeds.contains(st.getItem()));
                if (unequippedOpt.isEmpty()) {
                    if (moved > 0) {
                        inv.setChanged();
                        controller.getItemStorage().registerSlotAction();
                    }
                    if (InventoryPolicy.freeMainSlots(bot) <= 0) {
                        return "INVENTORY_FULL: 升级装备/背包需先将穿戴中的物品卸回主背包，但主背包已满(free=0/36)，请先腾出 1 格空位";
                    }
                } else {
                    var u = unequippedOpt.get();
                    temporarilyUnequippedItem = u.stack().getItem();
                    temporarilyUnequippedSlot = u.slotName();
                    moved++;
                    AMCP.LOG.info("[AMCP] auto-unequipped {} from {}:{}[{}] to craft {}",
                            BuiltInRegistries.ITEM.getKey(temporarilyUnequippedItem),
                            u.sourceSystem(), u.slotName(), u.slotIndex(), item);
                }
            }
        }

        if (moved > 0) {
            inv.setChanged();
            controller.getItemStorage().registerSlotAction();
            AMCP.LOG.info("[AMCP] withdrew {} crafting supply item(s) from portable bags for {}", moved, item);
        }
        return null;
    }

    private static int pullStonecutIngredientsFromBags(
            ServerPlayer bot,
            net.minecraft.world.item.crafting.RecipeManager mgr,
            net.minecraft.core.RegistryAccess access,
            Item targetItem,
            int wantCount,
            String materialHint) {
        Item explicit = WorkSupport.resolveItem(materialHint);
        var inv = bot.getInventory();
        for (var holder : mgr.getAllRecipesFor(RecipeType.STONECUTTING)) {
            var recipe = holder.value();
            ItemStack out = recipe.getResultItem(access);
            if (out.getItem() != targetItem || recipe.getIngredients().isEmpty()) continue;
            ItemStack[] stacks = recipe.getIngredients().get(0).getItems();
            if (stacks.length == 0) continue;
            int need = Math.max(1, (int) Math.ceil((double) Math.max(1, wantCount) / Math.max(1, out.getCount())));
            Set<Item> acceptable = new LinkedHashSet<>();
            int have = 0;
            for (ItemStack st : stacks) {
                if (explicit != null && st.getItem() != explicit) continue;
                acceptable.add(st.getItem());
                have += inv.countItem(st.getItem());
            }
            if (acceptable.isEmpty() || have >= need) continue;
            int moved = ModpackPlayerBridge.tryWithdrawMatchingFromPortableBags(
                    bot, st -> !st.isEmpty() && !ModpackPlayerBridge.isPortableStorage(st)
                            && acceptable.contains(st.getItem()),
                    need - have);
            if (moved > 0) return moved;
        }
        return 0;
    }

    private static boolean isRecolorRecipe(Item outputItem, List<Ingredient> ingredients) {
        if (!(outputItem instanceof net.minecraft.world.item.BlockItem outBi)) return false;
        Class<?> outBlockClass = outBi.getBlock().getClass();
        if (outBlockClass == net.minecraft.world.level.block.Block.class
                || outBlockClass == net.minecraft.world.level.block.Blocks.AIR.getClass()) {
            return false;
        }
        for (Ingredient ing : ingredients) {
            if (ing == null || ing.isEmpty()) continue;
            for (ItemStack st : ing.getItems()) {
                if (st.getItem() instanceof net.minecraft.world.item.BlockItem inBi
                        && inBi.getBlock().getClass() == outBlockClass) {
                    return true;
                }
            }
        }
        return false;
    }

    private String equipUpgradedResultIfApplicable(ServerPlayer bot, PlayerEngineController controller) {
        if (temporarilyUnequippedItem == null || bot == null) return "";
        Item targetItem = WorkSupport.resolveItem(item);
        String preferred = temporarilyUnequippedSlot;
        temporarilyUnequippedItem = null;
        temporarilyUnequippedSlot = null;
        if (targetItem == null) return "";
        String eqRes = ModpackPlayerBridge.equipFromInventoryToBackOrCurio(bot, targetItem, preferred);
        if (controller != null) {
            bot.getInventory().setChanged();
            controller.getItemStorage().registerSlotAction();
        }
        return eqRes == null ? "" : " (" + eqRes + ")";
    }

    private void restoreTemporarilyUnequippedItem(ServerPlayer bot, PlayerEngineController controller) {
        if (temporarilyUnequippedItem == null) return;
        Item orig = temporarilyUnequippedItem;
        String slot = temporarilyUnequippedSlot;
        temporarilyUnequippedItem = null;
        temporarilyUnequippedSlot = null;
        if (bot == null) return;
        String res = ModpackPlayerBridge.equipFromInventoryToBackOrCurio(bot, orig, slot);
        if (res != null) {
            AMCP.LOG.info("[AMCP] restored temporarily unequipped item after aborted craft: {}", res);
            if (controller != null) {
                bot.getInventory().setChanged();
                controller.getItemStorage().registerSlotAction();
            }
        }
    }

    private static void pullSmeltSuppliesFromPortableBags(
            ServerPlayer bot,
            PlayerEngineController controller,
            int wantIncrement,
            String material) {
        if (bot == null) return;
        var inv = bot.getInventory();
        int moved = 0;

        boolean hasFuel = false;
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack st = inv.items.get(i);
            if (!st.isEmpty() && AbstractFurnaceBlockEntity.isFuel(st)
                    && !ModpackPlayerBridge.isPortableStorage(st)) {
                hasFuel = true;
                break;
            }
        }
        if (!hasFuel) {
            int wantFuel = Math.max(4, Math.min(16, (wantIncrement + 7) / 8 + 2));
            moved += ModpackPlayerBridge.tryWithdrawMatchingFromPortableBags(
                    bot,
                    st -> !st.isEmpty() && AbstractFurnaceBlockEntity.isFuel(st)
                            && !ModpackPlayerBridge.isPortableStorage(st),
                    wantFuel);
        }

        if (material != null && !material.isBlank()) {
            Item matItem = WorkSupport.resolveItem(material);
            if (matItem != null) {
                int heldMat = inv.countItem(matItem);
                if (heldMat < wantIncrement) {
                    moved += ModpackPlayerBridge.tryWithdrawMatchingFromPortableBags(
                            bot, st -> st.is(matItem), wantIncrement - heldMat);
                }
            }
        }

        if (moved > 0 && controller != null) {
            inv.setChanged();
            controller.getItemStorage().registerSlotAction();
        }
    }

    @Override
    public Intent.Kind kind() {
        return Intent.Kind.CRAFT;
    }

    @Override
    public void start(Intent intent) {
        current = intent;
        task = null;
        item = WorkSupport.stringArg(intent, "item");
        target = WorkSupport.intArg(intent, "target", WorkSupport.intArg(intent, "count", 1));
        postTargetReclaimTicks = 0;
        stationSweep = false;
        stationSweepTicks = 0;
        sweepState[0] = -1;
        sweepState[1] = 0;
        temporarilyUnequippedItem = null;
        temporarilyUnequippedSlot = null;
        result = null;

        PuppetDriver driver = owner.driver();
        PlayerEngineController controller = owner.controller();
        if (driver == null || controller == null || item == null) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        String adaptedItem = WorkSupport.adaptPlankToHeldLogs(owner.body(), item, owner.building());
        if (adaptedItem != null && !adaptedItem.equals(item)) {
            int wantIncrement = Math.max(1, WorkSupport.intArg(intent, "count", 1));
            item = adaptedItem;
            target = MineActuator.targetCount(driver.countItem(item), wantIncrement);
        }
        String base = WorkSupport.stringArg(intent, "base");
        String material = WorkSupport.stringArg(intent, "material");
        String template = WorkSupport.stringArg(intent, "template");
        if ("mind.smelt".equals(intent.source()) && owner.body() != null) {
            pullSmeltSuppliesFromPortableBags(owner.body(), controller, Math.max(1, WorkSupport.intArg(intent, "count", 1)), material);
        }
        Item resolvedTargetItem = WorkSupport.resolveItem(item);
        if (("mind.craft".equals(intent.source()) || "mind.smith".equals(intent.source()) || "mind.stonecut".equals(intent.source()))
                && owner.body() != null && resolvedTargetItem != null) {
            int wantIncrement = Math.max(1, WorkSupport.intArg(intent, "count", Math.max(1, target - driver.countItem(item))));
            String prepBlocker = prepareUpgradeIngredientsAndUnequipWornGear(
                    owner.body(), controller, intent.source(), resolvedTargetItem, wantIncrement, material);
            if (prepBlocker != null) {
                result = IntentResult.failed(intent, prepBlocker);
                return;
            }
        }
        try {
            task = WorkSupport.resolveCraftTask(controller, intent.source(), item, target, base, material, template);
        } catch (RuntimeException error) {
            restoreTemporarilyUnequippedItem(owner.body(), controller);
            AMCP.LOG.warn("[AMCP] craft resolve failed for {} ({}): {}", item, intent.source(), error.toString());
            result = IntentResult.failed(intent, "CRAFT_RESOLVE_ERROR: " + error.getMessage());
            return;
        }
        if (task == null) {
            restoreTemporarilyUnequippedItem(owner.body(), controller);
            String hint = WorkSupport.describeMissingRecipeIngredients(controller, item, intent.source());
            result = IntentResult.failed(intent, hint.isBlank() ? "NO_RECIPE" : "NO_RECIPE (" + hint + ")");
            return;
        }
        driver.allowWork(true);
        controller.getUserTaskChain().runTaskReplacing(controller, task, () -> { });
    }

    @Override
    public Status tick() {
        Intent intent = current;
        if (intent == null || result != null) return Status.FINISHED;
        if (!owner.arbiter().isActive(intent.id())) return Status.FINISHED;

        PuppetDriver driver = owner.driver();
        if (driver == null) {
            result = IntentResult.failed(intent, "NOT_READY");
            return Status.FINISHED;
        }
        if (stationSweep) {
            ServerPlayer bot = owner.body();
            if (bot == null || !(bot.level() instanceof ServerLevel level)) {
                result = IntentResult.succeeded(intent, "have=" + driver.countItem(item) + ", wanted=" + target);
                return Status.FINISHED;
            }
            boolean active = WorkSupport.stepSweepPickup(bot, driver, level, 8, true, sweepState);
            if (!active || stationSweepTicks++ >= 60) {
                String eqNote = equipUpgradedResultIfApplicable(bot, owner.controller());
                result = IntentResult.succeeded(intent, "have=" + driver.countItem(item) + ", wanted=" + target + eqNote);
                return Status.FINISHED;
            }
            return Status.RUNNING;
        }

        int have = driver.countItem(item);
        PlayerEngineController controller = owner.controller();
        if (have >= target) {
            boolean reclaiming = task != null && !task.isFinished()
                    && controller != null
                    && controller.getUserTaskChain().hasActiveNonIdleUserTask()
                    && postTargetReclaimTicks < 160;
            if (reclaiming) {
                postTargetReclaimTicks++;
                return Status.RUNNING;
            }
            if (WorkSupport.hasDroppedStationNearby(owner.body())) {
                stationSweep = true;
                stationSweepTicks = 0;
                sweepState[0] = -1;
                sweepState[1] = 0;
                return Status.RUNNING;
            }
            String eqNote = equipUpgradedResultIfApplicable(owner.body(), controller);
            result = IntentResult.succeeded(intent, "have=" + have + ", wanted=" + target + eqNote);
            return Status.FINISHED;
        }

        boolean stillRunning = controller != null
                && controller.getUserTaskChain().hasActiveNonIdleUserTask();
        if (!stillRunning) {
            restoreTemporarilyUnequippedItem(owner.body(), controller);
            String detail = WorkSupport.describeTaskShortfall(controller, task, item, intent.source());
            result = MineActuator.quantityResult(intent, have, target, detail);
            return Status.FINISHED;
        }
        return Status.RUNNING;
    }

    @Override
    public void stop(String reason) {
        PlayerEngineController controller = owner.controller();
        if (controller != null) {
            try {
                controller.getUserTaskChain().cancel(controller);
            } catch (RuntimeException error) {
                AMCP.LOG.warn("[AMCP] craft actuator stop failed: {}", error.toString());
            }
            SafetyGovernor safety = owner.safety();
            if (safety == null || (safety.state() != SafetyGovernor.State.DANGER
                    && !safety.isFallRescueActive() && !safety.isCombatRunnerActive())) {
                controller.getTaskRunner().disable();
            }
        }
        WorkSupport.returnCarriedItemToInventory(owner.body());
        restoreTemporarilyUnequippedItem(owner.body(), controller);
        reset();
    }

    @Override
    public IntentResult evaluate(Intent intent) {
        if (result != null) return result;
        return IntentResult.unknown(intent, "no result");
    }

    private void reset() {
        current = null;
        task = null;
        item = null;
        target = 0;
        postTargetReclaimTicks = 0;
        stationSweep = false;
        stationSweepTicks = 0;
        sweepState[0] = -1;
        sweepState[1] = 0;
        temporarilyUnequippedItem = null;
        temporarilyUnequippedSlot = null;
        result = null;
    }
}
