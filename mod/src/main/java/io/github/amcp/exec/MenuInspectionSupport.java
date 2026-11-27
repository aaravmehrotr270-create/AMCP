package io.github.amcp.exec;

import io.github.amcp.AMCP;
import io.github.amcp.ModpackRegistryAdapter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.BrewingStandMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.FurnaceFuelSlot;
import net.minecraft.world.inventory.FurnaceResultSlot;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.MerchantResultSlot;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Pure formatting and read-only inspection helpers for open {@link AbstractContainerMenu} GUIs,
 * block state diffs, and nearby item drops. Extracted from {@link InteractActuator}.
 */
final class MenuInspectionSupport {
    private static final Field MENU_DATA_SLOTS_FIELD = resolveMenuDataSlotsField();

    private MenuInspectionSupport() {
    }

    static ClickType parseClickType(String raw) {
        if (raw == null || raw.isBlank()) return ClickType.PICKUP;
        try {
            return ClickType.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    static String formatMenuState(ServerPlayer bot, AbstractContainerMenu menu, BlockPos pos) {
        String menuTypeName;
        try {
            ResourceLocation key = BuiltInRegistries.MENU.getKey(menu.getType());
            menuTypeName = key != null ? key.toString() : menu.getClass().getSimpleName();
        } catch (UnsupportedOperationException error) {
            menuTypeName = menu.getClass().getSimpleName();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("menu=").append(menuTypeName);
        if (pos != null) sb.append("@(").append(pos.toShortString()).append(')');
        sb.append(" totalSlots=").append(menu.slots.size());
        ItemStack carried = menu.getCarried();
        if (!carried.isEmpty()) {
            sb.append(" carried=").append(BuiltInRegistries.ITEM.getKey(carried.getItem()))
                    .append('*').append(carried.getCount());
        }

        int containerCount = 0;
        int containerEmpty = 0;
        int firstEmptyContainerSlot = -1;
        int lastContainerSlot = -1;
        List<String> containerItems = new ArrayList<>();
        List<String> playerItems = new ArrayList<>();
        int maxShownPerSection = 40;

        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.getSlot(i);
            boolean isPlayer = bot != null && slot.container == bot.getInventory();
            ItemStack st = slot.getItem();
            if (!isPlayer) {
                containerCount++;
                lastContainerSlot = i;
                if (st.isEmpty()) {
                    containerEmpty++;
                    if (firstEmptyContainerSlot < 0) firstEmptyContainerSlot = i;
                } else if (containerItems.size() < maxShownPerSection) {
                    containerItems.add("[" + i + "]=" + BuiltInRegistries.ITEM.getKey(st.getItem()) + "*" + st.getCount());
                } else if (containerItems.size() == maxShownPerSection) {
                    containerItems.add("...");
                }
            } else if (!st.isEmpty()) {
                if (playerItems.size() < maxShownPerSection) {
                    playerItems.add("[" + i + "]=" + BuiltInRegistries.ITEM.getKey(st.getItem()) + "*" + st.getCount());
                } else if (playerItems.size() == maxShownPerSection) {
                    playerItems.add("...");
                }
            }
        }
        if (containerCount > 0) {
            sb.append(" containerSlots=0..").append(lastContainerSlot)
                    .append("(count=").append(containerCount)
                    .append(", empty=").append(containerEmpty);
            if (firstEmptyContainerSlot >= 0) {
                sb.append(", firstEmpty=").append(firstEmptyContainerSlot);
            }
            sb.append(')');
            String rolesSummary = summarizeContainerSlotRoles(menu, bot);
            if (!rolesSummary.isBlank()) {
                sb.append(" slotRoles=[").append(rolesSummary).append(']');
            }
        }
        sb.append(" items=").append(containerItems);
        if (menu.slots.isEmpty()) {
            String lowerType = menuTypeName.toLowerCase(Locale.ROOT);
            if (lowerType.contains("waystone")) {
                sb.append(" (非槽位界面；石碑已激活，请用 map(\"list\",\"\") 与 map(\"tp\",\"石碑名\",\"\") 传送)");
            } else {
                sb.append(" (非槽位模组自定义界面，无容器物品槽)");
            }
        }
        if (!playerItems.isEmpty()) {
            sb.append(" playerSlots=").append(playerItems);
        }
        if (menu instanceof MerchantMenu merchant) {
            var offers = merchant.getOffers();
            if (offers != null && !offers.isEmpty()) {
                List<String> offerList = new ArrayList<>();
                int maxOffers = Math.min(12, offers.size());
                for (int i = 0; i < maxOffers; i++) {
                    MerchantOffer o = offers.get(i);
                    String costA = formatOfferStack(o.getCostA());
                    String costB = o.getCostB().isEmpty() ? "" : "+" + formatOfferStack(o.getCostB());
                    String res = formatOfferStack(o.getResult());
                    offerList.add("[" + i + "]" + (o.isOutOfStock() ? "(缺货)" : "") + ":" + costA + costB + "->" + res);
                }
                sb.append(" offers=").append(offerList);
            }
        }
        int[] dataValues = readMenuDataSlots(menu);
        if (dataValues.length > 0) {
            if (menu instanceof AbstractFurnaceMenu && dataValues.length >= 4) {
                int pct = dataValues[3] > 0 ? Math.max(0, Math.min(100, (dataValues[2] * 100) / dataValues[3])) : 0;
                sb.append(" furnace={burn=").append(dataValues[0]).append('/').append(dataValues[1])
                        .append(", progress=").append(dataValues[2]).append('/').append(dataValues[3])
                        .append(" (").append(pct).append("%)}");
            } else if (menu instanceof BrewingStandMenu && dataValues.length >= 2) {
                sb.append(" brewing={brewTime=").append(dataValues[0]).append(", fuel=").append(dataValues[1]).append('}');
            }
            sb.append(" dataSlots=").append(formatDataSlotsList(dataValues));
        }
        if (pos != null && bot != null && bot.level() instanceof ServerLevel sl && sl.isLoaded(pos)) {
            String machineState = ModpackRegistryAdapter.describeBlockMachineState(sl, pos);
            if (!machineState.isBlank()) {
                sb.append(" machine={").append(machineState).append('}');
            }
        }
        return sb.toString();
    }

    /** Classifies the semantic role of a single non-player container GUI slot safely without mutating state. */
    static String classifyContainerSlotRole(Slot slot) {
        if (slot == null) return "INPUT";
        if (slot instanceof ResultSlot
                || slot instanceof FurnaceResultSlot
                || slot instanceof MerchantResultSlot) {
            return "OUTPUT";
        }
        if (slot instanceof FurnaceFuelSlot) {
            return "FUEL";
        }
        String cls = slot.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (cls.contains("result") || cls.contains("output")) return "OUTPUT";
        if (cls.contains("fuel")) return "FUEL";
        if (cls.contains("upgrade") || cls.contains("augment") || cls.contains("filter") || cls.contains("card")) {
            return "UPGRADE";
        }
        if (cls.contains("energy") || cls.contains("battery") || cls.contains("charge") || cls.contains("power")) {
            return "ENERGY";
        }
        if (cls.contains("fluid") || cls.contains("tank") || cls.contains("bucket")) {
            return "FLUID";
        }
        if (slot.container instanceof CraftingContainer) {
            return "CRAFT";
        }
        if (slot.getItem().isEmpty()) {
            try {
                boolean acceptsStone = slot.mayPlace(new ItemStack(Items.STONE));
                boolean acceptsIron = slot.mayPlace(new ItemStack(Items.IRON_INGOT));
                boolean acceptsCoal = slot.mayPlace(new ItemStack(Items.COAL));
                if (!acceptsStone && !acceptsIron && !acceptsCoal) {
                    return "RESTRICTED";
                }
            } catch (RuntimeException error) {
                AMCP.LOG.warn("[AMCP] mayPlace probe failed for {}: {}", cls, error.toString());
            }
        }
        return "INPUT";
    }

    /** Compresses contiguous non-player slot roles into compact ranges (e.g. {@code 0:OUTPUT, 1-9:CRAFT}). */
    static String summarizeContainerSlotRoles(AbstractContainerMenu menu, ServerPlayer bot) {
        if (menu == null || menu.slots.isEmpty()) return "";
        List<String> indexedRoles = new ArrayList<>();
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.getSlot(i);
            boolean isPlayer = bot != null && slot.container == bot.getInventory();
            indexedRoles.add(isPlayer ? null : classifyContainerSlotRole(slot));
        }
        return SlotRoleFormat.compressSlotRoles(indexedRoles);
    }

    private static Field resolveMenuDataSlotsField() {
        try {
            Field f = AbstractContainerMenu.class.getDeclaredField("dataSlots");
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException e) {
            AMCP.LOG.warn("[AMCP] failed to bind AbstractContainerMenu.dataSlots: {}", e.toString());
            return null;
        }
    }

    private static int[] readMenuDataSlots(AbstractContainerMenu menu) {
        if (menu == null || MENU_DATA_SLOTS_FIELD == null) return new int[0];
        try {
            Object raw = MENU_DATA_SLOTS_FIELD.get(menu);
            if (!(raw instanceof List<?> list) || list.isEmpty()) return new int[0];
            int limit = Math.min(16, list.size());
            int[] values = new int[limit];
            int count = 0;
            for (int i = 0; i < limit; i++) {
                if (list.get(i) instanceof DataSlot ds) {
                    values[count++] = ds.get();
                }
            }
            if (count == limit) return values;
            return Arrays.copyOf(values, count);
        } catch (IllegalAccessException | RuntimeException e) {
            AMCP.LOG.warn("[AMCP] readMenuDataSlots failed: {}", e.toString());
            return new int[0];
        }
    }

    private static String formatDataSlotsList(int[] values) {
        List<String> parts = new ArrayList<>();
        if (values.length <= 8) {
            for (int i = 0; i < values.length; i++) {
                parts.add(i + ":" + values[i]);
            }
        } else {
            for (int i = 0; i < values.length; i++) {
                if (values[i] != 0) parts.add(i + ":" + values[i]);
            }
            if (parts.isEmpty()) {
                for (int i = 0; i < 4; i++) parts.add(i + ":" + values[i]);
            }
            parts.add("total=" + values.length);
        }
        return parts.toString();
    }

    static String formatBlockStateDiff(BlockState before, BlockState after) {
        if (before == null && after == null) return "unknown";
        if (before == null) return "none -> " + formatCompactBlockState(after);
        if (after == null) return formatCompactBlockState(before) + " -> none";
        if (before.equals(after)) return "unchanged";
        return formatCompactBlockState(before) + " -> " + formatCompactBlockState(after);
    }

    private static String formatCompactBlockState(BlockState state) {
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (state.getValues().isEmpty()) return id.toString();
        StringBuilder sb = new StringBuilder(id.toString()).append('[');
        boolean first = true;
        int shown = 0;
        for (var entry : state.getValues().entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(entry.getKey().getName()).append('=').append(propertyValueName(entry.getKey(), entry.getValue()));
            if (++shown >= 4) break;
        }
        sb.append(']');
        return sb.toString();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String propertyValueName(Property prop, Comparable val) {
        return prop.getName(val);
    }

    static Set<UUID> snapshotNearbyDropIds(ServerLevel level, BlockPos center, double radius) {
        Set<UUID> ids = new HashSet<>();
        AABB box = new AABB(center).inflate(radius);
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box, Entity::isAlive)) {
            ids.add(item.getUUID());
        }
        return ids;
    }

    static List<String> collectNewNearbyDrops(ServerLevel level, BlockPos center, double radius, Set<UUID> beforeIds) {
        List<String> added = new ArrayList<>();
        AABB box = new AABB(center).inflate(radius);
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box, Entity::isAlive)) {
            if (beforeIds != null && beforeIds.contains(item.getUUID())) continue;
            ItemStack st = item.getItem();
            if (!st.isEmpty()) {
                added.add(BuiltInRegistries.ITEM.getKey(st.getItem()) + "*" + st.getCount());
            }
        }
        return added;
    }

    private static String formatOfferStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "empty";
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath() + "*" + stack.getCount();
    }
}
