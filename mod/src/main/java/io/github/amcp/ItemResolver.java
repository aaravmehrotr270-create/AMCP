package io.github.amcp;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure item/material name resolver: handles vanilla IDs, stripped-to-unstripped log
 * translation, wood-species composition, and common Chinese aliases without bloating
 * CharacterRuntime.
 */
public final class ItemResolver {

    private static final List<String> WOOD_SPECIES = List.of(
            "oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry");

    private static final List<Map.Entry<String, String>> WOOD_ZH = List.of(
            Map.entry("深色橡", "dark_oak"),
            Map.entry("白桦", "birch"),
            Map.entry("桦", "birch"),
            Map.entry("云杉", "spruce"),
            Map.entry("樱花", "cherry"),
            Map.entry("丛林", "jungle"),
            Map.entry("金合欢", "acacia"),
            Map.entry("红树", "mangrove"),
            Map.entry("橡木", "oak")
    );

    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("原木", "oak_log"),
            Map.entry("木头", "oak_log"),
            Map.entry("橡木", "oak_log"),
            Map.entry("云杉", "spruce_log"),
            Map.entry("沙子", "sand"),
            Map.entry("砂岩", "sandstone"),
            Map.entry("玻璃", "glass"),
            Map.entry("玻璃板", "glass_pane"),
            Map.entry("灯笼", "lantern"),
            Map.entry("木桶", "barrel"),
            Map.entry("书架", "bookshelf"),
            Map.entry("铁锭", "iron_ingot"),
            Map.entry("金锭", "gold_ingot"),
            Map.entry("钻石", "diamond"),
            Map.entry("煤炭", "coal"),
            Map.entry("木炭", "charcoal"),
            Map.entry("羊毛", "white_wool"),
            Map.entry("圆石", "cobblestone"),
            Map.entry("石头", "stone"),
            Map.entry("木栅栏", "oak_fence"),
            Map.entry("栅栏", "oak_fence"),
            Map.entry("木楼梯", "oak_stairs"),
            Map.entry("木台阶", "oak_slab"),
            Map.entry("工作台", "crafting_table"),
            Map.entry("熔炉", "furnace"),
            Map.entry("高炉", "blast_furnace"),
            Map.entry("烟熏炉", "smoker"),
            Map.entry("切石机", "stonecutter"),
            Map.entry("锻造台", "smithing_table"),
            Map.entry("铁砧", "anvil"),
            Map.entry("箱子", "chest"),
            Map.entry("木棍", "stick"),
            Map.entry("火把", "torch"),
            Map.entry("木门", "oak_door"),
            Map.entry("木斧", "wooden_axe"),
            Map.entry("木镐", "wooden_pickaxe"),
            Map.entry("石斧", "stone_axe"),
            Map.entry("石镐", "stone_pickaxe"),
            Map.entry("铁斧", "iron_axe"),
            Map.entry("铁镐", "iron_pickaxe"),
            Map.entry("铁剑", "iron_sword"),
            Map.entry("钻石镐", "diamond_pickaxe"),
            Map.entry("钻石剑", "diamond_sword"),
            Map.entry("盾牌", "shield"),
            Map.entry("面包", "bread"),
            Map.entry("水桶", "water_bucket"),
            Map.entry("紫水晶碎片", "amethyst_shard"),
            Map.entry("紫水晶簇", "amethyst_cluster")
    );

    private ItemResolver() {
    }

    /** Resolve an English/Minecraft ID or Chinese alias into a canonical short item id. */
    public static String resolve(String raw, PuppetDriver driver) {
        return resolve(raw, ModpackRegistryAdapter::isRegisteredItem,
                wood -> driver != null && driver.countItem(wood + "_log") > 0);
    }

    /** Pure overload for JUnit tests without MC registry bootstrap. */
    static String resolvePure(String raw, java.util.function.Predicate<String> hasLog) {
        return resolve(raw, id -> false, hasLog);
    }

    private static String resolve(String raw,
                                  java.util.function.Predicate<String> validRegistryItem,
                                  java.util.function.Predicate<String> hasLog) {
        if (raw == null || raw.isBlank()) return "oak_planks";
        String stripped = raw.strip();

        String unstrippedEn = unstrippedCounterpart(stripped, validRegistryItem);
        if (unstrippedEn != null) {
            return stripNamespace(unstrippedEn);
        }

        String exact = resolveRegistryItem(stripped, validRegistryItem);
        if (exact != null) return exact;

        String key = stripped.toLowerCase(Locale.ROOT);
        if (key.contains("木板") || "planks".equals(key)) {
            String wood = detectWoodSpecies(key);
            if (wood != null) return wood + "_planks";
            if (hasLog != null) {
                for (String candidate : WOOD_SPECIES) {
                    if (hasLog.test(candidate)) return candidate + "_planks";
                }
            }
            return "oak_planks";
        }

        if (key.contains("去皮")) {
            if (key.contains("竹")) return "bamboo_block";
            String wood = detectWoodSpecies(key);
            return (wood != null ? wood : "oak") + "_log";
        }

        String wood = detectWoodSpecies(key);
        if (wood != null) {
            if (key.contains("原木") || key.endsWith("木")) return wood + "_log";
            if (key.contains("楼梯")) return wood + "_stairs";
            if (key.contains("台阶")) return wood + "_slab";
            if (key.contains("栅栏")) return wood + "_fence";
            if (key.contains("门")) return wood + "_door";
        }

        String alias = ALIASES.get(key);
        if (alias != null) return alias;
        for (var entry : ALIASES.entrySet()) {
            if (key.contains(entry.getKey())) return entry.getValue();
        }
        return stripped;
    }

    private static String unstrippedCounterpart(String itemId,
                                                java.util.function.Predicate<String> validRegistryItem) {
        String clean = itemId.contains(":") ? itemId.toLowerCase(Locale.ROOT)
                : "minecraft:" + itemId.toLowerCase(Locale.ROOT);
        int colon = clean.indexOf(':');
        if (colon < 0) return null;
        String ns = clean.substring(0, colon);
        String path = clean.substring(colon + 1);
        if (!path.startsWith("stripped_")) return null;
        String unstripped = ns + ":" + path.substring("stripped_".length());
        if (validRegistryItem.test(unstripped)) return unstripped;
        if (path.endsWith("_log") || path.endsWith("_wood") || path.endsWith("_stem")
                || path.endsWith("_hyphae") || "stripped_bamboo_block".equals(path)) {
            return unstripped;
        }
        return null;
    }

    private static String detectWoodSpecies(String key) {
        for (var entry : WOOD_ZH) {
            if (key.contains(entry.getKey())) return entry.getValue();
        }
        return null;
    }

    private static String resolveRegistryItem(String raw, java.util.function.Predicate<String> validRegistryItem) {
        String candidate = raw.contains(":") ? raw.toLowerCase(Locale.ROOT)
                : "minecraft:" + raw.toLowerCase(Locale.ROOT);
        if (!validRegistryItem.test(candidate)) return null;
        return stripNamespace(candidate);
    }

    private static String stripNamespace(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }
}
