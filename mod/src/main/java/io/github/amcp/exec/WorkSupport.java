package io.github.amcp.exec;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.TaskCatalogue;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.container.SmeltInFurnaceTask;
import com.player2.playerengine.tasks.container.StonecutTask;
import com.player2.playerengine.tasks.container.UpgradeInSmithingTableTask;
import com.player2.playerengine.tasks.crafting.CraftMacroResourceTask;
import com.player2.playerengine.tasks.crafting.CraftMacroTasks;
import com.player2.playerengine.tasks.smithing.resolver.SmithingRecipeAccess;
import com.player2.playerengine.tasks.smithing.resolver.SmithingRecipeAccessImpl;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.SmeltTarget;
import io.github.amcp.Intent;
import io.github.amcp.ModpackPlayerBridge;
import io.github.amcp.PuppetDriver;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * Shared workstation task resolution, drop pickup, and shortfall diagnostics
 * for {@link MineActuator} and {@link CraftActuator}.
 */
final class WorkSupport {

    private static final SmithingRecipeAccess SMITHING_ACCESS = new SmithingRecipeAccessImpl();

    private WorkSupport() {
    }

    @Nullable
    static Item resolveItem(@Nullable String itemId) {
        if (itemId == null || itemId.isBlank()) return null;
        String clean = itemId.contains(":") ? itemId.strip() : "minecraft:" + itemId.strip();
        ResourceLocation parsedId = ResourceLocation.tryParse(clean);
        if (parsedId == null) return null;
        Item resolved = BuiltInRegistries.ITEM.getOptional(parsedId).orElse(null);
        return resolved == null || resolved == Items.AIR ? null : resolved;
    }

