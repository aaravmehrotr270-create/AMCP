package io.github.amcp;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Isolated reflection bridge for Sophisticated Backpacks / Sophisticated Core upgrade slots,
 * cooking upgrades, and void upgrades. Extracted from {@link ModpackPlayerBridge}.
 */
final class SophisticatedBackpackBridge {
    private static final boolean SOPH_AVAILABLE;
    private static final Class<?> SOPH_BACKPACK_ITEM_CLASS;
    private static final Class<?> SOPH_UPGRADE_ITEM_CLASS;
    private static final Method SOPH_WRAPPER_FROM_STACK;
    private static final Method SOPH_WRAPPER_GET_UPGRADE_HANDLER;
    private static final Method SOPH_WRAPPER_MARK_CHANGED;
    private static final Method SOPH_UPGRADE_HANDLER_GET_SLOT_WRAPPERS;
    private static final Method SOPH_UPGRADE_HANDLER_GET_WRAPPERS_IMPL;
    private static final Method SOPH_UPGRADE_HANDLER_SAVE;
    private static final Method SOPH_UPGRADE_IS_ENABLED;
    private static final Method SOPH_UPGRADE_SET_ENABLED;
    private static final Class<?> SOPH_COOKING_UPGRADE_CLASS;
    private static final Method SOPH_COOKING_GET_LOGIC;
    private static final Method SOPH_COOKING_GET_INV;
    private static final Method SOPH_COOKING_GET_INPUT;
    private static final Method SOPH_COOKING_GET_FUEL;
    private static final Method SOPH_COOKING_GET_OUTPUT;
    private static final Method SOPH_COOKING_IS_COOKING;
    private static final Method SOPH_COOKING_AWARD_XP;
    private static final int SOPH_COOK_INPUT_SLOT;
    private static final int SOPH_COOK_OUTPUT_SLOT;
    private static final int SOPH_FUEL_SLOT;
    private static final Class<?> SOPH_VOID_UPGRADE_CLASS;

    static {
        Class<?> sophBpItem = null;
        Class<?> sophUpgItem = null;
        Method sophFromStack = null;
        Method sophGetUpgHandler = null;
        Method sophMarkChanged = null;
        Method sophGetSlotWrappers = null;
        Method sophGetWrappersImpl = null;
        Method sophUpgSave = null;
        Method sophUpgIsEnabled = null;
        Method sophUpgSetEnabled = null;
        Class<?> sophCookingClass = null;
        Method sophCookingGetLogic = null;
        Method sophCookingGetInv = null;
        Method sophCookingGetInput = null;
        Method sophCookingGetFuel = null;
        Method sophCookingGetOutput = null;
        Method sophCookingIsCooking = null;
        Method sophCookingAwardXp = null;
        int cookInSlot = 0;
        int cookOutSlot = 1;
        int cookFuelSlot = 2;
        Class<?> sophVoidClass = null;
        boolean sophOk = false;
        try {
            sophBpItem = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.BackpackItem");
            sophUpgItem = Class.forName("net.p3pp3rf1y.sophisticatedcore.upgrades.IUpgradeItem");
            Class<?> wrapperClass = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.BackpackWrapper");
            Class<?> iWrapperClass = Class.forName("net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper");
            Class<?> iBpWrapperClass = Class.forName("net.p3pp3rf1y.sophisticatedbackpacks.backpack.wrapper.IBackpackWrapper");
            Class<?> upgHandlerClass = Class.forName("net.p3pp3rf1y.sophisticatedcore.upgrades.UpgradeHandler");
            Class<?> iUpgWrapperClass = Class.forName("net.p3pp3rf1y.sophisticatedcore.upgrades.IUpgradeWrapper");
            sophCookingClass = Class.forName("net.p3pp3rf1y.sophisticatedcore.upgrades.cooking.ICookingUpgrade");
            Class<?> cookingLogicClass = Class.forName("net.p3pp3rf1y.sophisticatedcore.upgrades.cooking.CookingLogic");
            sophVoidClass = Class.forName("net.p3pp3rf1y.sophisticatedcore.upgrades.voiding.VoidUpgradeWrapper");

            sophFromStack = wrapperClass.getMethod("fromStack", ItemStack.class);
            sophGetUpgHandler = iWrapperClass.getMethod("getUpgradeHandler");
            sophMarkChanged = iBpWrapperClass.getMethod("markBackpackContentsChanged");
            sophGetSlotWrappers = upgHandlerClass.getMethod("getSlotWrappers");
            sophGetWrappersImpl = upgHandlerClass.getMethod("getWrappersThatImplement", Class.class);
            sophUpgSave = upgHandlerClass.getMethod("saveInventory");
            sophUpgIsEnabled = iUpgWrapperClass.getMethod("isEnabled");
            sophUpgSetEnabled = iUpgWrapperClass.getMethod("setEnabled", boolean.class);
            sophCookingGetLogic = sophCookingClass.getMethod("getCookingLogic");
            sophCookingGetInv = cookingLogicClass.getMethod("getCookingInventory");
            sophCookingGetInput = cookingLogicClass.getMethod("getCookInput");
            sophCookingGetFuel = cookingLogicClass.getMethod("getFuel");
            sophCookingGetOutput = cookingLogicClass.getMethod("getCookOutput");
            sophCookingIsCooking = cookingLogicClass.getMethod("isCooking");
            sophCookingAwardXp = cookingLogicClass.getMethod("awardUsedRecipesAndPopExperience", ServerPlayer.class);

            Field inF = cookingLogicClass.getField("COOK_INPUT_SLOT");
            Field outF = cookingLogicClass.getField("COOK_OUTPUT_SLOT");
            Field fuelF = cookingLogicClass.getField("FUEL_SLOT");
            cookInSlot = inF.getInt(null);
            cookOutSlot = outF.getInt(null);
            cookFuelSlot = fuelF.getInt(null);
            sophOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            sophOk = false;
        }
        SOPH_AVAILABLE = sophOk;
        SOPH_BACKPACK_ITEM_CLASS = sophBpItem;
        SOPH_UPGRADE_ITEM_CLASS = sophUpgItem;
        SOPH_WRAPPER_FROM_STACK = sophFromStack;
        SOPH_WRAPPER_GET_UPGRADE_HANDLER = sophGetUpgHandler;
        SOPH_WRAPPER_MARK_CHANGED = sophMarkChanged;
        SOPH_UPGRADE_HANDLER_GET_SLOT_WRAPPERS = sophGetSlotWrappers;
        SOPH_UPGRADE_HANDLER_GET_WRAPPERS_IMPL = sophGetWrappersImpl;
        SOPH_UPGRADE_HANDLER_SAVE = sophUpgSave;
        SOPH_UPGRADE_IS_ENABLED = sophUpgIsEnabled;
        SOPH_UPGRADE_SET_ENABLED = sophUpgSetEnabled;
        SOPH_COOKING_UPGRADE_CLASS = sophCookingClass;
        SOPH_COOKING_GET_LOGIC = sophCookingGetLogic;
        SOPH_COOKING_GET_INV = sophCookingGetInv;
        SOPH_COOKING_GET_INPUT = sophCookingGetInput;
        SOPH_COOKING_GET_FUEL = sophCookingGetFuel;
        SOPH_COOKING_GET_OUTPUT = sophCookingGetOutput;
        SOPH_COOKING_IS_COOKING = sophCookingIsCooking;
        SOPH_COOKING_AWARD_XP = sophCookingAwardXp;
        SOPH_COOK_INPUT_SLOT = cookInSlot;
        SOPH_COOK_OUTPUT_SLOT = cookOutSlot;
        SOPH_FUEL_SLOT = cookFuelSlot;
        SOPH_VOID_UPGRADE_CLASS = sophVoidClass;
    }

