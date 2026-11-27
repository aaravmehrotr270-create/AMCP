package io.github.amcp;

import io.github.amcp.memory.MemoryStore;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Externalized, hot-reloadable survival experience handbook and modpack-adaptive
 * intuition layer for AMCP companions. Stores human-editable markdown cards under
 * {@code config/amcp/handbook/} alongside an auto-generated modpack profile.
 */
public final class SurvivalHandbook {

    public static final String EARLY_FILE = "01-early-game.md";
    public static final String BACKPACK_FILE = "02-backpack-storage.md";
    public static final String GEAR_FILE = "03-gear-tools-accessories.md";
    public static final String QUEST_FILE = "04-quests-progression.md";
    public static final String AUTO_PROFILE_FILE = "auto-pack-profile.md";
    public static final String CUSTOM_OVERRIDES_FILE = "custom-overrides.md";
    public static final int BUNDLED_CARD_VERSION = 2;

    private static final Logger LOG = LoggerFactory.getLogger("AMCP");

    private static final List<String> DEFAULT_CARDS = List.of(
            EARLY_FILE, BACKPACK_FILE, GEAR_FILE, QUEST_FILE);

    private static final int MAX_READ_CHARS = 2600;

    private static final Set<String> STORAGE_MODS = Set.of(
            "toms_storage", "ae2", "appliedenergistics2", "refinedstorage",
            "sophisticatedstorage", "storagedrawers", "functionalstorage",
            "ironchest", "netherchested", "enderstorage");

    private static final Set<String> ACCESSORY_TRAVEL_MODS = Set.of(
            "accessories", "accessorify", "curios", "artifacts", "relics",
            "waystones", "naturescompass", "explorerscompass", "paraglider", "grappling_hook");

    private static final Set<String> FOOD_MODS = Set.of(
            "farmersdelight", "delightful", "croptopia", "brewinandchewin",
            "nethersdelight", "alexsdelight", "pamhc2foodcore");

    private static final Set<String> PROGRESSION_MODS = Set.of(
            "aether", "twilightforest", "deeperdarker", "cataclysm",
            "dragonloot", "advancednetherite", "simplyswords", "spartanweaponry",
            "irons_spellbooks", "create", "mekanism", "thermal", "botania");

    private static final String CUSTOM_TEMPLATE = """
            # 服主/玩家自定义整合包补充经验（可直接编辑，热生效）
            # 以 # 开头的注释行不会注入给 AI；在下方直接写条目即可让 AI 遵循：
            """;

    private static volatile Path handbookDir;
    private static volatile boolean packProfileHasChapters;

    private SurvivalHandbook() {
    }

    /** Bind {@code config/amcp}, create default cards if absent, and refresh the auto pack profile. */
    public static void bindAndSync(Path amcpConfigDir) {
        if (amcpConfigDir == null) return;
        Path dir = amcpConfigDir.resolve("handbook");
        try {
            Files.createDirectories(dir);
            handbookDir = dir;
            for (String card : DEFAULT_CARDS) {
                Path dest = dir.resolve(card);
                String bundled = loadBundledCard(card);
                if (bundled.isBlank()) continue;
                if (!Files.exists(dest)) {
                    Files.writeString(dest, bundled, StandardCharsets.UTF_8);
                } else {
                    String existing = Files.readString(dest, StandardCharsets.UTF_8);
                    if (ModpackFilterRules.shouldAutoUpgradeHandbookCard(existing, BUNDLED_CARD_VERSION)) {
                        Files.writeString(dest, bundled, StandardCharsets.UTF_8);
                        LOG.info("[AMCP] handbook upgraded legacy card {}", card);
                    }
                }
            }
            Path customPath = dir.resolve(CUSTOM_OVERRIDES_FILE);
            if (!Files.exists(customPath)) {
                Files.writeString(customPath, CUSTOM_TEMPLATE, StandardCharsets.UTF_8);
            }
            refreshAutoPackProfile(dir);
            LOG.info("[AMCP] SurvivalHandbook bound at {}", dir);
        } catch (Exception error) {
            LOG.warn("[AMCP] SurvivalHandbook bind failed at {}: {}", dir, error.toString());
        }
    }

