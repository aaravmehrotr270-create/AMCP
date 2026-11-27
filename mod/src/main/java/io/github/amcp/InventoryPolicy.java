package io.github.amcp;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.item.component.Tool;
import net.neoforged.neoforge.capabilities.Capabilities;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Survival inventory hygiene during collection and bulk container offloads:
 * guarantees free slots for incoming drops while strictly preserving
 * essential tools, weapons, armor, torches, and food.
 */
public final class InventoryPolicy {

    public static final int DEFAULT_COLLECTION_FREE_SLOTS = 2;
    public static final int PROACTIVE_STOW_FREE_SLOTS = 4;
    public static final int BULK_KEEP_LOGS = 16;
    public static final int BULK_KEEP_SCAFFOLD_BLOCKS = 32;
    public static final int BULK_KEEP_TORCHES = 64;
    public static final int BULK_KEEP_FOOD_STACKS = 2;
    private static final java.util.Map<java.util.UUID, java.util.Map<java.util.UUID, Long>> IGNORED_DROPS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private InventoryPolicy() {
    }

    /** Record an ItemEntity to skip during ambient drop pickup until {@code untilTick}. */
    public static void markIgnoredDrop(ServerPlayer bot, java.util.UUID dropId, long untilTick) {
        if (bot == null || dropId == null) return;
        var map = IGNORED_DROPS.computeIfAbsent(bot.getUUID(),
                k -> new java.util.concurrent.ConcurrentHashMap<>());
        long now = bot.level() != null ? bot.level().getGameTime() : 0L;
        if (map.size() > 64) {
            map.entrySet().removeIf(e -> e.getValue() <= now);
        }
        map.put(dropId, untilTick);
    }

    /** True when {@code dropId} is temporarily ignored by {@code bot} (e.g. intentionally dropped). */
    public static boolean isDropIgnored(ServerPlayer bot, java.util.UUID dropId) {
        if (bot == null || dropId == null) return false;
        long nowTick = bot.level() != null ? bot.level().getGameTime() : 0L;
        return isDropIgnored(bot, dropId, nowTick);
    }

    private static boolean isDropIgnored(ServerPlayer bot, java.util.UUID dropId, long nowTick) {
        if (bot == null || dropId == null) return false;
        var map = IGNORED_DROPS.get(bot.getUUID());
        if (map == null || map.isEmpty()) return false;
        Long expiry = map.get(dropId);
        if (expiry == null) return false;
        if (expiry <= nowTick) {
            map.remove(dropId);
            return false;
        }
        return true;
    }

    /** Combat firing mode for ranged weapons and casting implements. */
    public enum RangedMode {
        NONE,
        INSTANT_USE,
        CHARGE_RELEASE
    }

    /** True for tools, weapons, shields, armor, and utility survival gear (vanilla + modpack). */
    public static boolean isEssentialToolOrArmor(ItemStack stack) {
        return ModpackRegistryAdapter.isToolOrWeapon(stack);
    }

    /** True for edible food items (vanilla + modpack). */
    public static boolean isFood(ItemStack stack) {
        return ModpackRegistryAdapter.isEdibleFood(stack);
    }

    /** True for torches and lighting utilities worth keeping on hand. */
    public static boolean isTorch(ItemStack stack) {
        return ModpackRegistryAdapter.isLightSource(stack);
    }

    /** True for a water bucket kept in the travel kit for fall clutch, lava quenching, and fire safety. */
    public static boolean isWaterBucket(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.is(Items.WATER_BUCKET);
    }

    /** True for wood logs (vanilla or modded) matching {@code #minecraft:logs}. */
    public static boolean isLog(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.is(ItemTags.LOGS);
    }

    /** True for cheap solid blocks suitable for pillaring, bridging, and lava plugging. */
    public static boolean isScaffoldBlock(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        return item == Items.COBBLESTONE
                || item == Items.COBBLED_DEEPSLATE
                || item == Items.DIRT
                || item == Items.NETHERRACK
                || item == Items.STONE
                || item == Items.ANDESITE
                || item == Items.DIORITE
                || item == Items.GRANITE;
    }

