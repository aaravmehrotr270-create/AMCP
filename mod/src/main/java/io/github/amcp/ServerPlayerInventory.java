package io.github.amcp;

import com.google.common.collect.ImmutableList;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.WeakHashMap;

import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/**
 * 把 Automatone（Baritone 的服务端 fork）的物品栏抽象对准真玩家的 PlayerInventory。
 *
 * 背景：LivingEntityInventory 的构造器里自己 new 了三个空 NonNullList（36/4/1），
 * 再拼成一个 ImmutableList 当"合并视图"。它假设被控实体是普通 LivingEntity、
 * 自己拿着物品栏。而我们的 bot 是 ServerPlayer，物品在 PlayerInventory 里，
 * 于是 Baritone 读到的永远是三个空列表：能算路径，但选不了工具、挖不动方块。
 *
 * 做法：不复制、不同步内容 —— 直接把父类那三个字段的引用换成 PlayerInventory
 * 的真列表，再把 combinedInventory 重建成同一批引用的视图。之后 Baritone 的每一次
 * 读写（包括它绕过 setter 直接摸 main.get(i) 的地方）都落在真物品栏上。
 *
 *   PlayerInventory 的布局和 LivingEntityInventory 完全一致：
 *   items(0-35) / armor(36-39) / offhand(40)，索引不用转换。
 *
 * 唯一要手动对齐的是"选中槽"：Baritone 直接写 selectedSlot 字段，而真实手持物品
 * 看 PlayerInventory.selected。字段写拦不到，所以每次取用时同步一次。
 *
 * 为什么这个类必须实现 IInventoryProvider：PlayerEngine 里有 7 处
 * `entity instanceof IInventoryProvider` 的硬判断（EntityContext.inventory、
 * CalculationContext 的 player/toolSet、InventoryBehavior、MovementHelper、
 * BuilderProcess、BlockPlaceHelper）。少一处，那条链路就静默失效。
 * 配合 mixin（ServerPlayerMixin）让 ServerPlayer 真实现这个接口，7 处一次全通。
 *
 * 许可：本文件是 PlayerEngine (LGPL-3.0) 的衍生修改，同样按 LGPL-3.0 使用和分发。
 */
public final class ServerPlayerInventory extends LivingEntityInventory implements IInventoryProvider {

    private static final Map<ServerPlayer, ServerPlayerInventory> CACHE = new WeakHashMap<>();

    private static Field F_MAIN;
    private static Field F_ARMOR;
    private static Field F_OFF_HAND;
    private static Field F_COMBINED;
    private static boolean broken;

    private final ServerPlayer serverPlayer;
    private int lastEngineSelected;
    private int lastRealSelected;

    private ServerPlayerInventory(ServerPlayer player) {
        super(player);
        this.serverPlayer = player;
        Inventory inv = player.getInventory();
        rebind(inv.items, inv.armor, inv.offhand);
        this.selectedSlot = inv.selected;
        this.lastEngineSelected = inv.selected;
        this.lastRealSelected = inv.selected;
    }

    /** mixin 挂在 ServerPlayer 上的接口方法 —— 这行让 7 处 instanceof 全部通过。 */
    @Override
    public LivingEntityInventory getLivingInventory() {
        return this;
    }

    /** 每个 ServerPlayer 一个实例（Baritone 每 tick 会反复取，不能每次 new）。 */
    public static ServerPlayerInventory of(ServerPlayer player) {
        ServerPlayerInventory inv;
        synchronized (CACHE) {
            inv = CACHE.get(player);
            if (inv == null) {
                inv = new ServerPlayerInventory(player);
                CACHE.put(player, inv);
            }
        }
        inv.syncSelection();
        return inv;
    }

    /** Keep PlayerEngine's selectedSlot and Minecraft's Inventory.selected in two-way sync. */
    public void syncSelection() {
        Inventory real = this.serverPlayer.getInventory();
        boolean engineChanged = this.selectedSlot != this.lastEngineSelected;
        boolean realChanged = real.selected != this.lastRealSelected;
        if (engineChanged && !realChanged) {
            real.selected = this.selectedSlot;
        } else if (realChanged) {
            this.selectedSlot = real.selected;
        }
        this.lastEngineSelected = this.selectedSlot;
        this.lastRealSelected = real.selected;
    }

    /**
     * 把父类那三个"自己的空列表"换成真列表。
     *
     * 字段是 final 的，子类不能直接赋值，只能反射。JDK 21 上对非静态 final 字段的
     * Field.set 仍然有效（实测通过）；万一将来被挡住，只打一次错并退回"挖不了方块"
     * 的旧行为，不会让游戏崩掉。
     */
    private void rebind(NonNullList<ItemStack> main,
                        NonNullList<ItemStack> armor,
                        NonNullList<ItemStack> offHand) {
        if (broken) {
            return;
        }
        try {
            if (F_MAIN == null) {
                F_MAIN = LivingEntityInventory.class.getDeclaredField("main");
                F_ARMOR = LivingEntityInventory.class.getDeclaredField("armor");
                F_OFF_HAND = LivingEntityInventory.class.getDeclaredField("offHand");
                F_COMBINED = LivingEntityInventory.class.getDeclaredField("combinedInventory");
                for (Field f : new Field[]{F_MAIN, F_ARMOR, F_OFF_HAND, F_COMBINED}) {
                    f.setAccessible(true);
                }
            }
            F_MAIN.set(this, main);
            F_ARMOR.set(this, armor);
            F_OFF_HAND.set(this, offHand);
            F_COMBINED.set(this, ImmutableList.of(main, armor, offHand));
        } catch (Throwable t) {
            broken = true;
            LOGGER.error("[AMCP] 物品栏桥接失败，Baritone 挖不了方块（寻路仍在，只是看不到物品）", t);
        }
    }
}