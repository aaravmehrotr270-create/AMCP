package io.github.amcp.build;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.level.block.state.BlockState;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Inspects survival tool availability and selects the highest-tier replacement tool
 * craftable from items currently carried in inventory (diamond > iron > stone > wooden).
 */
public final class ToolReplenisher {

    public enum ToolFamily {
        PICKAXE(3, "_pickaxe"),
        SHOVEL(1, "_shovel"),
        AXE(3, "_axe");

        private final int headCost;
        private final String suffix;

        ToolFamily(int headCost, String suffix) {
            this.headCost = headCost;
            this.suffix = suffix;
        }

        public int headCost() {
            return headCost;
        }

        public String suffix() {
            return suffix;
        }

        public String itemId(Item tool) {
            return BuiltInRegistries.ITEM.getKey(tool).getPath();
        }
    }

    private ToolReplenisher() {
    }

    /** True if the bot carries at least one usable tool in {@code family}. */
    public static boolean hasTool(ServerPlayer bot, ToolFamily family) {
        if (bot == null || family == null) return false;
        for (ItemStack stack : bot.getInventory().items) {
            if (matchesFamily(stack, family)) return true;
        }
        for (ItemStack stack : bot.getInventory().offhand) {
            if (matchesFamily(stack, family)) return true;
        }
        return false;
    }

    private static boolean matchesFamily(ItemStack stack, ToolFamily family) {
        if (stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        return switch (family) {
            case PICKAXE -> item instanceof PickaxeItem;
            case SHOVEL -> item instanceof ShovelItem;
            case AXE -> item instanceof AxeItem;
        };
    }

    /** Computes which tool families speed up clearing {@code targets} cleanly. */
    public static Set<ToolFamily> requiredToolsForClearing(ServerLevel level,
                                                           List<BlockPos> targets,
                                                           boolean needsStrippingAxe) {
        EnumSet<ToolFamily> needed = EnumSet.noneOf(ToolFamily.class);
        if (needsStrippingAxe) needed.add(ToolFamily.AXE);
        if (level == null || targets == null || targets.isEmpty()) return needed;
        for (BlockPos pos : targets) {
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || !state.getFluidState().isEmpty()) continue;
            if (state.is(BlockTags.MINEABLE_WITH_PICKAXE) || state.requiresCorrectToolForDrops()) {
                needed.add(ToolFamily.PICKAXE);
            } else if (state.is(BlockTags.MINEABLE_WITH_SHOVEL)) {
                needed.add(ToolFamily.SHOVEL);
            } else if (state.is(BlockTags.MINEABLE_WITH_AXE)) {
                needed.add(ToolFamily.AXE);
            }
        }
        return needed;
    }

    /** Returns the highest-tier tool in {@code family} craftable from {@code bot}'s inventory, or null. */
    public static Item bestCraftableTool(ServerPlayer bot, ToolFamily family) {
        if (bot == null || family == null) return null;
        Map<String, Integer> counts = new HashMap<>();
        for (ItemStack stack : bot.getInventory().items) {
            if (stack.isEmpty()) continue;
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        return bestCraftableTool(family, counts);
    }

    /** Pure inventory-map selection returning the item path (e.g. {@code iron_shovel}), or null. */
    public static String bestCraftableToolId(ToolFamily family, Map<String, Integer> inventory) {
        if (family == null || inventory == null || inventory.isEmpty()) return null;
        int sticks = count(inventory, "minecraft:stick");
        int planks = countBySuffix(inventory, "_planks");
        int logs = countLogs(inventory);
        int planksPotential = planks + logs * 4;
        int maxSticksPossible = sticks + planksPotential * 2;
        if (maxSticksPossible < 2) return null;

        int head = family.headCost();
        String suffix = family.suffix();
        if (count(inventory, "minecraft:diamond") >= head) return "diamond" + suffix;
        if (count(inventory, "minecraft:iron_ingot") >= head) return "iron" + suffix;
        if (count(inventory, "minecraft:cobblestone") >= head) return "stone" + suffix;
        int planksForSticks = sticks >= 2 ? 0 : 2;
        if (planksPotential - planksForSticks >= head) return "wooden" + suffix;
        return null;
    }

    /** Pure inventory-map selection: diamond > iron > stone > wooden. */
    public static Item bestCraftableTool(ToolFamily family, Map<String, Integer> inventory) {
        String id = bestCraftableToolId(family, inventory);
        if (id == null) return null;
        return BuiltInRegistries.ITEM.getOptional(ResourceLocation.withDefaultNamespace(id)).orElse(null);
    }

    private static int count(Map<String, Integer> inv, String id) {
        int total = inv.getOrDefault(id, 0);
        if (id.startsWith("minecraft:")) {
            total += inv.getOrDefault(id.substring("minecraft:".length()), 0);
        }
        return total;
    }

    private static int countBySuffix(Map<String, Integer> inv, String suffix) {
        int total = 0;
        for (var e : inv.entrySet()) {
            if (e.getKey() != null && e.getKey().endsWith(suffix) && e.getValue() > 0) {
                total += e.getValue();
            }
        }
        return total;
    }

    private static int countLogs(Map<String, Integer> inv) {
        int total = 0;
        for (var e : inv.entrySet()) {
            if (e.getKey() == null || e.getValue() <= 0) continue;
            String key = e.getKey();
            if (key.endsWith("_log") || key.endsWith("_stem") || key.endsWith("_wood")) {
                total += e.getValue();
            }
        }
        return total;
    }
}