    /** Test helper to bind or reset handbook directory cleanly in unit tests. */
    public static void bindForTest(Path dir) {
        handbookDir = dir;
        packProfileHasChapters = false;
    }

    /** Reads the handbook directory index, auto-pack profile, or matching topic cards on demand. */
    public static String readHandbook(String topic, MemoryStore memory) {
        Path dir = handbookDir;
        if (dir != null && !packProfileHasChapters) {
            tryLazilyRefreshChapters(dir);
        }
        String q = topic == null ? "" : topic.strip().toLowerCase(Locale.ROOT);
        boolean wantsAll = q.isEmpty() || "all".equals(q) || "index".equals(q)
                || "目录".equals(q) || "overview".equals(q);

        StringBuilder out = new StringBuilder();
        if (wantsAll) {
            out.append("【整合包老玩家生存手册目录】（随时调 `lookup(\"guide\", \"关键词\")` 精读）：\n")
                    .append("- `early`（开局起手式：先看任务书领奖、尽早做背囊、踩石碑、吃高饱食食物、搜刮发育）\n")
                    .append("- `backpack`（背包与仓储：背囊优先于乱放箱子、金属富裕及时升级背囊、基地建集中仓储）\n")
                    .append("- `gear`（装备工具配饰：做之前先 `lookup(\"registry\"/\"recipe\")` 查本包上位替代、配饰栏别空）\n")
                    .append("- `quest`（任务与推进：按 FTB Quests 主线推进、顺手 `quest(\"claim\")` 领奖、采矿防险与跨维度清单）\n")
                    .append("- `custom`（自定义规则）/ `pack`（当前整合包自动探测速查卡）/ `books`（模组指导书列表）\n\n");

            String packProfile = readCardText(AUTO_PROFILE_FILE);
            if (packProfile.isBlank()) {
                packProfile = generateAutoPackProfile();
            }
            if (!packProfile.isBlank()) {
                out.append(packProfile.strip()).append("\n\n");
            }
            String custom = readCustomRuleBody();
            if (!custom.isBlank()) {
                out.append("【自定义经验规则】\n").append(custom).append("\n\n");
            }
            appendAiNotes(out, memory, null, 5);
            String modBooks = ModpackGuidebookBridge.listBooks(10);
            if (!modBooks.isBlank() && !modBooks.startsWith("当前环境未探测")) {
                out.append('\n').append(modBooks).append('\n');
            }
            return truncateClean(out.toString().strip());
        }

        if ("books".equals(q) || "guidebooks".equals(q) || "模组书".equals(q) || "指导书".equals(q)) {
            return truncateClean(ModpackGuidebookBridge.listBooks(30));
        }

        List<String> matchedCards = resolveMatchingCards(q);
        for (String card : matchedCards) {
            String body = readCardText(card);
            if (body.isBlank() && AUTO_PROFILE_FILE.equals(card)) {
                body = generateAutoPackProfile();
            }
            if (!body.isBlank()) {
                out.append(body.strip()).append("\n\n");
            }
        }
        if (dir != null && Files.isDirectory(dir)) {
            appendCustomMarkdownFiles(dir, q, matchedCards, out);
        }

        String custom = readCustomRuleBody();
        if (!custom.isBlank() && (q.contains("custom") || q.contains("自定义") || !matchedCards.isEmpty())) {
            out.append("【自定义经验规则】\n").append(custom).append("\n\n");
        }

        if (out.isEmpty()) {
            // Fall back to searching inside default cards or showing auto-profile
            for (String card : DEFAULT_CARDS) {
                String body = readCardText(card);
                if (!body.isBlank() && body.toLowerCase(Locale.ROOT).contains(q)) {
                    out.append(body.strip()).append("\n\n");
                }
            }
        }
        appendAiNotes(out, memory, q, 6);
        String guideBookHit = ModpackGuidebookBridge.searchAndRead(topic, out.isEmpty() ? 2200 : 1200);
        if (!guideBookHit.isBlank()) {
            out.append(guideBookHit).append("\n\n");
        }
        if (out.isEmpty()) {
            return "未在生存手册与模组指导书中发现 '" + topic + "' 精准匹配内容；可用 `lookup(\"guide\", \"\")` 查看目录与模组书列表，"
                    + "或配合 `quest(\"overview\")` / `lookup(\"modpack\", \"\")` 检索具体模组物品。";
        }
        return truncateClean(out.toString().strip());
    }

