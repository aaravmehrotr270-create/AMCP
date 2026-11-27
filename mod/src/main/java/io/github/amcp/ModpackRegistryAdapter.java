package io.github.amcp;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BrewingStandBlock;
import net.minecraft.world.level.block.CartographyTableBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.level.block.FletchingTableBlock;
import net.minecraft.world.level.block.GrindstoneBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LoomBlock;
import net.minecraft.world.level.block.SmithingTableBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.neoforge.capabilities.BlockCapability;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Modpack-agnostic registry, tag, NeoForge capability, and RecipeManager adapter (Vx4).
 * Replaces hardcoded vanilla item/block/recipe assumptions with dynamic registry discovery.
 */
public final class ModpackRegistryAdapter {
    private static final Map<Block, String> WORKSTATION_BLOCK_CACHE = new ConcurrentHashMap<>();
    private static final Map<Block, Boolean> FAST_NOTABLE_CACHE = new ConcurrentHashMap<>();
    private static final Map<RecipeManager, OutputRecipeIndex> OUTPUT_RECIPE_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Class<?>, Map<String, Optional<Method>>> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Map<String, Optional<Field>>> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, List<OutputAccessor>> OUTPUT_ACCESSOR_CACHE = new ConcurrentHashMap<>();
    private static volatile OutputIndexBuildTask activeBuild;

    private record OutputAccessor(boolean isMethod, Method method, Field field) {
        Object read(Object target) {
            try {
                return isMethod ? method.invoke(target) : field.get(target);
            } catch (ReflectiveOperationException | RuntimeException error) {
                return null;
            }
        }
    }

    private static final class OutputIndexBuildTask {
        final RecipeManager mgr;
        final List<RecipeHolder<?>> recipes;
        int cursor;
        int warnCount;
        long totalCpuNanos;
        int ticksSpent;
        final Map<Item, List<RecipeHolder<?>>> crafting = new LinkedHashMap<>();
        final Map<Item, List<RecipeHolder<?>>> smelting = new LinkedHashMap<>();
        final Map<Item, List<RecipeHolder<?>>> blasting = new LinkedHashMap<>();
        final Map<Item, List<RecipeHolder<?>>> smoking = new LinkedHashMap<>();
        final Map<Item, List<RecipeHolder<?>>> stonecutting = new LinkedHashMap<>();
        final Map<Item, List<RecipeHolder<?>>> smithing = new LinkedHashMap<>();
        final Map<Item, List<CustomRecipeHit>> custom = new LinkedHashMap<>();

        OutputIndexBuildTask(RecipeManager mgr) {
            this.mgr = mgr;
            this.recipes = new ArrayList<>(mgr.getRecipes());
        }
    }

    public record CustomRecipeHit(RecipeHolder<?> holder, int outCount) {
    }

    public record OutputRecipeIndex(
            Map<Item, List<RecipeHolder<?>>> crafting,
            Map<Item, List<RecipeHolder<?>>> smelting,
            Map<Item, List<RecipeHolder<?>>> blasting,
            Map<Item, List<RecipeHolder<?>>> smoking,
            Map<Item, List<RecipeHolder<?>>> stonecutting,
            Map<Item, List<RecipeHolder<?>>> smithing,
            Map<Item, List<CustomRecipeHit>> custom) {
    }