    private SophisticatedBackpackBridge() {
    }

    static boolean hasSophisticatedSupport() {
        return SOPH_AVAILABLE;
    }

    /** True when {@code stack} is a SophisticatedCore/SophisticatedBackpacks upgrade module item. */
    static boolean isBackpackUpgradeItem(ItemStack stack) {
        return SOPH_AVAILABLE && SOPH_UPGRADE_ITEM_CLASS != null
                && stack != null && !stack.isEmpty()
                && SOPH_UPGRADE_ITEM_CLASS.isInstance(stack.getItem());
    }

    /** True when {@code stack} is a Sophisticated Backpacks backpack item. */
    static boolean isSophisticatedBackpack(ItemStack stack) {
        return SOPH_AVAILABLE && SOPH_BACKPACK_ITEM_CLASS != null
                && stack != null && !stack.isEmpty()
                && SOPH_BACKPACK_ITEM_CLASS.isInstance(stack.getItem());
    }

    static boolean backpacksPreferredOrUpgrade(String mode) {
        return "upgrade".equals(mode) || "backpack_upgrade".equals(mode) || "升级".equals(mode);
    }

    static void appendUpgradesAndTrashSummary(ServerPlayer bot, StringBuilder sb) {
        if (bot == null) return;
        List<String> uninstalledUpgrades = new ArrayList<>();
        if (SOPH_AVAILABLE) {
            List<ItemStack> scan = new ArrayList<>(bot.getInventory().items);
            scan.addAll(bot.getInventory().offhand);
            for (ItemStack st : scan) {
                if (isBackpackUpgradeItem(st)) {
                    String label = ModpackPlayerBridge.shortItemLabel(st);
                    if (!uninstalledUpgrades.contains(label)) {
                        uninstalledUpgrades.add(label);
                    }
                }
            }
        }
        if (!uninstalledUpgrades.isEmpty()) {
            sb.append("未安装背包升级组件: ").append(String.join(", ", uninstalledUpgrades))
                    .append(" (可用 storage(\"backpack\", \"install_upgrade\", 物品ID, 0, \"\") 或 gear(\"equip\", 物品ID, \"upgrade\") 安装进背囊)\n");
        }
        if (TrashBridge.hasTrashSlotSupport()) {
            sb.append("背包内置垃圾桶(TrashSlot): 可用 (彻底销毁无用杂物用 storage(\"backpack\", \"trash\", 物品ID, 数量, \"\")，误删可用 storage(\"backpack\", \"untrash\", \"\", 0, \"\") 撤回)\n");
        }
    }