    /**
     * Generates at most 3 concise local experience cues (zero LLM cost) reminding the companion
     * to break vanilla-only habits when backpacks, gear upgrades, nearby loot, or unclaimed quests apply.
     */
    public static String buildContextualExperienceHint(ServerPlayer bot, String questBriefing) {
        return buildContextualExperienceHint(bot, questBriefing, null);
    }

    /**
     * Generates concise local experience &amp; modpack survival intuition cues (including nearby
     * unexplored containers / Tier-S modded blocks from {@code memory}).
     */
    public static String buildContextualExperienceHint(ServerPlayer bot, String questBriefing,
                                                       MemoryStore memory) {
        if (bot == null) return "";
        List<String> hints = new ArrayList<>(2);
        var inv = bot.getInventory();

        if (bot.level().dimension() == Level.NETHER
                && !bot.hasEffect(MobEffects.FIRE_RESISTANCE)
                && (bot.getHealth() < bot.getMaxHealth() * 0.85f || bot.isOnFire())) {
            hints.add("[下界安全] 下界无抗火注意避开岩浆/跌落，备方块与食物");
        } else if (bot.getHealth() <= 8.0f || bot.getFoodData().getFoodLevel() <= 8) {
            hints.add("[生存优先] 当前血量/饥饿偏低，先撤至安全处吃熟食回血");
        }

        boolean hasEquippedBackpack = false;
        try {
            for (ItemStack acc : ModpackPlayerBridge.equippedAccessoryStacks(bot)) {
                if (!acc.isEmpty() && ModpackPlayerBridge.isPortableStorage(acc)) {
                    hasEquippedBackpack = true;
                    break;
                }
            }
        } catch (Throwable err) {
            LOG.warn("[AMCP] experienceHint accessory scan error: {}", err.toString());
        }

        int carriedBackpacks = 0;
        ItemStack uninstalledUpgrade = ItemStack.EMPTY;
        ItemStack unequippedAccessory = ItemStack.EMPTY;
        int leather = inv.countItem(Items.LEATHER);
        int ironIngots = inv.countItem(Items.IRON_INGOT);
        int goldIngots = inv.countItem(Items.GOLD_INGOT);
        int diamonds = inv.countItem(Items.DIAMOND);
        int stringCount = inv.countItem(Items.STRING);

        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            if (ModpackPlayerBridge.isBackpackItem(st.getItem())) {
                carriedBackpacks++;
            } else if (uninstalledUpgrade.isEmpty() && ModpackPlayerBridge.isBackpackUpgradeItem(st)) {
                uninstalledUpgrade = st;
            } else if (unequippedAccessory.isEmpty()) {
                try {
                    String validSlots = ModpackPlayerBridge.validSlotNamesForStack(bot, st);
                    if (validSlots != null && !validSlots.isBlank()
                            && bot.getEquipmentSlotForItem(st).getType() != EquipmentSlot.Type.HUMANOID_ARMOR) {
                        unequippedAccessory = st;
                    }
                } catch (Throwable err) {
                    LOG.warn("[AMCP] experienceHint validSlot check error: {}", err.toString());
                }
            }
        }