    /**
     * When the AI requests {@code oak_planks} out of default alias habit while holding zero oak logs
     * and holding another log in {@code #minecraft:logs} (such as a modded tree log), returns the
     * registry id of the plank craftable from the held log so early-game wood processing works in any biome.
     */
    static String adaptPlankToHeldLogs(@Nullable ServerPlayer bot, @Nullable String itemId, boolean isBuilding) {
        if (bot == null || itemId == null || isBuilding) return itemId;
        String lower = itemId.strip().toLowerCase(java.util.Locale.ROOT);
        if (!"oak_planks".equals(lower) && !"minecraft:oak_planks".equals(lower)) {
            return itemId;
        }
        var inv = bot.getInventory();
        if (inv.countItem(Items.OAK_LOG) > 0
                || inv.countItem(Items.STRIPPED_OAK_LOG) > 0
                || inv.countItem(Items.OAK_WOOD) > 0
                || inv.countItem(Items.STRIPPED_OAK_WOOD) > 0) {
            return itemId;
        }
        Item heldLog = null;
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack st = inv.items.get(i);
            if (!st.isEmpty() && st.is(net.minecraft.tags.ItemTags.LOGS)) {
                heldLog = st.getItem();
                break;
            }
        }
        if (heldLog == null) return itemId;
        Level world = bot.level();
        if (world == null) return itemId;
        ItemStack probe = new ItemStack(heldLog);
        for (var holder : world.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            var recipe = holder.value();
            var ings = recipe.getIngredients();
            int nonEmpty = 0;
            boolean matches = false;
            for (Ingredient ing : ings) {
                if (ing != null && !ing.isEmpty()) {
                    nonEmpty++;
                    if (ing.test(probe)) matches = true;
                }
            }
            if (nonEmpty == 1 && matches) {
                ItemStack out = recipe.getResultItem(world.registryAccess());
                if (!out.isEmpty() && out.is(net.minecraft.tags.ItemTags.PLANKS)) {
                    return BuiltInRegistries.ITEM.getKey(out.getItem()).toString();
                }
            }
        }
        return itemId;
    }

    @Nullable
    static Task resolveCraftTask(
            PlayerEngineController controller,
            String mode,
            String itemId,
            int target,
            @Nullable String baseId,
            @Nullable String materialId,
            @Nullable String templateId) {
        if (controller == null) return null;
        Item resolvedItem = resolveItem(itemId);
        if (resolvedItem == null) return null;
        int safeTarget = Math.max(1, target);
        ItemTarget itemTarget = new ItemTarget(resolvedItem, safeTarget);

        if ("mind.stonecut".equals(mode)) {
            return new StonecutTask(resolvedItem, safeTarget, resolveItem(materialId));
        }
        if ("mind.smith".equals(mode)) {
            return resolveSmithTask(controller, resolvedItem, safeTarget, baseId, materialId, templateId);
        }
        if ("mind.smelt".equals(mode)) {
            return resolveSmeltTask(controller, resolvedItem, safeTarget, resolveItem(materialId));
        }

        Task macro = CraftMacroTasks.tryCreateMacroTask(controller, itemTarget);
        if (macro != null) {
            if (macro instanceof CraftMacroResourceTask craftMacro) {
                craftMacro.setAllowExternalCollect(false);
            }
            return macro;
        }

        Task smelt = resolveSmeltTask(controller, resolvedItem, safeTarget, resolveItem(materialId));
        if (smelt != null) return smelt;

        Task catTask = TaskCatalogue.getItemTask(itemTarget);
        if (catTask != null) return catTask;

        if (hasStonecutRecipe(controller.getWorld(), resolvedItem)) {
            return new StonecutTask(resolvedItem, safeTarget, resolveItem(materialId));
        }
        return null;
    }

    @Nullable
    static Task resolveSmeltTask(
            PlayerEngineController controller,
            Item outputItem,
            int target,
            @Nullable Item preferredMaterial) {
        Level world = controller.getWorld();
        if (world == null) return null;
        RecipeManager mgr = world.getRecipeManager();
        Set<Item> inputs = new LinkedHashSet<>();
        collectCookingInputs(world, mgr, RecipeType.SMELTING, outputItem, preferredMaterial, inputs);
        collectCookingInputs(world, mgr, RecipeType.BLASTING, outputItem, preferredMaterial, inputs);
        collectCookingInputs(world, mgr, RecipeType.SMOKING, outputItem, preferredMaterial, inputs);
        if (inputs.isEmpty()) return null;
        if (preferredMaterial == null && inputs.size() > 1) {
            int needed = Math.max(1, target - controller.getItemStorage().getItemCount(outputItem));
            List<Item> heldInputs = new ArrayList<>();
            int totalHeld = 0;
            for (Item candidate : inputs) {
                int have = controller.getItemStorage().getItemCount(candidate);
                if (have > 0) {
                    heldInputs.add(candidate);
                    totalHeld += have;
                }
            }
            if (!heldInputs.isEmpty() && totalHeld >= needed) {
                inputs.clear();
                inputs.addAll(heldInputs);
            }
        }
        ItemTarget outTarget = new ItemTarget(outputItem, target);
        ItemTarget matTarget = new ItemTarget(inputs.toArray(Item[]::new), target);
        return new SmeltInFurnaceTask(new SmeltTarget(outTarget, matTarget));
    }

    private static <C extends AbstractCookingRecipe> void collectCookingInputs(
            Level world,
            RecipeManager mgr,
            RecipeType<C> type,
            Item outputItem,
            @Nullable Item preferredMaterial,
            Set<Item> outInputs) {
        for (RecipeHolder<C> holder : mgr.getAllRecipesFor(type)) {
            C recipe = holder.value();
            ItemStack res = recipe.getResultItem(world.registryAccess());
            if (res.getItem() != outputItem || recipe.getIngredients().isEmpty()) continue;
            for (ItemStack st : recipe.getIngredients().get(0).getItems()) {
                if (st.isEmpty() || st.getItem() == Items.AIR) continue;
                if (preferredMaterial == null || st.getItem() == preferredMaterial) {
                    outInputs.add(st.getItem());
                }
            }
        }
    }

    @Nullable
    private static Task resolveSmithTask(
            PlayerEngineController controller,
            Item outputItem,
            int target,
            @Nullable String baseOrMat,
            @Nullable String additionId,
            @Nullable String templateId) {
        Level world = controller.getWorld();
        if (world == null) return null;
        Optional<SmithingRecipeAccess.SmithingResolution> resolvedOpt =
                SMITHING_ACCESS.resolve(world.getRecipeManager(), outputItem, world.registryAccess());
        if (resolvedOpt.isEmpty()) return null;
        SmithingRecipeAccess.SmithingResolution res = resolvedOpt.get();

        Item explicitBase = resolveItem(baseOrMat);
        Item explicitAddition = resolveItem(additionId);
        Item explicitTemplate = resolveItem(templateId);

        ItemTarget baseTarget = explicitBase != null
                ? new ItemTarget(explicitBase, target)
                : new ItemTarget(res.base().toArray(Item[]::new), target);
        ItemTarget additionTarget = explicitAddition != null
                ? new ItemTarget(explicitAddition, target)
                : new ItemTarget(res.addition().toArray(Item[]::new), target);
        ItemTarget templateTarget = explicitTemplate != null
                ? new ItemTarget(explicitTemplate, target)
                : new ItemTarget(res.template().toArray(Item[]::new), target);

        return new UpgradeInSmithingTableTask(
                baseTarget,
                additionTarget,
                templateTarget,
                new ItemTarget(outputItem, target));
    }

    private static boolean hasStonecutRecipe(@Nullable Level world, Item outputItem) {
        if (world == null) return false;
        for (var holder : world.getRecipeManager().getAllRecipesFor(RecipeType.STONECUTTING)) {
            if (holder.value().getResultItem(world.registryAccess()).getItem() == outputItem) {
                return true;
            }
        }
        return false;
    }

    static void returnCarriedItemToInventory(@Nullable ServerPlayer bot) {
        if (bot == null || bot.containerMenu == null) return;
        ItemStack carried = bot.containerMenu.getCarried();
        if (carried.isEmpty()) return;
        ItemStack copy = carried.copy();
        if (!bot.getInventory().add(copy) && !copy.isEmpty()) {
            for (int i = 0; i < bot.getInventory().items.size(); i++) {
                if (bot.getInventory().items.get(i).isEmpty()) {
                    bot.getInventory().items.set(i, copy);
                    copy = ItemStack.EMPTY;
                    break;
                }
            }
        }
        bot.containerMenu.setCarried(copy.isEmpty() ? ItemStack.EMPTY : copy);
        bot.getInventory().setChanged();
        bot.containerMenu.broadcastChanges();
    }

    static boolean isTemporaryStationItem(Item candidate) {
        return candidate == Items.CRAFTING_TABLE
                || candidate == Items.FURNACE
                || candidate == Items.BLAST_FURNACE
                || candidate == Items.SMOKER
                || candidate == Items.STONECUTTER
                || candidate == Items.SMITHING_TABLE
                || candidate == Items.LOOM
                || candidate == Items.CARTOGRAPHY_TABLE
                || candidate == Items.FLETCHING_TABLE
                || candidate == Items.GRINDSTONE
                || candidate == Items.ANVIL;
    }

    static boolean hasDroppedStationNearby(ServerPlayer bot) {
        if (bot == null || !(bot.level() instanceof ServerLevel level)) return false;
        return !level.getEntitiesOfClass(
                        ItemEntity.class,
                        bot.getBoundingBox().inflate(6.0),
                        e -> e.isAlive() && isTemporaryStationItem(e.getItem().getItem()))
                .isEmpty();
    }

    /**
     * Advances a single pickup tick toward ground item entities within {@code radius}.
     * Returns {@code true} when sweeping should keep running, or {@code false} when no matching items remain.
     */
    static boolean stepSweepPickup(
            ServerPlayer bot,
            PuppetDriver driver,
            ServerLevel level,
            int radius,
            boolean stationOnly,
            int[] state) {
        List<ItemEntity> items = level.getEntitiesOfClass(
                ItemEntity.class,
                bot.getBoundingBox().inflate(radius),
                e -> e.isAlive() && (stationOnly
                        ? isTemporaryStationItem(e.getItem().getItem())
                        : io.github.amcp.InventoryPolicy.shouldCollectDrop(bot, e)));
        if (items.isEmpty()) {
            return false;
        }
        ItemEntity nearest = null;
        double best = Double.MAX_VALUE;
        for (ItemEntity itemEntity : items) {
            double distance = itemEntity.distanceToSqr(bot);
            if (distance < best) {
                best = distance;
                nearest = itemEntity;
            }
        }
        if (nearest == null) {
            return false;
        }
        if (best <= 2.25) {
            int beforeCount = nearest.getItem().getCount();
            nearest.setNoPickUpDelay();
            nearest.playerTouch(bot);
            if (!stationOnly && nearest.isAlive() && !nearest.getItem().isEmpty()
                    && nearest.getItem().getCount() >= beforeCount) {
                io.github.amcp.InventoryPolicy.markIgnoredDrop(
                        bot, nearest.getUUID(), level.getGameTime() + 600L);
            }
            state[0] = -1;
            return true;
        }
        if (nearest.getId() != state[0] || state[1] > 120) {
            var pos = nearest.blockPosition();
            driver.goTo(pos.getX(), pos.getY(), pos.getZ(), 1);
            state[0] = nearest.getId();
            state[1] = 0;
        } else {
            state[1]++;
        }
        return true;
    }

    static String describeTaskShortfall(PlayerEngineController controller, @Nullable Task task, @Nullable String itemId) {
        return describeTaskShortfall(controller, task, itemId, null);
    }

    static String describeTaskShortfall(PlayerEngineController controller, @Nullable Task task,
                                        @Nullable String itemId, @Nullable String intentSource) {
        StringBuilder sb = new StringBuilder();
        if (task instanceof CraftMacroResourceTask macro) {
            String fail = macro.getFailureReason();
            if (fail != null && !fail.isBlank()) {
                sb.append(fail);
            }
        } else if (task instanceof ResourceTask rt) {
            rt.getAggregatedFailureReason().ifPresent(sb::append);
        }
        if (sb.isEmpty() && task != null) {
            String dbg = task.toString();
            if (dbg != null && !dbg.isBlank()) {
                sb.append(dbg);
            }
        }
        String recipeHint = describeMissingRecipeIngredients(controller, itemId, intentSource);
        if (!recipeHint.isBlank()) {
            if (!sb.isEmpty()) sb.append(" | ");
            sb.append(recipeHint);
        }
        return sb.toString();
    }

    static String describeMissingRecipeIngredients(PlayerEngineController controller, @Nullable String itemId) {
        return describeMissingRecipeIngredients(controller, itemId, null);
    }

    static String describeMissingRecipeIngredients(PlayerEngineController controller, @Nullable String itemId,
                                                   @Nullable String intentSource) {
        if (controller == null || controller.getWorld() == null) return "";
        Item resolved = resolveItem(itemId);
        if (resolved == null) return "";

        var mgr = controller.getWorld().getRecipeManager();
        var access = controller.getWorld().registryAccess();
        if ("mind.smelt".equals(intentSource)) {
            String smeltHint = describeMissingSmeltInput(controller, mgr, access, resolved);
            if (!smeltHint.isBlank()) {
                return smeltHint;
            }
        }
        String bestHint = null;
        int bestMissingTotal = Integer.MAX_VALUE;
        boolean bestRecolor = true;
        boolean bestDeprioritized = true;
        for (var holder : mgr.getAllRecipesFor(RecipeType.CRAFTING)) {
            var recipe = holder.value();
            ItemStack resultStack = recipe.getResultItem(access);
            if (resultStack.getItem() != resolved) continue;
            List<Ingredient> ings = recipe.getIngredients();
            if (ings.isEmpty()) continue;
            List<String> missing = new ArrayList<>();
            int missingTotal = 0;
            boolean recolor = isRecolorCraftingRecipe(resolved, ings);
            boolean unpack = isUnpackBlockRecipe(resolved, resultStack.getCount(), ings);
            boolean heldAnyInput = false;
            Map<Ingredient, Integer> grouped = new LinkedHashMap<>();
            for (Ingredient ing : ings) {
                if (ing != null && !ing.isEmpty()) {
                    grouped.merge(ing, 1, Integer::sum);
                }
            }
            for (var entry : grouped.entrySet()) {
                ItemStack[] stacks = entry.getKey().getItems();
                if (stacks.length == 0) continue;
                int need = entry.getValue();
                int held = 0;
                for (ItemStack st : stacks) {
                    held += controller.getItemStorage().getItemCount(st.getItem());
                }
                if (held > 0) {
                    heldAnyInput = true;
                }
                if (held < need) {
                    missingTotal += (need - held);
                    int inBag = countStacksInPortableBags(
                            controller.getPlayer() instanceof ServerPlayer sp ? sp : null, stacks);
                    StringBuilder part = new StringBuilder(preferredDisplayPath(stacks, controller))
                            .append("(need ").append(need).append(", have ").append(held);
                    if (inBag > 0) {
                        part.append(", in_bag=").append(inBag);
                    }
                    part.append(')');
                    missing.add(part.toString());
                }
            }
            if (missing.isEmpty()) {
                return "";
            }
            boolean deprioritized = recolor || (unpack && !heldAnyInput);
            if ((!deprioritized && bestDeprioritized)
                    || (deprioritized == bestDeprioritized
                            && (missingTotal < bestMissingTotal || (missingTotal == bestMissingTotal && !recolor && bestRecolor)))) {
                bestDeprioritized = deprioritized;
                bestMissingTotal = missingTotal;
                bestRecolor = recolor;
                bestHint = "missing_recipe_ingredients=[" + String.join(", ", missing) + "]";
            }
        }
        if (bestHint != null) {
            return bestHint;
        }
        return describeMissingSmeltInput(controller, mgr, access, resolved);
    }

    /** True for 1x storage-block -> 4+ ingot/alloy unpack recipes so shortfall hints prefer real synthesis recipes (BUG-16b). */
    static boolean isUnpackBlockRecipe(Item outputItem, int outputCount, List<Ingredient> ings) {
        if (outputItem == null || outputCount < 4 || ings == null) return false;
        String outPath = BuiltInRegistries.ITEM.getKey(outputItem).getPath();
        if (outPath.contains("_block")) return false;
        Ingredient single = null;
        for (Ingredient ing : ings) {
            if (ing == null || ing.isEmpty()) continue;
            if (single != null) return false;
            single = ing;
        }
        if (single == null) return false;
        ItemStack[] stacks = single.getItems();
        if (stacks.length == 0) return false;
        for (ItemStack st : stacks) {
            if (st == null || st.isEmpty()) continue;
            String inPath = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
            if (!(inPath.endsWith("_block") || inPath.startsWith("block_of_") || inPath.contains("storage_block"))) {
                return false;
            }
        }
        return true;
    }

    private static String describeMissingSmeltInput(
            PlayerEngineController controller,
            net.minecraft.world.item.crafting.RecipeManager mgr,
            net.minecraft.core.RegistryAccess access,
            Item resolved) {
        for (var type : List.of(RecipeType.SMELTING, RecipeType.BLASTING, RecipeType.SMOKING)) {
            for (var holder : mgr.getAllRecipesFor(type)) {
                var recipe = holder.value();
                if (recipe.getResultItem(access).getItem() != resolved || recipe.getIngredients().isEmpty()) continue;
                ItemStack[] stacks = recipe.getIngredients().get(0).getItems();
                if (stacks.length == 0) continue;
                int held = 0;
                for (ItemStack st : stacks) {
                    held += controller.getItemStorage().getItemCount(st.getItem());
                }
                if (held == 0) {
                    return "missing_smelt_input=[" + preferredDisplayPath(stacks, controller) + "]";
                }
                return "";
            }
        }
        return "";
    }

    private static int countStacksInPortableBags(@Nullable ServerPlayer bot, ItemStack[] stacks) {
        if (bot == null || stacks == null || stacks.length == 0) return 0;
        Set<Item> acceptable = new LinkedHashSet<>();
        for (ItemStack st : stacks) {
            if (st != null && !st.isEmpty()) acceptable.add(st.getItem());
        }
        if (acceptable.isEmpty()) return 0;
        return ModpackPlayerBridge.countMatchingInPortableBags(
                bot, st -> !st.isEmpty() && acceptable.contains(st.getItem()));
    }

    static String formatItemId(@Nullable Item item) {
        if (item == null || item == Items.AIR) return "air";
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        return "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
    }

    static String preferredDisplayPath(ItemStack[] stacks, @Nullable PlayerEngineController controller) {
        if (stacks == null || stacks.length == 0) return "unknown";
        Item bestItem = null;
        int bestScore = Integer.MIN_VALUE;
        for (ItemStack st : stacks) {
            if (st == null || st.isEmpty()) continue;
            Item candidate = st.getItem();
            int score = scoreCandidateNamespace(BuiltInRegistries.ITEM.getKey(candidate).getNamespace());
            if (controller != null && controller.getItemStorage().getItemCount(candidate) > 0) {
                score += 1000;
            }
            if (score > bestScore) {
                bestScore = score;
                bestItem = candidate;
            }
        }
        if (bestItem == null) return "unknown";
        String chosen = formatItemId(bestItem);
        if (stacks.length > 1 && chosen.contains(":")) {
            return chosen + "(或同类矿辞)";
        }
        return chosen;
    }

    /** Ranks ATM10 unified/craftable namespaces above obscure uncraftable tag aliases (BUG-16). */
    public static int scoreCandidateNamespace(String ns) {
        if (ns == null || ns.isBlank()) return 0;
        return switch (ns) {
            case "minecraft" -> 500;
            case "alltheores" -> 260;
            case "mekanism", "create", "immersiveengineering" -> 220;
            case "thermal", "ae2", "powah", "enderio" -> 180;
            case "ad_astra", "mffs", "everythingcopper", "modern_industrialization" -> -120;
            default -> 40;
        };
    }

    private static boolean isRecolorCraftingRecipe(Item outputItem, List<Ingredient> ingredients) {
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

    @Nullable
    static String stringArg(Intent intent, String key) {
        if (intent == null) return null;
        Object value = intent.args().get(key);
        return value == null ? null : String.valueOf(value);
    }

    static int intArg(Intent intent, String key, int fallback) {
        if (intent == null) return fallback;
        Object value = intent.args().get(key);
        if (value instanceof Number number) return number.intValue();
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