    private static Object getSophisticatedUpgradeHandler(ItemStack bagStack) throws ReflectiveOperationException {
        if (!SOPH_AVAILABLE || !isSophisticatedBackpack(bagStack) || SOPH_WRAPPER_FROM_STACK == null) {
            return null;
        }
        Object wrapper = SOPH_WRAPPER_FROM_STACK.invoke(null, bagStack);
        if (wrapper == null) return null;
        return SOPH_WRAPPER_GET_UPGRADE_HANDLER.invoke(wrapper);
    }

    private static void saveSophisticatedWrapper(ItemStack bagStack, Object upgradeHandler) {
        try {
            if (upgradeHandler != null && SOPH_UPGRADE_HANDLER_SAVE != null) {
                SOPH_UPGRADE_HANDLER_SAVE.invoke(upgradeHandler);
            }
            if (SOPH_WRAPPER_FROM_STACK != null && SOPH_WRAPPER_MARK_CHANGED != null && isSophisticatedBackpack(bagStack)) {
                Object wrapper = SOPH_WRAPPER_FROM_STACK.invoke(null, bagStack);
                if (wrapper != null) {
                    SOPH_WRAPPER_MARK_CHANGED.invoke(wrapper);
                }
            }
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] saveSophisticatedWrapper failed: {}", error.toString());
        }
    }

    static String describeBackpackUpgrades(ItemStack bagStack) {
        if (!SOPH_AVAILABLE || !isSophisticatedBackpack(bagStack)) return "";
        try {
            Object upgObj = getSophisticatedUpgradeHandler(bagStack);
            if (!(upgObj instanceof IItemHandler upgHandler)) return "";
            int totalSlots = upgHandler.getSlots();
            if (totalSlots <= 0) return "";
            Map<?, ?> slotWrappers = (SOPH_UPGRADE_HANDLER_GET_SLOT_WRAPPERS != null)
                    ? (Map<?, ?>) SOPH_UPGRADE_HANDLER_GET_SLOT_WRAPPERS.invoke(upgObj)
                    : Map.of();
            int used = 0;
            List<String> installed = new ArrayList<>();
            for (int i = 0; i < totalSlots; i++) {
                ItemStack st = upgHandler.getStackInSlot(i);
                if (st.isEmpty()) continue;
                used++;
                String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                String stateTag = "";
                Object wrapper = slotWrappers.get(i);
                if (wrapper != null && SOPH_UPGRADE_IS_ENABLED != null) {
                    boolean enabled = Boolean.TRUE.equals(SOPH_UPGRADE_IS_ENABLED.invoke(wrapper));
                    stateTag = enabled ? "(开)" : "(关)";
                }
                installed.add("[" + i + "]" + path + stateTag);
            }
            StringBuilder out = new StringBuilder();
            out.append(" | 升级槽 ").append(used).append('/').append(totalSlots).append(": ")
                    .append(installed.isEmpty() ? "空" : String.join(", ", installed));
            if (SOPH_COOKING_UPGRADE_CLASS != null && SOPH_UPGRADE_HANDLER_GET_WRAPPERS_IMPL != null) {
                List<?> cookers = (List<?>) SOPH_UPGRADE_HANDLER_GET_WRAPPERS_IMPL.invoke(upgObj, SOPH_COOKING_UPGRADE_CLASS);
                if (cookers != null && !cookers.isEmpty()) {
                    for (Object cooker : cookers) {
                        Object logic = SOPH_COOKING_GET_LOGIC.invoke(cooker);
                        if (logic != null) {
                            ItemStack in = (ItemStack) SOPH_COOKING_GET_INPUT.invoke(logic);
                            ItemStack fuel = (ItemStack) SOPH_COOKING_GET_FUEL.invoke(logic);
                            ItemStack res = (ItemStack) SOPH_COOKING_GET_OUTPUT.invoke(logic);
                            boolean active = Boolean.TRUE.equals(SOPH_COOKING_IS_COOKING.invoke(logic));
                            out.append(" [烧炼槽: 原料=").append(ModpackPlayerBridge.shortItemLabel(in))
                                    .append(", 燃料=").append(ModpackPlayerBridge.shortItemLabel(fuel))
                                    .append(", 成品=").append(ModpackPlayerBridge.shortItemLabel(res))
                                    .append(", 状态=").append(active ? "烧炼中" : "空闲").append("]");
                        }
                    }
                }
            }
            return out.toString();
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] describeBackpackUpgrades failed: {}", error.toString());
            return "";
        }
    }

    private static List<ModpackPlayerBridge.PortableBag> findSophisticatedBags(
            List<ModpackPlayerBridge.PortableBag> bags) {
        List<ModpackPlayerBridge.PortableBag> out = new ArrayList<>();
        for (ModpackPlayerBridge.PortableBag bag : bags) {
            if (isSophisticatedBackpack(bag.stack())) {
                out.add(bag);
            }
        }
        return out;
    }

    static String installUpgradeFromInventorySlot(ServerPlayer bot, Inventory inv, int invSlot) {
        if (bot == null || inv == null || invSlot < 0 || invSlot >= inv.getContainerSize()) return null;
        ItemStack stack = inv.getItem(invSlot);
        if (!isBackpackUpgradeItem(stack)) return null;
        List<ModpackPlayerBridge.PortableBag> sophBags = findSophisticatedBags(
                ModpackPlayerBridge.discoverPortableBags(bot));
        if (sophBags.isEmpty()) {
            return "未找到可安装升级组件的 Sophisticated 模组背包";
        }
        ItemStack single = stack.copyWithCount(1);
        int totalSlotCapacity = 0;
        int totalUsedSlots = 0;
        boolean sawConflictOrIncompatible = false;
        String lastError = null;
        for (ModpackPlayerBridge.PortableBag targetBag : sophBags) {
            try {
                Object upgObj = getSophisticatedUpgradeHandler(targetBag.stack());
                if (!(upgObj instanceof IItemHandler upgHandler)) continue;
                int totalSlots = upgHandler.getSlots();
                totalSlotCapacity += totalSlots;
                totalUsedSlots += countNonEmptySlots(upgHandler);
                for (int i = 0; i < totalSlots; i++) {
                    if (!upgHandler.getStackInSlot(i).isEmpty()) continue;
                    if (upgHandler.isItemValid(i, single)) {
                        ItemStack rem = upgHandler.insertItem(i, single, false);
                        if (rem.isEmpty()) {
                            inv.removeItem(invSlot, 1);
                            inv.setChanged();
                            bot.containerMenu.broadcastChanges();
                            saveSophisticatedWrapper(targetBag.stack(), upgObj);
                            ModpackPlayerBridge.persistPortableBagChanges(bot, targetBag);
                            int usedAfter = countNonEmptySlots(upgHandler);
                            AMCP.LOG.info("[AMCP] installed upgrade {} into {} slot {} ({}/{})",
                                    ModpackPlayerBridge.shortItemLabel(single), targetBag.displayLabel(), i,
                                    usedAfter, totalSlots);
                            return "SUCCEEDED (已将升级组件 " + ModpackPlayerBridge.shortItemLabel(single)
                                    + " 安装到 " + targetBag.displayLabel() + " 的升级槽[" + i + "]；当前升级槽="
                                    + usedAfter + "/" + totalSlots + ")";
                        }
                    } else {
                        sawConflictOrIncompatible = true;
                    }
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] installUpgradeFromInventorySlot failed on {}: {}",
                        targetBag.displayLabel(), error.toString());
                lastError = error.getMessage();
            }
        }
        if (totalSlotCapacity <= 0) {
            return lastError != null
                    ? "安装背包升级组件失败: " + lastError
                    : "所有携带的 Sophisticated 背囊当前均无可用升级槽位(0/0)";
        }
        if (!sawConflictOrIncompatible) {
            return "所有背囊升级槽已满(共 " + totalUsedSlots + "/" + totalSlotCapacity
                    + ")，可先 storage(\"backpack\", \"remove_upgrade\", 升级件, 0, \"\") 卸下不需要的升级件或升级背囊阶位";
        }
        return "该升级组件与现有升级冲突或不兼容当前背囊: " + ModpackPlayerBridge.shortItemLabel(single);
    }

    private static int countNonEmptySlots(IItemHandler handler) {
        int used = 0;
        for (int i = 0; i < handler.getSlots(); i++) {
            if (!handler.getStackInSlot(i).isEmpty()) used++;
        }
        return used;
    }

    static String installBackpackUpgrade(ServerPlayer bot, PuppetDriver driver, String itemQuery) {
        if (!SOPH_AVAILABLE) {
            return "当前环境未加载 SophisticatedBackpacks 升级系统";
        }
        String q = itemQuery == null ? "" : itemQuery.strip();
        String qLower = q.toLowerCase(Locale.ROOT);
        boolean matchAny = q.isEmpty() || "all".equalsIgnoreCase(q) || "auto".equalsIgnoreCase(q);
        Item wanted = matchAny ? null : ModpackPlayerBridge.resolveSingleItem(q, driver);
        Inventory inv = bot.getInventory();
        int chosenSlot = -1;
        int offhandStart = inv.items.size() + inv.armor.size();
        for (int pass = 0; pass < 2 && chosenSlot < 0; pass++) {
            int start = pass == 0 ? 0 : offhandStart;
            int end = pass == 0 ? inv.items.size() : offhandStart + inv.offhand.size();
            for (int i = start; i < end; i++) {
                ItemStack st = inv.getItem(i);
                if (!isBackpackUpgradeItem(st)) continue;
                ResourceLocation key = BuiltInRegistries.ITEM.getKey(st.getItem());
                String idLower = key.toString().toLowerCase(Locale.ROOT);
                String pathLower = key.getPath().toLowerCase(Locale.ROOT);
                String hoverLower = st.getHoverName().getString().toLowerCase(Locale.ROOT);
                if (matchAny || (wanted != null && st.getItem() == wanted)
                        || idLower.equals(qLower) || idLower.contains(qLower)
                        || pathLower.contains(qLower) || hoverLower.contains(qLower)) {
                    chosenSlot = i;
                    break;
                }
            }
        }
        if (chosenSlot < 0) {
            return "主背包及副手里未找到可用的背包升级组件: " + (q.isEmpty() ? "(任意升级组件)" : itemQuery);
        }
        String res = installUpgradeFromInventorySlot(bot, inv, chosenSlot);
        return res != null ? res : "未能安装背包升级组件";
    }

    static String removeBackpackUpgrade(ServerPlayer bot, PuppetDriver driver, String itemQuery) {
        if (!SOPH_AVAILABLE) {
            return "当前环境未加载 SophisticatedBackpacks 升级系统";
        }
        List<ModpackPlayerBridge.PortableBag> sophBags = findSophisticatedBags(
                ModpackPlayerBridge.discoverPortableBags(bot));
        if (sophBags.isEmpty()) {
            return "未找到已穿戴或携带的 Sophisticated 模组背包";
        }
        String q = itemQuery == null ? "" : itemQuery.strip().toLowerCase(Locale.ROOT);
        boolean matchAny = q.isEmpty() || "all".equalsIgnoreCase(q);
        Item wanted = matchAny ? null : ModpackPlayerBridge.resolveSingleItem(q, driver);
        for (ModpackPlayerBridge.PortableBag targetBag : sophBags) {
            try {
                Object upgObj = getSophisticatedUpgradeHandler(targetBag.stack());
                if (!(upgObj instanceof IItemHandler upgHandler)) continue;
                for (int i = 0; i < upgHandler.getSlots(); i++) {
                    ItemStack st = upgHandler.getStackInSlot(i);
                    if (st.isEmpty()) continue;
                    String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString().toLowerCase(Locale.ROOT);
                    String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath().toLowerCase(Locale.ROOT);
                    boolean matches = matchAny || (wanted != null && st.getItem() == wanted)
                            || id.contains(q) || path.contains(q);
                    if (!matches) continue;
                    if (InventoryPolicy.maxInsertable(bot, st) < st.getCount()) {
                        return "INVENTORY_FULL: 主背包已满(free=" + InventoryPolicy.freeMainSlots(bot)
                                + "/36)，无法安全拆下升级组件 " + ModpackPlayerBridge.shortItemLabel(st);
                    }
                    ItemStack extracted = upgHandler.extractItem(i, 1, false);
                    if (extracted.isEmpty()) {
                        return "无法拆下该升级组件(可能含禁用拆卸限制): " + ModpackPlayerBridge.shortItemLabel(st);
                    }
                    if (!bot.getInventory().add(extracted)) {
                        upgHandler.insertItem(i, extracted, false);
                        return "INVENTORY_FULL: 主背包空间不足，升级组件已放回原槽位";
                    }
                    saveSophisticatedWrapper(targetBag.stack(), upgObj);
                    ModpackPlayerBridge.persistPortableBagChanges(bot, targetBag);
                    return "SUCCEEDED (已从 " + targetBag.displayLabel() + " 拆下升级组件 "
                            + ModpackPlayerBridge.shortItemLabel(extracted) + " 放回主背包)";
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] removeBackpackUpgrade failed on {}: {}",
                        targetBag.displayLabel(), error.toString());
            }
        }
        return "未在已穿戴/携带的 Sophisticated 背囊中找到匹配的已安装升级组件: " + itemQuery;
    }

    static String toggleBackpackUpgrade(ServerPlayer bot, PuppetDriver driver, String itemQuery) {
        if (!SOPH_AVAILABLE) {
            return "当前环境未加载 SophisticatedBackpacks 升级系统";
        }
        List<ModpackPlayerBridge.PortableBag> sophBags = findSophisticatedBags(
                ModpackPlayerBridge.discoverPortableBags(bot));
        if (sophBags.isEmpty()) {
            return "未找到已穿戴或携带的 Sophisticated 模组背包";
        }
        String q = itemQuery == null ? "" : itemQuery.strip().toLowerCase(Locale.ROOT);
        Item wanted = q.isEmpty() ? null : ModpackPlayerBridge.resolveSingleItem(q, driver);
        for (ModpackPlayerBridge.PortableBag targetBag : sophBags) {
            try {
                Object upgObj = getSophisticatedUpgradeHandler(targetBag.stack());
                if (!(upgObj instanceof IItemHandler upgHandler) || SOPH_UPGRADE_HANDLER_GET_SLOT_WRAPPERS == null) {
                    continue;
                }
                Map<?, ?> wrappers = (Map<?, ?>) SOPH_UPGRADE_HANDLER_GET_SLOT_WRAPPERS.invoke(upgObj);
                for (int i = 0; i < upgHandler.getSlots(); i++) {
                    ItemStack st = upgHandler.getStackInSlot(i);
                    if (st.isEmpty()) continue;
                    String id = BuiltInRegistries.ITEM.getKey(st.getItem()).toString().toLowerCase(Locale.ROOT);
                    boolean matches = q.isEmpty() || "all".equals(q) || (wanted != null && st.getItem() == wanted) || id.contains(q);
                    if (!matches) continue;
                    Object wrapper = wrappers.get(i);
                    if (wrapper == null || SOPH_UPGRADE_IS_ENABLED == null || SOPH_UPGRADE_SET_ENABLED == null) continue;
                    boolean cur = Boolean.TRUE.equals(SOPH_UPGRADE_IS_ENABLED.invoke(wrapper));
                    SOPH_UPGRADE_SET_ENABLED.invoke(wrapper, !cur);
                    saveSophisticatedWrapper(targetBag.stack(), upgObj);
                    ModpackPlayerBridge.persistPortableBagChanges(bot, targetBag);
                    return "SUCCEEDED (已将 " + targetBag.displayLabel() + " 的 " + ModpackPlayerBridge.shortItemLabel(st)
                            + " 切换为 " + (!cur ? "开启" : "关闭") + ")";
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] toggleBackpackUpgrade failed on {}: {}",
                        targetBag.displayLabel(), error.toString());
            }
        }
        return "未找到可切换的已安装升级组件: " + itemQuery;
    }

    static int takeFromCookingOutput(ServerPlayer bot, ModpackPlayerBridge.PortableBag bag,
                                     Predicate<ItemStack> matcher, int maxTake, Map<String, Integer> takenCounts) {
        if (!SOPH_AVAILABLE || SOPH_COOKING_UPGRADE_CLASS == null || !isSophisticatedBackpack(bag.stack()) || maxTake <= 0) {
            return 0;
        }
        try {
            Object upgObj = getSophisticatedUpgradeHandler(bag.stack());
            if (upgObj == null) return 0;
            List<?> cookers = (List<?>) SOPH_UPGRADE_HANDLER_GET_WRAPPERS_IMPL.invoke(upgObj, SOPH_COOKING_UPGRADE_CLASS);
            if (cookers == null || cookers.isEmpty()) return 0;
            int totalTaken = 0;
            for (Object cooker : cookers) {
                if (totalTaken >= maxTake) break;
                Object logic = SOPH_COOKING_GET_LOGIC.invoke(cooker);
                if (logic == null) continue;
                Object cookingInvObj = SOPH_COOKING_GET_INV.invoke(logic);
                if (!(cookingInvObj instanceof IItemHandler cookingInv)) continue;
                ItemStack out = cookingInv.getStackInSlot(SOPH_COOK_OUTPUT_SLOT);
                if (out.isEmpty() || !matcher.test(out)) continue;
                int fit = InventoryPolicy.maxInsertable(bot, out);
                int want = Math.min(Math.min(out.getCount(), fit), maxTake - totalTaken);
                if (want <= 0) continue;
                ItemStack extracted = cookingInv.extractItem(SOPH_COOK_OUTPUT_SLOT, want, false);
                if (extracted.isEmpty()) continue;
                int beforeCount = extracted.getCount();
                String path = BuiltInRegistries.ITEM.getKey(extracted.getItem()).getPath();
                bot.getInventory().add(extracted);
                if (!extracted.isEmpty()) {
                    cookingInv.insertItem(SOPH_COOK_OUTPUT_SLOT, extracted, false);
                }
                int moved = beforeCount - extracted.getCount();
                if (moved > 0) {
                    totalTaken += moved;
                    takenCounts.merge(path, moved, Integer::sum);
                    SOPH_COOKING_AWARD_XP.invoke(logic, bot);
                }
            }
            if (totalTaken > 0) {
                saveSophisticatedWrapper(bag.stack(), upgObj);
                ModpackPlayerBridge.persistPortableBagChanges(bot, bag);
            }
            return totalTaken;
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] takeFromCookingOutput failed: {}", error.toString());
            return 0;
        }
    }

    static String smeltInBackpack(ServerPlayer bot, PuppetDriver driver, String itemQuery, int count) {
        if (!SOPH_AVAILABLE || SOPH_COOKING_UPGRADE_CLASS == null) {
            return "当前环境未加载 SophisticatedBackpacks 背包烧炼升级";
        }
        List<ModpackPlayerBridge.PortableBag> sophBags = findSophisticatedBags(
                ModpackPlayerBridge.discoverPortableBags(bot));
        if (sophBags.isEmpty()) {
            return "未找到已穿戴或携带的 Sophisticated 模组背包";
        }
        try {
            ModpackPlayerBridge.PortableBag targetBag = null;
            Object upgObj = null;
            List<?> cookers = null;
            for (ModpackPlayerBridge.PortableBag bag : sophBags) {
                Object candidateUpg = getSophisticatedUpgradeHandler(bag.stack());
                if (candidateUpg == null) continue;
                List<?> found = (List<?>) SOPH_UPGRADE_HANDLER_GET_WRAPPERS_IMPL.invoke(
                        candidateUpg, SOPH_COOKING_UPGRADE_CLASS);
                if (found != null && !found.isEmpty()) {
                    targetBag = bag;
                    upgObj = candidateUpg;
                    cookers = found;
                    break;
                }
            }
            if (cookers == null || cookers.isEmpty()) {
                return "当前背囊尚未安装熔炼/高炉/烟熏升级组件（smelting_upgrade / blasting_upgrade / smoking_upgrade），请先 storage(\"backpack\", \"install_upgrade\", \"smelting_upgrade\", 0, \"\")";
            }
            Object cooker = cookers.get(0);
            if (SOPH_UPGRADE_IS_ENABLED != null && SOPH_UPGRADE_SET_ENABLED != null
                    && !Boolean.TRUE.equals(SOPH_UPGRADE_IS_ENABLED.invoke(cooker))) {
                SOPH_UPGRADE_SET_ENABLED.invoke(cooker, true);
            }
            Object logic = SOPH_COOKING_GET_LOGIC.invoke(cooker);
            Object cookingInvObj = SOPH_COOKING_GET_INV.invoke(logic);
            if (!(cookingInvObj instanceof IItemHandler cookingInv)) {
                return "无法访问背包烧炼槽位";
            }

            Map<String, Integer> takenOut = new LinkedHashMap<>();
            takeFromCookingOutput(bot, targetBag, st -> true, 64, takenOut);

            String q = itemQuery == null ? "" : itemQuery.strip().toLowerCase(Locale.ROOT);
            boolean statusOrCollect = q.isEmpty() || "collect".equals(q) || "take".equals(q)
                    || "status".equals(q) || "output".equals(q) || "取出".equals(q) || "收菜".equals(q);
            int insertedInput = 0;
            String insertedInputName = "";
            int insertedFuel = 0;
            String insertedFuelName = "";

            if (!statusOrCollect) {
                Item inputItem = ModpackPlayerBridge.resolveSingleItem(itemQuery, driver);
                if (inputItem == null) {
                    return "未识别要放入背囊烧炼槽的原料: " + itemQuery;
                }
                int wantInput = count <= 0 ? 64 : Math.min(64, count);
                ItemStack pulledInput = extractMatchingFromInvOrBag(bot, targetBag, st -> st.getItem() == inputItem, wantInput);
                if (!pulledInput.isEmpty()) {
                    ItemStack rem = cookingInv.insertItem(SOPH_COOK_INPUT_SLOT, pulledInput.copy(), false);
                    insertedInput = pulledInput.getCount() - rem.getCount();
                    insertedInputName = BuiltInRegistries.ITEM.getKey(inputItem).getPath();
                    if (!rem.isEmpty()) {
                        returnLeftoverToInvOrBag(bot, targetBag, rem);
                    }
                }
                ItemStack existingFuel = cookingInv.getStackInSlot(SOPH_FUEL_SLOT);
                if (existingFuel.isEmpty() || existingFuel.getCount() < 4) {
                    int wantFuel = Math.max(4, (insertedInput + 7) / 8 + 2);
                    ItemStack pulledFuel = extractPreferredFuelFromInvOrBag(bot, targetBag, wantFuel);
                    if (!pulledFuel.isEmpty()) {
                        ItemStack remFuel = cookingInv.insertItem(SOPH_FUEL_SLOT, pulledFuel.copy(), false);
                        insertedFuel = pulledFuel.getCount() - remFuel.getCount();
                        insertedFuelName = BuiltInRegistries.ITEM.getKey(pulledFuel.getItem()).getPath();
                        if (!remFuel.isEmpty()) {
                            returnLeftoverToInvOrBag(bot, targetBag, remFuel);
                        }
                    }
                }
                if (insertedInput == 0 && cookingInv.getStackInSlot(SOPH_COOK_INPUT_SLOT).isEmpty()) {
                    return "主背包及背囊中缺少可烧炼原料 " + itemQuery + "（或烧炼槽已有其他未完成原料）";
                }
            }

            saveSophisticatedWrapper(targetBag.stack(), upgObj);
            ModpackPlayerBridge.persistPortableBagChanges(bot, targetBag);

            ItemStack curIn = (ItemStack) SOPH_COOKING_GET_INPUT.invoke(logic);
            ItemStack curFuel = (ItemStack) SOPH_COOKING_GET_FUEL.invoke(logic);
            ItemStack curOut = (ItemStack) SOPH_COOKING_GET_OUTPUT.invoke(logic);
            boolean active = Boolean.TRUE.equals(SOPH_COOKING_IS_COOKING.invoke(logic));
            List<String> notes = new ArrayList<>();
            if (!takenOut.isEmpty()) notes.add("已取出成品=" + ModpackPlayerBridge.formatItemCounts(takenOut));
            if (insertedInput > 0) notes.add("装入原料=" + insertedInputName + "x" + insertedInput);
            if (insertedFuel > 0) notes.add("补充燃料=" + insertedFuelName + "x" + insertedFuel);
            if (curFuel.isEmpty() && !curIn.isEmpty() && !active) {
                notes.add("提示: 烧炼槽缺少燃料，请准备煤炭/木炭/木板");
            }
            return "SUCCEEDED (背囊烧炼升级"
                    + (notes.isEmpty() ? "" : ": " + String.join(", ", notes))
                    + " | 当前烧炼槽: 原料=" + ModpackPlayerBridge.shortItemLabel(curIn)
                    + ", 燃料=" + ModpackPlayerBridge.shortItemLabel(curFuel)
                    + ", 成品=" + ModpackPlayerBridge.shortItemLabel(curOut)
                    + ", 状态=" + (active ? "烧炼中" : "空闲") + ")";
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] smeltInBackpack failed: {}", error.toString());
            return "背囊烧炼操作失败: " + error.getMessage();
        }
    }

    private static ItemStack extractMatchingFromInvOrBag(ServerPlayer bot, ModpackPlayerBridge.PortableBag bag,
                                                           Predicate<ItemStack> matcher, int maxCount) {
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack st = inv.items.get(i);
            if (!st.isEmpty() && matcher.test(st)) {
                int take = Math.min(st.getCount(), maxCount);
                return inv.removeItem(i, take);
            }
        }
        IItemHandler bagHandler = bag.stack().getCapability(Capabilities.ItemHandler.ITEM);
        if (bagHandler != null) {
            for (int slot = 0; slot < bagHandler.getSlots(); slot++) {
                ItemStack st = bagHandler.getStackInSlot(slot);
                if (!st.isEmpty() && matcher.test(st)) {
                    int take = Math.min(st.getCount(), maxCount);
                    ItemStack extracted = bagHandler.extractItem(slot, take, false);
                    if (!extracted.isEmpty()) return extracted;
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack extractPreferredFuelFromInvOrBag(ServerPlayer bot, ModpackPlayerBridge.PortableBag bag,
                                                                int maxCount) {
        ItemStack coal = extractMatchingFromInvOrBag(bot, bag,
                st -> st.is(Items.COAL) || st.is(Items.CHARCOAL), maxCount);
        if (!coal.isEmpty()) return coal;
        return extractMatchingFromInvOrBag(bot, bag,
                st -> AbstractFurnaceBlockEntity.isFuel(st)
                        && !ModpackPlayerBridge.isBackpackItem(st.getItem())
                        && st.getItem() != Items.LAVA_BUCKET,
                maxCount);
    }

    private static void returnLeftoverToInvOrBag(ServerPlayer bot, ModpackPlayerBridge.PortableBag bag,
                                                 ItemStack leftover) {
        if (leftover == null || leftover.isEmpty()) return;
        if (bot.getInventory().add(leftover) && leftover.isEmpty()) return;
        IItemHandler bagHandler = bag.stack().getCapability(Capabilities.ItemHandler.ITEM);
        if (bagHandler != null) {
            ItemStack rem = leftover;
            for (int slot = 0; slot < bagHandler.getSlots() && !rem.isEmpty(); slot++) {
                rem = bagHandler.insertItem(slot, rem, false);
            }
            if (!rem.isEmpty()) {
                bot.drop(rem, false, true);
            }
        } else {
            bot.drop(leftover, false, true);
        }
    }

    static boolean hasInstalledVoidUpgrade(ServerPlayer bot) {
        if (!SOPH_AVAILABLE || SOPH_VOID_UPGRADE_CLASS == null || bot == null) return false;
        for (ModpackPlayerBridge.PortableBag bag : ModpackPlayerBridge.discoverPortableBags(bot)) {
            if (!isSophisticatedBackpack(bag.stack())) continue;
            try {
                Object upgObj = getSophisticatedUpgradeHandler(bag.stack());
                if (upgObj != null) {
                    List<?> voids = (List<?>) SOPH_UPGRADE_HANDLER_GET_WRAPPERS_IMPL.invoke(upgObj, SOPH_VOID_UPGRADE_CLASS);
                    if (voids != null && !voids.isEmpty()) return true;
                }
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] void upgrade inspection failed: {}", error.toString());
            }
        }
        return false;
    }
}