        int freeSlots = InventoryPolicy.freeMainSlots(bot);
        int copperIngots = inv.countItem(Items.COPPER_INGOT);
        ModpackPlayerBridge.BackpackUpgradeAssessment bpState = ModpackPlayerBridge.assessBackpackUpgradeState(bot);
        if (hints.size() < 2) {
            if (freeSlots <= InventoryPolicy.PROACTIVE_STOW_FREE_SLOTS
                    && hasEquippedBackpack
                    && (bpState.totalSlots() <= 0 || bpState.usedSlots() < bpState.totalSlots())) {
                hints.add("[背包] 主包仅剩 " + freeSlots + " 空位，可用 `storage(\"backpack\", \"store\", \"surplus\", 0, \"\")` 腾位");
            } else if (!hasEquippedBackpack && carriedBackpacks == 0
                    && (leather >= 4 || ironIngots >= 4 || stringCount >= 4)) {
                hints.add("[经验] 已有材料且无背囊，调 `lookup(\"guide\", \"backpack\")` 做出随身背囊并 `gear(\"equip\", id, \"backpack\")` 穿戴");
            } else if (!hasEquippedBackpack && carriedBackpacks > 0) {
                hints.add("[经验] 主包内有背囊，可用 `gear(\"equip\", id, \"backpack\")` 背到背囊栏");
            } else if (bpState.hasBackpack() && bpState.lowTier()
                    && ((bpState.totalSlots() > 0 && bpState.usedSlots() * 4 >= bpState.totalSlots() * 3)
                    || copperIngots >= 4 || ironIngots >= 4 || goldIngots >= 4 || diamonds >= 4)) {
                hints.add("[经验] 当前背囊(" + bpState.equippedId() + ")可调 `lookup(\"recipe\", ...)` 升阶扩容");
            }
        }

        if (hints.size() < 2 && bpState.hasBackpack() && !uninstalledUpgrade.isEmpty()) {
            ResourceLocation upgId = BuiltInRegistries.ITEM.getKey(uninstalledUpgrade.getItem());
            hints.add("[经验] 主包有未安装背囊升级 `" + upgId + "`，可调 `storage(\"backpack\", \"install_upgrade\", \"" + upgId + "\", 0, \"\")`");
        }

        if (hints.size() < 2 && !unequippedAccessory.isEmpty()) {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(unequippedAccessory.getItem());
            hints.add("[经验] 配饰 `" + id + "` 未穿戴，可调 `gear(\"equip\", \"" + id + "\", \"accessory\")`");
        }

        if (hints.size() < 2) {
            if (questBriefing != null && (questBriefing.contains("待领奖励") || questBriefing.contains("阅读勾选"))) {
                hints.add("[经验] 任务书有可领取奖励，顺手调 `quest(\"act\", \"all\")` 领奖");
            } else if (memory != null) {
                String poiHint = ModpackSalienceEngine.summarizeNearbyPoiHint(bot, memory);
                if (!poiHint.isBlank()) {
                    hints.add(poiHint);
                }
            }
        }

