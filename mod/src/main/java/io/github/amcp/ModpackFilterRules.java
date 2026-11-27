package io.github.amcp;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM filtering and handbook-upgrade rules shared across modpack discovery,
 * salience classification, and survival handbook syncing (AMCP P0 overhaul).
 * Has zero Minecraft dependencies so JUnit tests can exercise every rule directly.
 */
public final class ModpackFilterRules {

    private static final Set<String> EXCLUDED_DECORATIVE_MODS = Set.of(
            "chipped", "rechiseled", "morered", "framedblocks",
            "domum_ornamentum", "xtonesreworked", "chisel"
    );

    private static final String[] EXCLUDED_PROFILE_PATH_TOKENS = {
            "creative", "ritual_dummy", "dummy", "debug", "test_", "bundled_",
            "cable", "carpet", "plank", "wool", "glass", "concrete",
            "terracotta", "brick", "slab", "stair", "wall", "fence",
            "door", "trapdoor", "sign"
    };

    private static final String[] EXCLUDED_INTERACTIVE_PATH_TOKENS = {
            "stain", "blood", "puddle", "decal", "rug", "carpet", "flower",
            "grass", "moss", "vine", "leaf", "leaves", "cobweb", "snow",
            "dust", "ash", "fire", "smoke", "mist"
    };

    private static final String[] INTERACTIVE_BLOCK_PATH_TOKENS = {
            "waystone", "sharestone", "warp_plate", "warp_stone", "spawner",
            "altar", "pedestal", "portal", "beacon", "conduit", "teleporter",
            "terminal", "controller", "crafter", "anvil", "enchant", "furnace",
            "smelter", "generator", "reactor", "machine", "tank", "pylon",
            "infuser", "crusher", "macerator", "compressor", "centrifuge",
            "charger", "workbench", "crafting", "table", "grindstone",
            "smithing", "loom", "stonecutter", "brewing", "cauldron",
            "grave", "tombstone", "shrine", "ritual", "nexus", "drive",
            "interface", "importer", "exporter", "storage_bus", "pattern"
    };

    private static final Pattern CARD_VERSION_PATTERN =
            Pattern.compile("<!--\\s*amcp-card-version:\\s*(\\d+)\\s*-->");

    private static final String[] LEGACY_V4_TOOL_SIGNATURES = {
            "useBackpack(", "questOverview(", "questAct(", "questInspect(", "readHandbook(",
            "searchRegistry(", "lookupRecipe(", "mineVein(", "scanArea(",
            "todoWrite(", "useBlock(", "modpackOverview(",
            "`useBackpack`", "`questOverview`", "`questAct`", "`questInspect`", "`readHandbook`",
            "`searchRegistry`", "`lookupRecipe`", "`inspectItem`", "`inspectBlock`",
            "`mineVein`", "`scanArea`", "`todoWrite`", "`useBlock`", "`modpackOverview`"
    };

    private ModpackFilterRules() {
    }

    /** True for decorative mods or building/creative/dummy items that must not pollute auto-pack profiles or backpack matching. */
    public static boolean isProfileExcludedModOrPath(String namespace, String path) {
        String ns = norm(namespace);
        String p = norm(path);
        if (EXCLUDED_DECORATIVE_MODS.contains(ns)) {
            return true;
        }
        for (String token : EXCLUDED_PROFILE_PATH_TOKENS) {
            if (p.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /** Strict backpack/portable-bag identifier filter that avoids false positives like {@code chipped:bundled_black_carpet}. */
    public static boolean isLikelyBackpackItemId(String namespace, String path) {
        if (namespace == null || path == null) return false;
        String ns = norm(namespace);
        String p = norm(path);
        if (ns.isEmpty() || p.isEmpty()) return false;
        if (isProfileExcludedModOrPath(ns, p)) return false;

        if ("backpacked".equals(ns) || "inmis".equals(ns) || "sophisticatedbackpacks".equals(ns)) {
            return p.contains("backpack") || p.contains("pouch");
        }
        if ("travelersbackpack".equals(ns)) {
            return !p.contains("upgrade") && !p.contains("tank")
                    && !p.contains("hose") && !p.contains("nozzle")
                    && !p.contains("sleeping_bag");
        }
        if ("minecraft".equals(ns)) {
            return "bundle".equals(p) || p.endsWith("_bundle") || p.contains("shulker_box");
        }
        return p.contains("backpack") || p.contains("pouch") || p.contains("satchel")
                || p.contains("shulker_box") || p.contains("knapsack")
                || p.contains("rucksack") || "bundle".equals(p);
    }

    /** Ordering score for {@code auto-pack-profile.md} (lower number = higher priority). */
    public static int backpackProfilePriority(String namespace, String path) {
        String ns = norm(namespace);
        if ("sophisticatedbackpacks".equals(ns) || "travelersbackpack".equals(ns)
                || "backpacked".equals(ns) || "inmis".equals(ns)) {
            return 0;
        }
        if ("enderstorage".equals(ns) || "toolbelt".equals(ns)
                || "dankstorage".equals(ns) || "pocketstorage".equals(ns)
                || norm(path).contains("pouch")) {
            return 1;
        }
        if ("minecraft".equals(ns)) {
            return 2;
        }
        return 3;
    }

    /**
     * Heuristic contract for modded blocks without standard capabilities/menus: rejects floor decals/stains
     * like {@code evilcraft:blood_stain} while recognizing interactive stations, shrines, and network terminals.
     */
    public static boolean isInteractiveBlockPath(String namespace, String path) {
        String ns = norm(namespace);
        String p = norm(path);
        if (p.isEmpty() || EXCLUDED_DECORATIVE_MODS.contains(ns)) {
            return false;
        }
        for (String excluded : EXCLUDED_INTERACTIVE_PATH_TOKENS) {
            if (p.contains(excluded)) {
                return false;
            }
        }
        for (String interactive : INTERACTIVE_BLOCK_PATH_TOKENS) {
            if (p.contains(interactive)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Upgrades an existing on-disk handbook card ONLY when it declares an older {@code amcp-card-version}
     * marker OR still contains deleted V4 tool names, preserving custom player/admin edits without markers.
     */
    public static boolean shouldAutoUpgradeHandbookCard(String existingContent, int targetVersion) {
        if (existingContent == null || existingContent.isBlank()) {
            return true;
        }
        Matcher m = CARD_VERSION_PATTERN.matcher(existingContent);
        if (m.find()) {
            try {
                int currentVersion = Integer.parseInt(m.group(1));
                return currentVersion < targetVersion;
            } catch (NumberFormatException ignored) {
                return true;
            }
        }
        for (String legacySig : LEGACY_V4_TOOL_SIGNATURES) {
            if (existingContent.contains(legacySig)) {
                return true;
            }
        }
        return false;
    }

    private static String norm(String raw) {
        return raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
    }
}
