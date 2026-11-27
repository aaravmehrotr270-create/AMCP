package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import io.github.amcp.InventoryPolicy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Schematic bill-of-materials computation, procurement normalization, raw ingredient
 * estimation, and backpack stack capacity calculation.
 */
final class MaterialEstimator {
    private static final String[] WOOD_PREFIXES = {
            "dark_oak", "oak", "spruce", "birch", "jungle",
            "acacia", "mangrove", "cherry", "bamboo", "crimson", "warped"
    };

    enum Scope {
        ALL,
        STRUCTURAL_ONLY,
        LIGHT_ONLY
    }

    private MaterialEstimator() {
    }

    static MaterialPlan analyze(IStaticSchematic schematic, Level level, Vec3i origin, boolean includeLights) {
        return analyze(schematic, level, origin, includeLights ? Scope.ALL : Scope.STRUCTURAL_ONLY);
    }

    static MaterialPlan analyze(IStaticSchematic schematic, Level level, Vec3i origin, Scope scope) {
        Map<String, Integer> required = new TreeMap<>();
        int total = 0;
        for (int y = 0; y < schematic.heightY(); y++) {
            for (int z = 0; z < schematic.lengthZ(); z++) {
                for (int x = 0; x < schematic.widthX(); x++) {
                    var state = schematic.getDirect(x, y, z);
                    boolean include = switch (scope) {
                        case ALL -> !BlockStateMatcher.isIgnoredSchematicDecoration(state);
                        case STRUCTURAL_ONLY -> BlockStateMatcher.isStructuralSchematicCell(state);
                        case LIGHT_ONLY -> !BlockStateMatcher.isIgnoredSchematicDecoration(state)
                                && BuildVerifier.isLight(state);
                    };
                    if (!include) {
                        continue;
                    }
                    var item = state.getBlock().asItem();
                    total++;
                    if (level != null && origin != null) {
                        BlockPos pos = new BlockPos(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                        if (BlockStateMatcher.statesMatch(level.getBlockState(pos), state)) continue;
                    }
                    String id = BuiltInRegistries.ITEM.getKey(item).toString();
                    required.merge(id, 1, Integer::sum);
                }
            }
        }
        return new MaterialPlan(required, total);
    }

    static Map<String, Integer> missing(MaterialPlan plan, Map<String, Integer> inventory) {
        Map<String, Integer> remaining = new HashMap<>(inventory);
        Map<String, Integer> firstPassDeficit = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : plan.required().entrySet()) {
            int have = remaining.getOrDefault(entry.getKey(), 0);
            int used = Math.min(have, entry.getValue());
            if (used > 0) remaining.put(entry.getKey(), have - used);
            if (used < entry.getValue()) firstPassDeficit.put(entry.getKey(), entry.getValue() - used);
        }
        Map<String, Integer> missing = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : firstPassDeficit.entrySet()) {
            int need = entry.getValue();
            String unstripped = BlockStateMatcher.unstrippedItemCounterpart(entry.getKey());
            if (unstripped != null) {
                int haveUnstripped = remaining.getOrDefault(unstripped, 0);
                int usedUnstripped = Math.min(haveUnstripped, need);
                if (usedUnstripped > 0) {
                    remaining.put(unstripped, haveUnstripped - usedUnstripped);
                    need -= usedUnstripped;
                }
            }
            if (need > 0 && BlockStateMatcher.isDirtOrGrassId(entry.getKey())) {
                for (String alt : BlockStateMatcher.dirtEquivalentsFor(entry.getKey())) {
                    if (need <= 0) break;
                    int haveAlt = remaining.getOrDefault(alt, 0);
                    int usedAlt = Math.min(haveAlt, need);
                    if (usedAlt > 0) {
                        remaining.put(alt, haveAlt - usedAlt);
                        need -= usedAlt;
                    }
                }
            }
            if (need > 0) missing.put(entry.getKey(), need);
        }
        return missing;
    }

    static Map<String, Integer> normalizeForProcurement(Map<String, Integer> items,
                                                        Map<String, Integer> inventory) {
        Map<String, Integer> out = new TreeMap<>();
        if (items == null || items.isEmpty()) return out;
        boolean needsAxe = false;
        for (Map.Entry<String, Integer> entry : items.entrySet()) {
            int count = Math.max(0, entry.getValue());
            if (count == 0) continue;
            String unstripped = BlockStateMatcher.unstrippedItemCounterpart(entry.getKey());
            if (unstripped != null) {
                needsAxe = true;
                out.merge(unstripped, count, Integer::sum);
            } else if (BlockStateMatcher.isDirtOrGrassId(entry.getKey())) {
                out.merge("minecraft:dirt", count, Integer::sum);
            } else {
                out.merge(entry.getKey(), count, Integer::sum);
            }
        }
        if (needsAxe && !hasAnyAxeInInventory(inventory)
                && !out.containsKey("minecraft:wooden_axe")
                && !out.containsKey("minecraft:stone_axe")
                && !out.containsKey("minecraft:iron_axe")) {
            out.put("minecraft:wooden_axe", 1);
        }
        return out;
    }

    private static boolean hasAnyAxeInInventory(Map<String, Integer> inventory) {
        if (inventory == null || inventory.isEmpty()) return false;
        for (Map.Entry<String, Integer> e : inventory.entrySet()) {
            if (e.getValue() <= 0 || e.getKey() == null) continue;
            if (e.getKey().endsWith("_axe")) return true;
        }
        return false;
    }

    static Map<String, Integer> estimateRawMaterials(Map<String, Integer> missingItems) {
        Map<String, Integer> raw = new TreeMap<>();
        if (missingItems == null || missingItems.isEmpty()) return raw;
        for (Map.Entry<String, Integer> entry : missingItems.entrySet()) {
            String id = entry.getKey();
            int count = Math.max(0, entry.getValue());
            if (count == 0) continue;
            String unstripped = BlockStateMatcher.unstrippedItemCounterpart(id);
            if (unstripped != null) {
                raw.merge(unstripped, count, Integer::sum);
                continue;
            }
            String shortId = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
            String wood = extractWoodPrefix(shortId);
            if (shortId.endsWith("_planks")) {
                String plankWood = shortId.substring(0, shortId.length() - "_planks".length());
                raw.merge("minecraft:" + plankWood + "_log", (count + 3) / 4, Integer::sum);
            } else if (wood != null && (shortId.endsWith("_stairs") || shortId.endsWith("_slab")
                    || shortId.endsWith("_fence") || shortId.endsWith("_fence_gate")
                    || shortId.endsWith("_door") || shortId.endsWith("_trapdoor")
                    || shortId.endsWith("_button") || shortId.endsWith("_pressure_plate")
                    || shortId.endsWith("_sign") || shortId.endsWith("_hanging_sign"))) {
                int planksNeeded = shortId.endsWith("_door") ? (count + 2) / 3 * 6
                        : (shortId.endsWith("_slab") ? (count + 1) / 2 : count * 2);
                raw.merge("minecraft:" + wood + "_log", Math.max(1, (planksNeeded + 3) / 4), Integer::sum);
            } else if ("stick".equals(shortId) || "ladder".equals(shortId)) {
                raw.merge("minecraft:oak_log", Math.max(1, (count + 7) / 8), Integer::sum);
            } else if ("crafting_table".equals(shortId)) {
                raw.merge("minecraft:oak_log", count, Integer::sum);
            } else if ("chest".equals(shortId) || "barrel".equals(shortId) || "chiseled_bookshelf".equals(shortId)) {
                raw.merge("minecraft:oak_log", count * 2, Integer::sum);
            } else if ("bookshelf".equals(shortId)) {
                raw.merge("minecraft:oak_log", count * 2, Integer::sum);
                raw.merge("minecraft:book", count * 3, Integer::sum);
            } else if ("stone_bricks".equals(shortId) || "stone".equals(shortId) || "furnace".equals(shortId)
                    || "smooth_stone".equals(shortId) || "smooth_stone_slab".equals(shortId)
                    || "stone_brick_stairs".equals(shortId) || "stone_brick_slab".equals(shortId)
                    || "stone_brick_wall".equals(shortId) || "chiseled_stone_bricks".equals(shortId)
                    || "cracked_stone_bricks".equals(shortId) || "cobblestone_wall".equals(shortId)
                    || "cobblestone_slab".equals(shortId) || "cobblestone_stairs".equals(shortId)) {
                int cobble = "furnace".equals(shortId) ? count * 8
                        : (shortId.endsWith("_slab") ? Math.max(1, (count + 1) / 2) : count);
                raw.merge("minecraft:cobblestone", cobble, Integer::sum);
            } else if ("sandstone".equals(shortId) || "smooth_sandstone".equals(shortId)
                    || "sandstone_wall".equals(shortId) || "sandstone_slab".equals(shortId)
                    || "sandstone_stairs".equals(shortId)) {
                raw.merge("minecraft:sand", count * 4, Integer::sum);
            } else if ("glass".equals(shortId) || "glass_pane".equals(shortId)) {
                int sand = "glass_pane".equals(shortId) ? (count + 15) / 16 * 6 : count;
                raw.merge("minecraft:sand", Math.max(1, sand), Integer::sum);
            } else if ("lantern".equals(shortId)) {
                raw.merge("minecraft:iron_ingot", count, Integer::sum);
                raw.merge("minecraft:torch", count, Integer::sum);
            } else if ("campfire".equals(shortId)) {
                raw.merge("minecraft:oak_log", count * 3, Integer::sum);
                raw.merge("minecraft:coal", count, Integer::sum);
            } else if (shortId.endsWith("_carpet")) {
                String color = shortId.substring(0, shortId.length() - "_carpet".length());
                raw.merge("minecraft:" + color + "_wool", Math.max(1, (count * 2 + 2) / 3), Integer::sum);
            } else if (shortId.endsWith("_bed")) {
                String color = shortId.substring(0, shortId.length() - "_bed".length());
                raw.merge("minecraft:" + color + "_wool", count * 3, Integer::sum);
                raw.merge("minecraft:oak_log", count, Integer::sum);
            } else if ("flower_pot".equals(shortId)) {
                raw.merge("minecraft:brick", count * 3, Integer::sum);
            } else if ("iron_bars".equals(shortId)) {
                raw.merge("minecraft:iron_ingot", Math.max(1, (count * 6 + 15) / 16), Integer::sum);
            } else if (BlockStateMatcher.isDirtOrGrassId(id)) {
                raw.merge("minecraft:dirt", count, Integer::sum);
            } else {
                raw.merge(id, count, Integer::sum);
            }
        }
        return raw;
    }

    private static String extractWoodPrefix(String shortId) {
        for (String wood : WOOD_PREFIXES) {
            if (shortId.startsWith(wood + "_")) return wood;
        }
        return null;
    }

    static int stacksRequired(Map<String, Integer> items) {
        if (items == null || items.isEmpty()) return 0;
        int stacks = 0;
        for (Map.Entry<String, Integer> entry : items.entrySet()) {
            int count = entry.getValue() == null ? 0 : entry.getValue();
            if (count <= 0) continue;
            int maxStack = 64;
            String id = entry.getKey();
            ResourceLocation rl = id == null ? null : ResourceLocation.tryParse(id.contains(":") ? id : "minecraft:" + id);
            if (rl != null) {
                var optItem = BuiltInRegistries.ITEM.getOptional(rl);
                if (optItem.isPresent() && optItem.get() != Items.AIR) {
                    maxStack = Math.max(1, optItem.get().getDefaultMaxStackSize());
                }
            }
            stacks += (count + maxStack - 1) / maxStack;
        }
        return stacks;
    }

    static boolean exceedsInventoryCapacity(MaterialPlan plan) {
        if (plan == null || plan.required().isEmpty()) return false;
        Map<String, Integer> normalized = normalizeForProcurement(plan.required(), Map.of());
        return stacksRequired(normalized) > BuildAnalyzer.DEFAULT_BATCH_STACK_LIMIT;
    }

    static int availableBuildStacks(ServerPlayer bot) {
        if (bot == null) return BuildAnalyzer.DEFAULT_BATCH_STACK_LIMIT;
        int cargoSlots = 0;
        var items = bot.getInventory().items;
        for (int i = 0; i < items.size(); i++) {
            var stack = items.get(i);
            if (stack.isEmpty()
                    || (!InventoryPolicy.isEssentialToolOrArmor(stack)
                        && !InventoryPolicy.isFood(stack)
                        && !InventoryPolicy.isTorch(stack))) {
                cargoSlots++;
            }
        }
        return Math.max(BuildAnalyzer.DEFAULT_BATCH_STACK_LIMIT, Math.min(22, cargoSlots));
    }

    static Set<String> directPlaceableItemIds(Map<String, Integer> bill) {
        Set<String> out = new LinkedHashSet<>();
        collectDirectBuildIds(bill, out);
        return out;
    }

    static Set<String> expandProtectedWithRaw(Map<String, Integer> bill) {
        Set<String> out = new LinkedHashSet<>();
        if (bill == null || bill.isEmpty()) return out;
        collectDirectBuildIds(bill, out);
        Map<String, Integer> raw = estimateRawMaterials(bill);
        for (var entry : raw.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0 && !"minecraft:air".equals(entry.getKey())) {
                out.add(entry.getKey());
            }
        }
        return out;
    }

    private static void collectDirectBuildIds(Map<String, Integer> bill, Set<String> out) {
        if (bill == null || bill.isEmpty()) return;
        for (var entry : bill.entrySet()) {
            if (entry.getValue() == null || entry.getValue() <= 0) continue;
            String id = entry.getKey();
            if (id == null || id.isBlank() || "minecraft:air".equals(id)) continue;
            out.add(id);
            if (BlockStateMatcher.isDirtOrGrassId(id)) {
                out.add("minecraft:dirt");
                out.add("minecraft:grass_block");
                out.add("minecraft:farmland");
                out.add("minecraft:dirt_path");
            }
            ResourceLocation loc = ResourceLocation.tryParse(id);
            if (loc != null) {
                Block block = BuiltInRegistries.BLOCK.getOptional(loc).orElse(null);
                Block unstripped = block == null ? null : BlockStateMatcher.unstrippedBlockCounterpart(block);
                if (unstripped != null) {
                    out.add(BuiltInRegistries.ITEM.getKey(unstripped.asItem()).toString());
                }
            }
        }
    }
}
