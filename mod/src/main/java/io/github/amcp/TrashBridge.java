package io.github.amcp;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Method;

/**
 * Isolated bridge for inventory item trashing and restoration across TrashSlot
 * and SophisticatedBackpacks Void Upgrades.
 */
public final class TrashBridge {

    private static final boolean TRASHSLOT_AVAILABLE;
    private static final Method TRASH_CAN_DELETE;
    private static final Method TRASH_SET_ITEM;
    private static final Method TRASH_GET_ITEM;

    static {
        Method trashCanDelete = null;
        Method trashSetItem = null;
        Method trashGetItem = null;
        boolean trashOk = false;
        try {
            Class<?> trashHelper = Class.forName("net.blay09.mods.trashslot.TrashHelper");
            trashCanDelete = trashHelper.getMethod("canDelete", ItemStack.class);
            trashSetItem = trashHelper.getMethod("setTrashItem", Player.class, ItemStack.class);
            trashGetItem = trashHelper.getMethod("getTrashItem", Player.class);
            trashOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            trashOk = false;
        }
        TRASHSLOT_AVAILABLE = trashOk;
        TRASH_CAN_DELETE = trashCanDelete;
        TRASH_SET_ITEM = trashSetItem;
        TRASH_GET_ITEM = trashGetItem;
    }

    private TrashBridge() {
    }

    public static boolean hasTrashSlotSupport() {
        return TRASHSLOT_AVAILABLE;
    }

    /** Destroys explicitly specified unwanted items via TrashSlot (preferred) or installed Void Upgrade. */
    public static String trashItem(ServerPlayer bot, PuppetDriver driver, String itemQuery, int count) {
        if (bot == null) return "身体未就绪";
        String q = itemQuery == null ? "" : itemQuery.strip();
        if (q.isEmpty() || "all".equalsIgnoreCase(q) || "surplus".equalsIgnoreCase(q) || "*".equals(q)) {
            return "出于安全限制，销毁物品必须明确指定具体物品名称或 ID，禁止传 empty / all / surplus";
        }
        boolean hasVoidUpgrade = ModpackPlayerBridge.hasInstalledVoidUpgrade(bot);
        if (!TRASHSLOT_AVAILABLE && !hasVoidUpgrade) {
            return "当前环境未加载背包垃圾桶(TrashSlot)或背包虚空升级(void_upgrade)，无法直接销毁物品；"
                    + "可用 storage(\"backpack\", \"store\", ...) 存入背囊、storage(\"container\", \"store\", ...) 存箱或 gear(\"drop\", ...) 丢弃";
        }
        Item target = ModpackPlayerBridge.resolveSingleItem(q, driver);
        if (target == null) {
            return "未识别要销毁的物品: " + itemQuery;
        }
        if (ModpackPlayerBridge.isBackpackItem(target)) {
            return "安全保护: 禁止使用垃圾桶销毁随身背囊/便携容器";
        }
        int limit = count <= 0 ? Integer.MAX_VALUE : count;
        int trashed = 0;
        ItemStack lastTrashed = ItemStack.EMPTY;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.items.size() && trashed < limit; i++) {
            ItemStack st = inv.items.get(i);
            if (st.isEmpty() || st.getItem() != target) continue;
            if (ModpackPlayerBridge.isPortableStorage(st) || ModpackPlayerBridge.isBackpackUpgradeItem(st)) {
                return "安全保护: 禁止使用垃圾桶销毁便携存储或背包升级组件";
            }
            if (TRASHSLOT_AVAILABLE && TRASH_CAN_DELETE != null) {
                try {
                    if (!Boolean.TRUE.equals(TRASH_CAN_DELETE.invoke(null, st))) {
                        return "TrashSlot 拒绝销毁受保护物品: " + ModpackPlayerBridge.shortItemLabel(st);
                    }
                } catch (ReflectiveOperationException error) {
                    AMCP.LOG.warn("[AMCP] TrashHelper.canDelete failed: {}", error.toString());
                }
            }
            int take = Math.min(st.getCount(), limit - trashed);
            ItemStack removed = inv.removeItem(i, take);
            if (!removed.isEmpty()) {
                trashed += removed.getCount();
                lastTrashed = removed.copy();
            }
        }
        if (trashed <= 0) {
            return "主背包中没有找到待销毁的物品: " + BuiltInRegistries.ITEM.getKey(target).getPath();
        }
        if (TRASHSLOT_AVAILABLE && TRASH_SET_ITEM != null && !lastTrashed.isEmpty()) {
            try {
                TRASH_SET_ITEM.invoke(null, bot, lastTrashed);
            } catch (ReflectiveOperationException error) {
                AMCP.LOG.warn("[AMCP] TrashHelper.setTrashItem failed: {}", error.toString());
            }
        }
        inv.setChanged();
        bot.containerMenu.broadcastChanges();
        String itemName = BuiltInRegistries.ITEM.getKey(target).getPath();
        AMCP.LOG.info("[AMCP] trashed {}x{} via {} (freeSlots={})",
                itemName, trashed, TRASHSLOT_AVAILABLE ? "TrashSlot" : "VoidUpgrade", InventoryPolicy.freeMainSlots(bot));
        return "SUCCEEDED (已通过" + (TRASHSLOT_AVAILABLE ? "背包垃圾桶(TrashSlot)" : "背包虚空升级")
                + "销毁 " + itemName + " x" + trashed
                + "；主背包空余格=" + InventoryPolicy.freeMainSlots(bot) + "/36"
                + (TRASHSLOT_AVAILABLE ? "，误删可用 storage(\"backpack\", \"untrash\", \"\", 0, \"\") 撤回最后一次销毁" : "") + ")";
    }

    /** Restores the last item placed into TrashSlot back into main inventory. */
    public static String untrashItem(ServerPlayer bot) {
        if (bot == null) return "身体未就绪";
        if (!TRASHSLOT_AVAILABLE || TRASH_GET_ITEM == null || TRASH_SET_ITEM == null) {
            return "当前环境未加载 TrashSlot 垃圾桶，无法撤回销毁";
        }
        try {
            ItemStack last = (ItemStack) TRASH_GET_ITEM.invoke(null, bot);
            if (last == null || last.isEmpty()) {
                return "TrashSlot 垃圾桶里没有可撤回的物品";
            }
            if (InventoryPolicy.maxInsertable(bot, last) < last.getCount()) {
                return "INVENTORY_FULL: 主背包已满(free=" + InventoryPolicy.freeMainSlots(bot)
                        + "/36)，请先腾空再撤回 " + ModpackPlayerBridge.shortItemLabel(last);
            }
            ItemStack copy = last.copy();
            if (!bot.getInventory().add(copy)) {
                return "INVENTORY_FULL: 主背包放不下 " + ModpackPlayerBridge.shortItemLabel(last);
            }
            TRASH_SET_ITEM.invoke(null, bot, ItemStack.EMPTY);
            bot.getInventory().setChanged();
            bot.containerMenu.broadcastChanges();
            return "SUCCEEDED (已从 TrashSlot 垃圾桶撤回 " + ModpackPlayerBridge.shortItemLabel(last) + " 回主背包)";
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] untrashItem failed: {}", error.toString());
            return "撤回垃圾桶物品失败: " + error.getMessage();
        }
    }
}