        return String.join("\n", hints);
    }

    private static List<String> resolveMatchingCards(String q) {
        List<String> cards = new ArrayList<>();
        if (containsAny(q, "early", "01", "开局", "新手", "起手", "food", "食物", "waystone", "石碑")) {
            cards.add(EARLY_FILE);
        }
        if (containsAny(q, "backpack", "02", "bag", "storage", "pouch", "背包", "背囊", "箱子", "仓储", "存储", "终端", "inmis", "tom")) {
            cards.add(BACKPACK_FILE);
        }
        if (containsAny(q, "gear", "03", "tool", "weapon", "armor", "accessor", "curio", "装备", "工具", "武器", "护甲", "饰品", "配饰", "upgrade", "升级")) {
            cards.add(GEAR_FILE);
        }
        if (containsAny(q, "quest", "04", "progress", "dimension", "boss", "mine", "任务", "进度", "章节", "维度", "探索", "挖矿")) {
            cards.add(QUEST_FILE);
        }
        if (containsAny(q, "pack", "mod", "profile", "auto", "整合包", "模组", "速查")) {
            cards.add(AUTO_PROFILE_FILE);
        }
        return cards;
    }

    private static void appendCustomMarkdownFiles(Path dir, String q, List<String> alreadyIncluded, StringBuilder out) {
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".md"))
                    .sorted()
                    .forEach(p -> {
                        String name = p.getFileName().toString();
                        if (alreadyIncluded.contains(name)
                                || DEFAULT_CARDS.contains(name)
                                || AUTO_PROFILE_FILE.equals(name)
                                || CUSTOM_OVERRIDES_FILE.equals(name)) {
                            return;
                        }
                        try {
                            String content = Files.readString(p, StandardCharsets.UTF_8);
                            if (!content.isBlank()
                                    && (name.toLowerCase(Locale.ROOT).contains(q)
                                    || content.toLowerCase(Locale.ROOT).contains(q))) {
                                out.append(content.strip()).append("\n\n");
                            }
                        } catch (Exception err) {
                            LOG.warn("[AMCP] failed reading custom handbook card {}: {}", p, err.toString());
                        }
                    });
        } catch (Exception err) {
            LOG.warn("[AMCP] failed listing handbook dir {}: {}", dir, err.toString());
        }
    }

    private static void appendAiNotes(StringBuilder out, MemoryStore memory, String filter, int limit) {
        if (memory == null) return;
        try {
            Map<String, String> notes = memory.allAiNotes(limit);
            if (notes.isEmpty()) return;
            List<String> lines = new ArrayList<>();
            for (Map.Entry<String, String> e : notes.entrySet()) {
                if (filter != null && !filter.isBlank()) {
                    String kl = e.getKey().toLowerCase(Locale.ROOT);
                    String vl = e.getValue().toLowerCase(Locale.ROOT);
                    if (!kl.contains(filter) && !vl.contains(filter)) continue;
                }
                lines.add("- " + e.getKey() + ": " + e.getValue());
            }
            if (!lines.isEmpty()) {
                out.append("【本角色积累的整合包跨局笔记 (plan \"note\" 可扩充)】\n")
                        .append(String.join("\n", lines)).append("\n\n");
            }
        } catch (Exception err) {
            LOG.warn("[AMCP] readHandbook ai_notes error: {}", err.toString());
        }
    }

    private static String readCardText(String fileName) {
        Path dir = handbookDir;
        if (dir != null) {
            Path p = dir.resolve(fileName);
            if (Files.isRegularFile(p)) {
                try {
                    return Files.readString(p, StandardCharsets.UTF_8);
                } catch (Exception error) {
                    LOG.warn("[AMCP] read handbook file {} failed: {}", p, error.toString());
                }
            }
        }
        return DEFAULT_CARDS.contains(fileName) ? loadBundledCard(fileName) : "";
    }

    private static String readCustomRuleBody() {
        String raw = readCardText(CUSTOM_OVERRIDES_FILE);
        if (raw.isBlank()) return "";
        List<String> body = new ArrayList<>();
        for (String line : raw.split("\\R")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            body.add(trimmed);
        }
        return String.join("\n", body);
    }

    private static String loadBundledCard(String fileName) {
        try (InputStream in = SurvivalHandbook.class.getResourceAsStream("/amcp/handbook/" + fileName)) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (Exception error) {
            LOG.warn("[AMCP] could not read bundled handbook card {}: {}", fileName, error.toString());
        }
        return "";
    }

    private static void tryLazilyRefreshChapters(Path dir) {
        try {
            String chapters = ModpackQuestBridge.chapterNamesSummary();
            if (chapters != null && !chapters.isBlank()) {
                refreshAutoPackProfile(dir);
            }
        } catch (Throwable err) {
            LOG.warn("[AMCP] lazy chapter profile refresh failed: {}", err.toString());
        }
    }

    private static void refreshAutoPackProfile(Path dir) {
        String content = generateAutoPackProfile();
        try {
            Files.writeString(dir.resolve(AUTO_PROFILE_FILE), content, StandardCharsets.UTF_8);
        } catch (Exception error) {
            LOG.warn("[AMCP] write auto-pack-profile failed: {}", error.toString());
        }
    }

    private static String generateAutoPackProfile() {
        StringBuilder sb = new StringBuilder();
        sb.append("# 本整合包实用生态速查（启动自动探测生成）\n");

        Map<String, String> loadedMods = new LinkedHashMap<>();
        try {
            ModList modList = ModList.get();
            if (modList != null) {
                for (IModInfo info : modList.getMods()) {
                    loadedMods.put(info.getModId().toLowerCase(Locale.ROOT), info.getDisplayName());
                }
            }
        } catch (Throwable err) {
            LOG.warn("[AMCP] ModList scan skipped in handbook profile: {}", err.toString());
        }
        sb.append("<!-- amcp-pack-fingerprint: mods=").append(loadedMods.size()).append(" -->\n");

        Map<String, Integer> backpackPriorities = new LinkedHashMap<>();
        Set<String> storageItems = new LinkedHashSet<>();
        Set<String> utilityItems = new LinkedHashSet<>();
        Map<String, Integer> recipeNamespaces = new LinkedHashMap<>();
        try {
            for (ResourceLocation id : BuiltInRegistries.ITEM.keySet()) {
                String ns = id.getNamespace().toLowerCase(Locale.ROOT);
                String path = id.getPath().toLowerCase(Locale.ROOT);
                if ("minecraft".equals(ns)) continue;
                if (ModpackFilterRules.isProfileExcludedModOrPath(ns, path)) continue;
                Item item = BuiltInRegistries.ITEM.get(id);
                if (ModpackPlayerBridge.isBackpackItem(item)
                        || ModpackFilterRules.isLikelyBackpackItemId(ns, path)) {
                    backpackPriorities.put(id.toString(), ModpackFilterRules.backpackProfilePriority(ns, path));
                    continue;
                }
                if (storageItems.size() < 10 && STORAGE_MODS.contains(ns)
                        && (path.contains("terminal") || path.contains("connector")
                        || path.contains("chest") || path.contains("controller") || path.contains("drawer"))) {
                    storageItems.add(id.toString());
                    continue;
                }
                if (utilityItems.size() < 10 && ACCESSORY_TRAVEL_MODS.contains(ns)
                        && (path.contains("waystone") || path.contains("compass") || path.contains("paraglider")
                        || path.contains("charm") || path.contains("ring") || path.contains("totem"))) {
                    utilityItems.add(id.toString());
                }
            }
            for (ResourceLocation rtId : BuiltInRegistries.RECIPE_TYPE.keySet()) {
                String ns = rtId.getNamespace().toLowerCase(Locale.ROOT);
                if (!"minecraft".equals(ns)) {
                    recipeNamespaces.merge(ns, 1, Integer::sum);
                }
            }
        } catch (Throwable err) {
            LOG.warn("[AMCP] Item registry scan skipped in handbook profile: {}", err.toString());
        }

        List<Map.Entry<String, Integer>> sortedBackpacks = new ArrayList<>(backpackPriorities.entrySet());
        sortedBackpacks.sort(Comparator
                .comparingInt((Map.Entry<String, Integer> e) -> e.getValue())
                .thenComparing(Map.Entry::getKey));
        Set<String> backpacks = new LinkedHashSet<>();
        for (Map.Entry<String, Integer> entry : sortedBackpacks) {
            backpacks.add(entry.getKey());
            if (backpacks.size() >= 14) break;
        }

        if (!backpacks.isEmpty()) {
            sb.append("- **可制作/升级背囊 ID**: ").append(String.join(", ", backpacks))
                    .append("（原版另有 shulker_box/bundle；用 `lookup(\"recipe\", id)` 查升级线）\n");
        }
        String detectedStorageMods = summarizeMatchingMods(loadedMods, STORAGE_MODS);
        if (!detectedStorageMods.isEmpty() || !storageItems.isEmpty()) {
            sb.append("- **集中/扩容仓储**: ").append(detectedStorageMods);
            if (!storageItems.isEmpty()) {
                sb.append(" | 关键部件: ").append(String.join(", ", storageItems));
            }
            sb.append("\n");
        }
        String detectedUtilityMods = summarizeMatchingMods(loadedMods, ACCESSORY_TRAVEL_MODS);
        if (!detectedUtilityMods.isEmpty() || !utilityItems.isEmpty()) {
            sb.append("- **跑图传送与配饰系**: ").append(detectedUtilityMods);
            if (!utilityItems.isEmpty()) {
                sb.append(" | 常见好物: ").append(String.join(", ", utilityItems));
            }
            sb.append("\n");
        }
        String detectedFoodMods = summarizeMatchingMods(loadedMods, FOOD_MODS);
        if (!detectedFoodMods.isEmpty()) {
            sb.append("- **食物与烹饪增强**: ").append(detectedFoodMods).append("\n");
        }
        String detectedProgMods = summarizeMatchingMods(loadedMods, PROGRESSION_MODS);
        if (!detectedProgMods.isEmpty()) {
            sb.append("- **高阶装备/新维度扩展**: ").append(detectedProgMods)
                    .append("（`lookup(\"modpack\", \"模组ID\")` 可查全量物品）\n");
        }
        if (!recipeNamespaces.isEmpty()) {
            List<Map.Entry<String, Integer>> topRecipeMods = new ArrayList<>(recipeNamespaces.entrySet());
            topRecipeMods.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                    .thenComparing(Map.Entry::getKey));
            List<String> tags = new ArrayList<>(10);
            for (int i = 0; i < Math.min(10, topRecipeMods.size()); i++) {
                var e = topRecipeMods.get(i);
                tags.add(e.getKey() + "(" + e.getValue() + ")");
            }
            sb.append("- **主要模组加工配方系**: ").append(String.join(", ", tags))
                    .append("（用 `lookup(\"recipe\", id)` 查加工台，再用 `ui(\"batch\", ...)` 操作机器）\n");
        }
        try {
            ModpackSpiBootstrap.ensureInitialized();
            String spiCompact = io.github.amcp.spi.ModpackCapabilityRegistry.compactCapabilityLine();
            if (!spiCompact.isBlank()) {
                sb.append("- **").append(spiCompact).append("**\n");
            }
        } catch (Throwable err) {
            LOG.warn("[AMCP] SPI line skipped in handbook profile: {}", err.toString());
        }

        String chapters = "";
        try {
            chapters = ModpackQuestBridge.chapterNamesSummary();
        } catch (Throwable err) {
            LOG.warn("[AMCP] FTB chapter scan skipped in handbook profile: {}", err.toString());
        }
        if (!chapters.isBlank()) {
            packProfileHasChapters = true;
            sb.append("- **FTB 任务书主线章节**: ").append(chapters).append("\n");
        }
        if (loadedMods.isEmpty() && chapters.isBlank()) {
            sb.append("- 运行在轻量测试或未挂载 ModList 环境；可用 `quest(\"overview\", \"\")` 与 `lookup(\"modpack\", \"\")` 现场侦察当前包内容。\n");
        }
        return sb.toString();
    }

    private static String summarizeMatchingMods(Map<String, String> loadedMods, Set<String> targets) {
        List<String> matched = new ArrayList<>();
        for (String id : targets) {
            String display = loadedMods.get(id);
            if (display != null) {
                matched.add(display + "(" + id + ")");
            }
        }
        return String.join(", ", matched);
    }

    private static boolean containsAny(String q, String... keys) {
        for (String k : keys) {
            if (q.contains(k)) return true;
        }
        return false;
    }

    private static String truncateClean(String text) {
        if (text.length() <= MAX_READ_CHARS) return text;
        return text.substring(0, MAX_READ_CHARS - 20) + "\n...(手册已截断，请传更具体关键词)";
    }
}
