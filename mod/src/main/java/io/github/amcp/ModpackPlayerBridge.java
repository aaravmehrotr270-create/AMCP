package io.github.amcp;

import io.github.amcp.spi.ModpackCapabilityRegistry;
import io.github.amcp.spi.ModpackSpi;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BundleItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reflection-based soft bridge for modpack player extensions and portable storage:
 * WispForest Accessories (and Curios/Trinkets compat layers), MrCrayfish Backpacked,
 * Inmis backpacks, vanilla Shulker Boxes / Bundles, and generic ItemHandler / menu-backed bags.
 * Safe in vanilla/dev environments where optional mods are absent.
 */
public final class ModpackPlayerBridge {

    private static final long AUTO_STOW_SUPPRESS_TICKS = 300L;
    private static final Map<UUID, Long> AUTO_STOW_SUPPRESS_UNTIL = new ConcurrentHashMap<>();

    private static final boolean ACCESSORIES_AVAILABLE;
    private static final Method ACC_CAP_GET_OPT;
    private static final Method ACC_CAP_GET_ALL_EQUIPPED;
    private static final Method ACC_CAP_GET_CONTAINERS;
    private static final Method ACC_CAP_EQUIP;
    private static final Method ACC_CAP_UPDATE;
    private static final Method ACC_API_IS_VALID;
    private static final Method ACC_API_VALID_SLOTS;
    private static final Method SLOT_ENTRY_REF;
    private static final Method SLOT_ENTRY_STACK;
    private static final Method SLOT_REF_NAME;
    private static final Method SLOT_REF_INDEX;
    private static final Method SLOT_TYPE_NAME;
    private static final Method CONTAINER_GET_ACCESSORIES;
    private static final Method CONTAINER_MARK_CHANGED;
    private static final Method CONTAINER_UPDATE;

    private static final boolean BACKPACKED_AVAILABLE;
    private static final Method BP_GET_FIRST_STACK;
    private static final Method BP_EQUIP;
    private static final Method BP_REMOVE_ALL;
    private static final Class<?> BP_INV_ACCESS_CLASS;
    private static final Method BP_GET_INV;
    private static final Method BP_SAVE_TO_STACK;

    private static final boolean INMIS_AVAILABLE;
    private static final Class<?> INMIS_BACKPACK_ITEM_CLASS;
    private static final Class<?> INMIS_ENDER_BACKPACK_CLASS;
    private static final Method INMIS_OPEN_SCREEN;
    private static final Method INMIS_GET_OR_CREATE_COMPONENT;
    private static final Method INMIS_COMP_STACKS;

    private static final boolean CURIOS_AVAILABLE;
    private static final Method CURIOS_GET_INVENTORY;
    private static final Method CURIOS_GET_ITEM_SLOTS;
    private static final Method CURIOS_HANDLER_GET_CURIOS;
    private static final Method CURIOS_STACKS_HANDLER_GET_STACKS;
    private static final Method CURIOS_STACKS_HANDLER_UPDATE;

    public record GraveTarget(String dimension, BlockPos pos, String source) {
    }

    public record BackpackUpgradeAssessment(
            boolean hasBackpack,
            String equippedId,
            int usedSlots,
            int totalSlots,
            boolean lowTier,
            int extraCarriedBackpacks) {
    }

    public static boolean hasAccessoriesSupport() { return ACCESSORIES_AVAILABLE; }
    public static boolean hasCuriosSupport() { return CURIOS_AVAILABLE; }
    public static boolean hasBackpackedSupport() { return BACKPACKED_AVAILABLE; }
    public static boolean hasInmisSupport() { return INMIS_AVAILABLE; }
    public static boolean hasSophisticatedSupport() { return SophisticatedBackpackBridge.hasSophisticatedSupport(); }
    public static boolean hasTombstoneSupport() { return GraveRecoveryBridge.hasTombstoneSupport(); }
    public static boolean hasTrashSlotSupport() { return TrashBridge.hasTrashSlotSupport(); }

    static {
        Method capGetOpt = null;
        Method capGetAll = null;
        Method capGetContainers = null;
        Method capEquip = null;
        Method capUpdate = null;
        Method apiIsValid = null;
        Method apiValidSlots = null;
        Method entryRef = null;
        Method entryStack = null;
        Method refName = null;
        Method refIndex = null;
        Method typeName = null;
        Method contGetAcc = null;
        Method contMarkChanged = null;
        Method contUpdate = null;
        boolean accOk = false;
        try {
            Class<?> capClass = Class.forName("io.wispforest.accessories.api.AccessoriesCapability");
            Class<?> apiClass = Class.forName("io.wispforest.accessories.api.AccessoriesAPI");
            Class<?> entryClass = Class.forName("io.wispforest.accessories.api.slot.SlotEntryReference");
            Class<?> refClass = Class.forName("io.wispforest.accessories.api.slot.SlotReference");
            Class<?> typeClass = Class.forName("io.wispforest.accessories.api.slot.SlotType");
            Class<?> contClass = Class.forName("io.wispforest.accessories.api.AccessoriesContainer");
            capGetOpt = capClass.getMethod("getOptionally", LivingEntity.class);
            capGetAll = capClass.getMethod("getAllEquipped");
            capGetContainers = capClass.getMethod("getContainers");
            capEquip = capClass.getMethod("equipAccessory", ItemStack.class, boolean.class);
            capUpdate = capClass.getMethod("updateContainers");
            apiIsValid = apiClass.getMethod("isValidAccessory", ItemStack.class, Level.class, LivingEntity.class);
            apiValidSlots = apiClass.getMethod("getValidSlotTypes", LivingEntity.class, ItemStack.class);
            entryRef = entryClass.getMethod("reference");
            entryStack = entryClass.getMethod("stack");
            refName = refClass.getMethod("slotName");
            refIndex = refClass.getMethod("slot");
            typeName = typeClass.getMethod("name");
            contGetAcc = contClass.getMethod("getAccessories");
            contMarkChanged = contClass.getMethod("markChanged");
            contUpdate = contClass.getMethod("update");
            accOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            accOk = false;
        }
        ACCESSORIES_AVAILABLE = accOk;
        ACC_CAP_GET_OPT = capGetOpt;
        ACC_CAP_GET_ALL_EQUIPPED = capGetAll;
        ACC_CAP_GET_CONTAINERS = capGetContainers;
        ACC_CAP_EQUIP = capEquip;
        ACC_CAP_UPDATE = capUpdate;
        ACC_API_IS_VALID = apiIsValid;
        ACC_API_VALID_SLOTS = apiValidSlots;
        SLOT_ENTRY_REF = entryRef;
        SLOT_ENTRY_STACK = entryStack;
        SLOT_REF_NAME = refName;
        SLOT_REF_INDEX = refIndex;
        SLOT_TYPE_NAME = typeName;
        CONTAINER_GET_ACCESSORIES = contGetAcc;
        CONTAINER_MARK_CHANGED = contMarkChanged;
        CONTAINER_UPDATE = contUpdate;

        Method bpFirst = null;
        Method bpEquip = null;
        Method bpRemoveAll = null;
        Class<?> bpAccess = null;
        Method bpGetInv = null;
        Method bpSave = null;
        boolean bpOk = false;
        try {
            Class<?> helperClass = Class.forName("com.mrcrayfish.backpacked.BackpackHelper");
            bpAccess = Class.forName("com.mrcrayfish.backpacked.inventory.BackpackedInventoryAccess");
            Class<?> bpInvClass = Class.forName("com.mrcrayfish.backpacked.inventory.BackpackInventory");
            bpFirst = helperClass.getMethod("getFirstBackpackStack", Player.class);
            bpEquip = helperClass.getMethod("equipBackpack", Player.class, ItemStack.class);
            bpRemoveAll = helperClass.getMethod("removeAllBackpacks", Player.class);
            bpGetInv = bpAccess.getMethod("backpacked$GetBackpackInventory", int.class);
            bpSave = bpInvClass.getMethod("saveItemsToStack");
            bpOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            bpOk = false;
        }
        BACKPACKED_AVAILABLE = bpOk;
        BP_GET_FIRST_STACK = bpFirst;
        BP_EQUIP = bpEquip;
        BP_REMOVE_ALL = bpRemoveAll;
        BP_INV_ACCESS_CLASS = bpAccess;
        BP_GET_INV = bpGetInv;
        BP_SAVE_TO_STACK = bpSave;

        Class<?> inmisBpItem = null;
        Class<?> inmisEnderBp = null;
        Method inmisOpenScreen = null;
        Method inmisGetComp = null;
        Method inmisCompStacks = null;
        boolean inmisOk = false;
        try {
            Class<?> inmisMain = Class.forName("draylar.inmis.Inmis");
            inmisBpItem = Class.forName("draylar.inmis.item.BackpackItem");
            inmisEnderBp = Class.forName("draylar.inmis.item.EnderBackpackItem");
            Class<?> inmisComp = Class.forName("draylar.inmis.item.component.BackpackComponent");
            inmisOpenScreen = inmisBpItem.getMethod("openScreen", Player.class, ItemStack.class);
            inmisGetComp = inmisMain.getMethod("getOrCreateComponent", ItemStack.class);
            inmisCompStacks = inmisComp.getMethod("stacks");
            inmisOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            inmisOk = false;
        }
        INMIS_AVAILABLE = inmisOk;
        INMIS_BACKPACK_ITEM_CLASS = inmisBpItem;
        INMIS_ENDER_BACKPACK_CLASS = inmisEnderBp;
        INMIS_OPEN_SCREEN = inmisOpenScreen;
        INMIS_GET_OR_CREATE_COMPONENT = inmisGetComp;
        INMIS_COMP_STACKS = inmisCompStacks;

        Method curiosGetInv = null;
        Method curiosGetItemSlots = null;
        Method curiosHandlerGetCurios = null;
        Method curiosStacksGetStacks = null;
        Method curiosStacksUpdate = null;
        boolean curiosOk = false;
        try {
            Class<?> curiosApiClass = Class.forName("top.theillusivec4.curios.api.CuriosApi");
            Class<?> curiosHandlerClass = Class.forName("top.theillusivec4.curios.api.type.capability.ICuriosItemHandler");
            Class<?> stacksHandlerClass = Class.forName("top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler");
            curiosGetInv = curiosApiClass.getMethod("getCuriosInventory", LivingEntity.class);
            curiosGetItemSlots = curiosApiClass.getMethod("getItemStackSlots", ItemStack.class, LivingEntity.class);
            curiosHandlerGetCurios = curiosHandlerClass.getMethod("getCurios");
            curiosStacksGetStacks = stacksHandlerClass.getMethod("getStacks");
            curiosStacksUpdate = stacksHandlerClass.getMethod("update");
            curiosOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            curiosOk = false;
        }
        CURIOS_AVAILABLE = curiosOk;
        CURIOS_GET_INVENTORY = curiosGetInv;
        CURIOS_GET_ITEM_SLOTS = curiosGetItemSlots;
        CURIOS_HANDLER_GET_CURIOS = curiosHandlerGetCurios;
        CURIOS_STACKS_HANDLER_GET_STACKS = curiosStacksGetStacks;
        CURIOS_STACKS_HANDLER_UPDATE = curiosStacksUpdate;
    }

    enum BagOrigin {
        BACKPACKED,
        ACCESSORY,
        CURIO,
        ARMOR,
        OFFHAND,
        INVENTORY
    }

    record PortableBag(
            BagOrigin origin,
            String locationLabel,
            ItemStack stack,
            Object accessoryContainer,
            int invSlot
    ) {
        String displayLabel() {
            return shortItemLabel(stack) + "@" + locationLabel;
        }
    }

    private ModpackPlayerBridge() {
    }

    public record UnequippedWornItem(
            ItemStack stack,
            String sourceSystem,
            String slotName,
            int slotIndex) {
    }

    /** Formats equipped Curios, Accessories, wearable candidates in inventory, and all worn/carried portable bags. */
    public static String describePlayerSystems(ServerPlayer bot) {
        if (bot == null) return "";
        StringBuilder sb = new StringBuilder();
        List<ItemStack> seenStacks = new ArrayList<>();
        if (CURIOS_AVAILABLE) {
            appendCuriosSummary(bot, sb, seenStacks);
        }
        if (ACCESSORIES_AVAILABLE) {
            appendAccessoriesSummary(bot, sb, seenStacks);
        }
        appendPortableBagsSummary(bot, sb);
        SophisticatedBackpackBridge.appendUpgradesAndTrashSummary(bot, sb);
        return sb.toString();
    }