    /**
     * True if {@code stack} must stay in the player's inventory during bulk
     * cleanup ("all" / "surplus") or automatic pre-collection offloading.
     */
    public static boolean isProtectedFromBulkStore(ItemStack stack, Set<String> extraProtectedIds) {
        if (stack == null || stack.isEmpty()) return false;
        if (isEssentialToolOrArmor(stack) || isFood(stack) || isTorch(stack) || isWaterBucket(stack)) {
            return true;
        }
        if (extraProtectedIds != null && !extraProtectedIds.isEmpty()) {
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (key != null && extraProtectedIds.contains(key.toString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tracks cumulative expedition-kit reserves across slots during one bulk
     * {@code surplus}/{@code all} store pass.
     *
     * <p>When constructed via {@link #forPlayer(ServerPlayer)}, only the single best tool/weapon per
     * category, top 2 cooked/safe food stacks, 1 water bucket, 1 stack of torches, up to 16 logs,
     * and up to 32 scaffold blocks are kept; duplicate/inferior tools, spare unequipped armor, raw/excess
     * foods, and unneeded valuables are freed for storage in the companion's modded backpack or chest.</p>
     */
    public static final class BulkStoreTracker {
        private final boolean smartMode;
        private final Set<ItemStack> keptExactStacks;
        private int keptLogs;
        private int keptScaffold;
        private int keptWaterBuckets;
        private int keptTorches;
        private int keptAmmoStacks;

        public BulkStoreTracker() {
            this.smartMode = false;
            this.keptExactStacks = Collections.emptySet();
        }

        private BulkStoreTracker(Set<ItemStack> keptExactStacks, boolean offhandHasShield) {
            this.smartMode = true;
            this.keptExactStacks = keptExactStacks;
        }

        /** Builds a player-aware tracker that keeps only the best tool per category, top 2 foods, and travel kit. */
        public static BulkStoreTracker forPlayer(ServerPlayer bot) {
            if (bot == null) return new BulkStoreTracker();
            boolean offhandShield = !bot.getOffhandItem().isEmpty()
                    && bot.getOffhandItem().getItem() instanceof ShieldItem;
            return forInventoryStacks(bot.getInventory().items, offhandShield);
        }

        /** Package-private helper for deterministic unit testing of inventory-aware bulk keeping. */
        static BulkStoreTracker forInventoryStacks(List<ItemStack> mainItems, boolean offhandHasShield) {
            Set<ItemStack> kept = Collections.newSetFromMap(new IdentityHashMap<>());
            if (mainItems == null || mainItems.isEmpty()) {
                return new BulkStoreTracker(kept, offhandHasShield);
            }
            Map<String, ItemStack> bestTools = new LinkedHashMap<>();
            Map<String, Double> bestToolScores = new LinkedHashMap<>();
            record ScoredFood(ItemStack stack, double score) {}
            List<ScoredFood> foods = new ArrayList<>();

            for (ItemStack st : mainItems) {
                if (st == null || st.isEmpty()) continue;
                String cat = toolCategory(st);
                if (cat != null) {
                    if ("shield".equals(cat) && offhandHasShield) {
                        continue;
                    }
                    double score = scoreTool(st);
                    Double prev = bestToolScores.get(cat);
                    if (prev == null || score > prev) {
                        bestToolScores.put(cat, score);
                        bestTools.put(cat, st);
                    }
                    continue;
                }
                if (isFood(st)) {
                    double fScore = scoreFood(st);
                    if (fScore > 0.0) {
                        foods.add(new ScoredFood(st, fScore));
                    }
                }
            }
            kept.addAll(bestTools.values());
            foods.sort((a, b) -> Double.compare(b.score(), a.score()));
            for (int i = 0; i < Math.min(BULK_KEEP_FOOD_STACKS, foods.size()); i++) {
                kept.add(foods.get(i).stack());
            }
            return new BulkStoreTracker(kept, offhandHasShield);
        }

        /** Returns how many items from {@code stack} may be bulk-stored while preserving reserves. */
        public int storableCount(ItemStack stack, Set<String> extraProtectedIds) {
            if (stack == null || stack.isEmpty()) return 0;
            if (extraProtectedIds != null && !extraProtectedIds.isEmpty()) {
                ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
                if (key != null && extraProtectedIds.contains(key.toString())) {
                    return 0;
                }
            }
            if (!smartMode) {
                if (isProtectedFromBulkStore(stack, extraProtectedIds)) {
                    return 0;
                }
            } else {
                if (ModpackPlayerBridge.isPortableStorage(stack)
                        || ModpackPlayerBridge.isBackpackUpgradeItem(stack)) {
                    return 0;
                }
                if (keptExactStacks.contains(stack)) {
                    return 0;
                }
                int count = stack.getCount();
                if (isWaterBucket(stack)) {
                    if (keptWaterBuckets < 1) {
                        keptWaterBuckets++;
                        return Math.max(0, count - 1);
                    }
                    return count;
                }
                if (isTorch(stack)) {
                    int needed = Math.max(0, BULK_KEEP_TORCHES - keptTorches);
                    int keepHere = Math.min(count, needed);
                    keptTorches += keepHere;
                    return count - keepHere;
                }
                if (isRangedAmmo(stack)) {
                    if (keptAmmoStacks < 2) {
                        keptAmmoStacks++;
                        return 0;
                    }
                    return count;
                }
            }
            int count = stack.getCount();
            boolean activeBuildMode = extraProtectedIds != null && !extraProtectedIds.isEmpty();
            if (!activeBuildMode) {
                if (isLog(stack)) {
                    int needed = Math.max(0, BULK_KEEP_LOGS - keptLogs);
                    int keepHere = Math.min(count, needed);
                    keptLogs += keepHere;
                    return count - keepHere;
                }
                if (isScaffoldBlock(stack)) {
                    int needed = Math.max(0, BULK_KEEP_SCAFFOLD_BLOCKS - keptScaffold);
                    int keepHere = Math.min(count, needed);
                    keptScaffold += keepHere;
                    return count - keepHere;
                }
            }
            return count;
        }

        private static String toolCategory(ItemStack stack) {
            Item item = stack.getItem();
            if (item instanceof ArmorItem) return null;
            if (ModpackPlayerBridge.isPortableStorage(stack)
                    || ModpackPlayerBridge.isBackpackUpgradeItem(stack)) {
                return null;
            }
            if (item instanceof PickaxeItem || stack.is(ItemTags.PICKAXES)) return "pickaxe";
            if (item instanceof AxeItem || stack.is(ItemTags.AXES)) return "axe";
            if (item instanceof ShovelItem || stack.is(ItemTags.SHOVELS)) return "shovel";
            if (item instanceof SwordItem || stack.is(ItemTags.SWORDS)) return "sword";
            if (item instanceof HoeItem || stack.is(ItemTags.HOES)) return "hoe";
            if (item instanceof ShearsItem) return "shears";
            if (item instanceof BowItem) return "bow";
            if (item instanceof CrossbowItem) return "crossbow";
            if (classifyRangedWeapon(stack, false) != RangedMode.NONE) {
                ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
                return "ranged:" + key;
            }
            if (item instanceof FlintAndSteelItem) return "flint_and_steel";
            if (item instanceof ShieldItem) return "shield";
            if (item == Items.BUCKET) return "empty_bucket";
            if (item == Items.WATER_BUCKET) return null;
            if (isEssentialToolOrArmor(stack)) {
                ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
                return "tool:" + key;
            }
            return null;
        }

        private static double scoreTool(ItemStack stack) {
            double score = 1.0;
            if (stack.getItem() instanceof TieredItem tiered) {
                score += tiered.getTier().getSpeed() * 10.0
                        + tiered.getTier().getAttackDamageBonus() * 5.0;
            } else {
                Tool tool = stack.get(DataComponents.TOOL);
                if (tool != null) {
                    float bestSpeed = Math.max(
                            tool.getMiningSpeed(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()),
                            tool.getMiningSpeed(net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState()));
                    score += bestSpeed * 10.0;
                }
            }
            var ench = stack.get(DataComponents.ENCHANTMENTS);
            if (ench != null && !ench.isEmpty()) {
                score += ench.size() * 25.0;
            }
            if (stack.isDamageableItem() && stack.getMaxDamage() > 0) {
                double remainingRatio = 1.0 - ((double) stack.getDamageValue() / stack.getMaxDamage());
                score += Math.max(0.0, remainingRatio) * 5.0;
            }
            return score;
        }

        private static double scoreFood(ItemStack stack) {
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            String path = key == null ? "" : key.getPath().toLowerCase(Locale.ROOT);
            if ("rotten_flesh".equals(path) || "spider_eye".equals(path)
                    || "pufferfish".equals(path) || "poisonous_potato".equals(path)) {
                return -1.0;
            }
            var food = stack.get(DataComponents.FOOD);
            double score = food != null ? (food.nutrition() + food.saturation() * 2.0) : 4.0;
            if (path.startsWith("raw_") || path.endsWith("_raw")
                    || "beef".equals(path) || "porkchop".equals(path)
                    || "chicken".equals(path) || "mutton".equals(path)
                    || "rabbit".equals(path) || "cod".equals(path) || "salmon".equals(path)) {
                score = Math.max(0.5, score - 12.0);
            }
            score += Math.min(stack.getCount(), 16) * 0.05;
            return score;
        }
    }

    /** Counts empty main-inventory slots (0..35, excluding armor/offhand). */
    public static int freeMainSlots(ServerPlayer player) {
        if (player == null) return 0;
        var items = player.getInventory().items;
        int empty = 0;
        for (ItemStack stack : items) {
            if (stack.isEmpty()) {
                empty++;
            }
        }
        return empty;
    }

    /** True when the backpack can absorb drops for {@code itemId} without immediately overflowing. */
    public static boolean hasRoomForCollection(ServerPlayer player, String itemId, int desiredAdditional) {
        if (player == null) return false;
        int free = freeMainSlots(player);
        if (free >= 1) return true;
        if (itemId == null || itemId.isBlank()) return false;
        String clean = itemId.contains(":") ? itemId : "minecraft:" + itemId;
        int partialRoom = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (stack.isEmpty()) continue;
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (key != null && clean.equals(key.toString())) {
                partialRoom += Math.max(0, stack.getMaxStackSize() - stack.getCount());
            }
        }
        return partialRoom >= Math.max(1, desiredAdditional);
    }

    /**
     * Exact count of {@code probe} that can currently fit into main inventory
     * slots (0..35) without overflowing, accounting for partial stackable slots.
     */
    public static int maxInsertable(ServerPlayer bot, ItemStack probe) {
        if (bot == null || probe == null || probe.isEmpty()) return 0;
        int maxStack = Math.max(1, probe.getMaxStackSize());
        long capacity = 0;
        for (ItemStack existing : bot.getInventory().items) {
            if (existing.isEmpty()) {
                capacity += maxStack;
            } else if (ItemStack.isSameItemSameComponents(existing, probe)
                    && existing.getCount() < maxStack) {
                capacity += (maxStack - existing.getCount());
            }
            if (capacity >= Integer.MAX_VALUE / 2) return Integer.MAX_VALUE / 2;
        }
        return (int) capacity;
    }

    /** Summarizes the largest non-essential stacks that could be stored to free backpack space. */
    public static String summarizeNonEssentialStacks(ServerPlayer player, Set<String> extraProtectedIds) {
        if (player == null) return "";
        Map<String, Integer> counts = new LinkedHashMap<>();
        BulkStoreTracker tracker = BulkStoreTracker.forPlayer(player);
        for (ItemStack stack : player.getInventory().items) {
            if (stack.isEmpty()) continue;
            int storable = tracker.storableCount(stack, extraProtectedIds);
            if (storable <= 0) continue;
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (key == null) continue;
            String shortId = "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
            counts.merge(shortId, storable, Integer::sum);
        }
        if (counts.isEmpty()) return "";
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry::getKey));
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(5, sorted.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append(", ");
            var entry = sorted.get(i);
            sb.append(entry.getKey()).append(" x").append(entry.getValue());
        }
        return sb.toString();
    }

    /**
     * Decide whether an alive ground item is loot/gift for this bot rather than
     * something a player just dropped at their own feet.
     */
    public static boolean shouldCollectDrop(ServerPlayer bot,
                                            net.minecraft.world.entity.item.ItemEntity item) {
        if (bot == null || item == null || !item.isAlive()) return false;
        long nowTick = bot.level() != null ? bot.level().getGameTime() : 0L;
        if (isDropIgnored(bot, item.getUUID(), nowTick)) return false;
        var stack = item.getItem();
        if (stack.isEmpty()) return false;
        if (bot.getInventory().getFreeSlot() < 0
                && bot.getInventory().getSlotWithRemainingSpace(stack) < 0) {
            return false;
        }
        if (item.getOwner() instanceof ServerPlayer thrower
                && !BodyAdapter.isAmcpBody(thrower)) {
            double throwerDistSq = item.distanceToSqr(thrower);
            double botDistSq = item.distanceToSqr(bot);
            if (throwerDistSq <= 2.25 && throwerDistSq <= botDistSq) {
                return false;
            }
        }
        return true;
    }

    /** Effective mainhand attack damage from attribute modifiers (1 + bonus), or TieredItem fallback. */
    public static double mainhandAttackDamage(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0.0;
        final double[] bonus = {0.0};
        final boolean[] sawAttr = {false};
        stack.getAttributeModifiers().forEach(EquipmentSlot.MAINHAND, (holder, mod) -> {
            if (holder.equals(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)) {
                bonus[0] += mod.amount();
                sawAttr[0] = true;
            }
        });
        if (sawAttr[0]) {
            return bonus[0] > 0.0 ? 1.0 + bonus[0] : 0.0;
        }
        if (stack.getItem() instanceof TieredItem tiered) {
            return 1.0 + tiered.getTier().getAttackDamageBonus();
        }
        return 0.0;
    }

    /** Highest effective combat attack damage across main inventory (includes ready ranged weapons). */
    public static double bestCarriedWeaponDamage(ServerPlayer bot) {
        if (bot == null) return 1.0;
        double best = Math.max(1.0, mainhandAttackDamage(bot.getMainHandItem()));
        var inv = bot.getInventory();
        for (int i = 0; i < Math.min(36, inv.getContainerSize()); i++) {
            double d = mainhandAttackDamage(inv.getItem(i));
            if (d > best) best = d;
        }
        if (best < 7.0 && findBestRangedWeaponSlot(bot) >= 0) {
            best = 7.0;
        }
        return best;
    }

    /** True when carrying any sword, axe, or high-damage modded melee weapon (excludes bare pickaxe/shovel/hoe). */
    public static boolean hasCombatWeapon(ServerPlayer bot) {
        if (bot == null) return false;
        var inv = bot.getInventory();
        for (int slot = 0; slot < Math.min(36, inv.getContainerSize()); slot++) {
            ItemStack st = inv.getItem(slot);
            if (st.isEmpty()) continue;
            if (st.is(ItemTags.SWORDS) || st.is(ItemTags.AXES)) return true;
            if (!st.is(ItemTags.PICKAXES) && !st.is(ItemTags.SHOVELS) && !st.is(ItemTags.HOES)
                    && mainhandAttackDamage(st) >= 5.0) {
                return true;
            }
        }
        return false;
    }

    /** Pure-JVM ranged weapon registry ID classifier shared with JUnit tests. */
    public static boolean isRangedWeaponId(String namespace, String path, boolean allowConsumable) {
        if (path == null || path.isBlank()) return false;
        String p = path.toLowerCase(Locale.ROOT);
        if (p.contains("gunpart_") || p.contains("barrel_assembly") || p.contains("grip_assembly")
                || p.contains("hammer_assembly") || p.endsWith("_barrel") || p.endsWith("_drum")
                || p.endsWith("_grip") || p.endsWith("_hammer") || p.contains("casing")
                || p.contains("mold") || p.contains("blueprint") || p.contains("upgrade")
                || p.contains("scrap") || p.contains("bookshelf") || p.contains("book_shelf")
                || p.contains("guidebook") || p.contains("pattern") || p.contains("template")
                || p.startsWith("blank_") || p.startsWith("empty_") || p.contains("core")) {
            return false;
        }
        if (p.contains("scroll")) {
            return allowConsumable;
        }
        return p.contains("revolver") || p.contains("handgun") || p.contains("pistol")
                || p.contains("rifle") || p.contains("shotgun") || p.contains("minigun")
                || p.contains("railgun") || p.contains("potato_cannon") || p.contains("blaster")
                || p.contains("musket") || p.contains("flintlock")
                || p.contains("spell_book") || p.contains("spellbook")
                || p.contains("casting_wand") || p.contains("laser_gun") || p.contains("plasma_gun")
                || p.endsWith("_wand") || p.endsWith("_staff") || p.endsWith("_gun")
                || p.endsWith("_bow") || p.endsWith("_crossbow");
    }

    /** Pure-JVM ammo item ID classifier (excludes empty casings and crafting parts). */
    public static boolean isRangedAmmoId(String path) {
        if (path == null || path.isBlank()) return false;
        String p = path.toLowerCase(Locale.ROOT);
        if (p.contains("gunpart_") || p.contains("empty_") || p.contains("mold")) return false;
        return p.contains("casull") || p.contains("cartridge") || p.contains("bullet")
                || p.contains("buckshot") || p.contains("ammo") || p.endsWith("_shot")
                || p.endsWith("_slug") || "arrow".equals(p) || p.endsWith("_arrow")
                || p.equals("firework_rocket");
    }

    public static RangedMode classifyRangedWeapon(ItemStack stack) {
        return classifyRangedWeapon(stack, false);
    }

    public static RangedMode classifyRangedWeapon(ItemStack stack, boolean allowConsumable) {
        if (stack == null || stack.isEmpty()) return RangedMode.NONE;
        Item item = stack.getItem();
        if (item instanceof BlockItem || item instanceof ArmorItem || item instanceof ShieldItem
                || item instanceof FlintAndSteelItem || item instanceof ShearsItem
                || item instanceof PotionItem || isFood(stack)) {
            return RangedMode.NONE;
        }
        if (item instanceof CrossbowItem) {
            return CrossbowItem.isCharged(stack) ? RangedMode.INSTANT_USE : RangedMode.CHARGE_RELEASE;
        }
        if (item instanceof BowItem) {
            return RangedMode.CHARGE_RELEASE;
        }
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        boolean knownRangedId = isRangedWeaponId(key.getNamespace(), key.getPath(), allowConsumable);
        if (!(item instanceof ProjectileWeaponItem) && !knownRangedId) {
            return RangedMode.NONE;
        }
        UseAnim anim = stack.getUseAnimation();
        if (anim == UseAnim.BOW || anim == UseAnim.CROSSBOW || anim == UseAnim.SPEAR) {
            return RangedMode.CHARGE_RELEASE;
        }
        return RangedMode.INSTANT_USE;
    }

    public static boolean isRangedAmmo(ItemStack stack) {
        if (stack == null || stack.isEmpty() || stack.getItem() instanceof BlockItem) return false;
        if (stack.is(ItemTags.ARROWS)) return true;
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return isRangedAmmoId(key.getPath());
    }

    /** True when the bot has ready ammunition, energy, or usable charge to fire {@code stack}. */
    public static boolean hasRangedAmmoOrEnergy(ServerPlayer bot, ItemStack stack) {
        if (bot == null || stack == null || stack.isEmpty()) return false;
        if (bot.getCooldowns().isOnCooldown(stack.getItem())) return false;
        Item item = stack.getItem();
        if (item instanceof CrossbowItem) {
            return CrossbowItem.isCharged(stack) || !bot.getProjectile(stack).isEmpty();
        }
        if (item instanceof ProjectileWeaponItem) {
            return !bot.getProjectile(stack).isEmpty();
        }
        var energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (energy != null) {
            return energy.getEnergyStored() > 0;
        }
        String path = BuiltInRegistries.ITEM.getKey(item).getPath().toLowerCase(Locale.ROOT);
        if (path.contains("potato_cannon")) {
            return hasAnyMainInvItem(bot, st -> st.is(Items.POTATO) || st.is(Items.BAKED_POTATO)
                    || st.is(Items.CARROT) || st.is(Items.BEETROOT));
        }
        var itemCap = stack.getCapability(Capabilities.ItemHandler.ITEM);
        if (itemCap != null) {
            for (int i = 0; i < itemCap.getSlots(); i++) {
                if (!itemCap.getStackInSlot(i).isEmpty()) return true;
            }
            return hasAnyMainInvItem(bot, InventoryPolicy::isRangedAmmo);
        }
        if (path.contains("revolver") || path.contains("handgun") || path.contains("pistol")
                || path.contains("rifle") || path.contains("shotgun") || path.contains("minigun")
                || path.contains("musket") || path.contains("flintlock")) {
            return stack.has(DataComponents.CUSTOM_DATA) || hasAnyMainInvItem(bot, InventoryPolicy::isRangedAmmo);
        }
        return true;
    }

    private static boolean hasAnyMainInvItem(ServerPlayer bot, java.util.function.Predicate<ItemStack> pred) {
        var inv = bot.getInventory();
        for (int i = 0; i < Math.min(36, inv.getContainerSize()); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && pred.test(st)) return true;
        }
        return false;
    }

    /** Returns the inventory slot (0..35) of the highest-priority ready ranged weapon, or -1 if none. */
    public static int findBestRangedWeaponSlot(ServerPlayer bot) {
        if (bot == null) return -1;
        var inv = bot.getInventory();
        int bestSlot = -1;
        double bestScore = -1.0;
        for (int slot = 0; slot < Math.min(36, inv.getContainerSize()); slot++) {
            ItemStack st = inv.getItem(slot);
            RangedMode mode = classifyRangedWeapon(st, false);
            if (mode == RangedMode.NONE || !hasRangedAmmoOrEnergy(bot, st)) continue;
            double score = scoreRangedWeapon(st);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    private static double scoreRangedWeapon(ItemStack stack) {
        String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().toLowerCase(Locale.ROOT);
        double score = 10.0;
        if (path.contains("revolver") || path.contains("handgun") || path.contains("railgun")
                || path.contains("minigun") || path.contains("potato_cannon")
                || path.contains("rifle") || path.contains("shotgun") || path.contains("blaster")) {
            score = 30.0;
        } else if (stack.getItem() instanceof CrossbowItem && CrossbowItem.isCharged(stack)) {
            score = 22.0;
        } else if (stack.getItem() instanceof BowItem || stack.getItem() instanceof CrossbowItem) {
            score = 14.0;
        } else if (path.contains("spell") || path.contains("wand") || path.contains("staff")) {
            score = 12.0;
        }
        var ench = stack.get(DataComponents.ENCHANTMENTS);
        if (ench != null && !ench.isEmpty()) {
            score += ench.size() * 4.0;
        }
        if (stack.isDamageableItem() && stack.getMaxDamage() > 0) {
            score += 2.0 * (1.0 - (double) stack.getDamageValue() / stack.getMaxDamage());
        }
        return score;
    }

    /** Returns the inventory slot (0..35) of the best melee weapon by real attribute damage. */
    public static int findBestWeaponSlot(net.minecraft.world.entity.player.Inventory inv) {
        if (inv == null) return -1;
        int bestSlot = -1;
        double bestScore = -1.0;
        for (int slot = 0; slot < Math.min(36, inv.getContainerSize()); slot++) {
            ItemStack st = inv.getItem(slot);
            if (st.isEmpty()) continue;
            boolean sword = st.is(ItemTags.SWORDS);
            boolean axe = st.is(ItemTags.AXES);
            boolean tiered = st.getItem() instanceof TieredItem;
            double dmg = mainhandAttackDamage(st);
            if (!sword && !axe && !tiered && dmg <= 2.5) continue;
            double score = dmg + (sword ? 0.5 : (axe ? 0.25 : 0.0));
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }
}
