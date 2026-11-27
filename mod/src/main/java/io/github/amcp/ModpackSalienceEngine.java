package io.github.amcp;

import io.github.amcp.memory.MemoryStore;
import io.github.amcp.memory.PlaceMemory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.block.SpawnerBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Modpack-agnostic 3-tier salience classifier (Tier S / Tier A / Tier C),
 * DataComponents intrinsic value &amp; gear comparator, lazy JEI U-key reverse
 * recipe index, and token-efficient 32-block semantic census ({@link #surveyArea}).
 */
public final class ModpackSalienceEngine {

    public enum SalienceTier {
        TIER_S,
        TIER_A,
        TIER_C
    }

    private record UseEntry(Item resultItem, String resultId, String recipeLabel, int score, String note) {
    }

    private record BlockStats(String blockId, String tags, int count, BlockPos nearestPos, double nearestDistSq) {
    }

    private static final int MAX_REVERSE_ENTRIES_PER_ITEM = 20;
    private static final int MAX_INGREDIENT_VARIANTS = 24;

    private static final Map<RecipeManager, Map<Item, List<UseEntry>>> REVERSE_RECIPE_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile ReverseIndexBuildTask activeReverseBuild;

    private static final class ReverseIndexBuildTask {
        final RecipeManager mgr;
        final List<RecipeHolder<?>> recipes;
        int cursor;
        int warnCount;
        long totalCpuNanos;
        int ticksSpent;
        final Map<Item, Map<Item, UseEntry>> perInputBest = new HashMap<>();
        final Set<Item> seenInputs = new HashSet<>();

        ReverseIndexBuildTask(RecipeManager mgr) {
            this.mgr = mgr;
            this.recipes = new ArrayList<>(mgr.getRecipes());
        }
    }
    private static final Map<Item, Boolean> CUSTOM_USE_CACHE = new ConcurrentHashMap<>();
    private static final Map<Block, SalienceTier> STATIC_BLOCK_TIER_CACHE = new ConcurrentHashMap<>();

    private ModpackSalienceEngine() {
    }

    private static SalienceTier cachedStaticTier(BlockState state) {
        if (state == null || state.isAir()) return SalienceTier.TIER_C;
        Block b = state.getBlock();
        if (b instanceof CropBlock || b instanceof SweetBerryBushBlock || b instanceof BushBlock) {
            return classifyBlock(null, null, state, null);
        }
        return STATIC_BLOCK_TIER_CACHE.computeIfAbsent(b,
                block -> classifyBlock(null, null, state, null));
    }

    /** Classifies any block using vanilla + NeoForge contracts without hardcoding mod names. */
    public static SalienceTier classifyBlock(ServerLevel level, BlockPos pos, BlockState state, BlockEntity be) {
        if (state == null || state.isAir()) return SalienceTier.TIER_C;
        Block block = state.getBlock();

        if (be != null) {
            if (isAmbientDecorativeBlockEntity(be)) return SalienceTier.TIER_C;
            ResourceLocation blockKey = BuiltInRegistries.BLOCK.getKey(block);
            if ((level != null && pos != null && AmcpContainer.isStorageContainer(level, pos))
                    || ModpackPlayerBridge.isPlayerGraveBlock(block)
                    || be instanceof MenuProvider
                    || be instanceof Container
                    || (level != null && pos != null && hasFunctionalCapability(level, pos, state, be))
                    || (level != null && pos != null && ModpackRegistryAdapter.workstationShortName(level, pos, state) != null)
                    || ModpackFilterRules.isInteractiveBlockPath(blockKey.getNamespace(), blockKey.getPath())) {
                return SalienceTier.TIER_S;
            }
        }

        if (block instanceof BedBlock
                || block instanceof SpawnerBlock
                || block instanceof Portal
                || block == Blocks.ENCHANTING_TABLE
                || block == Blocks.NETHER_PORTAL
                || block == Blocks.END_PORTAL
                || block == Blocks.END_PORTAL_FRAME
                || ModpackPlayerBridge.isPlayerGraveBlock(block)) {
            return SalienceTier.TIER_S;
        }
        ResourceLocation blockKey = BuiltInRegistries.BLOCK.getKey(block);
        if (ModpackFilterRules.isInteractiveBlockPath(blockKey.getNamespace(), blockKey.getPath())) {
            return SalienceTier.TIER_S;
        }
        if (level != null && pos != null && state.getEnchantPowerBonus(level, pos) > 0.0f) {
            return SalienceTier.TIER_S;
        }
        if (block == Blocks.BOOKSHELF) {
            return SalienceTier.TIER_S;
        }

        if (ModpackRegistryAdapter.isOreBlock(state)
                || ModpackRegistryAdapter.isLogBlock(state)
                || block == Blocks.COBWEB
                || isMatureCrop(state)) {
            return SalienceTier.TIER_A;
        }
        return SalienceTier.TIER_C;
    }

    private static boolean hasFunctionalCapability(ServerLevel level, BlockPos pos, BlockState state, BlockEntity be) {
        return level.getCapability(Capabilities.ItemHandler.BLOCK, pos, state, be, null) != null
                || level.getCapability(Capabilities.FluidHandler.BLOCK, pos, state, be, null) != null
                || level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, state, be, null) != null;
    }

    private static boolean isAmbientDecorativeBlockEntity(BlockEntity be) {
        return be instanceof SignBlockEntity
                || be instanceof BannerBlockEntity
                || be instanceof SkullBlockEntity
                || be instanceof BellBlockEntity;
    }

    private static boolean isMatureCrop(BlockState state) {
        Block b = state.getBlock();
        if (b instanceof CropBlock crop) return crop.isMaxAge(state);
        if (b instanceof SweetBerryBushBlock) return state.getValue(SweetBerryBushBlock.AGE) >= 2;
        return b == Blocks.MELON || b instanceof net.minecraft.world.level.block.PumpkinBlock;
    }

    /** Evaluates an item's intrinsic modpack/gear/curio/magic value compared to {@code bot}'s equipped gear. */
    public static String describeItemValueTag(ServerPlayer bot, ItemStack stack) {
        if (stack == null || stack.isEmpty() || stack.getItem() == Items.AIR) return "";
        Item item = stack.getItem();
        List<String> tags = new ArrayList<>();

        if (ModpackPlayerBridge.isPortableStorage(stack)) {
            tags.add("随身扩容容器");
        }
        if (bot != null) {
            String curioSlots = ModpackPlayerBridge.validSlotNamesForStack(bot, stack);
            if (!curioSlots.isBlank()) {
                tags.add("饰品:" + curioSlots);
            }
        }

        double weaponDmg = mainhandAttackDamage(stack);
        if (weaponDmg > 1.5) {
            double equippedDmg = bot == null ? 0.0 : bestCarriedWeaponDamage(bot);
            if (weaponDmg > equippedDmg + 0.5) {
                tags.add(String.format(Locale.ROOT, "上位武器:攻%.1f>当前%.1f", weaponDmg, equippedDmg));
            }
        }

        EquipmentSlot armorSlot = armorSlotOf(item);
        if (armorSlot != null) {
            double newArmor = slotArmorScore(stack, armorSlot);
            double curArmor = bot == null ? 0.0 : slotArmorScore(bot.getItemBySlot(armorSlot), armorSlot);
            if (newArmor > curArmor + 0.25) {
                tags.add(String.format(Locale.ROOT, "上位护甲(%s):甲%.0f>当前%.0f",
                        armorSlot.getName(), newArmor, curArmor));
            }
        }

        Tool tool = stack.get(DataComponents.TOOL);
        if (tool != null) {
            float pickSpeed = tool.getMiningSpeed(Blocks.STONE.defaultBlockState());
            float axeSpeed = tool.getMiningSpeed(Blocks.OAK_LOG.defaultBlockState());
            float bestSpeed = Math.max(pickSpeed, axeSpeed);
            if (bestSpeed >= 8.0f) {
                tags.add(String.format(Locale.ROOT, "高效工具:速度%.0f", bestSpeed));
            }
        }

        IEnergyStorage energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (energy != null) {
            tags.add("充能装备");
        }
        appendEnchantmentTag(stack, DataComponents.ENCHANTMENTS, "附魔", tags);
        appendEnchantmentTag(stack, DataComponents.STORED_ENCHANTMENTS, "附魔书", tags);
        appendNestedContentsTag(stack, tags);
        appendModdedComponentTags(stack, tags);

        Rarity rarity = stack.get(DataComponents.RARITY);
        if (rarity != null && rarity != Rarity.COMMON) {
            tags.add("稀有:" + rarity.name().toLowerCase(Locale.ROOT));
        }

        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        String ns = key.getNamespace().toLowerCase(Locale.ROOT);
        String path = key.getPath().toLowerCase(Locale.ROOT);
        boolean specialKeyword = path.contains("wand") || path.contains("staff")
                || path.contains("spell") || path.contains("scroll") || path.contains("tome")
                || path.contains("guide") || path.contains("manual") || path.contains("lexicon")
                || path.contains("relic") || path.contains("artifact") || path.contains("totem")
                || path.contains("charm") || path.contains("waystone") || path.contains("template")
                || path.contains("upgrade") || path.contains("catalyst") || path.contains("pearl")
                || path.contains("gem") || path.contains("jewel") || path.contains("crystal")
                || path.contains("ring") || path.contains("amulet") || path.contains("necklace")
                || path.contains("bracelet") || path.contains("anklet") || path.contains("talisman")
                || path.contains("rune") || path.contains("orb") || path.contains("sigil");
        if (tags.isEmpty() && !"minecraft".equals(ns) && !(item instanceof BlockItem)) {
            if (specialKeyword || hasCustomRightClickUse(item)) {
                tags.add("特殊道具");
            }
        } else if (tags.isEmpty() && specialKeyword) {
            tags.add("特殊道具");
        }

        if (tags.isEmpty()) return "";
        return "[" + String.join("|", tags.subList(0, Math.min(4, tags.size()))) + "]";
    }

    private static void appendEnchantmentTag(ItemStack stack, DataComponentType<ItemEnchantments> compType,
                                             String prefix, List<String> tags) {
        ItemEnchantments enchants = stack.get(compType);
        if (enchants == null || enchants.isEmpty()) return;
        List<String> names = new ArrayList<>();
        for (var entry : enchants.entrySet()) {
            String path = entry.getKey().unwrapKey()
                    .map(k -> k.location().getPath())
                    .orElse("enchant");
            names.add(path + (entry.getIntValue() > 1 ? " " + entry.getIntValue() : ""));
            if (names.size() >= 2) break;
        }
        if (!names.isEmpty()) {
            tags.add(prefix + ":" + String.join("+", names));
        }
    }

    private static void appendNestedContentsTag(ItemStack stack, List<String> tags) {
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            List<String> inside = new ArrayList<>();
            for (int i = 0; i < container.getSlots(); i++) {
                ItemStack inner = container.getStackInSlot(i);
                if (!inner.isEmpty()) {
                    String path = BuiltInRegistries.ITEM.getKey(inner.getItem()).getPath();
                    inside.add(path + "x" + inner.getCount());
                    if (inside.size() >= 3) break;
                }
            }
            if (!inside.isEmpty()) {
                tags.add("内含物:" + String.join("+", inside));
                return;
            }
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            List<String> inside = new ArrayList<>();
            for (ItemStack inner : bundle.items()) {
                if (!inner.isEmpty()) {
                    String path = BuiltInRegistries.ITEM.getKey(inner.getItem()).getPath();
                    inside.add(path + "x" + inner.getCount());
                    if (inside.size() >= 3) break;
                }
            }
            if (!inside.isEmpty()) {
                tags.add("内含物:" + String.join("+", inside));
            }
        }
    }

    private static void appendModdedComponentTags(ItemStack stack, List<String> tags) {
        String gemDetail = null;
        boolean sawAffixes = false;
        boolean sawRelic = false;
        String rarityVal = null;
        int sockets = 0;

        for (TypedDataComponent<?> entry : stack.getComponents()) {
            ResourceLocation key = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(entry.type());
            if (key == null || "minecraft".equals(key.getNamespace())) continue;
            String ns = key.getNamespace().toLowerCase(Locale.ROOT);
            String path = key.getPath().toLowerCase(Locale.ROOT);
            Object val = entry.value();
            String valStr = val == null ? "" : String.valueOf(val);

            if ("rarity".equals(path) && !valStr.isBlank()) {
                String clean = stripComponentHolderPrefix(valStr);
                if (!"common".equalsIgnoreCase(clean)) {
                    rarityVal = clean;
                }
            } else if ("sockets".equals(path) && val instanceof Number num && num.intValue() > 0) {
                sockets = num.intValue();
            } else if ("affixes".equals(path) && !valStr.isBlank() && !"{}".equals(valStr) && !valStr.contains("size=0")) {
                sawAffixes = true;
            } else if ("gem".equals(path) || "purity".equals(path)) {
                String clean = stripComponentHolderPrefix(valStr);
                if (!clean.isBlank()) {
                    gemDetail = gemDetail == null ? clean : gemDetail + "/" + clean;
                }
            } else if ("relics".equals(ns) || "artifacts".equals(ns) || path.contains("relic") || path.contains("artifact")) {
                sawRelic = true;
            }
        }

        if (rarityVal != null) tags.add("品质:" + rarityVal);
        if (gemDetail != null) tags.add("宝石:" + gemDetail);
        if (sockets > 0) tags.add("宝石孔:" + sockets);
        if (sawAffixes) tags.add("词条属性");
        if (sawRelic) tags.add("遗物/古物");
    }

    private static String stripComponentHolderPrefix(String raw) {
        if (raw == null) return "";
        int colon = raw.lastIndexOf(':');
        String s = colon >= 0 ? raw.substring(colon + 1) : raw;
        s = s.replace("}", "").replace("]", "").replace("=", ":").strip();
        int slash = s.indexOf('/');
        return slash >= 0 ? s.substring(0, slash) : s;
    }

    /** Formats concise value annotations for real container ItemStacks, preserving affixes/enchants/nested loot. */
    public static String annotateContainerStacks(ServerPlayer bot, List<ItemStack> stacks) {
        if (bot == null || stacks == null || stacks.isEmpty()) return "";
        List<String> highlights = new ArrayList<>();
        Set<String> seenLabels = new LinkedHashSet<>();
        RecipeManager mgr = bot.level() != null ? bot.level().getRecipeManager() : null;
        RegistryAccess access = bot.level() != null ? bot.level().registryAccess() : null;
        for (ItemStack st : stacks) {
            if (st == null || st.isEmpty()) continue;
            if (highlights.size() >= 10) break;
            ResourceLocation rl = BuiltInRegistries.ITEM.getKey(st.getItem());
            String tag = describeItemValueTag(bot, st);
            if (tag.isEmpty() && !"minecraft".equals(rl.getNamespace()) && mgr != null && access != null) {
                String topUse = topUseBrief(mgr, access, st.getItem());
                if (!topUse.isEmpty()) {
                    tag = "[用途:" + topUse + "]";
                }
            }
            if (tag.isEmpty()) continue;
            String hover = st.getHoverName().getString();
            String baseName = st.getItem().getDescription().getString();
            String display = (!hover.isBlank() && !hover.equals(baseName))
                    ? rl.getPath() + "(" + hover + ")" + tag
                    : rl.getPath() + tag;
            if (seenLabels.add(display)) {
                highlights.add(display);
            }
        }
        return highlights.isEmpty() ? "" : "\n- 重点/特殊物品详情: " + String.join(", ", highlights);
    }

    /** Formats concise value annotations for items discovered inside a container summary. */
    public static String annotateContainerSummary(ServerPlayer bot, Map<String, Integer> summary) {
        if (bot == null || summary == null || summary.isEmpty()) return "";
        List<ItemStack> fallbackStacks = new ArrayList<>(summary.size());
        for (String itemId : summary.keySet()) {
            ResourceLocation rl = ResourceLocation.tryParse(itemId);
            if (rl == null) continue;
            Item item = BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
            if (item != null && item != Items.AIR) {
                fallbackStacks.add(new ItemStack(item));
            }
        }
        return annotateContainerStacks(bot, fallbackStacks);
    }

    /** Summarizes high-value inventory upgrades/special items the AI might otherwise overlook. */
    public static String summarizeInventoryOpportunities(ServerPlayer bot) {
        if (bot == null) return "";
        List<String> items = new ArrayList<>();
        Set<String> seenEntries = new LinkedHashSet<>();
        for (int i = 0; i < bot.getInventory().items.size(); i++) {
            ItemStack st = bot.getInventory().items.get(i);
            if (st.isEmpty()) continue;
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(st.getItem());
            String tag = describeItemValueTag(bot, st);
            if (!tag.isEmpty() && (tag.contains("上位") || tag.contains("饰品:")
                    || tag.contains("扩容容器") || tag.contains("稀有:") || tag.contains("特殊")
                    || tag.contains("品质:") || tag.contains("词条") || tag.contains("宝石")
                    || tag.contains("附魔") || tag.contains("内含物") || tag.contains("遗物"))) {
                String entry = id + tag;
                if (seenEntries.add(entry)) {
                    items.add(entry);
                    if (items.size() >= 6) break;
                }
            }
        }
        return items.isEmpty() ? "" : String.join(", ", items);
    }

    /** Summarizes nearby unexplored loot containers and Tier-S modded blocks within 32 blocks from memory. */
    public static String summarizeNearbyPoiHint(ServerPlayer bot, MemoryStore memory) {
        if (bot == null || memory == null || !(bot.level() instanceof ServerLevel sl)) return "";
        String dim = sl.dimension().location().toString();
        BlockPos botPos = bot.blockPosition();
        int unexploredChests = 0;
        PlaceMemory nearestChest = null;
        double nearestChestDistSq = Double.MAX_VALUE;
        int modBlocks = 0;
        PlaceMemory nearestModBlock = null;
        double nearestModDistSq = Double.MAX_VALUE;
        for (PlaceMemory p : memory.places()) {
            if (p == null || !dim.equals(p.dimension()) || p.kind() == null) continue;
            BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
            double distSq = pos.distSqr(botPos);
            if (distSq > 32.0 * 32.0) continue;
            if ("poi:unexplored_chest".equals(p.kind())) {
                unexploredChests++;
                if (distSq < nearestChestDistSq) {
                    nearestChestDistSq = distSq;
                    nearestChest = p;
                }
            } else if ("poi:modpack_block".equals(p.kind())) {
                modBlocks++;
                if (distSq < nearestModDistSq) {
                    nearestModDistSq = distSq;
                    nearestModBlock = p;
                }
            }
        }
        if (unexploredChests == 0 && modBlocks == 0) return "";
        StringBuilder poiHint = new StringBuilder("[整合包生存直觉] 32格内发现 ");
        if (unexploredChests > 0 && nearestChest != null) {
            poiHint.append(unexploredChests).append(" 个未探索战利品容器(最近 ")
                    .append(nearestChest.name()).append(')');
        }
        if (unexploredChests > 0 && modBlocks > 0) {
            poiHint.append(" 与 ");
        }
        if (modBlocks > 0 && nearestModBlock != null) {
            poiHint.append(modBlocks).append(" 个关键模组/特殊方块(最近 ")
                    .append(nearestModBlock.name()).append(')');
        }
        poiHint.append("，建议走近用 `readContainer` / `interactAt` 或调 `surveyArea(32)` 摸清机遇。");
        return poiHint.toString();
    }

    /** JEI U-key reverse lookup: what high-value items or machines {@code target} can craft into. */
    public static String formatItemUses(ServerPlayer bot, RecipeManager mgr, RegistryAccess access,
                                        Item target, int maxEntries) {
        if (mgr == null || access == null || target == null || target == Items.AIR) return "";
        Map<Item, List<UseEntry>> index = reverseIndexFor(mgr, access);
        List<UseEntry> uses = index.get(target);
        if (uses == null || uses.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("【用途(JEI U键): 可用于 ").append(uses.size()).append(" 项典型合成/加工（高价值优先）】\n");
        int shown = 0;
        int cap = Math.max(1, Math.min(maxEntries, 12));
        for (UseEntry u : uses) {
            if (shown++ >= cap) break;
            String liveTag = bot == null ? u.note() : describeItemValueTag(bot, new ItemStack(u.resultItem()));
            String note = !liveTag.isEmpty() ? liveTag : u.note();
            sb.append("  -> ").append(u.resultId())
                    .append(" [").append(u.recipeLabel()).append("]")
                    .append(note.isEmpty() ? "" : " " + note)
                    .append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** Returns one short target name this item feeds into (e.g. for ores or materials). */
    public static String topUseBrief(RecipeManager mgr, RegistryAccess access, Item item) {
        if (mgr == null || access == null || item == null || item == Items.AIR) return "";
        List<UseEntry> uses = reverseIndexFor(mgr, access).get(item);
        if (uses == null || uses.isEmpty()) return "";
        ResourceLocation first = BuiltInRegistries.ITEM.getKey(uses.get(0).resultItem());
        return first.getPath();
    }

    /**
     * On-demand 32-block semantic census grouped into Tier S (important blocks/chests/machines),
     * Tier A (logs/ores/crops), entities/valuable drops, and 1-line collapsed Tier C decor/terrain.
     */
    public static String surveyArea(ServerPlayer bot, MemoryStore memory, int radius) {
        if (bot == null || !(bot.level() instanceof ServerLevel level)) {
            return "身体还没准备好";
        }
        int r = radius <= 0 ? 24 : Math.max(8, Math.min(radius, 32));
        int vRad = 12;
        BlockPos origin = bot.blockPosition();
        int minX = origin.getX() - r;
        int maxX = origin.getX() + r;
        int minY = Math.max(level.getMinBuildHeight(), origin.getY() - vRad);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, origin.getY() + vRad);
        int minZ = origin.getZ() - r;
        int maxZ = origin.getZ() + r;

        Map<String, MutableGroup> tierS = new LinkedHashMap<>();
        Map<String, MutableGroup> logGroups = new LinkedHashMap<>();
        Map<String, MutableGroup> oreGroups = new LinkedHashMap<>();
        int cropCount = 0;
        BlockPos nearestCrop = null;
        double nearestCropDist = Double.MAX_VALUE;
        int tierCTotal = 0;
        Set<String> tierCSamples = new LinkedHashSet<>();
        Set<Block> seenTierCBlocks = new HashSet<>();
        Set<BlockPos> scannedBePositions = new HashSet<>();

        int minSec = level.getMinSection();
        int cMinX = minX >> 4;
        int cMaxX = maxX >> 4;
        int cMinZ = minZ >> 4;
        int cMaxZ = maxZ >> 4;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;

                // 1. Inspect every BlockEntity in range with full positional & capability accuracy
                for (var beEntry : chunk.getBlockEntities().entrySet()) {
                    BlockPos pos = beEntry.getKey();
                    if (pos.getX() < minX || pos.getX() > maxX
                            || pos.getZ() < minZ || pos.getZ() > maxZ
                            || pos.getY() < minY || pos.getY() > maxY) {
                        continue;
                    }
                    BlockEntity be = beEntry.getValue();
                    BlockState state = chunk.getBlockState(pos);
                    if (state.isAir()) continue;
                    SalienceTier tier = classifyBlock(level, pos, state, be);
                    if (tier == SalienceTier.TIER_S) {
                        scannedBePositions.add(pos.immutable());
                        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                        String tag = describeTierSBlockTags(bot, level, pos, state, be, memory);
                        tierS.computeIfAbsent(id, k -> new MutableGroup(id))
                                .add(pos, origin.distSqr(pos), tag);
                    }
                }

                // 2. Scan sections in palette/block form (palette-pruned fast path for Tier-C-only sections)
                LevelChunkSection[] sections = chunk.getSections();
                int baseX = chunk.getPos().getMinBlockX();
                int baseZ = chunk.getPos().getMinBlockZ();
                int lxStart = Math.max(0, minX - baseX);
                int lxEnd = Math.min(15, maxX - baseX);
                int lzStart = Math.max(0, minZ - baseZ);
                int lzEnd = Math.min(15, maxZ - baseZ);
                if (lxStart > lxEnd || lzStart > lzEnd) continue;

                for (int si = 0; si < sections.length; si++) {
                    int secBottomY = (minSec + si) << 4;
                    int secTopY = secBottomY + 15;
                    if (secTopY < minY || secBottomY > maxY) continue;
                    LevelChunkSection sec = sections[si];
                    if (sec == null || sec.hasOnlyAir()) continue;

                    int lyStart = Math.max(0, minY - secBottomY);
                    int lyEnd = Math.min(15, maxY - secBottomY);
                    boolean hasInteresting = sec.maybeHas(s -> !s.isAir()
                            && (s.hasBlockEntity() || cachedStaticTier(s) != SalienceTier.TIER_C));
                    if (!hasInteresting) {
                        int nonEmptySpan = (lyEnd - lyStart + 1) * (lzEnd - lzStart + 1) * (lxEnd - lxStart + 1);
                        tierCTotal += nonEmptySpan;
                        if (tierCSamples.size() < 6) {
                            sampleSectionTierC(sec, lyStart, lyEnd, lzStart, lzEnd, lxStart, lxEnd,
                                    seenTierCBlocks, tierCSamples);
                        }
                        continue;
                    }

                    for (int ly = lyStart; ly <= lyEnd; ly++) {
                        int wy = secBottomY + ly;
                        for (int lz = lzStart; lz <= lzEnd; lz++) {
                            int wz = baseZ + lz;
                            for (int lx = lxStart; lx <= lxEnd; lx++) {
                                int wx = baseX + lx;
                                BlockState state = sec.getBlockState(lx, ly, lz);
                                if (state.isAir()) continue;
                                if (state.hasBlockEntity()) {
                                    cursor.set(wx, wy, wz);
                                    if (scannedBePositions.contains(cursor)) continue;
                                }
                                Block b = state.getBlock();
                                SalienceTier tier = cachedStaticTier(state);
                                if (tier == SalienceTier.TIER_C) {
                                    tierCTotal++;
                                    recordTierCSample(b, seenTierCBlocks, tierCSamples);
                                    continue;
                                }

                                cursor.set(wx, wy, wz);
                                double distSq = origin.distSqr(cursor);
                                if (tier == SalienceTier.TIER_S) {
                                    String id = BuiltInRegistries.BLOCK.getKey(b).toString();
                                    String tag = state.getEnchantPowerBonus(level, cursor) > 0.0f ? "附魔加成" : "";
                                    tierS.computeIfAbsent(id, k -> new MutableGroup(id))
                                            .add(cursor.immutable(), distSq, tag);
                                } else if (ModpackRegistryAdapter.isLogBlock(state)) {
                                    String id = BuiltInRegistries.BLOCK.getKey(b).toString();
                                    logGroups.computeIfAbsent(id, k -> new MutableGroup(id))
                                            .add(cursor.immutable(), distSq, "");
                                } else if (ModpackRegistryAdapter.isOreBlock(state)) {
                                    String id = BuiltInRegistries.BLOCK.getKey(b).toString();
                                    oreGroups.computeIfAbsent(id, k -> new MutableGroup(id))
                                            .add(cursor.immutable(), distSq, "");
                                } else if (isMatureCrop(state)) {
                                    cropCount++;
                                    if (distSq < nearestCropDist) {
                                        nearestCropDist = distSq;
                                        nearestCrop = cursor.immutable();
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Entity & valuable item drop census
        Map<String, MutableGroup> mobCounts = new LinkedHashMap<>();
        Map<String, MutableGroup> dropCounts = new LinkedHashMap<>();
        for (Entity e : level.getEntities(bot, bot.getBoundingBox().inflate(r), Entity::isAlive)) {
            double dSq = e.distanceToSqr(bot);
            if (e instanceof ItemEntity drop && !drop.getItem().isEmpty()) {
                ItemStack st = drop.getItem();
                String itemId = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
                String tag = describeItemValueTag(bot, st);
                MutableGroup g = dropCounts.computeIfAbsent(itemId, k -> new MutableGroup(itemId));
                g.addCount(st.getCount(), drop.blockPosition(), dSq, tag);
            } else if (e instanceof LivingEntity && !(e instanceof Player)) {
                String entId = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
                String role = (e instanceof Mob mob && mob.getType().getCategory() == MobCategory.MONSTER)
                        ? "敌对" : (e instanceof Animal ? "动物" : (e instanceof Villager ? "村民" : ""));
                mobCounts.computeIfAbsent(entId, k -> new MutableGroup(entId))
                        .add(e.blockPosition(), dSq, role);
            }
        }

        // 4. Format structured output
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "【全量语义普查 r=%d (Y=%d..%d)】当前=(%d,%d,%d)%n",
                r, minY, maxY, origin.getX(), origin.getY(), origin.getZ()));

        if (tierS.isEmpty()) {
            sb.append("- Tier S 重点方块(容器/祭坛/书架/机器/石碑): 0\n");
        } else {
            sb.append("- Tier S 重点方块(").append(tierS.size()).append("类):\n");
            tierS.values().stream()
                    .sorted(Comparator.comparingDouble(g -> g.nearestDistSq))
                    .limit(12)
                    .forEach(g -> sb.append("  * ").append(g.id).append(" x").append(g.count)
                            .append(g.tag.isEmpty() ? "" : " [" + g.tag + "]")
                            .append(" 最近@").append(g.nearestPos.getX()).append(',').append(g.nearestPos.getY())
                            .append(',').append(g.nearestPos.getZ())
                            .append(String.format(Locale.ROOT, "(d=%.1f)%n", Math.sqrt(g.nearestDistSq))));
        }

        int totalLogs = logGroups.values().stream().mapToInt(g -> g.count).sum();
        if (totalLogs > 0) {
            sb.append("- Tier A 树木(#minecraft:logs 共").append(totalLogs).append("格): ");
            logGroups.values().stream()
                    .sorted(Comparator.comparingDouble(g -> g.nearestDistSq))
                    .limit(5)
                    .forEach(g -> sb.append(g.id).append('*').append(g.count)
                            .append('@').append(g.nearestPos.toShortString()).append(' '));
            sb.append('\n');
        } else {
            sb.append("- Tier A 树木: 0\n");
        }

        int totalOres = oreGroups.values().stream().mapToInt(g -> g.count).sum();
        if (totalOres > 0) {
            sb.append("- Tier A 矿石(#c:ores 共").append(totalOres).append("格): ");
            oreGroups.values().stream()
                    .sorted(Comparator.comparingDouble(g -> g.nearestDistSq))
                    .limit(8)
                    .forEach(g -> sb.append(g.id).append('*').append(g.count)
                            .append('@').append(g.nearestPos.toShortString()).append(' '));
            sb.append('\n');
        } else {
            sb.append("- Tier A 矿石: 0\n");
        }

        if (cropCount > 0 && nearestCrop != null) {
            sb.append("- 成熟农作物/果丛: ").append(cropCount).append(" 格 (最近@")
                    .append(nearestCrop.toShortString()).append(")\n");
        }

        if (!mobCounts.isEmpty()) {
            sb.append("- 生物(").append(mobCounts.size()).append("种): ");
            mobCounts.values().stream()
                    .sorted(Comparator.comparingDouble(g -> g.nearestDistSq))
                    .limit(8)
                    .forEach(g -> sb.append(g.id).append('*').append(g.count)
                            .append(g.tag.isEmpty() ? "" : "(" + g.tag + ")").append(' '));
            sb.append('\n');
        }

        if (!dropCounts.isEmpty()) {
            sb.append("- 地面掉落物: ");
            dropCounts.values().stream()
                    .sorted((a, b) -> Boolean.compare(b.tag.isEmpty(), a.tag.isEmpty()))
                    .limit(8)
                    .forEach(g -> sb.append(g.id).append('*').append(g.count)
                            .append(g.tag.isEmpty() ? "" : g.tag)
                            .append('@').append(g.nearestPos.toShortString()).append(' '));
            sb.append('\n');
        }

        sb.append("- Tier C 背景地形/装饰: 已折叠 ").append(tierCSamples.size())
                .append("+ 种普通地形与装饰方块（共 ").append(tierCTotal).append(" 格）\n");
        sb.append("提示：对陌生 Tier S 方块调 `inspect(\"block\", \"x y z\")` 或 `inspect(\"container\", \"x y z\")` 查详情，对陌生矿石/物品调 `lookup(\"recipe\", id)` 同时看合成表(R)与用途(U)。");
        return sb.toString().stripTrailing();
    }

    private static String describeTierSBlockTags(ServerPlayer bot, ServerLevel level, BlockPos pos, BlockState state,
                                                 BlockEntity be, MemoryStore memory) {
        List<String> tags = new ArrayList<>();
        if (AmcpContainer.isStorageContainer(level, pos)) {
            boolean inMemory = memory != null && memory.containers().stream()
                    .anyMatch(c -> c.x() == pos.getX() && c.y() == pos.getY() && c.z() == pos.getZ());
            if (AmcpContainer.isUnopenedLootContainer(level, pos, bot) && !inMemory) {
                tags.add("未开启箱子!");
            } else {
                tags.add("存储容器");
            }
        } else if (be instanceof MenuProvider || be instanceof Container) {
            tags.add("GUI/功能方块");
        }
        if (level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, state, be, null) != null) {
            tags.add("能量");
        }
        if (level.getCapability(Capabilities.FluidHandler.BLOCK, pos, state, be, null) != null) {
            tags.add("流体");
        }
        if (state.getEnchantPowerBonus(level, pos) > 0.0f) {
            tags.add("附魔加成");
        }
        return String.join(",", tags);
    }

    private static void sampleSectionTierC(LevelChunkSection sec,
                                           int lyStart, int lyEnd,
                                           int lzStart, int lzEnd,
                                           int lxStart, int lxEnd,
                                           Set<Block> seenTierCBlocks,
                                           Set<String> tierCSamples) {
        for (int ly = lyStart; ly <= lyEnd; ly += 4) {
            for (int lz = lzStart; lz <= lzEnd; lz += 4) {
                for (int lx = lxStart; lx <= lxEnd; lx += 4) {
                    BlockState st = sec.getBlockState(lx, ly, lz);
                    if (!st.isAir()) {
                        recordTierCSample(st.getBlock(), seenTierCBlocks, tierCSamples);
                    }
                }
            }
        }
    }

    private static void recordTierCSample(Block b, Set<Block> seenTierCBlocks, Set<String> tierCSamples) {
        if (!seenTierCBlocks.add(b) || tierCSamples.size() >= 12) {
            return;
        }
        ResourceLocation rl = BuiltInRegistries.BLOCK.getKey(b);
        if (tierCSamples.size() < 6) {
            tierCSamples.add(rl.toString());
        } else {
            tierCSamples.add(rl.getNamespace() + ":*");
        }
    }

    public static void warmReverseIndex(RecipeManager mgr, RegistryAccess access) {
        if (mgr != null && access != null) {
            reverseIndexFor(mgr, access);
        }
    }

    /**
     * Incremental time-sliced builder for the reverse JEI-U recipe index so large modpacks
     * warm without blocking any single server tick.
     */
    public static boolean stepReverseWarmup(RecipeManager mgr, RegistryAccess access, long budgetNanos) {
        if (mgr == null || access == null) return true;
        synchronized (REVERSE_RECIPE_CACHE) {
            if (REVERSE_RECIPE_CACHE.containsKey(mgr)) {
                return true;
            }
            ReverseIndexBuildTask task = activeReverseBuild;
            if (task == null || task.mgr != mgr) {
                task = new ReverseIndexBuildTask(mgr);
                activeReverseBuild = task;
            }
            long start = System.nanoTime();
            long deadline = budgetNanos <= 0 || budgetNanos == Long.MAX_VALUE
                    ? Long.MAX_VALUE : start + budgetNanos;
            task.ticksSpent++;

            while (task.cursor < task.recipes.size()) {
                int batchEnd = Math.min(task.recipes.size(), task.cursor + 64);
                for (; task.cursor < batchEnd; task.cursor++) {
                    indexSingleReverseRecipe(task, task.recipes.get(task.cursor), access);
                }
                if (System.nanoTime() >= deadline) {
                    task.totalCpuNanos += System.nanoTime() - start;
                    return false;
                }
            }

            task.totalCpuNanos += System.nanoTime() - start;
            Map<Item, List<UseEntry>> built = new HashMap<>(task.perInputBest.size());
            for (var e : task.perInputBest.entrySet()) {
                List<UseEntry> sorted = new ArrayList<>(e.getValue().values());
                sorted.sort(Comparator.comparingInt(UseEntry::score).reversed()
                        .thenComparing(UseEntry::resultId));
                if (sorted.size() > MAX_REVERSE_ENTRIES_PER_ITEM) {
                    sorted = sorted.subList(0, MAX_REVERSE_ENTRIES_PER_ITEM);
                }
                built.put(e.getKey(), List.copyOf(sorted));
            }
            REVERSE_RECIPE_CACHE.put(mgr, built);
            activeReverseBuild = null;
            AMCP.LOG.info("[AMCP] warmed reverse recipe index: recipes={}, ticks={}, cpu_ms={}",
                    task.recipes.size(), task.ticksSpent, task.totalCpuNanos / 1_000_000L);
            return true;
        }
    }

    private static void indexSingleReverseRecipe(ReverseIndexBuildTask task,
                                                 RecipeHolder<?> holder,
                                                 RegistryAccess access) {
        ItemStack out;
        try {
            out = holder.value().getResultItem(access);
        } catch (RuntimeException error) {
            if (task.warnCount++ < 5) {
                AMCP.LOG.warn("[AMCP] reverse index getResultItem skipped for {}: {}", holder.id(), error.toString());
            }
            return;
        }
        if (out == null || out.isEmpty() || out.getItem() == Items.AIR) return;

        task.seenInputs.clear();
        for (var ing : holder.value().getIngredients()) {
            if (ing == null || ing.isEmpty()) continue;
            ItemStack[] choices = ing.getItems();
            if (choices.length == 0 || choices.length > MAX_INGREDIENT_VARIANTS) continue;
            for (ItemStack choice : choices) {
                if (choice != null && !choice.isEmpty() && choice.getItem() != Items.AIR) {
                    task.seenInputs.add(choice.getItem());
                }
            }
        }
        if (task.seenInputs.isEmpty()) return;

        Item outItem = out.getItem();
        ResourceLocation outId = BuiltInRegistries.ITEM.getKey(outItem);
        String recipeLabel = shortRecipeTypeLabel(holder.value().getType());
        int score = scoreUseOutput(out, outId);
        String note = quickOutputNote(out, outId);
        UseEntry candidate = new UseEntry(outItem, outId.toString(), recipeLabel, score, note);

        for (Item inItem : task.seenInputs) {
            if (inItem == outItem) continue;
            Map<Item, UseEntry> bestMap = task.perInputBest.computeIfAbsent(inItem, k -> new HashMap<>());
            UseEntry prev = bestMap.get(outItem);
            if (prev == null || candidate.score() > prev.score()) {
                bestMap.put(outItem, candidate);
            }
        }
    }

    private static Map<Item, List<UseEntry>> reverseIndexFor(RecipeManager mgr, RegistryAccess access) {
        synchronized (REVERSE_RECIPE_CACHE) {
            Map<Item, List<UseEntry>> existing = REVERSE_RECIPE_CACHE.get(mgr);
            if (existing != null) return existing;
            stepReverseWarmup(mgr, access, Long.MAX_VALUE);
            Map<Item, List<UseEntry>> built = REVERSE_RECIPE_CACHE.get(mgr);
            return built != null ? built : Map.of();
        }
    }

    private static String shortRecipeTypeLabel(RecipeType<?> type) {
        if (type == RecipeType.CRAFTING) return "工作台";
        if (type == RecipeType.SMELTING) return "熔炉";
        if (type == RecipeType.BLASTING) return "高炉";
        if (type == RecipeType.SMOKING) return "烟熏";
        if (type == RecipeType.STONECUTTING) return "切石";
        if (type == RecipeType.SMITHING) return "锻造";
        ResourceLocation id = BuiltInRegistries.RECIPE_TYPE.getKey(type);
        return id == null ? "mod_recipe" : id.toString();
    }

    private static int scoreUseOutput(ItemStack out, ResourceLocation id) {
        Item item = out.getItem();
        int score = 0;
        if (ModpackPlayerBridge.isPortableStorage(out)) score += 60;
        if (item instanceof ArmorItem || item instanceof Equipable) score += 45;
        if (out.has(DataComponents.TOOL)) score += 45;
        double dmg = mainhandAttackDamage(out);
        if (dmg > 2.0) score += 40 + (int) Math.min(30, dmg * 2);
        if (item instanceof BlockItem bi && bi.getBlock() instanceof net.minecraft.world.level.block.EntityBlock) {
            score += 40;
        }
        Rarity r = out.get(DataComponents.RARITY);
        if (r != null && r != Rarity.COMMON) score += 35;
        if (!"minecraft".equals(id.getNamespace())) score += 15;
        String path = id.getPath().toLowerCase(Locale.ROOT);
        if (path.contains("ingot") || path.contains("gem") || path.contains("alloy")
                || path.contains("circuit") || path.contains("processor")) {
            score += 20;
        }
        if (score == 0) score = 5;
        return score;
    }

    private static String quickOutputNote(ItemStack out, ResourceLocation id) {
        if (ModpackPlayerBridge.isPortableStorage(out)) return "[背囊/便携存储]";
        double dmg = mainhandAttackDamage(out);
        if (dmg > 2.0) return String.format(Locale.ROOT, "[武器:攻%.1f]", dmg);
        EquipmentSlot armorSlot = armorSlotOf(out.getItem());
        if (armorSlot != null) {
            return String.format(Locale.ROOT, "[护甲:%.0f]", slotArmorScore(out, armorSlot));
        }
        if (out.has(DataComponents.TOOL)) return "[工具]";
        if (out.getItem() instanceof BlockItem bi
                && bi.getBlock() instanceof net.minecraft.world.level.block.EntityBlock) {
            return "[功能方块/机器]";
        }
        return "";
    }

    private static double mainhandAttackDamage(ItemStack stack) {
        return InventoryPolicy.mainhandAttackDamage(stack);
    }

    private static double bestCarriedWeaponDamage(ServerPlayer bot) {
        return InventoryPolicy.bestCarriedWeaponDamage(bot);
    }

    private static EquipmentSlot armorSlotOf(Item item) {
        if (item instanceof ArmorItem armor) return armor.getEquipmentSlot();
        if (item instanceof Equipable eq) {
            EquipmentSlot s = eq.getEquipmentSlot();
            if (s.getType() == EquipmentSlot.Type.HUMANOID_ARMOR) return s;
        }
        return null;
    }

    private static double slotArmorScore(ItemStack stack, EquipmentSlot slot) {
        if (stack == null || stack.isEmpty() || slot == null) return 0.0;
        AtomicInteger dummy = new AtomicInteger(0);
        AtomicReference<Double> armor = new AtomicReference<>(0.0);
        AtomicReference<Double> tough = new AtomicReference<>(0.0);
        stack.getAttributeModifiers().forEach(slot, (holder, mod) -> {
            if (holder.equals(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR)) {
                armor.set(armor.get() + mod.amount());
                dummy.incrementAndGet();
            } else if (holder.equals(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS)) {
                tough.set(tough.get() + mod.amount());
            }
        });
        return armor.get() + tough.get() * 0.5;
    }

    private static boolean hasCustomRightClickUse(Item item) {
        return CUSTOM_USE_CACHE.computeIfAbsent(item, it -> {
            try {
                Method m = it.getClass().getMethod("use", Level.class, Player.class, InteractionHand.class);
                return m.getDeclaringClass() != Item.class;
            } catch (NoSuchMethodException | SecurityException ignored) {
                return false;
            }
        });
    }

    private static final class MutableGroup {
        final String id;
        int count;
        BlockPos nearestPos = BlockPos.ZERO;
        double nearestDistSq = Double.MAX_VALUE;
        String tag = "";

        MutableGroup(String id) {
            this.id = id;
        }

        void add(BlockPos pos, double distSq, String tag) {
            count++;
            if (distSq < nearestDistSq) {
                nearestDistSq = distSq;
                nearestPos = pos;
                if (tag != null && !tag.isEmpty()) this.tag = tag;
            } else if (this.tag.isEmpty() && tag != null && !tag.isEmpty()) {
                this.tag = tag;
            }
        }

        void addCount(int qty, BlockPos pos, double distSq, String tag) {
            count += Math.max(1, qty);
            if (distSq < nearestDistSq) {
                nearestDistSq = distSq;
                nearestPos = pos;
            }
            if (this.tag.isEmpty() && tag != null && !tag.isEmpty()) {
                this.tag = tag;
            }
        }
    }
}