    /** Returns all currently equipped Curios and Accessories stacks on the player (empty if unavailable). */
    public static List<ItemStack> equippedAccessoryStacks(ServerPlayer bot) {
        List<ItemStack> out = new ArrayList<>();
        if (bot == null) return out;
        if (CURIOS_AVAILABLE) {
            try {
                Optional<?> curioOpt = (Optional<?>) CURIOS_GET_INVENTORY.invoke(null, bot);
                if (curioOpt != null && curioOpt.isPresent()) {
                    Map<?, ?> curios = (Map<?, ?>) CURIOS_HANDLER_GET_CURIOS.invoke(curioOpt.get());
                    if (curios != null) {
                        for (Object stacksHandler : curios.values()) {
                            Object dyn = CURIOS_STACKS_HANDLER_GET_STACKS.invoke(stacksHandler);
                            if (dyn instanceof IItemHandler handler) {
                                for (int i = 0; i < handler.getSlots(); i++) {
                                    ItemStack st = handler.getStackInSlot(i);
                                    if (!st.isEmpty() && !containsSameStackRef(out, st)) {
                                        out.add(st);
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] equippedCurioStacks failed: {}", error.toString());
            }
        }
        if (ACCESSORIES_AVAILABLE) {
            try {
                Optional<?> capOpt = (Optional<?>) ACC_CAP_GET_OPT.invoke(null, bot);
                if (capOpt != null && capOpt.isPresent()) {
                    List<?> equipped = (List<?>) ACC_CAP_GET_ALL_EQUIPPED.invoke(capOpt.get());
                    if (equipped != null) {
                        for (Object entry : equipped) {
                            ItemStack st = (ItemStack) SLOT_ENTRY_STACK.invoke(entry);
                            if (st != null && !st.isEmpty() && !containsSameStackRef(out, st)) {
                                out.add(st);
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] equippedAccessoryStacks failed: {}", error.toString());
            }
        }
        return out;
    }

    private static boolean containsSameStackRef(List<ItemStack> list, ItemStack stack) {
        for (ItemStack existing : list) {
            if (existing == stack) {
                return true;
            }
        }
        return false;
    }

    /** Returns slash-separated valid Curios/Accessories slot names for {@code stack}, or empty if none. */
    public static String validSlotNamesForStack(ServerPlayer bot, ItemStack stack) {
        if (bot == null || stack == null || stack.isEmpty()) return "";
        Set<String> names = new LinkedHashSet<>();
        if (CURIOS_AVAILABLE) {
            String curioSlots = validCurioSlotNames(bot, stack);
            if (!curioSlots.isEmpty()) {
                for (String s : curioSlots.split("/")) {
                    if (!s.isBlank()) names.add(s);
                }
            }
        }
        if (ACCESSORIES_AVAILABLE) {
            try {
                if (Boolean.TRUE.equals(ACC_API_IS_VALID.invoke(null, stack, bot.level(), bot))) {
                    String slots = validSlotNames(bot, stack);
                    if (!slots.isEmpty()) {
                        for (String s : slots.split("/")) {
                            if (!s.isBlank()) names.add(s);
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] validSlotNamesForStack failed: {}", error.toString());
            }
        }
        return names.isEmpty() ? "" : String.join("/", names);
    }

    private static String validCurioSlotNames(ServerPlayer bot, ItemStack stack) {
        if (!CURIOS_AVAILABLE || bot == null || stack == null || stack.isEmpty()) return "";
        try {
            Map<?, ?> slots = (Map<?, ?>) CURIOS_GET_ITEM_SLOTS.invoke(null, stack, bot);
            if (slots == null || slots.isEmpty()) return "";
            List<String> names = new ArrayList<>();
            for (Object key : slots.keySet()) {
                names.add(String.valueOf(key));
            }
            return String.join("/", names);
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] curio slot lookup failed: {}", error.toString());
            return "";
        }
    }

    private static void appendAccessoriesSummary(ServerPlayer bot, StringBuilder sb, List<ItemStack> seenStacks) {
        try {
            Optional<?> capOpt = (Optional<?>) ACC_CAP_GET_OPT.invoke(null, bot);
            if (capOpt == null || capOpt.isEmpty()) return;
            Object cap = capOpt.get();
            List<?> equipped = (List<?>) ACC_CAP_GET_ALL_EQUIPPED.invoke(cap);
            List<String> wornList = new ArrayList<>();
            if (equipped != null) {
                for (Object entry : equipped) {
                    ItemStack st = (ItemStack) SLOT_ENTRY_STACK.invoke(entry);
                    if (st == null || st.isEmpty()) continue;
                    if (containsSameStackRef(seenStacks, st)) continue;
                    seenStacks.add(st);
                    Object ref = SLOT_ENTRY_REF.invoke(entry);
                    String slotName = String.valueOf(SLOT_REF_NAME.invoke(ref));
                    int idx = (Integer) SLOT_REF_INDEX.invoke(ref);
                    wornList.add(slotName + "[" + idx + "]=" + shortItemLabel(st));
                }
            }
            List<String> candidates = new ArrayList<>();
            Inventory inv = bot.getInventory();
            for (int i = 0; i < inv.items.size() && candidates.size() < 12; i++) {
                ItemStack st = inv.items.get(i);
                if (st.isEmpty()) continue;
                boolean valid = Boolean.TRUE.equals(ACC_API_IS_VALID.invoke(null, st, bot.level(), bot));
                if (valid) {
                    String slots = validSlotNames(bot, st);
                    String label = shortItemLabel(st) + (slots.isEmpty() ? "" : "(槽位:" + slots + ")");
                    if (!candidates.contains(label)) {
                        candidates.add(label);
                    }
                }
            }
            if (!wornList.isEmpty() || !candidates.isEmpty() || !CURIOS_AVAILABLE) {
                sb.append("配饰栏(Accessories): 已穿戴=")
                        .append(wornList.isEmpty() ? "无" : String.join(", ", wornList));
                if (!candidates.isEmpty()) {
                    sb.append(" | 背包内可穿戴配饰=").append(String.join(", ", candidates))
                            .append(" (可用 equip(物品, \"accessory\") 穿戴)");
                }
                sb.append('\n');
            }
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] accessories status inspection failed: {}", error.toString());
        }
    }

    private static void appendCuriosSummary(ServerPlayer bot, StringBuilder sb, List<ItemStack> seenStacks) {
        try {
            Optional<?> curioOpt = (Optional<?>) CURIOS_GET_INVENTORY.invoke(null, bot);
            if (curioOpt == null || curioOpt.isEmpty()) return;
            Map<?, ?> curios = (Map<?, ?>) CURIOS_HANDLER_GET_CURIOS.invoke(curioOpt.get());
            List<String> wornList = new ArrayList<>();
            if (curios != null) {
                for (var entry : curios.entrySet()) {
                    String slotName = String.valueOf(entry.getKey());
                    Object stacksHandler = entry.getValue();
                    Object dyn = CURIOS_STACKS_HANDLER_GET_STACKS.invoke(stacksHandler);
                    if (dyn instanceof IItemHandler handler) {
                        for (int i = 0; i < handler.getSlots(); i++) {
                            ItemStack st = handler.getStackInSlot(i);
                            if (st.isEmpty()) continue;
                            if (containsSameStackRef(seenStacks, st)) continue;
                            seenStacks.add(st);
                            wornList.add(slotName + "[" + i + "]=" + shortItemLabel(st));
                        }
                    }
                }
            }
            List<String> candidates = new ArrayList<>();
            Inventory inv = bot.getInventory();
            for (int i = 0; i < inv.items.size() && candidates.size() < 12; i++) {
                ItemStack st = inv.items.get(i);
                if (st.isEmpty()) continue;
                String slots = validCurioSlotNames(bot, st);
                if (!slots.isEmpty()) {
                    String label = shortItemLabel(st) + "(槽位:" + slots + ")";
                    if (!candidates.contains(label)) {
                        candidates.add(label);
                    }
                }
            }
            sb.append("饰品栏(Curios): 已穿戴=")
                    .append(wornList.isEmpty() ? "无" : String.join(", ", wornList));
            if (!candidates.isEmpty()) {
                sb.append(" | 背包内可穿戴饰品=").append(String.join(", ", candidates))
                        .append(" (可用 equip(物品, \"curios\") 穿戴)");
            }
            sb.append('\n');
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] curios status inspection failed: {}", error.toString());
        }
    }

    private static String validSlotNames(ServerPlayer bot, ItemStack stack) {
        try {
            Collection<?> types = (Collection<?>) ACC_API_VALID_SLOTS.invoke(null, bot, stack);
            if (types == null || types.isEmpty()) return "";
            List<String> names = new ArrayList<>();
            for (Object t : types) {
                names.add(String.valueOf(SLOT_TYPE_NAME.invoke(t)));
            }
            return String.join("/", names);
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] accessory slot type lookup failed: {}", error.toString());
            return "";
        }
    }

    private static void appendPortableBagsSummary(ServerPlayer bot, StringBuilder sb) {
        List<PortableBag> bags = discoverPortableBags(bot);
        if (bags.isEmpty()) return;
        int shown = 0;
        for (PortableBag bag : bags) {
            if (shown++ >= 3) break;
            sb.append("随身背囊/便携存储[").append(bag.displayLabel()).append("]: ")
                    .append(inspectSingleBagSummary(bot, bag)).append('\n');
        }
        if (bags.size() > 3) {
            sb.append("(另有 ").append(bags.size() - 3).append(" 个便携存储，可用 storage(\"backpack\", \"inspect\", \"\", 0, \"\") 查看全部)\n");
        }
    }

    static List<PortableBag> discoverPortableBags(ServerPlayer bot) {
        List<PortableBag> bags = new ArrayList<>();
        if (bot == null) return bags;

        // 1. Backpacked slot
        if (BACKPACKED_AVAILABLE) {
            try {
                ItemStack worn = (ItemStack) BP_GET_FIRST_STACK.invoke(null, bot);
                if (worn != null && !worn.isEmpty()) {
                    bags.add(new PortableBag(BagOrigin.BACKPACKED, "backpacked_slot", worn, null, -1));
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] Backpacked discovery failed: {}", error.toString());
            }
        }

        // 2. Curios API slots (prioritized on Curios/hybrid packs like ATM10)
        List<ItemStack> seenStacks = new ArrayList<>();
        if (CURIOS_AVAILABLE) {
            try {
                Optional<?> curioOpt = (Optional<?>) CURIOS_GET_INVENTORY.invoke(null, bot);
                if (curioOpt != null && curioOpt.isPresent()) {
                    Map<?, ?> curios = (Map<?, ?>) CURIOS_HANDLER_GET_CURIOS.invoke(curioOpt.get());
                    if (curios != null) {
                        for (var entry : curios.entrySet()) {
                            String slotName = String.valueOf(entry.getKey());
                            Object stacksHandler = entry.getValue();
                            Object dyn = CURIOS_STACKS_HANDLER_GET_STACKS.invoke(stacksHandler);
                            if (dyn instanceof IItemHandler handler) {
                                for (int i = 0; i < handler.getSlots(); i++) {
                                    ItemStack st = handler.getStackInSlot(i);
                                    if (!st.isEmpty() && !containsSameStackRef(seenStacks, st) && isPortableStorage(st)) {
                                        seenStacks.add(st);
                                        bags.add(new PortableBag(
                                                BagOrigin.CURIO, "curios:" + slotName + "[" + i + "]", st, stacksHandler, i));
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] Curios bag discovery failed: {}", error.toString());
            }
        }

        // 2b. Accessories slots (e.g. Inmis in back[0], Aether accessories)
        if (ACCESSORIES_AVAILABLE) {
            try {
                Optional<?> capOpt = (Optional<?>) ACC_CAP_GET_OPT.invoke(null, bot);
                if (capOpt != null && capOpt.isPresent()) {
                    Object cap = capOpt.get();
                    Map<?, ?> containers = (Map<?, ?>) ACC_CAP_GET_CONTAINERS.invoke(cap);
                    if (containers != null) {
                        for (var entry : containers.entrySet()) {
                            String slotName = String.valueOf(entry.getKey());
                            Object accCont = entry.getValue();
                            Container simple = (Container) CONTAINER_GET_ACCESSORIES.invoke(accCont);
                            for (int i = 0; i < simple.getContainerSize(); i++) {
                                ItemStack st = simple.getItem(i);
                                if (!st.isEmpty() && !containsSameStackRef(seenStacks, st) && isPortableStorage(st)) {
                                    seenStacks.add(st);
                                    bags.add(new PortableBag(
                                            BagOrigin.ACCESSORY, "accessories:" + slotName + "[" + i + "]", st, accCont, i));
                                }
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] Accessories bag discovery failed: {}", error.toString());
            }
        }

        // 3. Chest armor slot (when worn directly as Equipable)
        ItemStack chest = bot.getItemBySlot(EquipmentSlot.CHEST);
        if (!chest.isEmpty() && isPortableStorage(chest)) {
            bags.add(new PortableBag(BagOrigin.ARMOR, "chest_armor", chest, null, -1));
        }

        // 4. Offhand
        ItemStack offhand = bot.getOffhandItem();
        if (!offhand.isEmpty() && isPortableStorage(offhand)) {
            bags.add(new PortableBag(BagOrigin.OFFHAND, "offhand", offhand, null, -1));
        }

        // 5. Main inventory slots
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack st = inv.items.get(i);
            if (!st.isEmpty() && isPortableStorage(st)) {
                bags.add(new PortableBag(BagOrigin.INVENTORY, "inv[" + i + "]", st, null, i));
            }
        }
        return bags;
    }

    /**
     * Attempts to equip an item from {@code inv.getItem(invSlot)} into Backpacked, Curios, or Accessories slots.
     * Returns a non-null success message if equipped, or {@code null} if not a backpack/accessory/curio match.
     */
    public static String tryEquipModpackSlot(ServerPlayer bot, Inventory inv, int invSlot, String slotMode) {
        if (bot == null || inv == null || invSlot < 0 || invSlot >= inv.getContainerSize()) return null;
        ItemStack stack = inv.getItem(invSlot);
        if (stack.isEmpty()) return null;
        String mode = slotMode == null ? "" : slotMode.strip().toLowerCase(Locale.ROOT);
        if ("mainhand".equals(mode) || "hand".equals(mode) || "offhand".equals(mode)) {
            return null;
        }

        if (SophisticatedBackpackBridge.backpacksPreferredOrUpgrade(mode)
                || SophisticatedBackpackBridge.isBackpackUpgradeItem(stack)) {
            String upgradeRes = SophisticatedBackpackBridge.installUpgradeFromInventorySlot(bot, inv, invSlot);
            if (upgradeRes != null) return upgradeRes;
        }

        boolean explicitBackpack = "backpack".equals(mode) || "back".equals(mode);
        boolean implicitBackpack = (mode.isEmpty() || "accessory".equals(mode) || "curios".equals(mode) || "curio".equals(mode))
                && isBackpackedModItem(stack.getItem());
        if (BACKPACKED_AVAILABLE && (explicitBackpack || implicitBackpack) && isBackpackedModItem(stack.getItem())) {
            String bpRes = tryEquipBackpacked(bot, inv, invSlot, stack);
            if (bpRes != null) return bpRes;
        }

        boolean accessoriesPreferred = "accessory".equals(mode) || "accessories".equals(mode);
        if (accessoriesPreferred && ACCESSORIES_AVAILABLE) {
            String accRes = tryEquipAccessory(bot, inv, invSlot, stack, mode);
            if (accRes != null) return accRes;
        }
        if (CURIOS_AVAILABLE) {
            String curioRes = tryEquipCurio(bot, inv, invSlot, stack, mode);
            if (curioRes != null) return curioRes;
        }
        if (!accessoriesPreferred && ACCESSORIES_AVAILABLE) {
            return tryEquipAccessory(bot, inv, invSlot, stack, mode);
        }
        return null;
    }

    private static String tryEquipCurio(ServerPlayer bot, Inventory inv, int invSlot, ItemStack stack, String mode) {
        try {
            Map<?, ?> validSlots = (Map<?, ?>) CURIOS_GET_ITEM_SLOTS.invoke(null, stack, bot);
            if (validSlots == null || validSlots.isEmpty()) return null;
            Optional<?> curioOpt = (Optional<?>) CURIOS_GET_INVENTORY.invoke(null, bot);
            if (curioOpt == null || curioOpt.isEmpty()) return null;
            Map<?, ?> curios = (Map<?, ?>) CURIOS_HANDLER_GET_CURIOS.invoke(curioOpt.get());
            if (curios == null || curios.isEmpty()) return null;

            boolean genericMode = mode.isEmpty() || "curios".equals(mode) || "curio".equals(mode)
                    || "accessory".equals(mode) || "accessories".equals(mode) || "armor".equals(mode);
            boolean backpackAlias = "backpack".equals(mode);
            List<String> candidateSlotIds = new ArrayList<>();
            for (Object key : validSlots.keySet()) {
                String slotId = String.valueOf(key);
                if (!genericMode) {
                    if (backpackAlias) {
                        if ("back".equalsIgnoreCase(slotId)) {
                            candidateSlotIds.add(0, slotId);
                        } else {
                            candidateSlotIds.add(slotId);
                        }
                    } else if (slotId.equalsIgnoreCase(mode)) {
                        candidateSlotIds.add(slotId);
                    }
                } else {
                    candidateSlotIds.add(slotId);
                }
            }
            if (candidateSlotIds.isEmpty()) return null;

            for (String slotId : candidateSlotIds) {
                Object stacksHandler = curios.get(slotId);
                if (stacksHandler == null) continue;
                Object dyn = CURIOS_STACKS_HANDLER_GET_STACKS.invoke(stacksHandler);
                if (!(dyn instanceof IItemHandlerModifiable modifiable) || modifiable.getSlots() <= 0) continue;

                ItemStack toEquip = stack.copyWithCount(1);
                int chosenIdx = -1;
                int fallbackSwapIdx = -1;
                for (int i = 0; i < modifiable.getSlots(); i++) {
                    if (!modifiable.isItemValid(i, toEquip)) continue;
                    if (modifiable.getStackInSlot(i).isEmpty()) {
                        chosenIdx = i;
                        break;
                    }
                    if (fallbackSwapIdx < 0) {
                        fallbackSwapIdx = i;
                    }
                }
                boolean swapping = false;
                if (chosenIdx < 0) {
                    if (fallbackSwapIdx < 0) continue;
                    chosenIdx = fallbackSwapIdx;
                    swapping = true;
                }
                ItemStack prev = swapping ? modifiable.getStackInSlot(chosenIdx).copy() : ItemStack.EMPTY;
                boolean singleSource = stack.getCount() == 1;
                inv.removeItem(invSlot, 1);
                modifiable.setStackInSlot(chosenIdx, toEquip);
                if (!prev.isEmpty()) {
                    if (singleSource && inv.getItem(invSlot).isEmpty()) {
                        inv.setItem(invSlot, prev);
                    } else if (!inv.add(prev)) {
                        bot.drop(prev, false, true);
                    }
                }
                CURIOS_STACKS_HANDLER_UPDATE.invoke(stacksHandler);
                inv.setChanged();
                bot.containerMenu.broadcastChanges();
                return "equipped curio " + shortItemLabel(toEquip) + " into curios:" + slotId + "[" + chosenIdx + "]";
            }
            return null;
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] Curios equip failed (mode={}): {}", mode, error.toString());
            return null;
        }
    }

    private static String tryEquipBackpacked(ServerPlayer bot, Inventory inv, int invSlot, ItemStack stack) {
        try {
            ItemStack existing = (ItemStack) BP_GET_FIRST_STACK.invoke(null, bot);
            ItemStack existingCopy = (existing == null || existing.isEmpty()) ? ItemStack.EMPTY : existing.copy();
            ItemStack toEquip = stack.copyWithCount(1);
            boolean ok = Boolean.TRUE.equals(BP_EQUIP.invoke(null, bot, toEquip));
            if (!ok) return null;
            inv.removeItem(invSlot, 1);
            if (!existingCopy.isEmpty()) {
                if (!inv.add(existingCopy)) {
                    bot.drop(existingCopy, false, true);
                }
            }
            inv.setChanged();
            bot.containerMenu.broadcastChanges();
            return "equipped backpack " + shortItemLabel(toEquip) + " on back slot";
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] Backpacked equip failed: {}", error.toString());
            return null;
        }
    }

    private static String tryEquipAccessory(ServerPlayer bot, Inventory inv, int invSlot, ItemStack stack, String mode) {
        try {
            boolean valid = Boolean.TRUE.equals(ACC_API_IS_VALID.invoke(null, stack, bot.level(), bot));
            if (!valid) return null;
            if (!mode.isEmpty() && !"accessory".equals(mode) && !"accessories".equals(mode)
                    && !"curios".equals(mode) && !"curio".equals(mode) && !"backpack".equals(mode)) {
                String validNames = validSlotNames(bot, stack).toLowerCase(Locale.ROOT);
                boolean matched = false;
                for (String s : validNames.split("/")) {
                    if (s.equalsIgnoreCase(mode)) {
                        matched = true;
                        break;
                    }
                }
                if (!matched) return null;
            }
            Optional<?> capOpt = (Optional<?>) ACC_CAP_GET_OPT.invoke(null, bot);
            if (capOpt == null || capOpt.isEmpty()) return null;
            Object cap = capOpt.get();

            ItemStack toEquip = stack.copyWithCount(1);
            Object pair = ACC_CAP_EQUIP.invoke(cap, toEquip, true);
            if (pair == null) return null;
            Method firstMethod = pair.getClass().getMethod("first");
            Method secondMethod = pair.getClass().getMethod("second");
            Object slotRef = firstMethod.invoke(pair);
            if (slotRef == null) return null;

            boolean singleSource = stack.getCount() == 1;
            inv.removeItem(invSlot, 1);
            Object replacedObj = secondMethod.invoke(pair);
            if (replacedObj instanceof List<?> replacedList) {
                for (Object itemObj : replacedList) {
                    if (itemObj instanceof ItemStack oldStack && !oldStack.isEmpty()) {
                        ItemStack copy = oldStack.copy();
                        if (singleSource && inv.getItem(invSlot).isEmpty()) {
                            inv.setItem(invSlot, copy);
                        } else if (!inv.add(copy)) {
                            bot.drop(copy, false, true);
                        }
                    }
                }
            }
            ACC_CAP_UPDATE.invoke(cap);
            inv.setChanged();
            bot.containerMenu.broadcastChanges();
            String slotName = String.valueOf(SLOT_REF_NAME.invoke(slotRef));
            int slotIdx = (Integer) SLOT_REF_INDEX.invoke(slotRef);
            return "equipped accessory " + shortItemLabel(toEquip) + " into accessories:" + slotName + "[" + slotIdx + "]";
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] Accessories equip failed (mode={}): {}", mode, error.toString());
            return null;
        }
    }

    /**
     * Opens a worn or carried portable bag's genuine {@link AbstractContainerMenu} for interactive GUI control.
     * Returns {@code true} if {@code bot.containerMenu != bot.inventoryMenu} after opening.
     */
    public static boolean tryOpenPortableMenu(ServerPlayer bot, String optionalItemQuery) {
        if (bot == null) return false;
        List<PortableBag> bags = discoverPortableBags(bot);
        if (bags.isEmpty()) return false;
        String q = optionalItemQuery == null ? "" : optionalItemQuery.strip().toLowerCase(Locale.ROOT);
        PortableBag chosen = null;
        if (!q.isEmpty()) {
            for (PortableBag b : bags) {
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(b.stack.getItem());
                if (id.toString().toLowerCase(Locale.ROOT).contains(q)
                        || b.stack.getHoverName().getString().toLowerCase(Locale.ROOT).contains(q)) {
                    chosen = b;
                    break;
                }
            }
        }
        if (chosen == null) {
            chosen = bags.get(0);
        }
        return openBagMenuForPersistentView(bot, chosen);
    }

    /**
     * Inspects, stores into, withdraws from, or unequips any worn or carried portable storage
     * (Backpacked, Inmis, Accessories bags, Shulker Boxes, Bundles, or ItemHandler/menu-backed bags).
     */
    public static String useBackpackOrAccessory(ServerPlayer bot, PuppetDriver driver,
                                                String action, String itemQuery, int count,
                                                Set<String> protectedBuildItems) {
        if (bot == null) return "身体未就绪";
        String act = action == null ? "inspect" : action.strip().toLowerCase(Locale.ROOT);
        if ("inspect".equals(act) || "status".equals(act) || act.isEmpty()) {
            String desc = describePlayerSystems(bot);
            return desc.isBlank() ? "当前未穿戴或携带任何随身背包/配饰/便携存储" : desc.stripTrailing();
        }
        if ("unequip".equals(act) || "unequip_accessory".equals(act)) {
            return unequipAccessoryOrBackpack(bot, itemQuery);
        }
        if ("trash".equals(act) || "delete".equals(act) || "void".equals(act)
                || "destroy".equals(act) || "销毁".equals(act) || "垃圾桶".equals(act)) {
            return trashItem(bot, driver, itemQuery, count);
        }
        if ("untrash".equals(act) || "undo_trash".equals(act) || "撤回销毁".equals(act)) {
            return untrashItem(bot);
        }

        List<PortableBag> bags = discoverPortableBags(bot);
        if (bags.isEmpty()) {
            return "当前没有穿戴或携带任何随身背包/便携存储（支持 Backpacked、Inmis 背囊、潜影盒、收纳袋或模组背包；可先合成或取用后重试）";
        }

        if ("install_upgrade".equals(act) || "install".equals(act) || "upgrade".equals(act)
                || "安装升级".equals(act) || "装升级".equals(act)) {
            return SophisticatedBackpackBridge.installBackpackUpgrade(bot, driver, itemQuery);
        }
        if ("remove_upgrade".equals(act) || "uninstall".equals(act) || "uninstall_upgrade".equals(act)
                || "卸下升级".equals(act) || "拆升级".equals(act)) {
            return SophisticatedBackpackBridge.removeBackpackUpgrade(bot, driver, itemQuery);
        }
        if ("toggle_upgrade".equals(act) || "toggle".equals(act) || "开关升级".equals(act)) {
            return SophisticatedBackpackBridge.toggleBackpackUpgrade(bot, driver, itemQuery);
        }
        if ("smelt".equals(act) || "cook".equals(act) || "烧炼".equals(act)) {
            return SophisticatedBackpackBridge.smeltInBackpack(bot, driver, itemQuery, count);
        }
        if ("store".equals(act) || "deposit".equals(act)) {
            return storeAcrossBags(bot, driver, bags, itemQuery, count, protectedBuildItems);
        }
        if ("take".equals(act) || "withdraw".equals(act)) {
            return takeAcrossBags(bot, driver, bags, itemQuery, count);
        }
        return "未知 action: " + action
                + "（支持 inspect / store / take / unequip_accessory / install_upgrade / remove_upgrade / toggle_upgrade / smelt / trash / untrash）";
    }

    private static String storeAcrossBags(ServerPlayer bot, PuppetDriver driver, List<PortableBag> bags,
                                          String itemQuery, int count, Set<String> protectedBuildItems) {
        String q = itemQuery == null ? "surplus" : itemQuery.strip();
        boolean surplusMode = q.isEmpty() || "surplus".equalsIgnoreCase(q) || "all".equalsIgnoreCase(q);
        Item targetItem = null;
        if (!surplusMode) {
            targetItem = resolveSingleItem(q, driver);
            if (targetItem == null) {
                return "未识别要存入随身背囊的物品: " + itemQuery;
            }
        }
        Set<String> extraProtected = protectedBuildItems == null ? Set.of() : protectedBuildItems;
        int maxMove = count <= 0 ? Integer.MAX_VALUE : count;
        int remaining = maxMove;
        Map<String, Integer> movedCounts = new LinkedHashMap<>();
        List<String> usedBagLabels = new ArrayList<>();

        for (PortableBag bag : bags) {
            if (remaining <= 0) break;
            int movedHere = storeIntoSingleBag(bot, bag, surplusMode, targetItem, remaining, extraProtected, movedCounts);
            if (movedHere > 0) {
                remaining -= movedHere;
                usedBagLabels.add(bag.displayLabel());
            }
        }

        if (movedCounts.isEmpty()) {
            return "没有可存入随身背囊/便携存储的匹配物品（或背囊空间已满）";
        }
        return "SUCCEEDED (已存入 " + String.join(", ", usedBagLabels) + ": "
                + formatItemCounts(movedCounts) + "；主背包空余格=" + InventoryPolicy.freeMainSlots(bot) + ")";
    }

    /**
     * Automatically offloads surplus non-essential stacks (such as excess netherrack, stone, or ores)
     * into equipped or carried portable storage whenever main inventory drops to {@code <= 4} free slots.
     */
    public static String autoStowSurplusToBackpack(ServerPlayer bot, Set<String> protectedBuildItems) {
        if (bot == null || !bot.isAlive() || bot.containerMenu != bot.inventoryMenu) return "";
        if (InventoryPolicy.freeMainSlots(bot) > InventoryPolicy.PROACTIVE_STOW_FREE_SLOTS) return "";
        if (bot.level() != null) {
            long nowTick = bot.level().getGameTime();
            Long suppressUntil = AUTO_STOW_SUPPRESS_UNTIL.get(bot.getUUID());
            if (suppressUntil != null) {
                if (nowTick < suppressUntil) return "";
                AUTO_STOW_SUPPRESS_UNTIL.remove(bot.getUUID(), suppressUntil);
            }
        }
        List<PortableBag> bags = discoverPortableBags(bot);
        if (bags.isEmpty()) return "";
        Set<String> extraProtected = protectedBuildItems == null ? Set.of() : protectedBuildItems;
        Map<String, Integer> movedCounts = new LinkedHashMap<>();
        List<String> usedBagLabels = new ArrayList<>();
        for (PortableBag bag : bags) {
            int movedHere = storeIntoSingleBag(bot, bag, true, null, Integer.MAX_VALUE, extraProtected, movedCounts);
            if (movedHere > 0) {
                usedBagLabels.add(bag.displayLabel());
            }
        }
        if (movedCounts.isEmpty()) return "";
        String summary = formatItemCounts(movedCounts);
        AMCP.LOG.info("[AMCP] auto-stowed surplus into {}: {} (freeSlots={})",
                String.join(", ", usedBagLabels), summary, InventoryPolicy.freeMainSlots(bot));
        return summary;
    }

    private static String takeAcrossBags(ServerPlayer bot, PuppetDriver driver, List<PortableBag> bags,
                                         String itemQuery, int count) {
        String q = itemQuery == null ? "all" : itemQuery.strip();
        boolean allMode = q.isEmpty() || "all".equalsIgnoreCase(q);
        Item targetItem = null;
        if (!allMode) {
            targetItem = resolveSingleItem(q, driver);
            if (targetItem == null) {
                return "未识别要从随身背囊取出的物品: " + itemQuery;
            }
        }
        int maxTake = count <= 0 ? Integer.MAX_VALUE : count;
        int remaining = maxTake;
        Map<String, Integer> takenCounts = new LinkedHashMap<>();
        List<String> usedBagLabels = new ArrayList<>();

        Item finalTarget = targetItem;
        Predicate<ItemStack> matcher = allMode
                ? st -> true
                : st -> st.getItem() == finalTarget;
        for (PortableBag bag : bags) {
            if (remaining <= 0) break;
            int takenHere = takeFromSingleBag(bot, bag, matcher, remaining, takenCounts);
            if (takenHere > 0) {
                remaining -= takenHere;
                usedBagLabels.add(bag.displayLabel());
            }
        }
        if (takenCounts.isEmpty() && remaining > 0) {
            for (PortableBag bag : bags) {
                if (remaining <= 0) break;
                int cookedTaken = SophisticatedBackpackBridge.takeFromCookingOutput(
                        bot, bag, matcher, remaining, takenCounts);
                if (cookedTaken > 0) {
                    remaining -= cookedTaken;
                    usedBagLabels.add(bag.displayLabel() + "#烧炼成品");
                }
            }
        }

        if (takenCounts.isEmpty()) {
            return "随身背囊/便携存储内没有匹配物品或主背包已满";
        }
        if (bot.level() != null) {
            AUTO_STOW_SUPPRESS_UNTIL.put(bot.getUUID(), bot.level().getGameTime() + AUTO_STOW_SUPPRESS_TICKS);
        }
        return "SUCCEEDED (已从 " + String.join(", ", usedBagLabels) + " 取出: " + formatItemCounts(takenCounts) + ")";
    }

    private static int computeStorableAmount(ItemStack stack, boolean surplusMode, Item targetItem,
                                             InventoryPolicy.BulkStoreTracker bulkTracker,
                                             Set<String> extraProtected) {
        if (stack == null || stack.isEmpty() || isPortableStorage(stack)) return 0;
        if (surplusMode) {
            return bulkTracker.storableCount(stack, extraProtected);
        }
        return stack.getItem() == targetItem ? stack.getCount() : 0;
    }

    private static int storeIntoSingleBag(ServerPlayer bot, PortableBag bag, boolean surplusMode,
                                          Item targetItem, int maxMove, Set<String> extraProtected,
                                          Map<String, Integer> movedCounts) {
        if (bag.origin == BagOrigin.BACKPACKED) {
            Container bpInv = getWornBackpackContainer(bot);
            if (bpInv == null) return 0;
            int moved = storeIntoSimpleContainer(bot, bpInv, surplusMode, targetItem, maxMove, extraProtected, movedCounts);
            saveBackpackContainer(bpInv, bot);
            return moved;
        }
        if (isInmisItem(bag.stack) || isMenuOpenedPortableBag(bag)) {
            int moved = transferViaBagMenu(bot, bag, true, surplusMode, targetItem,
                    st -> surplusMode || st.getItem() == targetItem, maxMove, extraProtected, movedCounts);
            if (moved >= 0) return moved;
        }
        if (bag.stack.has(DataComponents.CONTAINER)) {
            return storeIntoContainerComponent(bot, bag, surplusMode, targetItem, maxMove, extraProtected, movedCounts);
        }
        if (bag.stack.has(DataComponents.BUNDLE_CONTENTS)) {
            return storeIntoBundleComponent(bot, bag, surplusMode, targetItem, maxMove, extraProtected, movedCounts);
        }
        IItemHandler capHandler = bag.stack.getCapability(Capabilities.ItemHandler.ITEM);
        if (capHandler != null) {
            return storeIntoItemHandler(bot, bag, capHandler, surplusMode, targetItem, maxMove, extraProtected, movedCounts);
        }
        // Generic fallback: try opening item menu via right-click if carried
        int moved = transferViaBagMenu(bot, bag, true, surplusMode, targetItem,
                st -> surplusMode || st.getItem() == targetItem, maxMove, extraProtected, movedCounts);
        return Math.max(0, moved);
    }

    private static int takeFromSingleBag(ServerPlayer bot, PortableBag bag, Predicate<ItemStack> matcher,
                                         int maxTake, Map<String, Integer> takenCounts) {
        if (bag.origin == BagOrigin.BACKPACKED) {
            Container bpInv = getWornBackpackContainer(bot);
            if (bpInv == null) return 0;
            int taken = takeFromSimpleContainer(bot, bpInv, matcher, maxTake, takenCounts);
            saveBackpackContainer(bpInv, bot);
            return taken;
        }
        if (isInmisItem(bag.stack) || isMenuOpenedPortableBag(bag)) {
            int taken = transferViaBagMenu(bot, bag, false, true, null, matcher, maxTake, Set.of(), takenCounts);
            if (taken >= 0) return taken;
        }
        if (bag.stack.has(DataComponents.CONTAINER)) {
            return takeFromContainerComponent(bot, bag, matcher, maxTake, takenCounts);
        }
        if (bag.stack.has(DataComponents.BUNDLE_CONTENTS)) {
            return takeFromBundleComponent(bot, bag, matcher, maxTake, takenCounts);
        }
        IItemHandler capHandler = bag.stack.getCapability(Capabilities.ItemHandler.ITEM);
        if (capHandler != null) {
            return takeFromItemHandler(bot, bag, capHandler, matcher, maxTake, takenCounts);
        }
        int taken = transferViaBagMenu(bot, bag, false, true, null, matcher, maxTake, Set.of(), takenCounts);
        return Math.max(0, taken);
    }

    private static String inspectSingleBagSummary(ServerPlayer bot, PortableBag bag) {
        if (bag.origin == BagOrigin.BACKPACKED) {
            Container bpInv = getWornBackpackContainer(bot);
            if (bpInv != null) {
                return summarizeContainerSlots(bpInv);
            }
            return "已穿戴";
        }
        if (isInmisItem(bag.stack) && INMIS_GET_OR_CREATE_COMPONENT != null && INMIS_COMP_STACKS != null) {
            try {
                Object comp = INMIS_GET_OR_CREATE_COMPONENT.invoke(null, bag.stack);
                if (comp != null && INMIS_COMP_STACKS.invoke(comp) instanceof List<?> list) {
                    return summarizeStackList(list);
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] Inmis component inspect failed: {}", error.toString());
            }
        }
        ItemContainerContents containerComp = bag.stack.get(DataComponents.CONTAINER);
        if (containerComp != null) {
            List<ItemStack> stacks = new ArrayList<>();
            for (int i = 0; i < containerComp.getSlots(); i++) {
                stacks.add(containerComp.getStackInSlot(i));
            }
            return summarizeStackList(stacks);
        }
        BundleContents bundleComp = bag.stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundleComp != null) {
            List<ItemStack> stacks = new ArrayList<>();
            bundleComp.items().forEach(stacks::add);
            return "容量权重=" + bundleComp.weight() + ", 内容=" + formatStacksCompact(stacks);
        }
        IItemHandler handler = bag.stack.getCapability(Capabilities.ItemHandler.ITEM);
        if (handler != null) {
            List<ItemStack> stacks = new ArrayList<>(handler.getSlots());
            for (int i = 0; i < handler.getSlots(); i++) {
                stacks.add(handler.getStackInSlot(i));
            }
            return summarizeStackList(stacks) + SophisticatedBackpackBridge.describeBackpackUpgrades(bag.stack);
        }
        // Fallback for pure menu-backed items (e.g. Ender Backpack)
        return inspectViaBagMenu(bot, bag) + SophisticatedBackpackBridge.describeBackpackUpgrades(bag.stack);
    }

    private static final class BagMenuSession implements AutoCloseable {
        private final ServerPlayer bot;
        private final Inventory inv;
        private final int savedSelected;
        private final int swappedFromSlot;
        private final boolean opened;

        private BagMenuSession(ServerPlayer bot, Inventory inv, int savedSelected,
                               int swappedFromSlot, boolean opened) {
            this.bot = bot;
            this.inv = inv;
            this.savedSelected = savedSelected;
            this.swappedFromSlot = swappedFromSlot;
            this.opened = opened;
        }

        boolean opened() {
            return opened;
        }

        @Override
        public void close() {
            returnCarriedItemToInventory(bot);
            if (bot != null && bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu) {
                bot.closeContainer();
            }
            if (inv != null) {
                if (swappedFromSlot >= 9 && swappedFromSlot < 36) {
                    ItemStack curHot = inv.getItem(savedSelected);
                    inv.setItem(savedSelected, inv.getItem(swappedFromSlot));
                    inv.setItem(swappedFromSlot, curHot);
                }
                inv.selected = savedSelected;
                inv.setChanged();
            }
            if (bot != null && bot.containerMenu != null) {
                bot.containerMenu.broadcastChanges();
            }
        }
    }

    private static String inspectViaBagMenu(ServerPlayer bot, PortableBag bag) {
        if (bot.containerMenu != bot.inventoryMenu) {
            bot.closeContainer();
        }
        try (BagMenuSession session = openBagMenuSession(bot, bag)) {
            if (!session.opened()) {
                return "便携存储就绪（" + shortItemLabel(bag.stack) + "）";
            }
            AbstractContainerMenu menu = bot.containerMenu;
            List<ItemStack> bagStacks = new ArrayList<>();
            for (Slot s : menu.slots) {
                if (s.container != bot.getInventory()) {
                    bagStacks.add(s.getItem());
                }
            }
            return summarizeStackList(bagStacks);
        }
    }

    private static boolean openBagMenuForPersistentView(ServerPlayer bot, PortableBag bag) {
        if (bot == null || bag == null || bag.stack.isEmpty()) return false;
        if (isInmisBackpackItem(bag.stack) && INMIS_OPEN_SCREEN != null) {
            try {
                INMIS_OPEN_SCREEN.invoke(null, bot, bag.stack);
                return bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu;
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] Inmis openScreen failed: {}", error.toString());
                return false;
            }
        }
        Inventory inv = bot.getInventory();
        if (bag.origin == BagOrigin.OFFHAND) {
            bot.gameMode.useItem(bot, bot.serverLevel(), bot.getOffhandItem(), InteractionHand.OFF_HAND);
            return bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu;
        }
        if (bag.origin == BagOrigin.INVENTORY && bag.invSlot >= 0 && bag.invSlot < 36) {
            if (bag.invSlot < 9) {
                inv.selected = bag.invSlot;
            } else {
                ItemStack curHot = inv.getItem(inv.selected);
                inv.setItem(inv.selected, inv.getItem(bag.invSlot));
                inv.setItem(bag.invSlot, curHot);
            }
            inv.setChanged();
            bot.gameMode.useItem(bot, bot.serverLevel(), bot.getMainHandItem(), InteractionHand.MAIN_HAND);
            return bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu;
        }
        return false;
    }

    private static BagMenuSession openBagMenuSession(ServerPlayer bot, PortableBag bag) {
        if (bot == null || bag == null || bag.stack.isEmpty()) {
            return new BagMenuSession(bot, null, 0, -1, false);
        }
        if (isInmisBackpackItem(bag.stack) && INMIS_OPEN_SCREEN != null) {
            try {
                INMIS_OPEN_SCREEN.invoke(null, bot, bag.stack);
                boolean ok = bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu;
                return new BagMenuSession(bot, null, 0, -1, ok);
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] Inmis openScreen failed: {}", error.toString());
                return new BagMenuSession(bot, null, 0, -1, false);
            }
        }
        Inventory inv = bot.getInventory();
        int savedSelected = inv.selected;
        int swappedSlot = -1;
        if (bag.origin == BagOrigin.OFFHAND) {
            bot.gameMode.useItem(bot, bot.serverLevel(), bot.getOffhandItem(), InteractionHand.OFF_HAND);
            boolean ok = bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu;
            return new BagMenuSession(bot, inv, savedSelected, -1, ok);
        }
        if (bag.origin == BagOrigin.INVENTORY && bag.invSlot >= 0 && bag.invSlot < 36) {
            if (bag.invSlot < 9) {
                inv.selected = bag.invSlot;
            } else {
                ItemStack curHot = inv.getItem(savedSelected);
                inv.setItem(savedSelected, inv.getItem(bag.invSlot));
                inv.setItem(bag.invSlot, curHot);
                swappedSlot = bag.invSlot;
            }
            inv.setChanged();
            bot.gameMode.useItem(bot, bot.serverLevel(), bot.getMainHandItem(), InteractionHand.MAIN_HAND);
            boolean ok = bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu;
            if (!ok && swappedSlot >= 9) {
                ItemStack curHot = inv.getItem(savedSelected);
                inv.setItem(savedSelected, inv.getItem(swappedSlot));
                inv.setItem(swappedSlot, curHot);
                swappedSlot = -1;
                inv.selected = savedSelected;
                inv.setChanged();
            }
            return new BagMenuSession(bot, inv, savedSelected, swappedSlot, ok);
        }
        return new BagMenuSession(bot, inv, savedSelected, -1, false);
    }

    /**
     * Performs real {@link AbstractContainerMenu} slot transfers between player slots and bag slots.
     * Returns moved count (>= 0), or -1 if no menu opened.
     */
    private static int transferViaBagMenu(ServerPlayer bot, PortableBag bag, boolean store,
                                          boolean matchAllOrSurplus, Item targetItem,
                                          Predicate<ItemStack> takeMatcher, int maxMove,
                                          Set<String> extraProtected, Map<String, Integer> movedCounts) {
        if (bot.containerMenu != bot.inventoryMenu) {
            bot.closeContainer();
        }
        int movedTotal = 0;
        try (BagMenuSession session = openBagMenuSession(bot, bag)) {
            if (!session.opened()) {
                return -1;
            }
            AbstractContainerMenu menu = bot.containerMenu;
            InventoryPolicy.BulkStoreTracker bulkTracker = (store && matchAllOrSurplus)
                    ? InventoryPolicy.BulkStoreTracker.forPlayer(bot) : null;
            List<Integer> sourceIndices = new ArrayList<>();
            List<Integer> destIndices = new ArrayList<>();
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.getSlot(i);
                boolean isPlayerSlot = slot.container == bot.getInventory();
                if (store ? isPlayerSlot : !isPlayerSlot) {
                    sourceIndices.add(i);
                } else {
                    destIndices.add(i);
                }
            }

            for (int srcIdx : sourceIndices) {
                if (movedTotal >= maxMove) break;
                ItemStack st = menu.getSlot(srcIdx).getItem();
                if (st.isEmpty()) continue;
                int allowedHere;
                if (store) {
                    allowedHere = computeStorableAmount(st, matchAllOrSurplus, targetItem, bulkTracker, extraProtected);
                    if (allowedHere <= 0) continue;
                } else {
                    if (takeMatcher != null && !takeMatcher.test(st)) continue;
                    allowedHere = st.getCount();
                }

                int remaining = Math.min(allowedHere, maxMove - movedTotal);
                int before = st.getCount();
                Item movedType = st.getItem();
                String path = BuiltInRegistries.ITEM.getKey(movedType).getPath();

                if (before <= remaining) {
                    menu.clicked(srcIdx, 0, ClickType.QUICK_MOVE, bot);
                } else {
                    movePartialAcrossMenu(bot, menu, srcIdx, destIndices, remaining);
                }
                returnCarriedItemToInventory(bot);
                ItemStack afterStack = menu.getSlot(srcIdx).getItem();
                int after = afterStack.getItem() == movedType ? afterStack.getCount() : 0;
                int delta = Math.max(0, before - after);
                if (delta > 0) {
                    movedTotal += delta;
                    movedCounts.merge(path, delta, Integer::sum);
                }
            }
            menu.broadcastChanges();
        }
        persistPortableBagChanges(bot, bag);
        return movedTotal;
    }

    private static void movePartialAcrossMenu(ServerPlayer bot, AbstractContainerMenu menu,
                                              int srcIdx, List<Integer> destIndices, int amount) {
        ItemStack src = menu.getSlot(srcIdx).getItem();
        if (src.isEmpty() || amount <= 0) return;
        menu.clicked(srcIdx, 0, ClickType.PICKUP, bot);
        int left = amount;
        for (int dstIdx : destIndices) {
            if (left <= 0) break;
            ItemStack carried = menu.getCarried();
            if (carried.isEmpty()) break;
            Slot dstSlot = menu.getSlot(dstIdx);
            if (!dstSlot.mayPlace(carried)) continue;
            ItemStack existing = dstSlot.getItem();
            int cap = dstSlot.getMaxStackSize(carried);
            int space;
            if (existing.isEmpty()) {
                space = cap;
            } else if (ItemStack.isSameItemSameComponents(existing, carried)) {
                space = Math.max(0, Math.min(cap, carried.getMaxStackSize()) - existing.getCount());
            } else {
                continue;
            }
            int drops = Math.min(left, space);
            for (int k = 0; k < drops; k++) {
                menu.clicked(dstIdx, 1, ClickType.PICKUP, bot);
                left--;
            }
        }
        if (!menu.getCarried().isEmpty()) {
            menu.clicked(srcIdx, 0, ClickType.PICKUP, bot);
        }
    }

    private static void returnCarriedItemToInventory(ServerPlayer bot) {
        if (bot == null || bot.containerMenu == null) return;
        ItemStack carried = bot.containerMenu.getCarried();
        if (carried == null || carried.isEmpty()) return;
        bot.containerMenu.setCarried(ItemStack.EMPTY);
        if (!bot.getInventory().add(carried) && !carried.isEmpty()) {
            bot.drop(carried, false);
        }
        bot.inventoryMenu.broadcastChanges();
    }

    private static int storeIntoSimpleContainer(ServerPlayer bot, Container container, boolean surplusMode,
                                                Item targetItem, int maxMove, Set<String> extraProtected,
                                                Map<String, Integer> movedCounts) {
        int movedTotal = 0;
        InventoryPolicy.BulkStoreTracker bulkTracker = surplusMode
                ? InventoryPolicy.BulkStoreTracker.forPlayer(bot) : null;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.items.size() && movedTotal < maxMove; i++) {
            ItemStack st = inv.items.get(i);
            int allowed = computeStorableAmount(st, surplusMode, targetItem, bulkTracker, extraProtected);
            if (allowed <= 0) continue;
            int want = Math.min(allowed, maxMove - movedTotal);
            int inserted = insertIntoContainer(container, st.copyWithCount(want));
            if (inserted > 0) {
                String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                inv.removeItem(i, inserted);
                movedTotal += inserted;
                movedCounts.merge(path, inserted, Integer::sum);
            }
        }
        return movedTotal;
    }

    private static int takeFromSimpleContainer(ServerPlayer bot, Container container, Predicate<ItemStack> matcher,
                                               int maxTake, Map<String, Integer> takenCounts) {
        int takenTotal = 0;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < container.getContainerSize() && takenTotal < maxTake; i++) {
            ItemStack st = container.getItem(i);
            if (st.isEmpty() || !matcher.test(st)) continue;
            int want = Math.min(st.getCount(), maxTake - takenTotal);
            ItemStack slice = st.copyWithCount(want);
            if (inv.add(slice)) {
                int actualMoved = want - slice.getCount();
                if (actualMoved > 0) {
                    String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                    container.removeItem(i, actualMoved);
                    takenTotal += actualMoved;
                    takenCounts.merge(path, actualMoved, Integer::sum);
                }
            }
        }
        return takenTotal;
    }

    private static int storeIntoContainerComponent(ServerPlayer bot, PortableBag bag, boolean surplusMode,
                                                   Item targetItem, int maxMove, Set<String> extraProtected,
                                                   Map<String, Integer> movedCounts) {
        ItemContainerContents contents = bag.stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY);
        int size = Math.max(27, contents.getSlots());
        NonNullList<ItemStack> slots = NonNullList.withSize(size, ItemStack.EMPTY);
        contents.copyInto(slots);

        int movedTotal = 0;
        InventoryPolicy.BulkStoreTracker bulkTracker = surplusMode
                ? InventoryPolicy.BulkStoreTracker.forPlayer(bot) : null;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.items.size() && movedTotal < maxMove; i++) {
            ItemStack st = inv.items.get(i);
            if (st.isEmpty() || !st.getItem().canFitInsideContainerItems()) continue;
            int allowed = computeStorableAmount(st, surplusMode, targetItem, bulkTracker, extraProtected);
            if (allowed <= 0) continue;
            int want = Math.min(allowed, maxMove - movedTotal);
            int inserted = insertIntoStackList(slots, st.copyWithCount(want));
            if (inserted > 0) {
                String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                inv.removeItem(i, inserted);
                movedTotal += inserted;
                movedCounts.merge(path, inserted, Integer::sum);
            }
        }
        if (movedTotal > 0) {
            bag.stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(slots));
            persistPortableBagChanges(bot, bag);
        }
        return movedTotal;
    }

    private static int takeFromContainerComponent(ServerPlayer bot, PortableBag bag, Predicate<ItemStack> matcher,
                                                  int maxTake, Map<String, Integer> takenCounts) {
        ItemContainerContents contents = bag.stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY);
        int size = Math.max(27, contents.getSlots());
        NonNullList<ItemStack> slots = NonNullList.withSize(size, ItemStack.EMPTY);
        contents.copyInto(slots);

        int takenTotal = 0;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < slots.size() && takenTotal < maxTake; i++) {
            ItemStack st = slots.get(i);
            if (st.isEmpty() || !matcher.test(st)) continue;
            int want = Math.min(st.getCount(), maxTake - takenTotal);
            ItemStack slice = st.copyWithCount(want);
            if (inv.add(slice)) {
                int actualMoved = want - slice.getCount();
                if (actualMoved > 0) {
                    String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                    st.shrink(actualMoved);
                    if (st.isEmpty()) slots.set(i, ItemStack.EMPTY);
                    takenTotal += actualMoved;
                    takenCounts.merge(path, actualMoved, Integer::sum);
                }
            }
        }
        if (takenTotal > 0) {
            bag.stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(slots));
            persistPortableBagChanges(bot, bag);
        }
        return takenTotal;
    }

    private static int storeIntoBundleComponent(ServerPlayer bot, PortableBag bag, boolean surplusMode,
                                                Item targetItem, int maxMove, Set<String> extraProtected,
                                                Map<String, Integer> movedCounts) {
        BundleContents current = bag.stack.getOrDefault(DataComponents.BUNDLE_CONTENTS, BundleContents.EMPTY);
        BundleContents.Mutable mut = new BundleContents.Mutable(current);
        int movedTotal = 0;
        InventoryPolicy.BulkStoreTracker bulkTracker = surplusMode
                ? InventoryPolicy.BulkStoreTracker.forPlayer(bot) : null;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.items.size() && movedTotal < maxMove; i++) {
            ItemStack st = inv.items.get(i);
            if (st.isEmpty() || !st.getItem().canFitInsideContainerItems()) continue;
            int allowed = computeStorableAmount(st, surplusMode, targetItem, bulkTracker, extraProtected);
            if (allowed <= 0) continue;
            int want = Math.min(allowed, maxMove - movedTotal);
            ItemStack slice = st.copyWithCount(want);
            int inserted = mut.tryInsert(slice);
            if (inserted > 0) {
                String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                inv.removeItem(i, inserted);
                movedTotal += inserted;
                movedCounts.merge(path, inserted, Integer::sum);
            }
        }
        if (movedTotal > 0) {
            bag.stack.set(DataComponents.BUNDLE_CONTENTS, mut.toImmutable());
            persistPortableBagChanges(bot, bag);
        }
        return movedTotal;
    }

    private static int takeFromBundleComponent(ServerPlayer bot, PortableBag bag, Predicate<ItemStack> matcher,
                                               int maxTake, Map<String, Integer> takenCounts) {
        BundleContents current = bag.stack.getOrDefault(DataComponents.BUNDLE_CONTENTS, BundleContents.EMPTY);
        if (current.isEmpty()) return 0;
        List<ItemStack> kept = new ArrayList<>();
        int takenTotal = 0;
        Inventory inv = bot.getInventory();
        for (ItemStack st : current.itemsCopy()) {
            if (st.isEmpty()) continue;
            if (takenTotal < maxTake && matcher.test(st)) {
                int want = Math.min(st.getCount(), maxTake - takenTotal);
                ItemStack slice = st.copyWithCount(want);
                if (inv.add(slice)) {
                    int actualMoved = want - slice.getCount();
                    if (actualMoved > 0) {
                        String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                        st.shrink(actualMoved);
                        takenTotal += actualMoved;
                        takenCounts.merge(path, actualMoved, Integer::sum);
                    }
                }
            }
            if (!st.isEmpty()) {
                kept.add(st);
            }
        }
        if (takenTotal > 0) {
            bag.stack.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(kept));
            persistPortableBagChanges(bot, bag);
        }
        return takenTotal;
    }

    private static int storeIntoItemHandler(ServerPlayer bot, PortableBag bag, IItemHandler handler,
                                            boolean surplusMode, Item targetItem, int maxMove,
                                            Set<String> extraProtected, Map<String, Integer> movedCounts) {
        int movedTotal = 0;
        InventoryPolicy.BulkStoreTracker bulkTracker = surplusMode
                ? InventoryPolicy.BulkStoreTracker.forPlayer(bot) : null;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.items.size() && movedTotal < maxMove; i++) {
            ItemStack st = inv.items.get(i);
            int allowed = computeStorableAmount(st, surplusMode, targetItem, bulkTracker, extraProtected);
            if (allowed <= 0) continue;
            int want = Math.min(allowed, maxMove - movedTotal);
            ItemStack toInsert = st.copyWithCount(want);
            for (int slot = 0; slot < handler.getSlots() && !toInsert.isEmpty(); slot++) {
                toInsert = handler.insertItem(slot, toInsert, false);
            }
            int inserted = want - toInsert.getCount();
            if (inserted > 0) {
                String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                inv.removeItem(i, inserted);
                movedTotal += inserted;
                movedCounts.merge(path, inserted, Integer::sum);
            }
        }
        if (movedTotal > 0) {
            persistPortableBagChanges(bot, bag);
        }
        return movedTotal;
    }

    private static int takeFromItemHandler(ServerPlayer bot, PortableBag bag, IItemHandler handler,
                                           Predicate<ItemStack> matcher, int maxTake,
                                           Map<String, Integer> takenCounts) {
        int takenTotal = 0;
        Inventory inv = bot.getInventory();
        for (int slot = 0; slot < handler.getSlots() && takenTotal < maxTake; slot++) {
            ItemStack st = handler.getStackInSlot(slot);
            if (st.isEmpty() || !matcher.test(st)) continue;
            int want = Math.min(st.getCount(), maxTake - takenTotal);
            ItemStack extracted = handler.extractItem(slot, want, false);
            if (extracted.isEmpty()) continue;
            int extractedCount = extracted.getCount();
            String path = BuiltInRegistries.ITEM.getKey(extracted.getItem()).getPath();
            inv.add(extracted);
            int leftover = extracted.getCount();
            if (leftover > 0) {
                handler.insertItem(slot, extracted, false);
            }
            int actualMoved = extractedCount - leftover;
            if (actualMoved > 0) {
                takenTotal += actualMoved;
                takenCounts.merge(path, actualMoved, Integer::sum);
            }
        }
        if (takenTotal > 0) {
            persistPortableBagChanges(bot, bag);
        }
        return takenTotal;
    }

    static void persistPortableBagChanges(ServerPlayer bot, PortableBag bag) {
        if (bag.origin == BagOrigin.ACCESSORY && bag.accessoryContainer != null) {
            try {
                CONTAINER_MARK_CHANGED.invoke(bag.accessoryContainer);
                CONTAINER_UPDATE.invoke(bag.accessoryContainer);
                Optional<?> capOpt = (Optional<?>) ACC_CAP_GET_OPT.invoke(null, bot);
                if (capOpt != null && capOpt.isPresent()) {
                    ACC_CAP_UPDATE.invoke(capOpt.get());
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] persist accessory bag change failed: {}", error.toString());
            }
        } else if (bag.origin == BagOrigin.CURIO && bag.accessoryContainer != null && CURIOS_STACKS_HANDLER_UPDATE != null) {
            try {
                CURIOS_STACKS_HANDLER_UPDATE.invoke(bag.accessoryContainer);
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] persist curio bag change failed: {}", error.toString());
            }
        }
        bot.getInventory().setChanged();
        bot.containerMenu.broadcastChanges();
    }

    private static boolean matchesUnequipQuery(String q, String slotName, ItemStack st) {
        if (q.isEmpty() || "all".equals(q)) return true;
        String cleanQ = q.startsWith("curios:") ? q.substring("curios:".length())
                : (q.startsWith("accessories:") ? q.substring("accessories:".length()) : q);
        if ((cleanQ.contains("背包") || cleanQ.contains("背囊")) && isBackpackItem(st.getItem())) {
            return true;
        }
        String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString().toLowerCase(Locale.ROOT);
        String shortPath = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath().toLowerCase(Locale.ROOT);
        String sl = slotName == null ? "" : slotName.toLowerCase(Locale.ROOT);
        return sl.contains(cleanQ) || id.contains(cleanQ) || shortPath.contains(cleanQ) || cleanQ.contains(shortPath);
    }

    /** Safely unequips worn Curios, Accessories, or Backpacked items into main inventory (never drops onto the ground when full). */
    public static String unequipAccessoryOrBackpack(ServerPlayer bot, String query) {
        if (bot == null) return "身体未就绪";
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        Inventory inv = bot.getInventory();
        List<String> blockedNames = new ArrayList<>();

        if (CURIOS_AVAILABLE) {
            try {
                Optional<?> curioOpt = (Optional<?>) CURIOS_GET_INVENTORY.invoke(null, bot);
                if (curioOpt != null && curioOpt.isPresent()) {
                    Map<?, ?> curios = (Map<?, ?>) CURIOS_HANDLER_GET_CURIOS.invoke(curioOpt.get());
                    List<String> removedNames = new ArrayList<>();
                    if (curios != null) {
                        for (var entry : curios.entrySet()) {
                            String slotName = String.valueOf(entry.getKey());
                            Object stacksHandler = entry.getValue();
                            Object dyn = CURIOS_STACKS_HANDLER_GET_STACKS.invoke(stacksHandler);
                            if (dyn instanceof IItemHandlerModifiable modifiable) {
                                boolean changed = false;
                                for (int i = 0; i < modifiable.getSlots(); i++) {
                                    ItemStack st = modifiable.getStackInSlot(i);
                                    if (st.isEmpty() || !matchesUnequipQuery(q, slotName, st)) continue;
                                    if (InventoryPolicy.maxInsertable(bot, st) < st.getCount()) {
                                        blockedNames.add("curios:" + slotName + "[" + i + "]=" + shortItemLabel(st));
                                        continue;
                                    }
                                    ItemStack taken = st.copy();
                                    if (!inv.add(taken)) {
                                        blockedNames.add("curios:" + slotName + "[" + i + "]=" + shortItemLabel(st));
                                        continue;
                                    }
                                    modifiable.setStackInSlot(i, ItemStack.EMPTY);
                                    removedNames.add("curios:" + slotName + "[" + i + "]=" + shortItemLabel(st));
                                    changed = true;
                                }
                                if (changed) {
                                    CURIOS_STACKS_HANDLER_UPDATE.invoke(stacksHandler);
                                }
                            }
                        }
                    }
                    if (!removedNames.isEmpty()) {
                        inv.setChanged();
                        bot.containerMenu.broadcastChanges();
                        return "SUCCEEDED (已卸下Curios饰品: " + String.join(", ", removedNames) + ")";
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] unequip curio failed: {}", error.toString());
            }
        }
        if (ACCESSORIES_AVAILABLE) {
            try {
                Optional<?> capOpt = (Optional<?>) ACC_CAP_GET_OPT.invoke(null, bot);
                if (capOpt != null && capOpt.isPresent()) {
                    Object cap = capOpt.get();
                    Map<?, ?> containers = (Map<?, ?>) ACC_CAP_GET_CONTAINERS.invoke(cap);
                    List<String> removedNames = new ArrayList<>();
                    if (containers != null) {
                        for (var entry : containers.entrySet()) {
                            String slotName = String.valueOf(entry.getKey());
                            Object accCont = entry.getValue();
                            Container simple = (Container) CONTAINER_GET_ACCESSORIES.invoke(accCont);
                            boolean changed = false;
                            for (int i = 0; i < simple.getContainerSize(); i++) {
                                ItemStack st = simple.getItem(i);
                                if (st.isEmpty() || !matchesUnequipQuery(q, slotName, st)) continue;
                                if (InventoryPolicy.maxInsertable(bot, st) < st.getCount()) {
                                    blockedNames.add("accessories:" + slotName + "[" + i + "]=" + shortItemLabel(st));
                                    continue;
                                }
                                ItemStack taken = simple.removeItemNoUpdate(i);
                                if (!inv.add(taken)) {
                                    simple.setItem(i, taken);
                                    blockedNames.add("accessories:" + slotName + "[" + i + "]=" + shortItemLabel(st));
                                    continue;
                                }
                                removedNames.add("accessories:" + slotName + "[" + i + "]=" + shortItemLabel(taken));
                                changed = true;
                            }
                            if (changed) {
                                CONTAINER_MARK_CHANGED.invoke(accCont);
                                CONTAINER_UPDATE.invoke(accCont);
                            }
                        }
                    }
                    if (!removedNames.isEmpty()) {
                        ACC_CAP_UPDATE.invoke(cap);
                        inv.setChanged();
                        bot.containerMenu.broadcastChanges();
                        return "SUCCEEDED (已卸下配饰: " + String.join(", ", removedNames) + ")";
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] unequip accessory failed: {}", error.toString());
            }
        }
        if (BACKPACKED_AVAILABLE && (q.isEmpty() || "all".equals(q) || q.contains("backpack") || q.contains("背包") || q.contains("背囊"))) {
            try {
                ItemStack existing = (ItemStack) BP_GET_FIRST_STACK.invoke(null, bot);
                if (existing != null && !existing.isEmpty()) {
                    if (InventoryPolicy.maxInsertable(bot, existing) < existing.getCount()) {
                        blockedNames.add("backpacked=" + shortItemLabel(existing));
                    } else {
                        NonNullList<?> removed = (NonNullList<?>) BP_REMOVE_ALL.invoke(null, bot);
                        int count = 0;
                        if (removed != null) {
                            for (Object obj : removed) {
                                if (obj instanceof ItemStack st && !st.isEmpty()) {
                                    if (!inv.add(st.copy())) bot.drop(st.copy(), false, true);
                                    count++;
                                }
                            }
                        }
                        if (count > 0) {
                            inv.setChanged();
                            bot.containerMenu.broadcastChanges();
                            return "SUCCEEDED (已卸下随身背包回到主背包)";
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] unequip backpack failed: {}", error.toString());
            }
        }
        if (!blockedNames.isEmpty()) {
            return "INVENTORY_FULL: 背包已满(free=" + InventoryPolicy.freeMainSlots(bot) + "/36)，无法安全卸下 "
                    + String.join(", ", blockedNames) + "，请先腾出 1 个主背包空位";
        }
        return "未找到匹配的已穿戴饰品/配饰或随身背包: " + (query == null ? "" : query);
    }

    /**
     * Unequips the first worn item (Curios -> Accessories -> Backpacked -> Chest armor) matching {@code matcher}
     * into main inventory so crafting/smithing recipes can consume it.
     */
    public static Optional<UnequippedWornItem> unequipFirstWornMatching(ServerPlayer bot, Predicate<ItemStack> matcher) {
        if (bot == null || matcher == null) return Optional.empty();
        Inventory inv = bot.getInventory();
        if (CURIOS_AVAILABLE) {
            try {
                Optional<?> curioOpt = (Optional<?>) CURIOS_GET_INVENTORY.invoke(null, bot);
                if (curioOpt != null && curioOpt.isPresent()) {
                    Map<?, ?> curios = (Map<?, ?>) CURIOS_HANDLER_GET_CURIOS.invoke(curioOpt.get());
                    if (curios != null) {
                        for (var entry : curios.entrySet()) {
                            String slotName = String.valueOf(entry.getKey());
                            Object stacksHandler = entry.getValue();
                            Object dyn = CURIOS_STACKS_HANDLER_GET_STACKS.invoke(stacksHandler);
                            if (dyn instanceof IItemHandlerModifiable modifiable) {
                                for (int i = 0; i < modifiable.getSlots(); i++) {
                                    ItemStack st = modifiable.getStackInSlot(i);
                                    if (st.isEmpty() || !matcher.test(st)) continue;
                                    if (InventoryPolicy.maxInsertable(bot, st) < st.getCount()) return Optional.empty();
                                    ItemStack taken = st.copy();
                                    if (!inv.add(taken)) return Optional.empty();
                                    modifiable.setStackInSlot(i, ItemStack.EMPTY);
                                    CURIOS_STACKS_HANDLER_UPDATE.invoke(stacksHandler);
                                    inv.setChanged();
                                    bot.containerMenu.broadcastChanges();
                                    return Optional.of(new UnequippedWornItem(st.copy(), "curios", slotName, i));
                                }
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] unequipFirstWornMatching curio failed: {}", error.toString());
            }
        }
        if (ACCESSORIES_AVAILABLE) {
            try {
                Optional<?> capOpt = (Optional<?>) ACC_CAP_GET_OPT.invoke(null, bot);
                if (capOpt != null && capOpt.isPresent()) {
                    Object cap = capOpt.get();
                    Map<?, ?> containers = (Map<?, ?>) ACC_CAP_GET_CONTAINERS.invoke(cap);
                    if (containers != null) {
                        for (var entry : containers.entrySet()) {
                            String slotName = String.valueOf(entry.getKey());
                            Object accCont = entry.getValue();
                            Container simple = (Container) CONTAINER_GET_ACCESSORIES.invoke(accCont);
                            for (int i = 0; i < simple.getContainerSize(); i++) {
                                ItemStack st = simple.getItem(i);
                                if (st.isEmpty() || !matcher.test(st)) continue;
                                if (InventoryPolicy.maxInsertable(bot, st) < st.getCount()) return Optional.empty();
                                ItemStack taken = simple.removeItemNoUpdate(i);
                                if (!inv.add(taken)) {
                                    simple.setItem(i, taken);
                                    return Optional.empty();
                                }
                                CONTAINER_MARK_CHANGED.invoke(accCont);
                                CONTAINER_UPDATE.invoke(accCont);
                                ACC_CAP_UPDATE.invoke(cap);
                                inv.setChanged();
                                bot.containerMenu.broadcastChanges();
                                return Optional.of(new UnequippedWornItem(taken.copy(), "accessories", slotName, i));
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] unequipFirstWornMatching accessory failed: {}", error.toString());
            }
        }
        if (BACKPACKED_AVAILABLE) {
            try {
                ItemStack existing = (ItemStack) BP_GET_FIRST_STACK.invoke(null, bot);
                if (existing != null && !existing.isEmpty() && matcher.test(existing)) {
                    if (InventoryPolicy.maxInsertable(bot, existing) < existing.getCount()) return Optional.empty();
                    NonNullList<?> removed = (NonNullList<?>) BP_REMOVE_ALL.invoke(null, bot);
                    if (removed != null) {
                        for (Object obj : removed) {
                            if (obj instanceof ItemStack st && !st.isEmpty()) {
                                if (!inv.add(st.copy())) bot.drop(st.copy(), false, true);
                                inv.setChanged();
                                bot.containerMenu.broadcastChanges();
                                return Optional.of(new UnequippedWornItem(st.copy(), "backpacked", "back", 0));
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] unequipFirstWornMatching backpacked failed: {}", error.toString());
            }
        }
        ItemStack chest = bot.getItemBySlot(EquipmentSlot.CHEST);
        if (!chest.isEmpty() && matcher.test(chest)) {
            if (InventoryPolicy.maxInsertable(bot, chest) < chest.getCount()) return Optional.empty();
            ItemStack copy = chest.copy();
            if (!inv.add(copy)) return Optional.empty();
            bot.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
            inv.setChanged();
            bot.containerMenu.broadcastChanges();
            return Optional.of(new UnequippedWornItem(chest.copy(), "armor", "chest", 0));
        }
        return Optional.empty();
    }

    /** Equips the first stack matching {@code item} from main inventory back into its preferred Curio/Accessory/Backpacked/Chest slot. */
    public static String equipFromInventoryToBackOrCurio(ServerPlayer bot, Item item, String preferredSlot) {
        if (bot == null || item == null) return null;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack st = inv.items.get(i);
            if (!st.isEmpty() && st.is(item)) {
                String slotHint = (preferredSlot != null && !preferredSlot.isBlank())
                        ? preferredSlot
                        : (isBackpackItem(item) ? "back" : "curios");
                String res = tryEquipModpackSlot(bot, inv, i, slotHint);
                if (res != null) return res;
                if (st.getItem() instanceof net.minecraft.world.item.Equipable eq) {
                    EquipmentSlot eqSlot = eq.getEquipmentSlot();
                    if (eqSlot.getType() == EquipmentSlot.Type.HUMANOID_ARMOR && bot.getItemBySlot(eqSlot).isEmpty()) {
                        ItemStack moved = inv.removeItem(i, 1);
                        bot.setItemSlot(eqSlot, moved);
                        inv.setChanged();
                        bot.containerMenu.broadcastChanges();
                        return "equipped " + eqSlot.getName() + " " + shortItemLabel(moved);
                    }
                }
                return null;
            }
        }
        return null;
    }

    private static Container getWornBackpackContainer(ServerPlayer bot) {
        if (!BACKPACKED_AVAILABLE || BP_INV_ACCESS_CLASS == null || !BP_INV_ACCESS_CLASS.isInstance(bot)) {
            return null;
        }
        try {
            Object inv = BP_GET_INV.invoke(bot, 0);
            return inv instanceof Container c ? c : null;
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] getWornBackpackContainer failed: {}", error.toString());
            return null;
        }
    }

    private static void saveBackpackContainer(Container bpInv, ServerPlayer bot) {
        bpInv.setChanged();
        if (BP_SAVE_TO_STACK != null) {
            try {
                BP_SAVE_TO_STACK.invoke(bpInv);
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] saveItemsToStack failed: {}", error.toString());
            }
        }
        bot.getInventory().setChanged();
        bot.containerMenu.broadcastChanges();
    }

    private static int insertIntoContainer(Container container, ItemStack stack) {
        if (stack.isEmpty()) return 0;
        int original = stack.getCount();
        int maxStack = Math.min(stack.getMaxStackSize(), container.getMaxStackSize());
        for (int i = 0; i < container.getContainerSize() && !stack.isEmpty(); i++) {
            if (!container.canPlaceItem(i, stack)) continue;
            ItemStack existing = container.getItem(i);
            if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(existing, stack) && existing.isStackable()) {
                int space = Math.max(0, maxStack - existing.getCount());
                int add = Math.min(space, stack.getCount());
                if (add > 0) {
                    existing.grow(add);
                    stack.shrink(add);
                }
            }
        }
        for (int i = 0; i < container.getContainerSize() && !stack.isEmpty(); i++) {
            if (!container.canPlaceItem(i, stack)) continue;
            ItemStack existing = container.getItem(i);
            if (existing.isEmpty()) {
                int take = Math.min(maxStack, stack.getCount());
                container.setItem(i, stack.split(take));
            }
        }
        return original - stack.getCount();
    }

    private static int insertIntoStackList(NonNullList<ItemStack> slots, ItemStack stack) {
        if (stack.isEmpty()) return 0;
        int original = stack.getCount();
        int maxStack = stack.getMaxStackSize();
        for (int i = 0; i < slots.size() && !stack.isEmpty(); i++) {
            ItemStack existing = slots.get(i);
            if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(existing, stack) && existing.isStackable()) {
                int space = Math.max(0, maxStack - existing.getCount());
                int add = Math.min(space, stack.getCount());
                if (add > 0) {
                    existing.grow(add);
                    stack.shrink(add);
                }
            }
        }
        for (int i = 0; i < slots.size() && !stack.isEmpty(); i++) {
            if (slots.get(i).isEmpty()) {
                int take = Math.min(maxStack, stack.getCount());
                slots.set(i, stack.split(take));
            }
        }
        return original - stack.getCount();
    }

    private static String summarizeContainerSlots(Container container) {
        int totalSlots = container.getContainerSize();
        List<ItemStack> stacks = new ArrayList<>(totalSlots);
        for (int i = 0; i < totalSlots; i++) {
            stacks.add(container.getItem(i));
        }
        return summarizeStackList(stacks);
    }

    private static String summarizeStackList(List<?> stacks) {
        int usedSlots = 0;
        int totalSlots = stacks.size();
        boolean hasPartialStack = false;
        List<ItemStack> nonEmpty = new ArrayList<>();
        for (Object obj : stacks) {
            if (obj instanceof ItemStack st && !st.isEmpty()) {
                usedSlots++;
                nonEmpty.add(st);
                if (st.isStackable() && st.getCount() < st.getMaxStackSize()) {
                    hasPartialStack = true;
                }
            }
        }
        String fullNote = (totalSlots > 0 && usedSlots == totalSlots)
                ? (hasPartialStack ? "（全槽占用，仅同类未满堆叠可继续并入）" : "（已彻底装满）")
                : "";
        return "已用槽位 " + usedSlots + "/" + totalSlots + fullNote + " (" + formatStacksCompact(nonEmpty) + ")";
    }

    private static String formatStacksCompact(List<ItemStack> stacks) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ItemStack st : stacks) {
            if (st != null && !st.isEmpty()) {
                String id = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                counts.merge(id, st.getCount(), Integer::sum);
            }
        }
        return counts.isEmpty() ? "空" : formatItemCounts(counts);
    }

    static String formatItemCounts(Map<String, Integer> counts) {
        List<String> parts = new ArrayList<>(counts.size());
        for (var e : counts.entrySet()) {
            parts.add(e.getKey() + "=" + e.getValue());
        }
        return String.join(", ", parts);
    }

    static Item resolveSingleItem(String query, PuppetDriver driver) {
        if (query == null || query.isBlank()) return null;
        String clean = query.strip().toLowerCase(Locale.ROOT);
        if (clean.contains(":")) {
            ResourceLocation exactRl = ResourceLocation.tryParse(clean);
            if (exactRl != null) {
                var exact = BuiltInRegistries.ITEM.getOptional(exactRl);
                if (exact.isPresent()) return exact.get();
            }
        }
        String resolved = ItemResolver.resolve(query, driver);
        ResourceLocation rl = ResourceLocation.tryParse(resolved.contains(":") ? resolved : "minecraft:" + resolved);
        return rl == null ? null : BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
    }

    private static boolean isBackpackedModItem(Item item) {
        if (item == null) return false;
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        return "backpacked".equals(key.getNamespace()) && key.getPath().contains("backpack");
    }

    private static boolean isInmisBackpackItem(ItemStack stack) {
        return INMIS_AVAILABLE && INMIS_BACKPACK_ITEM_CLASS != null
                && !stack.isEmpty() && INMIS_BACKPACK_ITEM_CLASS.isInstance(stack.getItem());
    }

    private static boolean isInmisItem(ItemStack stack) {
        if (!INMIS_AVAILABLE || stack.isEmpty()) return false;
        return (INMIS_BACKPACK_ITEM_CLASS != null && INMIS_BACKPACK_ITEM_CLASS.isInstance(stack.getItem()))
                || (INMIS_ENDER_BACKPACK_CLASS != null && INMIS_ENDER_BACKPACK_CLASS.isInstance(stack.getItem()));
    }

    private static boolean isMenuOpenedPortableBag(PortableBag bag) {
        if (bag == null || bag.stack.isEmpty()) return false;
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(bag.stack.getItem());
        String ns = key.getNamespace();
        return "inmis".equals(ns) || "travelersbackpack".equals(ns);
    }

    public static boolean isBackpackItem(Item item) {
        if (item == null) return false;
        if (item instanceof BundleItem) return true;
        if (item instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock) return true;
        if (INMIS_AVAILABLE && ((INMIS_BACKPACK_ITEM_CLASS != null && INMIS_BACKPACK_ITEM_CLASS.isInstance(item))
                || (INMIS_ENDER_BACKPACK_CLASS != null && INMIS_ENDER_BACKPACK_CLASS.isInstance(item)))) {
            return true;
        }
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
        return ModpackFilterRules.isLikelyBackpackItemId(key.getNamespace(), key.getPath());
    }

    public static boolean isPortableStorage(ItemStack stack) {
        if (stack == null || stack.isEmpty() || stack.getCount() > 1) return false;
        Item item = stack.getItem();
        if (isBackpackItem(item)) return true;
        // Placeable blocks (e.g. furnaces, chests, machines) are never portable bags (BUG-10).
        if (item instanceof BlockItem) return false;
        return stack.has(DataComponents.BUNDLE_CONTENTS)
                || stack.getCapability(Capabilities.ItemHandler.ITEM) != null;
    }

    static String shortItemLabel(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "空";
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        String id = "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
        return stack.getCount() > 1 ? id + "x" + stack.getCount() : id;
    }

    /**
     * Attempts to withdraw up to {@code maxCount} items matching {@code matcher} from worn or carried
     * portable storage into {@code bot}'s main inventory. Returns total items withdrawn.
     */
    public static int tryWithdrawMatchingFromPortableBags(
            ServerPlayer bot, Predicate<ItemStack> matcher, int maxCount) {
        if (bot == null || matcher == null || maxCount <= 0) return 0;
        List<PortableBag> bags = discoverPortableBags(bot);
        int remaining = maxCount;
        int total = 0;
        Map<String, Integer> taken = new LinkedHashMap<>();
        for (PortableBag bag : bags) {
            if (remaining <= 0) break;
            int movedHere = takeFromSingleBag(bot, bag, matcher, remaining, taken);
            if (movedHere > 0) {
                remaining -= movedHere;
                total += movedHere;
            }
        }
        if (remaining > 0) {
            ModpackSpiBootstrap.ensureInitialized();
            for (ModpackSpi.PortableStorageProvider provider : ModpackCapabilityRegistry.storageProviders()) {
                if (remaining <= 0) break;
                if (isBuiltinStorageSpiId(provider.id())) continue;
                int moved = provider.withdrawMatching(bot, matcher, remaining);
                if (moved > 0) {
                    total += moved;
                    remaining -= moved;
                }
            }
        }
        return total;
    }

    /**
     * Counts items matching {@code matcher} across all worn or carried portable storage bags.
     */
    public static int countMatchingInPortableBags(ServerPlayer bot, Predicate<ItemStack> matcher) {
        if (bot == null || matcher == null) return 0;
        List<PortableBag> bags = discoverPortableBags(bot);
        int total = 0;
        for (PortableBag bag : bags) {
            if (bag.origin == BagOrigin.BACKPACKED) {
                Container bpInv = getWornBackpackContainer(bot);
                if (bpInv != null) {
                    for (int i = 0; i < bpInv.getContainerSize(); i++) {
                        ItemStack st = bpInv.getItem(i);
                        if (!st.isEmpty() && matcher.test(st)) total += st.getCount();
                    }
                }
                continue;
            }
            ItemContainerContents containerComp = bag.stack.get(DataComponents.CONTAINER);
            if (containerComp != null) {
                for (int i = 0; i < containerComp.getSlots(); i++) {
                    ItemStack st = containerComp.getStackInSlot(i);
                    if (!st.isEmpty() && matcher.test(st)) total += st.getCount();
                }
                continue;
            }
            BundleContents bundleComp = bag.stack.get(DataComponents.BUNDLE_CONTENTS);
            if (bundleComp != null) {
                for (ItemStack st : bundleComp.items()) {
                    if (!st.isEmpty() && matcher.test(st)) total += st.getCount();
                }
                continue;
            }
            IItemHandler handler = bag.stack.getCapability(Capabilities.ItemHandler.ITEM);
            if (handler != null) {
                for (int i = 0; i < handler.getSlots(); i++) {
                    ItemStack st = handler.getStackInSlot(i);
                    if (!st.isEmpty() && matcher.test(st)) total += st.getCount();
                }
            }
        }
        ModpackSpiBootstrap.ensureInitialized();
        for (ModpackSpi.PortableStorageProvider provider : ModpackCapabilityRegistry.storageProviders()) {
            if (isBuiltinStorageSpiId(provider.id())) continue;
            total += provider.countMatching(bot, matcher);
        }
        return total;
    }

    private static boolean isBuiltinStorageSpiId(String id) {
        return "amcp:portable_bags_bridge".equals(id)
                || "neoforge:item_handler".equals(id)
                || "vanilla:container_components".equals(id);
    }

    /**
     * Assesses the highest-priority equipped or carried portable backpack tier and slot saturation
     * so survival intuition hints can remind the model to upgrade cramped low-tier backpacks.
     */
    public static BackpackUpgradeAssessment assessBackpackUpgradeState(ServerPlayer bot) {
        if (bot == null) {
            return new BackpackUpgradeAssessment(false, "", 0, 0, false, 0);
        }
        List<PortableBag> bags = discoverPortableBags(bot);
        if (bags.isEmpty()) {
            return new BackpackUpgradeAssessment(false, "", 0, 0, false, 0);
        }
        PortableBag primary = bags.get(0);
        String id = BuiltInRegistries.ITEM.getKey(primary.stack.getItem()).toString();
        int[] usage = countBagSlotUsage(bot, primary);
        String lower = id.toLowerCase(Locale.ROOT);
        boolean lowTier = "sophisticatedbackpacks:backpack".equals(lower)
                || "sophisticatedbackpacks:copper_backpack".equals(lower)
                || "sophisticatedbackpacks:iron_backpack".equals(lower)
                || "inmis:frayed_backpack".equals(lower)
                || "inmis:plated_backpack".equals(lower)
                || "backpacked:backpack".equals(lower);
        int extraCarried = 0;
        for (int i = 1; i < bags.size(); i++) {
            if (bags.get(i).origin == BagOrigin.INVENTORY && isBackpackItem(bags.get(i).stack.getItem())) {
                extraCarried++;
            }
        }
        return new BackpackUpgradeAssessment(true, id, usage[0], usage[1], lowTier, extraCarried);
    }

    private static int[] countBagSlotUsage(ServerPlayer bot, PortableBag bag) {
        if (bag == null || bag.stack.isEmpty()) return new int[]{0, 0};
        if (bag.origin == BagOrigin.BACKPACKED) {
            Container bpInv = getWornBackpackContainer(bot);
            if (bpInv == null) return new int[]{0, 0};
            int used = 0;
            for (int i = 0; i < bpInv.getContainerSize(); i++) {
                if (!bpInv.getItem(i).isEmpty()) used++;
            }
            return new int[]{used, bpInv.getContainerSize()};
        }
        ItemContainerContents containerComp = bag.stack.get(DataComponents.CONTAINER);
        if (containerComp != null) {
            int used = 0;
            for (int i = 0; i < containerComp.getSlots(); i++) {
                if (!containerComp.getStackInSlot(i).isEmpty()) used++;
            }
            return new int[]{used, containerComp.getSlots()};
        }
        IItemHandler handler = bag.stack.getCapability(Capabilities.ItemHandler.ITEM);
        if (handler != null) {
            int used = 0;
            for (int i = 0; i < handler.getSlots(); i++) {
                if (!handler.getStackInSlot(i).isEmpty()) used++;
            }
            return new int[]{used, handler.getSlots()};
        }
        return new int[]{0, 0};
    }

    /**
     * Attempts to withdraw up to 8 units of an edible food item from any worn/carried portable
     * storage (Backpacked, Inmis, Container component, Bundle, or ItemHandler) into main inventory.
     */
    public static boolean tryWithdrawFoodFromPortableBags(ServerPlayer bot) {
        if (bot == null) return false;
        List<PortableBag> bags = discoverPortableBags(bot);
        if (bags.isEmpty()) return false;
        for (PortableBag bag : bags) {
            Item foodItem = findEdibleFoodInBag(bot, bag);
            if (foodItem != null) {
                Map<String, Integer> taken = new LinkedHashMap<>();
                int count = takeFromSingleBag(bot, bag, st -> st.getItem() == foodItem, 8, taken);
                if (count > 0) {
                    AMCP.LOG.info("[AMCP] auto-withdrew food {}x{} from portable bag {}",
                            BuiltInRegistries.ITEM.getKey(foodItem), count, bag.displayLabel());
                    return true;
                }
            }
        }
        return false;
    }

    private static Item findEdibleFoodInBag(ServerPlayer bot, PortableBag bag) {
        if (bag.origin == BagOrigin.BACKPACKED) {
            Container bpInv = getWornBackpackContainer(bot);
            if (bpInv != null) {
                for (int i = 0; i < bpInv.getContainerSize(); i++) {
                    ItemStack st = bpInv.getItem(i);
                    if (isGoodAutoFood(st)) return st.getItem();
                }
            }
            return null;
        }
        ItemContainerContents containerComp = bag.stack.get(DataComponents.CONTAINER);
        if (containerComp != null) {
            for (int i = 0; i < containerComp.getSlots(); i++) {
                ItemStack st = containerComp.getStackInSlot(i);
                if (isGoodAutoFood(st)) return st.getItem();
            }
        }
        BundleContents bundleComp = bag.stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundleComp != null) {
            for (ItemStack st : bundleComp.items()) {
                if (isGoodAutoFood(st)) return st.getItem();
            }
        }
        IItemHandler handler = bag.stack.getCapability(Capabilities.ItemHandler.ITEM);
        if (handler != null) {
            for (int i = 0; i < handler.getSlots(); i++) {
                ItemStack st = handler.getStackInSlot(i);
                if (isGoodAutoFood(st)) return st.getItem();
            }
        }
        return null;
    }

    private static boolean isGoodAutoFood(ItemStack st) {
        if (st == null || st.isEmpty() || !st.has(DataComponents.FOOD)) return false;
        String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
        return !"rotten_flesh".equals(path)
                && !"spider_eye".equals(path)
                && !"pufferfish".equals(path)
                && !"poisonous_potato".equals(path)
                && !"chicken".equals(path);
    }

    /** Fallback safeguard ensuring death keys/soulbound items restore on respawn. */
    public static void onBotRespawnedFromDeath(ServerPlayer bot) {
        GraveRecoveryBridge.onBotRespawnedFromDeath(bot);
    }

    /** Resolves the bot's active gravestone or death location via registered grave SPI providers. */
    public static Optional<GraveTarget> findLastGraveLocation(ServerPlayer bot) {
        return GraveRecoveryBridge.findLastGraveLocation(bot);
    }

    /** Returns true if {@code block} is a player death gravestone block. */
    public static boolean isPlayerGraveBlock(Block block) {
        return GraveRecoveryBridge.isPlayerGraveBlock(block);
    }

    /** Universal 5-stage grave/corpse recovery pipeline at or within 3 blocks of {@code targetPos}. */
    public static String tryClaimGraveAt(ServerPlayer bot, ServerLevel level, BlockPos targetPos) {
        return GraveRecoveryBridge.tryClaimGraveAt(bot, level, targetPos);
    }

    /** True when {@code stack} is a SophisticatedCore/SophisticatedBackpacks upgrade module item. */
    public static boolean isBackpackUpgradeItem(ItemStack stack) {
        return SophisticatedBackpackBridge.isBackpackUpgradeItem(stack);
    }

    /** True when {@code stack} is a Sophisticated Backpacks backpack item. */
    public static boolean isSophisticatedBackpack(ItemStack stack) {
        return SophisticatedBackpackBridge.isSophisticatedBackpack(stack);
    }

    static boolean hasInstalledVoidUpgrade(ServerPlayer bot) {
        return SophisticatedBackpackBridge.hasInstalledVoidUpgrade(bot);
    }

    /** Destroys explicitly specified unwanted items via {@link TrashBridge}. */
    public static String trashItem(ServerPlayer bot, PuppetDriver driver, String itemQuery, int count) {
        return TrashBridge.trashItem(bot, driver, itemQuery, count);
    }

    /** Restores the last item placed into TrashSlot back into main inventory. */
    public static String untrashItem(ServerPlayer bot) {
        return TrashBridge.untrashItem(bot);
    }
}