    private static final TagKey<Item> TAG_COMMON_FOODS =
            TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("c", "foods"));
    private static final TagKey<Item> TAG_COMMON_TOOLS =
            TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("c", "tools"));
    private static final TagKey<Block> TAG_COMMON_ORES =
            TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c", "ores"));
    private static final TagKey<Block> TAG_FORGE_ORES =
            TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("forge", "ores"));
    private static final TagKey<Block> TAG_COMMON_LOGS =
            TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c", "logs"));
    private static final TagKey<Block> TAG_FORGE_LOGS =
            TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("forge", "logs"));

    private static final Map<String, List<String>> ITEM_DROP_SOURCES = Map.ofEntries(
            Map.entry("minecraft:amethyst_shard", List.of(
                    "minecraft:amethyst_cluster", "minecraft:large_amethyst_bud",
                    "minecraft:medium_amethyst_bud", "minecraft:small_amethyst_bud",
                    "minecraft:budding_amethyst")),
            Map.entry("minecraft:diamond", List.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore")),
            Map.entry("minecraft:emerald", List.of("minecraft:emerald_ore", "minecraft:deepslate_emerald_ore")),
            Map.entry("minecraft:coal", List.of("minecraft:coal_ore", "minecraft:deepslate_coal_ore")),
            Map.entry("minecraft:redstone", List.of("minecraft:redstone_ore", "minecraft:deepslate_redstone_ore")),
            Map.entry("minecraft:lapis_lazuli", List.of("minecraft:lapis_ore", "minecraft:deepslate_lapis_ore")),
            Map.entry("minecraft:quartz", List.of("minecraft:nether_quartz_ore")),
            Map.entry("minecraft:gold_nugget", List.of("minecraft:nether_gold_ore", "minecraft:gold_ore")),
            Map.entry("minecraft:glowstone_dust", List.of("minecraft:glowstone")),
            Map.entry("minecraft:flint", List.of("minecraft:gravel")),
            Map.entry("minecraft:clay_ball", List.of("minecraft:clay")),
            Map.entry("minecraft:snowball", List.of("minecraft:snow_block", "minecraft:snow")),
            Map.entry("minecraft:prismarine_shard", List.of("minecraft:sea_lantern")),
            Map.entry("minecraft:blaze_rod", List.of("entity:minecraft:blaze")),
            Map.entry("minecraft:ender_pearl", List.of("entity:minecraft:enderman")),
            Map.entry("minecraft:bone", List.of("entity:minecraft:skeleton")),
            Map.entry("minecraft:leather", List.of("entity:minecraft:cow")),
            Map.entry("minecraft:feather", List.of("entity:minecraft:chicken")),
            Map.entry("minecraft:string", List.of("minecraft:cobweb", "entity:minecraft:spider")),
            Map.entry("minecraft:slime_ball", List.of("entity:minecraft:slime"))
    );

    public enum TargetKind {
        BLOCK_OR_ITEM,
        TAG,
        ENTITY
    }

    public record TargetSpec(
            String canonicalKey,
            String displayName,
            TargetKind kind,
            Set<Block> blocks,
            Set<Item> items,
            Set<EntityType<?>> entities,
            TagKey<Block> blockTag,
            TagKey<Item> itemTag
    ) {
        public boolean isEmpty() {
            return blocks.isEmpty() && items.isEmpty() && entities.isEmpty()
                    && blockTag == null && itemTag == null;
        }

        public boolean matchesBlock(BlockState state) {
            if (state == null || state.isAir()) return false;
            if (blocks.contains(state.getBlock())) return true;
            return blockTag != null && state.is(blockTag);
        }

        public boolean matchesItem(ItemStack stack) {
            if (stack == null || stack.isEmpty()) return false;
            if (items.contains(stack.getItem())) return true;
            return itemTag != null && stack.is(itemTag);
        }

        public boolean matchesEntity(Entity entity) {
            if (entity == null || !entity.isAlive()) return false;
            if (entity instanceof ItemEntity drop) {
                return matchesItem(drop.getItem());
            }
            return entities.contains(entity.getType());
        }
    }

    private ModpackRegistryAdapter() {
    }

    public static boolean isRegisteredItem(String namespacedId) {
        if (namespacedId == null || namespacedId.isBlank()) return false;
        ResourceLocation rl = ResourceLocation.tryParse(namespacedId);
        if (rl == null) return false;
        Item item = BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
        return item != null && item != Items.AIR;
    }

    public static boolean isEdibleFood(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return stack.has(DataComponents.FOOD) || stack.is(TAG_COMMON_FOODS);
    }

    public static boolean isToolOrWeapon(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.has(DataComponents.TOOL)) return true;
        Item item = stack.getItem();
        if (item instanceof TieredItem
                || item instanceof BowItem
                || item instanceof CrossbowItem
                || item instanceof ShieldItem
                || item instanceof FlintAndSteelItem
                || item instanceof ShearsItem
                || item instanceof ArmorItem
                || item == Items.BUCKET
                || item == Items.WATER_BUCKET) {
            return true;
        }
        return stack.is(ItemTags.SWORDS)
                || stack.is(ItemTags.PICKAXES)
                || stack.is(ItemTags.AXES)
                || stack.is(ItemTags.SHOVELS)
                || stack.is(ItemTags.HOES)
                || stack.is(TAG_COMMON_TOOLS)
                || InventoryPolicy.classifyRangedWeapon(stack, false) != InventoryPolicy.RangedMode.NONE
                || ModpackPlayerBridge.isBackpackItem(stack.getItem());
    }

    public static boolean isLightSource(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        if (item == Items.TORCH || item == Items.SOUL_TORCH || item == Items.LANTERN || item == Items.SOUL_LANTERN) {
            return true;
        }
        if (item instanceof BlockItem bi) {
            return bi.getBlock().defaultBlockState().getLightEmission() >= 10;
        }
        return false;
    }

    public static String workstationShortName(ServerLevel level, BlockPos pos, BlockState state) {
        if (state == null || state.isAir()) return null;
        Block block = state.getBlock();
        String known = workstationShortName(block);
        if (known != null) return known;
        if (!state.hasBlockEntity()) return null;
        if (level != null && pos != null && level.isLoaded(pos)) {
            if (AmcpContainer.isStorageContainer(level, pos)) {
                return null;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof MenuProvider || state.getMenuProvider(level, pos) != null) {
                ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
                return "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
            }
        }
        return null;
    }

    public static String workstationShortName(Block block) {
        if (block == null || block == Blocks.AIR) return null;
        String cached = WORKSTATION_BLOCK_CACHE.get(block);
        if (cached != null) return cached.isEmpty() ? null : cached;
        String computed = computeWorkstationShortName(block);
        WORKSTATION_BLOCK_CACHE.put(block, computed == null ? "" : computed);
        return computed;
    }

    private static String computeWorkstationShortName(Block block) {
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
        if (block instanceof CraftingTableBlock
                || block instanceof AbstractFurnaceBlock
                || block instanceof StonecutterBlock
                || block instanceof SmithingTableBlock
                || block instanceof LoomBlock
                || block instanceof CartographyTableBlock
                || block instanceof FletchingTableBlock
                || block instanceof AnvilBlock
                || block instanceof EnchantingTableBlock
                || block instanceof BrewingStandBlock
                || block instanceof GrindstoneBlock
                || block instanceof ComposterBlock
                || block instanceof LecternBlock) {
            return "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
        }
        String path = key.getPath().toLowerCase(Locale.ROOT);
        if (path.contains("waystone") || path.contains("sharestone")
                || path.equals("warp_plate") || ModpackPlayerBridge.isPlayerGraveBlock(block)) {
            return key.toString();
        }
        return null;
    }

    public static boolean isOreBlock(BlockState state) {
        if (state == null || state.isAir()) return false;
        Block block = state.getBlock();
        if (block == Blocks.ANCIENT_DEBRIS) return true;
        if (state.is(TAG_COMMON_ORES) || state.is(TAG_FORGE_ORES)
                || state.is(BlockTags.IRON_ORES) || state.is(BlockTags.COAL_ORES)
                || state.is(BlockTags.GOLD_ORES) || state.is(BlockTags.DIAMOND_ORES)
                || state.is(BlockTags.EMERALD_ORES) || state.is(BlockTags.LAPIS_ORES)
                || state.is(BlockTags.REDSTONE_ORES) || state.is(BlockTags.COPPER_ORES)) {
            return true;
        }
        String path = BuiltInRegistries.BLOCK.getKey(block).getPath().toLowerCase(Locale.ROOT);
        if (path.endsWith("_ore") || path.startsWith("ore_") || path.contains("_ore_")) {
            return true;
        }
        return state.getTags().anyMatch(tag -> {
            String tagPath = tag.location().getPath();
            return "ores".equals(tagPath) || tagPath.startsWith("ores/");
        });
    }

    public static boolean isLogBlock(BlockState state) {
        if (state == null || state.isAir()) return false;
        if (state.is(BlockTags.LOGS) || state.is(TAG_COMMON_LOGS) || state.is(TAG_FORGE_LOGS)) {
            return true;
        }
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().toLowerCase(Locale.ROOT);
        return (path.endsWith("_log") || path.endsWith("_stem")) && !path.contains("stripped_");
    }

    public static boolean isFastNotableBlock(BlockState state) {
        if (state == null || state.isAir()) return false;
        if (state.hasBlockEntity()) return true;
        Block block = state.getBlock();
        Boolean cached = FAST_NOTABLE_CACHE.get(block);
        if (cached != null) return cached;
        boolean fast = state.is(BlockTags.BEDS)
                || isOreBlock(state)
                || isLogBlock(state)
                || workstationShortName(block) != null
                || block instanceof ChestBlock
                || block instanceof BarrelBlock;
        if (!fast) {
            String id = BuiltInRegistries.BLOCK.getKey(block).getPath();
            fast = id.contains("_ore")
                    || id.contains("chest")
                    || id.contains("barrel")
                    || id.contains("furnace")
                    || id.contains("crafter")
                    || id.contains("portal");
        }
        FAST_NOTABLE_CACHE.put(block, fast);
        return fast;
    }

    public static boolean isNotableBlock(ServerLevel level, BlockPos pos, BlockState state) {
        if (isFastNotableBlock(state)) return true;
        if (level != null && pos != null && state != null && !state.isAir() && state.hasBlockEntity()) {
            BlockEntity be = level.getBlockEntity(pos);
            return be instanceof Container
                    || be instanceof MenuProvider
                    || level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null) != null
                    || level.getCapability(Capabilities.FluidHandler.BLOCK, pos, null) != null
                    || level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, null) != null;
        }
        return false;
    }

    public static String inspectBlock(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return "位置无效";
        if (!level.isLoaded(pos)) return "该坐标区块尚未加载: (" + pos.toShortString() + ")";
        BlockState state = level.getBlockState(pos);
        Block block = state.getBlock();
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(block);
        StringBuilder sb = new StringBuilder();
        sb.append("方块(").append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ())
                .append("): id=").append(id)
                .append(", 名称=").append(block.getName().getString());

        if (!state.getValues().isEmpty()) {
            sb.append(", 状态={");
            boolean first = true;
            for (var entry : state.getValues().entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(entry.getKey().getName()).append('=').append(propertyValueName(entry.getKey(), entry.getValue()));
            }
            sb.append('}');
        }

        List<String> tools = new ArrayList<>();
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) tools.add("pickaxe");
        if (state.is(BlockTags.MINEABLE_WITH_AXE)) tools.add("axe");
        if (state.is(BlockTags.MINEABLE_WITH_SHOVEL)) tools.add("shovel");
        if (state.is(BlockTags.MINEABLE_WITH_HOE)) tools.add("hoe");
        String tier = state.is(BlockTags.NEEDS_DIAMOND_TOOL) ? "diamond"
                : (state.is(BlockTags.NEEDS_IRON_TOOL) ? "iron"
                : (state.is(BlockTags.NEEDS_STONE_TOOL) ? "stone" : "any"));
        sb.append(", 采集=[需要专精工具=").append(state.requiresCorrectToolForDrops())
                .append(", 硬度=").append(state.getDestroySpeed(level, pos))
                .append(", 工具=").append(tools.isEmpty() ? "any" : String.join("/", tools))
                .append(", 等级=").append(tier).append(']');

        if (!state.getFluidState().isEmpty()) {
            sb.append(", 流体=").append(BuiltInRegistries.FLUID.getKey(state.getFluidState().getType()))
                    .append(state.getFluidState().isSource() ? "(源)" : "(流)");
        }

        List<String> tags = state.getTags().map(t -> "#" + t.location()).limit(8).toList();
        if (!tags.isEmpty()) {
            sb.append(", 标签=").append(tags);
        }

        List<String> caps = new ArrayList<>();
        BlockEntity be = level.getBlockEntity(pos);
        if (be != null) {
            ResourceLocation beId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
            if (beId != null) caps.add("BlockEntity=" + beId);
        }
        boolean hasMenu = be instanceof MenuProvider || state.getMenuProvider(level, pos) != null;
        if (hasMenu) caps.add("Menu");
        boolean hasContainer = be instanceof Container;
        if (hasContainer) caps.add("Container");
        boolean hasItemCap = firstBlockCap(level, pos, Capabilities.ItemHandler.BLOCK) != null;
        if (hasItemCap) caps.add("ItemHandler");
        IFluidHandler fluidCap = firstBlockCap(level, pos, Capabilities.FluidHandler.BLOCK);
        if (fluidCap != null) caps.add("FluidHandler");
        IEnergyStorage energyCap = firstBlockCap(level, pos, Capabilities.EnergyStorage.BLOCK);
        if (energyCap != null) caps.add("EnergyStorage");
        if (!caps.isEmpty()) {
            sb.append(", 能力=").append(caps);
        }
        if (AmcpContainer.isAnyContainer(level, pos)) {
            sb.append(", 内容=[").append(AmcpContainer.render(AmcpContainer.peekContents(level, pos))).append(']');
        }
        if (fluidCap != null) {
            List<String> tanks = new ArrayList<>();
            int n = Math.min(4, fluidCap.getTanks());
            for (int i = 0; i < n; i++) {
                FluidStack fs = fluidCap.getFluidInTank(i);
                int capMb = fluidCap.getTankCapacity(i);
                String fluidName = fs.isEmpty() ? "空" : BuiltInRegistries.FLUID.getKey(fs.getFluid()).toString();
                tanks.add(fluidName + " " + fs.getAmount() + "/" + capMb + "mB");
            }
            if (!tanks.isEmpty()) sb.append(", 流体槽=").append(tanks);
        }
        if (energyCap != null) {
            sb.append(", 能量=").append(energyCap.getEnergyStored()).append('/').append(energyCap.getMaxEnergyStored()).append("FE");
        }
        List<String> hints = new ArrayList<>();
        if (hasMenu) hints.add("ui(\"open\", \"x y z\") 打开交互界面");
        if (hasContainer || hasItemCap) hints.add("storage(\"container\", \"read/take/store\", ...) 存取物品");
        if (fluidCap != null) hints.add("worldInteract(\"use_item\", item, \"x y z\") 持桶/容器交互流体");
        hints.add("worldInteract(\"use\", \"x y z\") 右键触发");
        hints.add("mine(\"mine\", item, 1) 挖掘采集");
        sb.append(", 通用用法=[").append(String.join("; ", hints)).append(']');
        return sb.toString();
    }

    /** Compact live energy/fluid readout for machine block entities backing an open menu. */
    public static String describeBlockMachineState(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return "";
        List<String> parts = new ArrayList<>();
        IEnergyStorage energyCap = firstBlockCap(level, pos, Capabilities.EnergyStorage.BLOCK);
        if (energyCap != null) {
            int stored = energyCap.getEnergyStored();
            int max = energyCap.getMaxEnergyStored();
            if (max > 0) {
                int pct = Math.max(0, Math.min(100, (int) ((stored * 100L) / max)));
                parts.add("energy=" + stored + "/" + max + "FE(" + pct + "%)");
            } else {
                parts.add("energy=" + stored + "/" + max + "FE");
            }
        }
        IFluidHandler fluidCap = firstBlockCap(level, pos, Capabilities.FluidHandler.BLOCK);
        if (fluidCap != null) {
            List<String> tanks = new ArrayList<>();
            int n = Math.min(4, fluidCap.getTanks());
            for (int i = 0; i < n; i++) {
                FluidStack fs = fluidCap.getFluidInTank(i);
                int capMb = fluidCap.getTankCapacity(i);
                if (!fs.isEmpty() || capMb > 0) {
                    String fluidName = fs.isEmpty() ? "empty" : BuiltInRegistries.FLUID.getKey(fs.getFluid()).toString();
                    tanks.add(fluidName + " " + fs.getAmount() + "/" + capMb + "mB");
                }
            }
            if (!tanks.isEmpty()) {
                parts.add("fluids=" + tanks);
            }
        }
        return String.join(", ", parts);
    }

    public static String inspectItem(ServerPlayer bot, String itemQuery) {
        String raw = itemQuery == null ? "" : itemQuery.strip();
        ItemStack liveStack = findLiveStackForInspect(bot, raw);
        Item targetItem = liveStack.isEmpty() ? null : liveStack.getItem();
        if (targetItem == null) {
            String resolved = ItemResolver.resolvePure(raw, ModpackRegistryAdapter::isRegisteredItem);
            String nsId = resolved.contains(":") ? resolved : "minecraft:" + resolved;
            ResourceLocation rl = ResourceLocation.tryParse(nsId);
            if (rl != null) {
                targetItem = BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
            }
            if ((targetItem == null || targetItem == Items.AIR) && !raw.isBlank()) {
                ResourceLocation rawRl = ResourceLocation.tryParse(raw.contains(":") ? raw.toLowerCase(Locale.ROOT)
                        : "minecraft:" + raw.toLowerCase(Locale.ROOT));
                if (rawRl != null) {
                    targetItem = BuiltInRegistries.ITEM.getOptional(rawRl).orElse(null);
                }
            }
            if (targetItem != null && targetItem != Items.AIR) {
                liveStack = new ItemStack(targetItem);
            }
        }
        if (liveStack.isEmpty() || liveStack.getItem() == Items.AIR) {
            return "未找到物品: " + itemQuery + "（可先用 searchRegistry 查找精确 ID）";
        }
        Item item = liveStack.getItem();
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        StringBuilder sb = new StringBuilder();
        sb.append("物品: id=").append(id)
                .append(", 名称=").append(liveStack.getHoverName().getString())
                .append(", 最大堆叠=").append(liveStack.getMaxStackSize());
        if (liveStack.getCount() > 1) {
            sb.append(", 当前堆叠=").append(liveStack.getCount());
        }
        List<String> tags = liveStack.getTags().map(t -> "#" + t.location()).limit(8).toList();
        if (!tags.isEmpty()) {
            sb.append(", 标签=").append(tags);
        }
        List<String> traits = new ArrayList<>();
        if (liveStack.has(DataComponents.FOOD)) {
            var food = liveStack.get(DataComponents.FOOD);
            if (food != null) traits.add("食物(饥饿+" + food.nutrition() + ")");
        }
        if (liveStack.has(DataComponents.TOOL)) traits.add("工具");
        if (liveStack.isDamageableItem()) {
            int max = liveStack.getMaxDamage();
            int dmg = liveStack.getDamageValue();
            traits.add("耐久=" + (max - dmg) + "/" + max);
        }
        ItemEnchantments ench = liveStack.get(DataComponents.ENCHANTMENTS);
        if (ench != null && !ench.isEmpty()) traits.add("附魔数=" + ench.size());
        ItemEnchantments storedEnch = liveStack.get(DataComponents.STORED_ENCHANTMENTS);
        if (storedEnch != null && !storedEnch.isEmpty()) traits.add("存储附魔数=" + storedEnch.size());
        if (liveStack.has(DataComponents.POTION_CONTENTS)) traits.add("药水效果");
        if (item instanceof ArmorItem armor) traits.add("护甲槽=" + armor.getEquipmentSlot().getName());
        else if (item instanceof Equipable eq) traits.add("可穿戴槽=" + eq.getEquipmentSlot().getName());
        if (liveStack.getItem() instanceof BlockItem bi) {
            traits.add("放置方块=" + BuiltInRegistries.BLOCK.getKey(bi.getBlock()));
        }
        ItemContainerContents containerComp = liveStack.get(DataComponents.CONTAINER);
        if (containerComp != null) {
            long nonEmpty = containerComp.nonEmptyStream().count();
            traits.add("容器组件(" + nonEmpty + "种非空物品)");
        }
        BundleContents bundleComp = liveStack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundleComp != null) {
            traits.add("收纳袋组件(" + bundleComp.size() + "组物品)");
        }
        if (liveStack.getCapability(Capabilities.ItemHandler.ITEM) != null) traits.add("ItemHandler能力");
        if (liveStack.getCapability(Capabilities.FluidHandler.ITEM) != null) traits.add("FluidHandler能力");
        IEnergyStorage itemEnergy = liveStack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (itemEnergy != null) {
            traits.add("能量=" + itemEnergy.getEnergyStored() + "/" + itemEnergy.getMaxEnergyStored() + "FE");
        }
        if (bot != null) {
            String accSlots = ModpackPlayerBridge.validSlotNamesForStack(bot, liveStack);
            if (!accSlots.isBlank()) traits.add("可穿戴配饰槽=[" + accSlots + "]");
        }
        boolean portable = ModpackPlayerBridge.isPortableStorage(liveStack);
        if (portable) traits.add("便携存储/背囊");
        String valueTag = ModpackSalienceEngine.describeItemValueTag(bot, liveStack);
        if (!valueTag.isEmpty()) {
            traits.add("价值评估=" + valueTag);
        }
        if (!traits.isEmpty()) {
            sb.append(", 属性=").append(traits);
        }
        List<String> usage = new ArrayList<>();
        if (portable) usage.add("storage(\"backpack\", \"inspect/store/take\", ...) 直接读写内部物品");
        if (item instanceof BlockItem) usage.add("worldInteract(\"place\", id, \"x y z\") 放置");
        if (liveStack.has(DataComponents.FOOD)) usage.add("gear(\"eat\", id) 食用");
        if (item instanceof Equipable || (bot != null && !ModpackPlayerBridge.validSlotNamesForStack(bot, liveStack).isBlank())) {
            usage.add("gear(\"equip\", id) 穿戴");
        }
        usage.add("worldInteract(\"use_item\", id, \"\") 右键使用");
        usage.add("lookup(\"recipe\", id) 查配方与用途");
        sb.append(", 通用用法=[").append(String.join("; ", usage)).append(']');
        if (bot != null && bot.level() != null) {
            String uses = ModpackSalienceEngine.formatItemUses(
                    bot, bot.level().getRecipeManager(), bot.level().registryAccess(), item, 6);
            if (!uses.isEmpty()) {
                sb.append('\n').append(uses);
            }
        }
        return sb.toString();
    }

    private static ItemStack findLiveStackForInspect(ServerPlayer bot, String raw) {
        if (bot == null) return ItemStack.EMPTY;
        if (raw == null || raw.isBlank() || "hand".equalsIgnoreCase(raw) || "mainhand".equalsIgnoreCase(raw)) {
            return bot.getMainHandItem();
        }
        if ("offhand".equalsIgnoreCase(raw)) {
            return bot.getOffhandItem();
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        String resolved = ItemResolver.resolvePure(raw, ModpackRegistryAdapter::isRegisteredItem).toLowerCase(Locale.ROOT);
        List<ItemStack> candidates = new ArrayList<>();
        candidates.add(bot.getMainHandItem());
        candidates.add(bot.getOffhandItem());
        for (EquipmentSlot eq : EquipmentSlot.values()) {
            candidates.add(bot.getItemBySlot(eq));
        }
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            candidates.add(inv.getItem(i));
        }
        candidates.addAll(ModpackPlayerBridge.equippedAccessoryStacks(bot));
        for (ItemStack st : candidates) {
            if (st == null || st.isEmpty()) continue;
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(st.getItem());
            if (id.toString().equalsIgnoreCase(resolved)
                    || id.toString().equalsIgnoreCase(lower)
                    || id.getPath().equalsIgnoreCase(lower)
                    || st.getHoverName().getString().toLowerCase(Locale.ROOT).contains(lower)) {
                return st;
            }
        }
        return ItemStack.EMPTY;
    }

    private static <T> T firstBlockCap(ServerLevel level, BlockPos pos, BlockCapability<T, Direction> cap) {
        T direct = level.getCapability(cap, pos, null);
        if (direct != null) return direct;
        for (Direction d : Direction.values()) {
            T sided = level.getCapability(cap, pos, d);
            if (sided != null) return sided;
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String propertyValueName(Property prop, Comparable val) {
        return prop.getName(val);
    }

    public static String searchRegistry(String query, String kind, int limit) {
        String raw = query == null ? "" : query.strip();
        if (raw.isBlank()) return "请提供搜索关键词或 #标签（支持中英文、modid 或路径片段）";
        int max = Math.max(1, Math.min(limit <= 0 ? 15 : limit, 30));
        String mode = kind == null ? "all" : kind.strip().toLowerCase(Locale.ROOT);
        boolean wantItems = "all".equals(mode) || "item".equals(mode) || "items".equals(mode);
        boolean wantBlocks = "all".equals(mode) || "block".equals(mode) || "blocks".equals(mode);
        boolean wantEntities = "all".equals(mode) || "entity".equals(mode) || "entities".equals(mode);

        List<String> hits = new ArrayList<>();
        if (raw.startsWith("#")) {
            String tagNeedle = raw.substring(1).toLowerCase(Locale.ROOT);
            if (wantItems) {
                BuiltInRegistries.ITEM.getTagNames()
                        .filter(t -> t.location().toString().contains(tagNeedle) || t.location().getPath().contains(tagNeedle))
                        .limit(max)
                        .forEach(t -> hits.add("item_tag:#" + t.location()));
            }
            if (wantBlocks && hits.size() < max) {
                BuiltInRegistries.BLOCK.getTagNames()
                        .filter(t -> t.location().toString().contains(tagNeedle) || t.location().getPath().contains(tagNeedle))
                        .limit(max - hits.size())
                        .forEach(t -> hits.add("block_tag:#" + t.location()));
            }
            return hits.isEmpty() ? "未找到匹配的标签: " + raw : "注册表匹配(" + raw + "): " + String.join(", ", hits);
        }

        String lower = raw.toLowerCase(Locale.ROOT);
        String resolvedPure = ItemResolver.resolvePure(raw, ModpackRegistryAdapter::isRegisteredItem).toLowerCase(Locale.ROOT);
        String resolvedNeedle = resolvedPure.contains(":") ? resolvedPure.substring(resolvedPure.indexOf(':') + 1) : resolvedPure;

        if (wantItems && hits.size() < max) {
            for (Item item : BuiltInRegistries.ITEM) {
                if (item == Items.AIR) continue;
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                String full = id.toString().toLowerCase(Locale.ROOT);
                String name = item.getDescription().getString().toLowerCase(Locale.ROOT);
                if (full.contains(lower) || (!resolvedNeedle.isBlank() && full.contains(resolvedNeedle)) || name.contains(lower)) {
                    hits.add("item:" + id + "(" + item.getDescription().getString() + ")");
                    if (hits.size() >= max) break;
                }
            }
        }
        if (wantBlocks && hits.size() < max) {
            for (Block block : BuiltInRegistries.BLOCK) {
                if (block == Blocks.AIR) continue;
                ResourceLocation id = BuiltInRegistries.BLOCK.getKey(block);
                String full = id.toString().toLowerCase(Locale.ROOT);
                String name = block.getName().getString().toLowerCase(Locale.ROOT);
                if (full.contains(lower) || (!resolvedNeedle.isBlank() && full.contains(resolvedNeedle)) || name.contains(lower)) {
                    hits.add("block:" + id + "(" + block.getName().getString() + ")");
                    if (hits.size() >= max) break;
                }
            }
        }
        if (wantEntities && hits.size() < max) {
            for (EntityType<?> et : BuiltInRegistries.ENTITY_TYPE) {
                ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(et);
                String full = id.toString().toLowerCase(Locale.ROOT);
                String name = et.getDescription().getString().toLowerCase(Locale.ROOT);
                if (full.contains(lower) || (!resolvedNeedle.isBlank() && full.contains(resolvedNeedle)) || name.contains(lower)) {
                    hits.add("entity:" + id + "(" + et.getDescription().getString() + ")");
                    if (hits.size() >= max) break;
                }
            }
        }
        return hits.isEmpty()
                ? "注册表未找到匹配条目: " + raw
                : "注册表匹配(" + hits.size() + "): " + String.join(", ", hits);
    }

    /** Pre-warms the per-RecipeManager output index so runtime {@code lookup("recipe")} stays O(1). */
    public static void warmRecipeIndex(RecipeManager mgr, RegistryAccess access) {
        if (mgr != null && access != null) {
            outputIndexFor(mgr, access);
        }
    }

    /**
     * Time-sliced incremental warmup step (called once per startup tick with e.g. 8ms budget)
     * so large modpacks warm thousands of recipes without hitching the server tick.
     */
    public static boolean stepWarmup(RecipeManager mgr, RegistryAccess access, long budgetNanos) {
        if (mgr == null || access == null) return true;
        synchronized (OUTPUT_RECIPE_CACHE) {
            if (OUTPUT_RECIPE_CACHE.containsKey(mgr)) {
                return true;
            }
            OutputIndexBuildTask task = activeBuild;
            if (task == null || task.mgr != mgr) {
                task = new OutputIndexBuildTask(mgr);
                activeBuild = task;
            }
            long start = System.nanoTime();
            long deadline = budgetNanos <= 0 || budgetNanos == Long.MAX_VALUE
                    ? Long.MAX_VALUE : start + budgetNanos;
            task.ticksSpent++;

            while (task.cursor < task.recipes.size()) {
                int batchEnd = Math.min(task.recipes.size(), task.cursor + 64);
                for (; task.cursor < batchEnd; task.cursor++) {
                    indexSingleOutputRecipe(task, task.recipes.get(task.cursor), access);
                }
                if (System.nanoTime() >= deadline) {
                    task.totalCpuNanos += System.nanoTime() - start;
                    return false;
                }
            }
            task.totalCpuNanos += System.nanoTime() - start;
            if (task.warnCount > 5) {
                AMCP.LOG.warn("[AMCP] total {} recipes skipped getResultItem during index build", task.warnCount);
            }
            OutputRecipeIndex built = new OutputRecipeIndex(
                    freezeRecipeListMap(task.crafting),
                    freezeRecipeListMap(task.smelting),
                    freezeRecipeListMap(task.blasting),
                    freezeRecipeListMap(task.smoking),
                    freezeRecipeListMap(task.stonecutting),
                    freezeRecipeListMap(task.smithing),
                    freezeCustomListMap(task.custom));
            OUTPUT_RECIPE_CACHE.put(mgr, built);
            activeBuild = null;
            AMCP.LOG.info("[AMCP] warmed output recipe index: recipes={}, ticks={}, cpu_ms={}",
                    task.recipes.size(), task.ticksSpent, task.totalCpuNanos / 1_000_000L);
            return true;
        }
    }

    private static void indexSingleOutputRecipe(OutputIndexBuildTask task,
                                                RecipeHolder<?> holder,
                                                RegistryAccess access) {
        net.minecraft.world.item.crafting.Recipe<?> recipe = holder.value();
        RecipeType<?> type = recipe.getType();
        ItemStack out = ItemStack.EMPTY;
        try {
            out = recipe.getResultItem(access);
        } catch (RuntimeException error) {
            if (task.warnCount++ < 5) {
                AMCP.LOG.warn("[AMCP] getResultItem skipped during index for {}: {}", holder.id(), error.toString());
            }
        }
        if (out != null && !out.isEmpty() && out.getItem() != Items.AIR) {
            Item outItem = out.getItem();
            if (type == RecipeType.CRAFTING) {
                appendCappedRecipe(task.crafting, outItem, holder, 8);
            } else if (type == RecipeType.SMELTING) {
                appendCappedRecipe(task.smelting, outItem, holder, 4);
            } else if (type == RecipeType.BLASTING) {
                appendCappedRecipe(task.blasting, outItem, holder, 4);
            } else if (type == RecipeType.SMOKING) {
                appendCappedRecipe(task.smoking, outItem, holder, 4);
            } else if (type == RecipeType.STONECUTTING) {
                appendCappedRecipe(task.stonecutting, outItem, holder, 4);
            } else if (type == RecipeType.SMITHING) {
                appendCappedRecipe(task.smithing, outItem, holder, 4);
            } else {
                appendCappedCustomHit(task.custom, outItem, new CustomRecipeHit(holder, Math.max(1, out.getCount())), 6);
            }
            return;
        }
        if (type != RecipeType.CRAFTING && type != RecipeType.SMELTING
                && type != RecipeType.BLASTING && type != RecipeType.SMOKING
                && type != RecipeType.STONECUTTING && type != RecipeType.SMITHING) {
            Map<Item, Integer> reflected = new LinkedHashMap<>();
            collectReflectiveOutputItems(recipe, reflected);
            for (var entry : reflected.entrySet()) {
                appendCappedCustomHit(task.custom, entry.getKey(),
                        new CustomRecipeHit(holder, Math.max(1, entry.getValue())), 6);
            }
        }
    }

    /** Builds or returns the cached per-RecipeManager reverse output index for vanilla &amp; custom recipes. */
    public static OutputRecipeIndex outputIndexFor(RecipeManager mgr, RegistryAccess access) {
        if (mgr == null || access == null) {
            return new OutputRecipeIndex(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
        }
        synchronized (OUTPUT_RECIPE_CACHE) {
            OutputRecipeIndex existing = OUTPUT_RECIPE_CACHE.get(mgr);
            if (existing != null) {
                return existing;
            }
            stepWarmup(mgr, access, Long.MAX_VALUE);
            OutputRecipeIndex built = OUTPUT_RECIPE_CACHE.get(mgr);
            return built != null ? built
                    : new OutputRecipeIndex(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
        }
    }

    private static void appendCappedRecipe(Map<Item, List<RecipeHolder<?>>> map,
                                           Item item, RecipeHolder<?> holder, int cap) {
        List<RecipeHolder<?>> list = map.computeIfAbsent(item, k -> new ArrayList<>(2));
        if (list.size() < cap) list.add(holder);
    }

    private static void appendCappedCustomHit(Map<Item, List<CustomRecipeHit>> map,
                                              Item item, CustomRecipeHit hit, int cap) {
        List<CustomRecipeHit> list = map.computeIfAbsent(item, k -> new ArrayList<>(2));
        if (list.size() < cap) list.add(hit);
    }

    private static Map<Item, List<RecipeHolder<?>>> freezeRecipeListMap(Map<Item, List<RecipeHolder<?>>> src) {
        Map<Item, List<RecipeHolder<?>>> out = new LinkedHashMap<>(src.size());
        for (var e : src.entrySet()) out.put(e.getKey(), List.copyOf(e.getValue()));
        return Collections.unmodifiableMap(out);
    }

    private static Map<Item, List<CustomRecipeHit>> freezeCustomListMap(Map<Item, List<CustomRecipeHit>> src) {
        Map<Item, List<CustomRecipeHit>> out = new LinkedHashMap<>(src.size());
        for (var e : src.entrySet()) out.put(e.getKey(), List.copyOf(e.getValue()));
        return Collections.unmodifiableMap(out);
    }

    /** Formats all custom/modpack RecipeType recipes producing {@code target} in O(1) via {@link #outputIndexFor}. */
    public static int appendCustomRecipes(RecipeManager mgr, RegistryAccess access, Item target,
                                          StringBuilder sb, int maxEntries) {
        if (mgr == null || access == null || target == null || target == Items.AIR || maxEntries <= 0) return 0;
        List<CustomRecipeHit> hits = outputIndexFor(mgr, access).custom().get(target);
        if (hits == null || hits.isEmpty()) return 0;
        int added = 0;
        for (CustomRecipeHit hit : hits) {
            net.minecraft.world.item.crafting.Recipe<?> recipe = hit.holder().value();
            ResourceLocation typeId = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
            String desc = describeCustomRecipeReflectively(typeId, recipe, access, hit.outCount(), hit.holder().id().toString());
            sb.append("  ").append(desc).append('\n');
            if (++added >= maxEntries) break;
        }
        return added;
    }

    /**
     * Introspects an arbitrary mod {@code Recipe<?>} instance using standard getters plus
     * reflective inspection for custom item, sized, fluid/chemical, energy, duration, and station hints.
     */
    public static String describeCustomRecipeReflectively(
            ResourceLocation typeId,
            Object recipe,
            RegistryAccess access,
            int outCountOverride,
            String fallbackId) {
        String typeLabel = typeId == null ? "custom" : typeId.toString();
        int outCount = outCountOverride > 0 ? outCountOverride : 1;
        if (recipe instanceof net.minecraft.world.item.crafting.Recipe<?> r && access != null) {
            try {
                ItemStack res = r.getResultItem(access);
                if (!res.isEmpty() && outCountOverride <= 0) {
                    outCount = Math.max(1, res.getCount());
                }
            } catch (RuntimeException error) {
                AMCP.LOG.warn("[AMCP] result count reflection error for {}: {}", typeLabel, error.toString());
            }
        }

        List<String> inputParts = new ArrayList<>();
        if (recipe instanceof net.minecraft.world.item.crafting.Recipe<?> r) {
            Map<Item, Integer> grouped = new LinkedHashMap<>();
            try {
                for (var ing : r.getIngredients()) {
                    if (ing == null || ing.isEmpty()) continue;
                    var stacks = ing.getItems();
                    if (stacks.length > 0) grouped.merge(stacks[0].getItem(), 1, Integer::sum);
                }
            } catch (RuntimeException error) {
                AMCP.LOG.warn("[AMCP] getIngredients skipped for {}: {}", typeLabel, error.toString());
            }
            for (var e : grouped.entrySet()) {
                inputParts.add(formatItemId(e.getKey()) + " x" + e.getValue());
            }
        }

        Set<String> extraInputs = new LinkedHashSet<>();
        for (String getter : List.of(
                "getInput", "getInputs", "getItemInput", "getItemInputs",
                "getMainInput", "getExtraInput", "getSecondaryInput",
                "getCatalyst", "getReagent", "getPedestalItems",
                "getFluidInput", "getFluidInputs", "getChemicalInput", "getGasInput")) {
            Object val = invokeNoArgReflective(recipe, getter);
            if (val != null) {
                collectReflectiveIngredientDescriptions(val, extraInputs, 0);
            }
        }
        if (inputParts.isEmpty() || extraInputs.stream().anyMatch(s -> s.contains("流体:") || s.contains("化学品:"))) {
            for (String extra : extraInputs) {
                if (inputParts.isEmpty() || extra.contains("流体:") || extra.contains("化学品:")) {
                    if (!inputParts.contains(extra)) inputParts.add(extra);
                }
            }
        }

        List<String> metaParts = new ArrayList<>();
        appendPositiveNumberMeta(recipe, metaParts, "FE", "getEnergy", "getEnergyRequired", "getSourceCost");
        appendPositiveNumberMeta(recipe, metaParts, "t", "getProcessingTime", "getDuration", "getCookingTime");
        appendPositiveNumberMeta(recipe, metaParts, "bar", "getPressure");

        String stationHint = findRecipeStationHint(typeId);
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(typeLabel).append(" x").append(outCount).append("] ");
        sb.append(inputParts.isEmpty() ? (fallbackId == null ? typeLabel : fallbackId) : String.join(", ", inputParts));
        if (!metaParts.isEmpty()) {
            sb.append(" (").append(String.join(", ", metaParts)).append(')');
        }
        if (!stationHint.isBlank()) {
            sb.append(" @").append(stationHint);
        }
        return sb.toString();
    }

    private static void collectReflectiveOutputItems(Object recipe, Map<Item, Integer> out) {
        if (recipe == null) return;
        List<OutputAccessor> accessors = OUTPUT_ACCESSOR_CACHE.computeIfAbsent(recipe.getClass(), cls -> {
            List<OutputAccessor> list = new ArrayList<>(2);
            for (String getter : List.of("getOutput", "getResult", "getOutputs", "getOutputDefinition", "getRollableResults")) {
                Optional<Method> m = resolveMethodCached(cls, getter);
                if (m.isPresent()) {
                    list.add(new OutputAccessor(true, m.get(), null));
                }
            }
            for (String fieldName : List.of("output", "result", "outputs", "results")) {
                Optional<Field> f = resolveFieldCached(cls, fieldName);
                if (f.isPresent()) {
                    list.add(new OutputAccessor(false, null, f.get()));
                }
            }
            return List.copyOf(list);
        });
        for (OutputAccessor acc : accessors) {
            Object val = acc.read(recipe);
            if (val != null) {
                extractOutputItems(val, out, 0);
            }
        }
    }

    private static void extractOutputItems(Object val, Map<Item, Integer> out, int depth) {
        if (val == null || depth > 2) return;
        if (val instanceof ItemStack st) {
            if (!st.isEmpty() && st.getItem() != Items.AIR) {
                out.merge(st.getItem(), Math.max(1, st.getCount()), Math::max);
            }
            return;
        }
        if (val instanceof java.util.Optional<?> opt) {
            opt.ifPresent(inner -> extractOutputItems(inner, out, depth + 1));
            return;
        }
        if (val instanceof Iterable<?> it) {
            for (Object elem : it) {
                extractOutputItems(elem, out, depth + 1);
            }
            return;
        }
        Object stackGetter = invokeNoArgReflective(val, "getStack");
        if (stackGetter instanceof ItemStack st && !st.isEmpty() && st.getItem() != Items.AIR) {
            out.merge(st.getItem(), Math.max(1, st.getCount()), Math::max);
        }
    }

    private static void collectReflectiveIngredientDescriptions(Object val, Set<String> out, int depth) {
        if (val == null || depth > 3 || out.size() >= 8) return;
        if (val instanceof java.util.Optional<?> opt) {
            if (opt.isPresent()) collectReflectiveIngredientDescriptions(opt.get(), out, depth + 1);
            return;
        }
        if (val instanceof net.minecraft.world.item.crafting.Ingredient ing) {
            if (!ing.isEmpty()) {
                ItemStack[] stacks = ing.getItems();
                if (stacks.length > 0) {
                    out.add(formatItemId(stacks[0].getItem()) + " x" + Math.max(1, stacks[0].getCount()));
                }
            }
            return;
        }
        if (val instanceof ItemStack st) {
            if (!st.isEmpty()) out.add(formatItemId(st.getItem()) + " x" + st.getCount());
            return;
        }
        if (val instanceof Item it) {
            if (it != Items.AIR) out.add(formatItemId(it) + " x1");
            return;
        }
        if (val instanceof Iterable<?> it) {
            for (Object elem : it) {
                collectReflectiveIngredientDescriptions(elem, out, depth + 1);
            }
            return;
        }
        if (val.getClass().isArray()) {
            int len = java.lang.reflect.Array.getLength(val);
            for (int i = 0; i < Math.min(len, 6); i++) {
                collectReflectiveIngredientDescriptions(java.lang.reflect.Array.get(val, i), out, depth + 1);
            }
            return;
        }
        // Handle SizedIngredient / custom wrappers exposing getItems() / ingredient() + count()
        Object innerIng = invokeNoArgReflective(val, "ingredient");
        Object countObj = invokeNoArgReflective(val, "count");
        if (innerIng instanceof net.minecraft.world.item.crafting.Ingredient ing && !ing.isEmpty()) {
            ItemStack[] stacks = ing.getItems();
            if (stacks.length > 0) {
                int cnt = countObj instanceof Number n ? Math.max(1, n.intValue()) : 1;
                out.add(formatItemId(stacks[0].getItem()) + " x" + cnt);
                return;
            }
        }
        Object itemsObj = invokeNoArgReflective(val, "getItems");
        if (itemsObj instanceof ItemStack[] stacks && stacks.length > 0) {
            int cnt = countObj instanceof Number n ? Math.max(1, n.intValue()) : Math.max(1, stacks[0].getCount());
            out.add(formatItemId(stacks[0].getItem()) + " x" + cnt);
            return;
        }
        // Handle fluid/chemical ingredients cleanly by class name + getFluids/getAmount/getRepresentations
        String clsLower = val.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (clsLower.contains("fluid") || clsLower.contains("chemical") || clsLower.contains("gas")) {
            Object reps = invokeNoArgReflective(val, "getRepresentations");
            if (reps instanceof Iterable<?> repIt) {
                for (Object rep : repIt) {
                    String tag = clsLower.contains("fluid") ? "流体:" : "化学品:";
                    String repStr = formatFluidOrChemStack(rep);
                    if (!repStr.isBlank()) out.add(tag + repStr);
                    break;
                }
                return;
            }
            String repStr = formatFluidOrChemStack(val);
            if (!repStr.isBlank()) {
                out.add((clsLower.contains("fluid") ? "流体:" : "化学品:") + repStr);
            }
        }
    }

    private static String formatFluidOrChemStack(Object obj) {
        if (obj == null) return "";
        Object amount = invokeNoArgReflective(obj, "getAmount");
        Object fluid = invokeNoArgReflective(obj, "getFluid");
        String name = fluid != null ? String.valueOf(fluid) : obj.toString();
        if (fluid != null) {
            try {
                @SuppressWarnings("unchecked")
                var key = BuiltInRegistries.FLUID.getKey((net.minecraft.world.level.material.Fluid) fluid);
                if (key != null) name = key.toString();
            } catch (ClassCastException ignored) {
                Object typeObj = invokeNoArgReflective(obj, "getType");
                if (typeObj != null) name = String.valueOf(typeObj);
            }
        }
        return amount instanceof Number n ? name + " " + n.longValue() + "mB" : name;
    }

    private static void appendPositiveNumberMeta(Object target, List<String> metaParts, String unit, String... methods) {
        for (String m : methods) {
            Object val = invokeNoArgReflective(target, m);
            if (val instanceof Number n && n.doubleValue() > 0) {
                long rounded = Math.round(n.doubleValue());
                metaParts.add((rounded == n.doubleValue() ? Long.toString(rounded) : n.toString()) + unit);
                return;
            }
        }
    }

    private static String findRecipeStationHint(ResourceLocation typeId) {
        if (typeId == null) return "";
        String ns = typeId.getNamespace();
        if ("minecraft".equals(ns)) return "";
        String path = typeId.getPath();
        String stem = path.replaceAll("(ing|ifying|tion)$", "");
        if (stem.length() < 4) stem = path;
        try {
            for (ResourceLocation blockId : BuiltInRegistries.BLOCK.keySet()) {
                if (!ns.equals(blockId.getNamespace())) continue;
                String bPath = blockId.getPath();
                if (bPath.contains(path) || bPath.contains(stem)) {
                    return blockId.toString();
                }
            }
        } catch (RuntimeException error) {
            AMCP.LOG.warn("[AMCP] station lookup skipped for {}: {}", typeId, error.toString());
        }
        return "";
    }

    private static Optional<Method> resolveMethodCached(Class<?> cls, String methodName) {
        Map<String, Optional<Method>> perClass = METHOD_CACHE.computeIfAbsent(cls, k -> new ConcurrentHashMap<>());
        return perClass.computeIfAbsent(methodName, name -> {
            try {
                Method method = cls.getMethod(name);
                method.setAccessible(true);
                return Optional.of(method);
            } catch (NoSuchMethodException | SecurityException error) {
                return Optional.empty();
            }
        });
    }

    private static Optional<Field> resolveFieldCached(Class<?> cls, String fieldName) {
        Map<String, Optional<Field>> perClass = FIELD_CACHE.computeIfAbsent(cls, k -> new ConcurrentHashMap<>());
        return perClass.computeIfAbsent(fieldName, name -> {
            for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Field field = c.getDeclaredField(name);
                    field.setAccessible(true);
                    return Optional.of(field);
                } catch (NoSuchFieldException | SecurityException error) {
                    if (c.getSuperclass() == null || c.getSuperclass() == Object.class) {
                        return Optional.empty();
                    }
                }
            }
            return Optional.empty();
        });
    }

    private static Object invokeNoArgReflective(Object target, String methodName) {
        if (target == null) return null;
        Optional<Method> cached = resolveMethodCached(target.getClass(), methodName);
        if (cached.isEmpty()) return null;
        try {
            return cached.get().invoke(target);
        } catch (ReflectiveOperationException error) {
            return null;
        }
    }

    private static Object readFieldReflective(Object target, String fieldName) {
        if (target == null) return null;
        Optional<Field> cached = resolveFieldCached(target.getClass(), fieldName);
        if (cached.isEmpty()) return null;
        try {
            return cached.get().get(target);
        } catch (ReflectiveOperationException error) {
            return null;
        }
    }

    private static String formatItemId(Item item) {
        if (item == null || item == Items.AIR) return "air";
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        return "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
    }

    public static TargetSpec resolveTargetSpec(String rawTarget) {
        String clean = rawTarget == null ? "" : rawTarget.strip();
        if (clean.isBlank()) {
            return new TargetSpec("", "", TargetKind.BLOCK_OR_ITEM, Set.of(), Set.of(), Set.of(), null, null);
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        if ("log".equals(lower) || "logs".equals(lower) || "wood".equals(lower)
                || "原木".equals(lower) || "木头".equals(lower) || "树木".equals(lower)) {
            Set<Block> allLogs = new LinkedHashSet<>();
            addTagBlocks(BlockTags.LOGS, allLogs);
            addTagBlocks(TAG_COMMON_LOGS, allLogs);
            addTagBlocks(TAG_FORGE_LOGS, allLogs);
            return new TargetSpec("#minecraft:logs", clean, TargetKind.TAG,
                    Set.copyOf(allLogs), Set.of(), Set.of(), BlockTags.LOGS, ItemTags.LOGS);
        }
        if ("plank".equals(lower) || "planks".equals(lower) || "木板".equals(lower)) {
            return new TargetSpec("#minecraft:planks", clean, TargetKind.TAG,
                    Set.of(), Set.of(), Set.of(), BlockTags.PLANKS, ItemTags.PLANKS);
        }
        if ("ore".equals(lower) || "ores".equals(lower) || "矿".equals(lower)
                || "矿石".equals(lower) || "矿物".equals(lower)) {
            boolean hasCommon = BuiltInRegistries.BLOCK.getTagOrEmpty(TAG_COMMON_ORES).iterator().hasNext();
            boolean hasForge = BuiltInRegistries.BLOCK.getTagOrEmpty(TAG_FORGE_ORES).iterator().hasNext();
            TagKey<Block> oreBlockTag = (hasCommon || !hasForge) ? TAG_COMMON_ORES : TAG_FORGE_ORES;
            String tagName = (hasCommon || !hasForge) ? "c" : "forge";
            TagKey<Item> itemOres = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(tagName, "ores"));
            Set<Block> allOres = new LinkedHashSet<>();
            addTagBlocks(TAG_COMMON_ORES, allOres);
            addTagBlocks(TAG_FORGE_ORES, allOres);
            return new TargetSpec("#" + tagName + ":ores", clean, TargetKind.TAG,
                    Set.copyOf(allOres), Set.of(), Set.of(), oreBlockTag, itemOres);
        }
        if ("grave".equals(lower) || "graves".equals(lower) || "tombstone".equals(lower)
                || lower.contains("坟墓") || lower.contains("墓碑")) {
            Set<Block> graveBlocks = new LinkedHashSet<>();
            for (Block b : BuiltInRegistries.BLOCK) {
                if (ModpackPlayerBridge.isPlayerGraveBlock(b)) {
                    graveBlocks.add(b);
                }
            }
            return new TargetSpec("tombstone:grave", clean, TargetKind.BLOCK_OR_ITEM,
                    Set.copyOf(graveBlocks), Set.of(), Set.of(), null, null);
        }
        if (lower.startsWith("entity:")) {
            String entRaw = lower.substring("entity:".length()).strip();
            ResourceLocation rl = ResourceLocation.tryParse(entRaw.contains(":") ? entRaw : "minecraft:" + entRaw);
            Set<EntityType<?>> entities = new LinkedHashSet<>();
            Set<Item> entityDropItems = new LinkedHashSet<>();
            if (rl != null) {
                BuiltInRegistries.ENTITY_TYPE.getOptional(rl).ifPresent(entities::add);
            }
            addDerivedDropsForEntities(entities, entityDropItems);
            String canonical = "entity:" + (rl != null ? rl : entRaw);
            return new TargetSpec(canonical, clean, TargetKind.ENTITY, Set.of(),
                    Set.copyOf(entityDropItems), Set.copyOf(entities), null, null);
        }
        if ("#c:ores".equals(lower) || "#forge:ores".equals(lower)) {
            TagKey<Block> oreBlockTag = "#forge:ores".equals(lower) ? TAG_FORGE_ORES : TAG_COMMON_ORES;
            String tagNs = "#forge:ores".equals(lower) ? "forge" : "c";
            TagKey<Item> itemOres = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(tagNs, "ores"));
            Set<Block> allOres = new LinkedHashSet<>();
            addTagBlocks(TAG_COMMON_ORES, allOres);
            addTagBlocks(TAG_FORGE_ORES, allOres);
            addTagBlocks(BlockTags.COAL_ORES, allOres);
            addTagBlocks(BlockTags.IRON_ORES, allOres);
            addTagBlocks(BlockTags.COPPER_ORES, allOres);
            addTagBlocks(BlockTags.GOLD_ORES, allOres);
            addTagBlocks(BlockTags.REDSTONE_ORES, allOres);
            addTagBlocks(BlockTags.EMERALD_ORES, allOres);
            addTagBlocks(BlockTags.LAPIS_ORES, allOres);
            addTagBlocks(BlockTags.DIAMOND_ORES, allOres);
            allOres.add(Blocks.ANCIENT_DEBRIS);
            return new TargetSpec(lower, clean, TargetKind.TAG,
                    Set.copyOf(allOres), Set.of(), Set.of(), oreBlockTag, itemOres);
        }
        if ((lower.startsWith("#") || !lower.contains(" ")) && lower.endsWith(":*")) {
            String ns = (lower.startsWith("#")
                    ? lower.substring(1, lower.length() - 2)
                    : lower.substring(0, lower.length() - 2)).strip();
            if (!ns.isEmpty()) {
                Set<Block> nsBlocks = new LinkedHashSet<>();
                for (Block b : BuiltInRegistries.BLOCK) {
                    if (b == Blocks.AIR) continue;
                    if (ns.equals(BuiltInRegistries.BLOCK.getKey(b).getNamespace())) {
                        nsBlocks.add(b);
                    }
                }
                Set<Item> nsItems = new LinkedHashSet<>();
                for (Item it : BuiltInRegistries.ITEM) {
                    if (it == Items.AIR) continue;
                    if (ns.equals(BuiltInRegistries.ITEM.getKey(it).getNamespace())) {
                        nsItems.add(it);
                    }
                }
                return new TargetSpec("#" + ns + ":*", clean, TargetKind.TAG,
                        Set.copyOf(nsBlocks), Set.copyOf(nsItems), Set.of(), null, null);
            }
        }
        if (lower.startsWith("#")) {
            String tagStr = lower.substring(1).strip();
            ResourceLocation tagRl = ResourceLocation.tryParse(tagStr.contains(":") ? tagStr : "minecraft:" + tagStr);
            TagKey<Block> bTag = tagRl == null ? null : TagKey.create(Registries.BLOCK, tagRl);
            TagKey<Item> iTag = tagRl == null ? null : TagKey.create(Registries.ITEM, tagRl);
            String canonical = "#" + (tagRl != null ? tagRl : tagStr);
            return new TargetSpec(canonical, clean, TargetKind.TAG, Set.of(), Set.of(), Set.of(), bTag, iTag);
        }

        String resolved = ItemResolver.resolvePure(clean, ModpackRegistryAdapter::isRegisteredItem);
        String nsId = resolved.contains(":") ? resolved : "minecraft:" + resolved;
        ResourceLocation rl = ResourceLocation.tryParse(nsId);

        Set<Block> blocks = new LinkedHashSet<>();
        Set<Item> items = new LinkedHashSet<>();
        Set<EntityType<?>> entities = new LinkedHashSet<>();

        if (rl != null) {
            Block exactBlock = BuiltInRegistries.BLOCK.getOptional(rl).orElse(null);
            if (exactBlock != null && exactBlock != Blocks.AIR) {
                blocks.add(exactBlock);
            }
            Item exactItem = BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
            if (exactItem != null && exactItem != Items.AIR) {
                items.add(exactItem);
                if (exactItem instanceof BlockItem bi && bi.getBlock() != Blocks.AIR) {
                    blocks.add(bi.getBlock());
                }
            }
            addDerivedSources(rl, blocks, entities);
        }
        // Fallback when raw input itself is an exact block or entity id.
        ResourceLocation rawRl = ResourceLocation.tryParse(lower.contains(":") ? lower : "minecraft:" + lower);
        if (rawRl != null && !rawRl.equals(rl)) {
            Block rawBlock = BuiltInRegistries.BLOCK.getOptional(rawRl).orElse(null);
            if (rawBlock != null && rawBlock != Blocks.AIR) blocks.add(rawBlock);
            Item rawItem = BuiltInRegistries.ITEM.getOptional(rawRl).orElse(null);
            if (rawItem != null && rawItem != Items.AIR) {
                items.add(rawItem);
                if (rawItem instanceof BlockItem bi && bi.getBlock() != Blocks.AIR) blocks.add(bi.getBlock());
            }
            if (blocks.isEmpty() && items.isEmpty()) {
                BuiltInRegistries.ENTITY_TYPE.getOptional(rawRl).ifPresent(entities::add);
            }
        }
        if (blocks.isEmpty() && items.isEmpty() && entities.isEmpty() && rl != null) {
            BuiltInRegistries.ENTITY_TYPE.getOptional(rl).ifPresent(entities::add);
        }
        boolean pureEntityTarget = !entities.isEmpty() && blocks.isEmpty() && items.isEmpty();
        if (!entities.isEmpty()) {
            addDerivedDropsForEntities(entities, items);
        }
        String canonical = pureEntityTarget
                ? "entity:" + BuiltInRegistries.ENTITY_TYPE.getKey(entities.iterator().next())
                : (rl != null ? rl.toString() : nsId);
        TargetKind kind = pureEntityTarget ? TargetKind.ENTITY : TargetKind.BLOCK_OR_ITEM;
        return new TargetSpec(canonical, clean, kind,
                Set.copyOf(blocks), Set.copyOf(items), Set.copyOf(entities), null, null);
    }

    private static void addDerivedDropsForEntities(Set<EntityType<?>> entities, Set<Item> items) {
        if (entities == null || entities.isEmpty()) return;
        for (EntityType<?> et : entities) {
            ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(et);
            String entTag = "entity:" + key;
            for (var entry : ITEM_DROP_SOURCES.entrySet()) {
                if (entry.getValue().contains(entTag)) {
                    ResourceLocation itemRl = ResourceLocation.tryParse(entry.getKey());
                    if (itemRl != null) {
                        Item item = BuiltInRegistries.ITEM.getOptional(itemRl).orElse(null);
                        if (item != null && item != Items.AIR) items.add(item);
                    }
                }
            }
            String path = key.getPath();
            if ("cow".equals(path) || "mooshroom".equals(path)) {
                items.add(Items.LEATHER);
                items.add(Items.BEEF);
                items.add(Items.COOKED_BEEF);
            } else if ("sheep".equals(path)) {
                items.add(Items.MUTTON);
                items.add(Items.COOKED_MUTTON);
                items.add(Items.WHITE_WOOL);
            } else if ("pig".equals(path)) {
                items.add(Items.PORKCHOP);
                items.add(Items.COOKED_PORKCHOP);
            } else if ("chicken".equals(path)) {
                items.add(Items.CHICKEN);
                items.add(Items.COOKED_CHICKEN);
                items.add(Items.FEATHER);
            } else if ("rabbit".equals(path)) {
                items.add(Items.RABBIT);
                items.add(Items.RABBIT_HIDE);
                items.add(Items.RABBIT_FOOT);
            } else if ("phantom".equals(path)) {
                items.add(Items.PHANTOM_MEMBRANE);
            }
        }
    }

    private static void addDerivedSources(ResourceLocation itemRl, Set<Block> blocks, Set<EntityType<?>> entities) {
        List<String> mapped = ITEM_DROP_SOURCES.get(itemRl.toString());
        if (mapped != null) {
            for (String src : mapped) {
                if (src.startsWith("entity:")) {
                    ResourceLocation erl = ResourceLocation.tryParse(src.substring("entity:".length()));
                    if (erl != null) BuiltInRegistries.ENTITY_TYPE.getOptional(erl).ifPresent(entities::add);
                } else {
                    ResourceLocation brl = ResourceLocation.tryParse(src);
                    if (brl != null) {
                        Block b = BuiltInRegistries.BLOCK.getOptional(brl).orElse(null);
                        if (b != null && b != Blocks.AIR) blocks.add(b);
                    }
                }
            }
        }
        String ns = itemRl.getNamespace();
        String path = itemRl.getPath();
        Set<String> materialNames = new LinkedHashSet<>();
        if (path.startsWith("raw_")) {
            materialNames.add(path.substring("raw_".length()));
        } else if (path.endsWith("_ingot") || path.endsWith("_gem") || path.endsWith("_shard")
                || path.endsWith("_crystal") || path.endsWith("_dust")) {
            int idx = path.lastIndexOf('_');
            if (idx > 0) {
                materialNames.add(path.substring(0, idx));
            }
        } else if ("coal".equals(path) || "diamond".equals(path) || "emerald".equals(path)
                || "redstone".equals(path) || "quartz".equals(path) || "ancient_debris".equals(path)
                || "fluorite".equals(path) || "sulfur".equals(path) || "saltpeter".equals(path)) {
            materialNames.add(path);
        } else if ("lapis_lazuli".equals(path)) {
            materialNames.add("lapis");
        } else if ("copper_ingot".equals(path) || "raw_copper".equals(path)) {
            materialNames.add("copper");
        }

        for (String mat : materialNames) {
            if (mat.isBlank()) continue;
            addBlockIfPresent(ResourceLocation.fromNamespaceAndPath(ns, mat + "_ore"), blocks);
            addBlockIfPresent(ResourceLocation.fromNamespaceAndPath(ns, "deepslate_" + mat + "_ore"), blocks);
            if (!"minecraft".equals(ns)) {
                addBlockIfPresent(ResourceLocation.fromNamespaceAndPath("minecraft", mat + "_ore"), blocks);
                addBlockIfPresent(ResourceLocation.fromNamespaceAndPath("minecraft", "deepslate_" + mat + "_ore"), blocks);
            }
            addTagBlocks(TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c", "ores/" + mat)), blocks);
            addTagBlocks(TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("forge", "ores/" + mat)), blocks);
            addMatchingTaggedOreBlocks(TAG_COMMON_ORES, mat, blocks);
            addMatchingTaggedOreBlocks(TAG_FORGE_ORES, mat, blocks);
        }
    }

    private static void addTagBlocks(TagKey<Block> tagKey, Set<Block> blocks) {
        for (Holder<Block> holder : BuiltInRegistries.BLOCK.getTagOrEmpty(tagKey)) {
            Block b = holder.value();
            if (b != null && b != Blocks.AIR) {
                blocks.add(b);
            }
        }
    }

    private static void addMatchingTaggedOreBlocks(TagKey<Block> tagKey, String material, Set<Block> blocks) {
        String matSuffix = material + "_ore";
        String matPrefix = "ore_" + material;
        String matInfix = "_" + material + "_ore";
        for (Holder<Block> holder : BuiltInRegistries.BLOCK.getTagOrEmpty(tagKey)) {
            Block b = holder.value();
            if (b == null || b == Blocks.AIR) continue;
            String p = BuiltInRegistries.BLOCK.getKey(b).getPath().toLowerCase(Locale.ROOT);
            if (p.equals(matSuffix) || p.startsWith(matPrefix) || p.endsWith(matInfix) || p.contains(matInfix + "_")) {
                blocks.add(b);
            }
        }
    }

    private static void addBlockIfPresent(ResourceLocation id, Set<Block> blocks) {
        Block b = BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
        if (b != null && b != Blocks.AIR) {
            blocks.add(b);
        }
    }
}
