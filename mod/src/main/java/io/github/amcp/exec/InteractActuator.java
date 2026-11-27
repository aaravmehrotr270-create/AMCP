package io.github.amcp.exec;

import io.github.amcp.AMCP;
import io.github.amcp.AmcpContainer;
import io.github.amcp.BedSupport;
import io.github.amcp.BodyLook;
import io.github.amcp.BodyResourceLock;
import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;
import io.github.amcp.InventoryPolicy;
import io.github.amcp.ModpackRegistryAdapter;
import io.github.amcp.PuppetDriver;
import io.github.amcp.ServerPlayerInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Kind.INTERACT: atomic world, entity, inventory, food, sleep, and generic
 * {@link AbstractContainerMenu} interactions using vanilla ServerPlayer mechanics
 * and {@link BodyResourceLock}.
 */
public final class InteractActuator implements Actuator {
    private static final double INTERACT_REACH = 4.5;
    private static final double CONTAINER_APPROACH_REACH = 4.25;
    private static final double MELEE_REACH_SQR = 10.5625;
    private static final double ENTITY_INTERACT_REACH_SQR = 16.0;
    private static final int MAX_WALK_TICKS = 200;
    private static final int MAX_COMBAT_TICKS = 480;
    private static final int COMBAT_LOOT_SWEEP_TICKS = 45;
    private static final int ENTITY_INTERACT_COLLECT_TICKS = 40;
    private static final int MAX_CONTAINER_WALK_TICKS = 240;
    private static final int MAX_BED_WALK_TICKS = 240;
    private static final int MAX_EAT_TICKS = 60;
    private static final int CONTAINER_LID_HOLD_TICKS = 12;
    private static final String MENU_LOCK_OWNER = "interact.container";
    private static final String MENU_OPEN_LOCK_OWNER = "interact.menu";
    private static final String MAINHAND_EAT_OWNER = "interact.eat";
    private static final String MAINHAND_ATTACK_OWNER = "interact.attack";
    private static final String MAINHAND_ENTITY_OWNER = "interact.entity";
    private static final String MAINHAND_USE_OWNER = "interact.use_item";
    private static final String SNEAK_USE_OWNER = "interact.use_item";

    private final CharacterContext owner;

    private Intent current;
    private String op;
    private String itemId;
    private String slotMode;
    private String handMode;
    private boolean sneakOnUse;
    private int count;
    private Set<String> protectedItems = Set.of();
    private BlockPos targetPos;
    private BlockPos bedFootPos;
    private String speakerName;
    private String entityQuery;
    private String weaponId;
    private int targetEntityId = -1;
    private int attackWarmupTicks;
    private int attackSwings;
    private int totalCombatHits;
    private int combatLootSweepTicks;
    private int targetKillGoal = 1;
    private int killedCount;
    private String mountedEntityKey = "";
    private final java.util.Map<String, Integer> combatStartInventory = new java.util.LinkedHashMap<>();
    private Vec3 lastTargetDeathPos;
    private String lastTargetName = "";
    private int combatWeaponSlot = -1;
    private Vec3 lastCombatPursuitPos;
    private int combatPursuitStallTicks;
    private int combatTargetStallCount;
    private BlockPos lastCombatGoToPos;
    private final Set<Integer> unreachableCombatTargetIds = new HashSet<>();
    private boolean combatPlaceEnabled;
    private boolean rangedCharging;
    private int rangedChargeTicks;
    private int rangedDesiredChargeTicks;
    private int rangedCooldownTicks;
    private int consecutiveNoDamageHits;
    private float lastAttackTargetHp = -1.0f;
    private boolean pendingDamageCheck;
    private int pendingDamageCheckTicks;
    private boolean lastAttackWasRanged;
    private int clickSlot;
    private int clickButton;
    private String clickTypeName;
    private int walkTicks;
    private int nextMoveRetryTick;
    private int useItemApproachRetries;
    private boolean walkingStarted;
    private boolean holdingMenuOpen;
    private int containerHoldTicks;
    private IntentResult pendingContainerResult;
    private boolean eatingActive;
    private int eatTicks;
    private String eatingItemName = "";
    private int savedMainhandSlot = -1;
    private String activeMainhandOwner;
    private boolean persistentMenuActive;
    private BlockPos persistentMenuPos;
    private boolean entityInteractCollecting;
    private int entityInteractCollectTicks;
    private Vec3 entityInteractLootCenter;
    private String entityInteractTargetName = "";
    private InteractionResult entityInteractResult = InteractionResult.PASS;
    private final Map<String, Integer> entityInteractInvBefore = new LinkedHashMap<>();
    private final Set<UUID> entityInteractDropIds = new HashSet<>();
    private IntentResult result;

    public InteractActuator(CharacterContext owner) {
        this.owner = owner;
    }

    @Override
    public Intent.Kind kind() {
        return Intent.Kind.INTERACT;
    }

    @Override
    public void start(Intent intent) {
        String incomingOp = WorkSupport.stringArg(intent, "op");
        if (incomingOp == null) incomingOp = "";
        ServerPlayer bot = owner.body();
        boolean keepPersistentMenu = "click_menu_slot".equals(incomingOp)
                || "click_menu_button".equals(incomingOp)
                || "close_menu".equals(incomingOp);
        if (!keepPersistentMenu) {
            closePersistentMenu(bot);
        }
        reset();
        current = intent;
        op = incomingOp;
        itemId = WorkSupport.stringArg(intent, "item");
        slotMode = WorkSupport.stringArg(intent, "slot");
        handMode = WorkSupport.stringArg(intent, "hand");
        sneakOnUse = Boolean.TRUE.equals(intent.args().get("sneak"));
        count = WorkSupport.intArg(intent, "count", 1);
        int x = WorkSupport.intArg(intent, "x", Integer.MIN_VALUE);
        int y = WorkSupport.intArg(intent, "y", Integer.MIN_VALUE);
        int z = WorkSupport.intArg(intent, "z", Integer.MIN_VALUE);
        targetPos = (x != Integer.MIN_VALUE && y != Integer.MIN_VALUE && z != Integer.MIN_VALUE)
                ? new BlockPos(x, y, z) : null;
        speakerName = WorkSupport.stringArg(intent, "speaker");
        entityQuery = WorkSupport.stringArg(intent, "target");
        weaponId = WorkSupport.stringArg(intent, "weapon");
        clickSlot = WorkSupport.intArg(intent, "clickSlot", 0);
        clickButton = WorkSupport.intArg(intent, "button", 0);
        clickTypeName = WorkSupport.stringArg(intent, "clickType");
        protectedItems = parseProtectedItems(intent);

        PuppetDriver driver = owner.driver();
        if (bot == null || driver == null) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        driver.allowWork(true);

        switch (op) {
            case "equip" -> result = executeEquip(intent, bot);
            case "drop" -> result = executeDrop(intent, bot);
            case "eat" -> beginEat(intent, bot);
            case "bind_bed" -> beginBindBed(intent, bot, driver);
            case "sleep" -> beginSleep(intent, bot, driver);
            case "attack_entity" -> beginAttackEntity(intent, bot, driver);
            case "interact_entity" -> beginInteractEntity(intent, bot, driver);
            case "read_container", "take_container", "store_container" -> beginContainerOp(intent, bot);
            case "open_menu" -> beginOpenMenu(intent);
            case "click_menu_slot" -> result = executeClickMenuSlot(intent, bot);
            case "click_menu_button" -> result = executeClickMenuButton(intent, bot);
            case "use_item" -> beginUseItem(intent, bot);
            case "close_menu" -> {
                closePersistentMenu(bot);
                result = IntentResult.succeeded(intent, "menu closed");
            }
            case "use_block", "place_block" -> {
                if (targetPos == null) {
                    result = IntentResult.failed(intent, "NO_TARGET");
                }
            }
            default -> result = IntentResult.failed(intent, "UNKNOWN_OP:" + op);
        }
    }

    @Override
    public Status tick() {
        Intent intent = current;
        if (intent == null || result != null) return Status.FINISHED;
        if (!owner.arbiter().isActive(intent.id())) return Status.FINISHED;

        ServerPlayer bot = owner.body();
        PuppetDriver driver = owner.driver();
        if (bot == null || driver == null || !(bot.level() instanceof ServerLevel level)) {
            closeContainerMenu(bot);
            releaseMainhandLock(bot);
            result = IntentResult.failed(intent, "NOT_READY");
            return Status.FINISHED;
        }

        if ("eat".equals(op)) {
            tickEat(intent, bot);
            return result == null ? Status.RUNNING : Status.FINISHED;
        }
        if ("attack_entity".equals(op)) {
            tickAttackEntity(intent, bot, driver, level);
            return result == null ? Status.RUNNING : Status.FINISHED;
        }
        if ("interact_entity".equals(op)) {
            tickInteractEntity(intent, bot, driver, level);
            return result == null ? Status.RUNNING : Status.FINISHED;
        }
        if ("use_item".equals(op)) {
            return tickUseItem(intent, bot, driver, level);
        }

        if (targetPos == null) {
            closeContainerMenu(bot);
            releaseMainhandLock(bot);
            result = IntentResult.failed(intent, "NO_TARGET");
            return Status.FINISHED;
        }

        if ("bind_bed".equals(op)) {
            tickBindBed(intent, bot, driver, level);
            return result == null ? Status.RUNNING : Status.FINISHED;
        }
        if ("sleep".equals(op)) {
            tickSleep(intent, bot, driver, level);
            return result == null ? Status.RUNNING : Status.FINISHED;
        }
        if (isContainerOp(op)) {
            return tickContainerOp(intent, bot, driver, level);
        }
        if ("open_menu".equals(op)) {
            return tickOpenMenu(intent, bot, driver, level);
        }

        double dist = bot.getEyePosition().distanceTo(Vec3.atCenterOf(targetPos));
        if (dist > INTERACT_REACH) {
            if (!walkingStarted || (walkTicks >= nextMoveRetryTick && !driver.isPathing())) {
                walkingStarted = true;
                nextMoveRetryTick = walkTicks + 20;
                driver.goTo(targetPos.getX(), targetPos.getY(), targetPos.getZ(), 2);
            }
            if (++walkTicks >= MAX_WALK_TICKS) {
                driver.stop();
                result = IntentResult.failed(intent, "OUT_OF_REACH at " + targetPos.toShortString()
                        + " (dist=" + String.format(Locale.ROOT, "%.1f", dist) + " > " + INTERACT_REACH + ")");
                return Status.FINISHED;
            }
            return Status.RUNNING;
        }

        if (walkingStarted) {
            driver.stop();
            walkingStarted = false;
        }

        if ("use_block".equals(op)) {
            result = executeUseBlock(intent, bot, level, targetPos);
        } else if ("place_block".equals(op)) {
            result = executePlaceBlock(intent, bot, level, targetPos, itemId);
        } else {
            result = IntentResult.failed(intent, "UNKNOWN_OP:" + op);
        }
        return Status.FINISHED;
    }

    private IntentResult executeEquip(Intent intent, ServerPlayer bot) {
        String mode = slotMode == null ? "" : slotMode.strip().toLowerCase(java.util.Locale.ROOT);
        if ("unequip".equals(mode) || "remove".equals(mode) || "off".equals(mode)
                || "takeoff".equals(mode) || "卸下".equals(mode) || "取下".equals(mode)) {
            return executeUnequip(intent, bot);
        }
        Item wanted = WorkSupport.resolveItem(itemId);
        if (wanted == null) return IntentResult.failed(intent, "UNKNOWN_ITEM:" + itemId);
        Inventory inv = bot.getInventory();
        int idx = findItemSlot(inv, wanted);
        boolean upgradeMode = "upgrade".equals(mode) || "backpack_upgrade".equals(mode) || "升级".equals(mode);
        if (idx < 0 && !bot.getOffhandItem().isEmpty() && bot.getOffhandItem().getItem() == wanted
                && (upgradeMode || io.github.amcp.ModpackPlayerBridge.isBackpackUpgradeItem(bot.getOffhandItem()))) {
            idx = inv.items.size() + inv.armor.size();
        }
        if (idx < 0) return IntentResult.failed(intent, "MISSING_ITEM:" + itemId);

        ItemStack stack = inv.getItem(idx);
        boolean modpackSlotOnly = "curios".equals(mode) || "curio".equals(mode)
                || "accessory".equals(mode) || "accessories".equals(mode);
        if (!modpackSlotOnly && ("armor".equals(mode) || mode.isEmpty()) && stack.getItem() instanceof ArmorItem armor) {
            EquipmentSlot eqSlot = armor.getEquipmentSlot();
            ItemStack prev = bot.getItemBySlot(eqSlot).copy();
            ItemStack moved = inv.removeItem(idx, 1);
            bot.setItemSlot(eqSlot, moved);
            if (!prev.isEmpty()) inv.add(prev);
            syncInventory(bot);
            return IntentResult.succeeded(intent, "equipped armor " + wanted.getDescription().getString());
        }
        if ("offhand".equals(mode) || wanted == Items.SHIELD) {
            ItemStack prev = bot.getOffhandItem().copy();
            ItemStack moved = inv.removeItem(idx, stack.getCount());
            bot.setItemSlot(EquipmentSlot.OFFHAND, moved);
            if (!prev.isEmpty()) inv.add(prev);
            syncInventory(bot);
            return IntentResult.succeeded(intent, "equipped offhand " + wanted.getDescription().getString());
        }
        if (!"mainhand".equals(mode)) {
            String modpackEquip = io.github.amcp.ModpackPlayerBridge.tryEquipModpackSlot(bot, inv, idx, mode);
            if (modpackEquip != null) {
                syncInventory(bot);
                return IntentResult.succeeded(intent, modpackEquip);
            }
            if (("armor".equals(mode) || "chest".equals(mode) || "head".equals(mode)
                    || "legs".equals(mode) || "feet".equals(mode))
                    && stack.getItem() instanceof Equipable eq) {
                EquipmentSlot eqSlot = eq.getEquipmentSlot();
                if (eqSlot.getType() == EquipmentSlot.Type.HUMANOID_ARMOR) {
                    ItemStack prev = bot.getItemBySlot(eqSlot).copy();
                    ItemStack moved = inv.removeItem(idx, 1);
                    bot.setItemSlot(eqSlot, moved);
                    if (!prev.isEmpty()) inv.add(prev);
                    syncInventory(bot);
                    return IntentResult.succeeded(intent, "equipped " + eqSlot.getName()
                            + " " + wanted.getDescription().getString());
                }
            }
        }

        if (idx < 9) {
            inv.selected = idx;
        } else {
            ItemStack hot = inv.getItem(inv.selected);
            inv.setItem(inv.selected, stack);
            inv.setItem(idx, hot);
        }
        syncInventory(bot);
        return IntentResult.succeeded(intent, "held " + wanted.getDescription().getString() + " in slot " + inv.selected);
    }

    private IntentResult executeUnequip(Intent intent, ServerPlayer bot) {
        Inventory inv = bot.getInventory();
        Item wanted = WorkSupport.resolveItem(itemId);
        EquipmentSlot[] eqOrder = {
                EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
                EquipmentSlot.FEET, EquipmentSlot.OFFHAND
        };
        for (EquipmentSlot eqSlot : eqOrder) {
            ItemStack worn = bot.getItemBySlot(eqSlot);
            if (worn.isEmpty()) continue;
            if (wanted != null ? worn.is(wanted) : (itemId != null && itemId.equalsIgnoreCase(eqSlot.getName()))) {
                if (io.github.amcp.InventoryPolicy.maxInsertable(bot, worn) < worn.getCount()) {
                    return IntentResult.failed(intent,
                            "INVENTORY_FULL: 背包已满(free=" + io.github.amcp.InventoryPolicy.freeMainSlots(bot)
                                    + "/36)，无法卸下 " + worn.getHoverName().getString());
                }
                ItemStack removed = worn.copy();
                if (!inv.add(removed)) {
                    return IntentResult.failed(intent, "INVENTORY_FULL: 无法将卸下物品放入主背包");
                }
                bot.setItemSlot(eqSlot, ItemStack.EMPTY);
                syncInventory(bot);
                return IntentResult.succeeded(intent, "unequipped " + eqSlot.getName() + " " + worn.getHoverName().getString());
            }
        }
        String query = (itemId == null || itemId.isBlank()) ? "all" : itemId;
        String res = io.github.amcp.ModpackPlayerBridge.unequipAccessoryOrBackpack(bot, query);
        if (res.startsWith("SUCCEEDED")) {
            syncInventory(bot);
            return IntentResult.succeeded(intent, res);
        }
        return IntentResult.failed(intent, res);
    }

    private IntentResult executeDrop(Intent intent, ServerPlayer bot) {
        Item wanted = WorkSupport.resolveItem(itemId);
        if (wanted == null) return IntentResult.failed(intent, "UNKNOWN_ITEM:" + itemId);
        Inventory inv = bot.getInventory();
        int wantCount = count <= 0 ? Integer.MAX_VALUE : count;
        int droppedTotal = 0;
        for (int i = 0; i < inv.getContainerSize() && droppedTotal < wantCount; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || st.getItem() != wanted) continue;
            int take = Math.min(wantCount - droppedTotal, st.getCount());
            ItemStack pulled = inv.removeItem(i, take);
            if (!pulled.isEmpty()) {
                var dropped = bot.drop(pulled, false, true);
                if (dropped != null && bot.level() != null) {
                    io.github.amcp.InventoryPolicy.markIgnoredDrop(
                            bot, dropped.getUUID(), bot.level().getGameTime() + 1200L);
                }
                droppedTotal += pulled.getCount();
            }
        }
        syncInventory(bot);
        if (owner.controller() != null) {
            owner.controller().getItemStorage().registerSlotAction();
        }
        if (droppedTotal == 0) {
            return IntentResult.failed(intent, "MISSING_ITEM:" + itemId);
        }
        return IntentResult.succeeded(intent, "dropped " + droppedTotal + "x " + wanted.getDescription().getString());
    }

    private IntentResult executeUseBlock(Intent intent, ServerPlayer bot, ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return IntentResult.failed(intent, "UNLOADED");
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return IntentResult.failed(intent, "TARGET_AIR");
        if (io.github.amcp.ModpackPlayerBridge.isPlayerGraveBlock(state.getBlock())) {
            String graveClaimed = io.github.amcp.ModpackPlayerBridge.tryClaimGraveAt(bot, level, pos);
            if (graveClaimed != null) {
                if (owner.memory() != null) {
                    owner.memory().forgetPlace("我的坟墓");
                }
                syncInventory(bot);
                return IntentResult.succeeded(intent, graveClaimed);
            }
        }
        BlockState blockBefore = state;
        Map<String, Integer> invBefore = snapshotInventoryCounts(bot);
        Set<UUID> dropsBefore = MenuInspectionSupport.snapshotNearbyDropIds(level, pos, 3.0);
        Vec3 center = Vec3.atCenterOf(pos);
        BodyLook.smoothLook(bot, center);
        if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
        bot.swing(InteractionHand.MAIN_HAND, true);
        BlockHitResult hit = new BlockHitResult(center, Direction.UP, pos, false);
        InteractionResult res = bot.gameMode.useItemOn(bot, level, bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        syncInventory(bot);
        if (bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu) {
            BodyResourceLock lock = owner.resourceLock();
            if (lock == null || lock.tryAcquire(BodyResourceLock.Slot.MENU, MENU_OPEN_LOCK_OWNER, BodyResourceLock.PRIORITY_INTENT)) {
                persistentMenuActive = true;
                persistentMenuPos = pos.immutable();
                if (AmcpContainer.isAnyContainer(level, pos)) {
                    owner.rememberContainer(level.dimension().location().toString(), pos,
                            AmcpContainer.peekContents(level, pos));
                }
                return IntentResult.succeeded(intent, "used " + state.getBlock().getName().getString()
                        + " -> " + MenuInspectionSupport.formatMenuState(bot, bot.containerMenu, persistentMenuPos));
            }
            bot.closeContainer();
        }
        BlockState blockAfter = level.getBlockState(pos);
        Map<String, Integer> invAfter = snapshotInventoryCounts(bot);
        ItemStack handAfter = bot.getMainHandItem();
        String afterLabel = handAfter.isEmpty() ? "empty"
                : BuiltInRegistries.ITEM.getKey(handAfter.getItem()) + "*" + handAfter.getCount();
        String invDelta = formatInventoryDelta(invBefore, invAfter);
        String blockDiff = MenuInspectionSupport.formatBlockStateDiff(blockBefore, blockAfter);
        List<String> newDrops = MenuInspectionSupport.collectNewNearbyDrops(level, pos, 3.0, dropsBefore);
        if (res == InteractionResult.FAIL && blockBefore.equals(blockAfter)
                && invDelta.isEmpty() && newDrops.isEmpty()) {
            return IntentResult.failed(intent, "USE_BLOCK_FAILED: " + state.getBlock().getName().getString()
                    + " at " + pos.toShortString() + " (result=FAIL, handAfter=" + afterLabel + ")");
        }
        StringBuilder msg = new StringBuilder();
        msg.append("used ").append(state.getBlock().getName().getString())
                .append(" at ").append(pos.toShortString())
                .append(" (result=").append(res)
                .append(", block=").append(blockDiff)
                .append(", handAfter=").append(afterLabel);
        if (!invDelta.isEmpty()) {
            msg.append(", delta=").append(invDelta);
        }
        if (!newDrops.isEmpty()) {
            msg.append(", newDrops=").append(newDrops);
        }
        msg.append(')');
        return IntentResult.succeeded(intent, msg.toString());
    }

    private IntentResult executePlaceBlock(Intent intent, ServerPlayer bot, ServerLevel level, BlockPos target, String rawItem) {
        if (!level.isLoaded(target)) return IntentResult.failed(intent, "UNLOADED");
        if (!level.getBlockState(target).canBeReplaced()) {
            return IntentResult.failed(intent, "OCCUPIED at " + target.toShortString());
        }
        Item wanted = WorkSupport.resolveItem(rawItem);
        if (!(wanted instanceof BlockItem)) {
            return IntentResult.failed(intent, "NOT_A_BLOCK:" + rawItem);
        }
        Inventory inv = bot.getInventory();
        int idx = findItemSlot(inv, wanted);
        if (idx < 0) return IntentResult.failed(intent, "MISSING_ITEM:" + rawItem);

        if (bot.getBoundingBox().intersects(new AABB(target))) {
            return IntentResult.failed(intent, "BODY_IN_TARGET_CELL");
        }

        if (idx < 9) {
            inv.selected = idx;
        } else {
            ItemStack hot = inv.getItem(inv.selected);
            inv.setItem(inv.selected, inv.getItem(idx));
            inv.setItem(idx, hot);
        }
        syncInventory(bot);

        for (Direction supportDir : Direction.values()) {
            BlockPos support = target.relative(supportDir);
            if (!level.isLoaded(support) || level.getBlockState(support).canBeReplaced()) continue;
            Direction face = supportDir.getOpposite();
            Vec3 hitVec = Vec3.atCenterOf(support).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.5));
            BodyLook.smoothLook(bot, hitVec);
            bot.swing(InteractionHand.MAIN_HAND, true);
            BlockHitResult hit = new BlockHitResult(hitVec, face, support, false);
            boolean wasSneaking = bot.isShiftKeyDown();
            bot.setShiftKeyDown(true);
            try {
                bot.gameMode.useItemOn(bot, level, bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
            } finally {
                bot.setShiftKeyDown(wasSneaking);
            }
            syncInventory(bot);
            if (!level.getBlockState(target).canBeReplaced()) {
                owner.onBotPlacedBlock(target);
                return IntentResult.succeeded(intent, "placed " + rawItem + " at " + target.toShortString());
            }
        }
        BlockItem blockItem = (BlockItem) wanted;
        ItemStack held = bot.getMainHandItem();
        if (com.player2.playerengine.automaton.api.entity.LivingEntityPlacementContext.placeExactBlock(
                bot, level, target, held, blockItem.getBlock().defaultBlockState())
                && !level.getBlockState(target).canBeReplaced()) {
            if (held.isEmpty()) {
                inv.setItem(inv.selected, ItemStack.EMPTY);
            }
            syncInventory(bot);
            owner.onBotPlacedBlock(target);
            return IntentResult.succeeded(intent, "placed " + rawItem + " at " + target.toShortString());
        }
        return IntentResult.failed(intent, "NO_SUPPORT at " + target.toShortString());
    }

    private static int findItemSlot(Inventory inv, Item wanted) {
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.getItem() == wanted) {
                return i;
            }
        }
        return -1;
    }

    private static void syncInventory(ServerPlayer bot) {
        bot.getInventory().setChanged();
        bot.containerMenu.broadcastChanges();
        try {
            ServerPlayerInventory.of(bot).syncSelection();
        } catch (RuntimeException error) {
            AMCP.LOG.warn("[AMCP] interact syncSelection failed: {}", error.toString());
        }
    }

    private void beginBindBed(Intent intent, ServerPlayer bot, PuppetDriver driver) {
        if (targetPos == null || !(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NO_TARGET");
            return;
        }
        if (!(level.getBlockState(targetPos).getBlock() instanceof BedBlock)) {
            result = IntentResult.failed(intent, "BED_MISSING");
            return;
        }
        bedFootPos = BedSupport.bedFootPos(level, targetPos);
        BlockPos reachable = BedSupport.reachableBedPart(bot, targetPos, bedFootPos);
        if (reachable != null) {
            BedSupport.clickBedBlock(bot, level, reachable, findSpeaker(bot, speakerName));
            bot.setRespawnPosition(level.dimension(), targetPos, bot.getYRot(), false, true);
            AMCP.LOG.info("[AMCP] bed bound immediately[{}]: head={} click={} respawn={}",
                    owner.name(), targetPos.toShortString(), reachable.toShortString(),
                    bot.getRespawnPosition());
            result = IntentResult.succeeded(intent, "已绑定床(" + targetPos.toShortString() + ")为重生点");
            return;
        }
        issueBedApproach(bot, driver);
        AMCP.LOG.info("[AMCP] bed bind walking[{}]: head={} bot={}",
                owner.name(), targetPos.toShortString(), bot.blockPosition().toShortString());
    }

    private void tickBindBed(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        if (!(level.getBlockState(targetPos).getBlock() instanceof BedBlock)) {
            result = IntentResult.failed(intent, "目标床已经不存在了");
            return;
        }
        BlockPos reachable = BedSupport.reachableBedPart(bot, targetPos, bedFootPos);
        if (reachable != null) {
            driver.stop();
            BedSupport.clickBedBlock(bot, level, reachable, findSpeaker(bot, speakerName));
            bot.setRespawnPosition(level.dimension(), targetPos, bot.getYRot(), false, true);
            AMCP.LOG.info("[AMCP] bed bound after walk[{}]: head={} click={} respawn={}",
                    owner.name(), targetPos.toShortString(), reachable.toShortString(),
                    bot.getRespawnPosition());
            result = IntentResult.succeeded(intent, "已走到床边并绑定床(" + targetPos.toShortString() + ")为重生点");
            return;
        }
        if (++walkTicks > MAX_BED_WALK_TICKS) {
            driver.stop();
            AMCP.LOG.warn("[AMCP] bed bind walk timed out[{}]: head={} bot={}",
                    owner.name(), targetPos.toShortString(), bot.blockPosition().toShortString());
            result = IntentResult.failed(intent, "没能走到床边(" + targetPos.toShortString() + ")，绑定未能触及床");
            return;
        }
        if (walkTicks >= nextMoveRetryTick && !driver.isPathing()) {
            issueBedApproach(bot, driver);
        }
    }

    private void issueBedApproach(ServerPlayer bot, PuppetDriver driver) {
        nextMoveRetryTick = walkTicks + 15;
        Vec3 stand = BedSupport.standableBesideBed(bot, targetPos, bedFootPos);
        Vec3 target = stand != null ? stand : Vec3.atCenterOf(bedFootPos != null ? bedFootPos : targetPos);
        driver.allowWork(true, false);
        driver.goTo(Mth.floor(target.x), Mth.floor(target.y), Mth.floor(target.z), 0);
    }

    private static ServerPlayer findSpeaker(ServerPlayer bot, String name) {
        if (name == null || name.isBlank() || bot == null || bot.getServer() == null) return null;
        return bot.getServer().getPlayerList().getPlayerByName(name);
    }

    @Override
    public void stop(String reason) {
        ServerPlayer bot = owner.body();
        stopRangedCharging(bot);
        closePersistentMenu(bot);
        closeContainerMenu(bot);
        releaseMainhandLock(bot);
        PuppetDriver driver = owner.driver();
        if (driver != null) {
            driver.stop();
        }
        reset();
    }

    /** Closes any open interactive container or modpack menu and releases its MENU lock. */
    public void closePersistentMenu(ServerPlayer bot) {
        if (bot != null) {
            WorkSupport.returnCarriedItemToInventory(bot);
            AmcpContainer.close(bot);
        }
        persistentMenuActive = false;
        persistentMenuPos = null;
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null) {
            lock.release(BodyResourceLock.Slot.MENU, MENU_OPEN_LOCK_OWNER);
            lock.release(BodyResourceLock.Slot.MENU, MENU_LOCK_OWNER);
        }
    }

    /** Executes a container op directly on the server thread under {@link BodyResourceLock.Slot#MENU}. */
    public static String performContainerSync(CharacterContext owner,
                                              String op,
                                              BlockPos pos,
                                              String itemQuery,
                                              int count,
                                              Set<String> extraProtected) {
        ServerPlayer bot = owner == null ? null : owner.body();
        if (bot == null || pos == null) return "身体还没准备好";
        BodyResourceLock lock = owner.resourceLock();
        String syncOwner = MENU_LOCK_OWNER + ".sync";
        if (lock != null && !lock.tryAcquire(BodyResourceLock.Slot.MENU, syncOwner, BodyResourceLock.PRIORITY_INTENT)) {
            return "容器正被其他动作占用: " + lock.ownerOf(BodyResourceLock.Slot.MENU);
        }
        try {
            AmcpContainer.close(bot);
            if ("read_container".equals(op)) {
                AmcpContainer.ReadOutcome outcome = AmcpContainer.readContainerReport(bot, pos, false);
                if (outcome.ok()) {
                    owner.rememberContainer(outcome.dimension(), pos, outcome.contents());
                }
                return outcome.message();
            }
            boolean store = "store_container".equals(op);
            AmcpContainer.TransferOutcome outcome = store
                    ? AmcpContainer.storeInto(bot, pos, itemQuery, count, false,
                            extraProtected == null ? Set.of() : extraProtected)
                    : AmcpContainer.withdrawFrom(bot, pos, itemQuery, count, false);
            if (outcome.ok()) {
                owner.rememberContainer(outcome.dimension(), pos, outcome.remaining());
            }
            return outcome.message();
        } finally {
            AmcpContainer.close(bot);
            if (lock != null) lock.release(BodyResourceLock.Slot.MENU, syncOwner);
        }
    }

    // ---- Eat ----

    private void beginEat(Intent intent, ServerPlayer bot) {
        Inventory inv = bot.getInventory();
        int foodSlot;
        if (itemId != null && !itemId.isBlank()) {
            Item wanted = WorkSupport.resolveItem(itemId);
            if (wanted == null) {
                result = IntentResult.failed(intent, "UNKNOWN_ITEM:" + itemId);
                return;
            }
            foodSlot = findItemSlot(inv, wanted);
            if (foodSlot < 0) {
                result = IntentResult.failed(intent, "MISSING_FOOD:" + itemId);
                return;
            }
            if (!ModpackRegistryAdapter.isEdibleFood(inv.getItem(foodSlot))) {
                result = IntentResult.failed(intent, "NOT_EDIBLE:" + itemId);
                return;
            }
        } else {
            foodSlot = findBestFoodSlot(inv);
            if (foodSlot < 0) {
                result = IntentResult.failed(intent, "NO_FOOD_IN_INVENTORY");
                return;
            }
        }

        ItemStack candidate = inv.getItem(foodSlot);
        FoodProperties props = candidate.get(DataComponents.FOOD);
        if (!bot.canEat(props != null && props.canAlwaysEat())) {
            result = IntentResult.succeeded(intent, "ALREADY_FULL food=" + bot.getFoodData().getFoodLevel() + "/20");
            return;
        }
        if (!acquireAndSelectSlot(bot, foodSlot, MAINHAND_EAT_OWNER)) {
            BodyResourceLock lock = owner.resourceLock();
            result = IntentResult.failed(intent, "MAINHAND_BUSY:"
                    + (lock != null ? lock.ownerOf(BodyResourceLock.Slot.MAINHAND) : "unknown"));
            return;
        }
        ItemStack held = bot.getMainHandItem();
        eatingItemName = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
        bot.gameMode.useItem(bot, (ServerLevel) bot.level(), held, InteractionHand.MAIN_HAND);
        if (!bot.isUsingItem()) {
            releaseMainhandLock(bot);
            if (bot.getFoodData().getFoodLevel() >= 20) {
                result = IntentResult.succeeded(intent, "ALREADY_FULL food=" + bot.getFoodData().getFoodLevel() + "/20");
            } else {
                result = IntentResult.failed(intent, "CANNOT_EAT:" + eatingItemName);
            }
            return;
        }
        eatingActive = true;
        eatTicks = 0;
    }

    private void tickEat(Intent intent, ServerPlayer bot) {
        if (!eatingActive) {
            releaseMainhandLock(bot);
            result = IntentResult.failed(intent, "NOT_EATING");
            return;
        }
        if (!bot.isUsingItem()) {
            eatingActive = false;
            releaseMainhandLock(bot);
            result = IntentResult.succeeded(intent, "ate " + eatingItemName
                    + " food=" + bot.getFoodData().getFoodLevel() + "/20"
                    + " hp=" + (Math.round(bot.getHealth() * 10.0f) / 10.0f));
            return;
        }
        if (++eatTicks >= MAX_EAT_TICKS) {
            bot.stopUsingItem();
            eatingActive = false;
            releaseMainhandLock(bot);
            result = IntentResult.failed(intent, "EAT_TIMEOUT food=" + bot.getFoodData().getFoodLevel() + "/20");
        }
    }

    private static int findBestFoodSlot(Inventory inv) {
        int bestSlot = -1;
        int bestNutrition = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!ModpackRegistryAdapter.isEdibleFood(st)) continue;
            FoodProperties props = st.get(DataComponents.FOOD);
            int nutrition = props != null ? props.nutrition() : 1;
            if (nutrition > bestNutrition) {
                bestNutrition = nutrition;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    // ---- Sleep ----

    private void beginSleep(Intent intent, ServerPlayer bot, PuppetDriver driver) {
        if (!(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        if (targetPos == null) {
            targetPos = findNearestBed(level, bot.blockPosition(), 16);
        }
        if (targetPos == null) {
            result = IntentResult.failed(intent, "NO_BED_NEARBY");
            return;
        }
        if (!level.isLoaded(targetPos)) {
            result = IntentResult.failed(intent, "UNLOADED");
            return;
        }
        if (!(level.getBlockState(targetPos).getBlock() instanceof BedBlock)) {
            result = IntentResult.failed(intent, "BED_MISSING at " + targetPos.toShortString());
            return;
        }
        bedFootPos = BedSupport.bedFootPos(level, targetPos);
        BlockPos reachable = BedSupport.reachableBedPart(bot, targetPos, bedFootPos);
        if (reachable != null) {
            result = clickBedToSleep(intent, bot, level, reachable);
            return;
        }
        walkingStarted = true;
        issueBedApproach(bot, driver);
    }

    private void tickSleep(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        if (!(level.getBlockState(targetPos).getBlock() instanceof BedBlock)) {
            result = IntentResult.failed(intent, "BED_MISSING at " + targetPos.toShortString());
            return;
        }
        BlockPos reachable = BedSupport.reachableBedPart(bot, targetPos, bedFootPos);
        if (reachable != null) {
            if (walkingStarted) {
                driver.stop();
                walkingStarted = false;
            }
            result = clickBedToSleep(intent, bot, level, reachable);
            return;
        }
        if (++walkTicks > MAX_BED_WALK_TICKS) {
            driver.stop();
            result = IntentResult.failed(intent, "OUT_OF_REACH at bed " + targetPos.toShortString());
            return;
        }
        if (walkTicks >= nextMoveRetryTick && !driver.isPathing()) {
            issueBedApproach(bot, driver);
        }
    }

    private IntentResult clickBedToSleep(Intent intent, ServerPlayer bot, ServerLevel level, BlockPos bedPart) {
        Vec3 hitVec = Vec3.atCenterOf(bedPart);
        BodyLook.smoothLook(bot, hitVec);
        if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
        bot.swing(InteractionHand.MAIN_HAND, true);
        BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, bedPart, false);
        InteractionResult res = bot.gameMode.useItemOn(bot, level, bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        if (bot.isSleeping()) {
            return IntentResult.succeeded(intent, "sleeping at " + bedPart.toShortString());
        }
        String respawn = bot.getRespawnPosition() == null ? "none" : bot.getRespawnPosition().toShortString();
        return IntentResult.succeeded(intent, "interacted bed at " + bedPart.toShortString()
                + " (isSleeping=false, isDay=" + level.isDay()
                + ", respawn=" + respawn + ", result=" + res + ")");
    }

    private static BlockPos findNearestBed(ServerLevel level, BlockPos center, int radius) {
        BlockPos best = null;
        double bestDistSqr = Double.MAX_VALUE;
        for (int dy = -6; dy <= 6; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos candidate = center.offset(dx, dy, dz);
                    if (!level.isLoaded(candidate)) continue;
                    if (level.getBlockState(candidate).getBlock() instanceof BedBlock) {
                        double d = candidate.distSqr(center);
                        if (d < bestDistSqr) {
                            bestDistSqr = d;
                            best = candidate.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    // ---- Attack / Interact Entity ----

    private void beginAttackEntity(Intent intent, ServerPlayer bot, PuppetDriver driver) {
        if (!(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        parseEntityQueryAndKillGoal();
        combatStartInventory.clear();
        combatStartInventory.putAll(snapshotInventoryCounts(bot));
        killedCount = 0;

        Entity target = EntityTargetResolver.resolveTargetEntity(
                bot, level, entityQuery, Set.of(),
                id -> owner.safety() != null && owner.safety().isCombatImmuneIgnored(id, level.getGameTime()));
        if (target == null) {
            autoMountQueryIfSpecific(bot, entityQuery);
            result = IntentResult.failed(intent, "NO_TARGET_ENTITY:" + (entityQuery == null ? "" : entityQuery));
            return;
        }
        double initDistSqr = bot.distanceToSqr(target);
        boolean initHasLos = EntityTargetResolver.hasCombatLineOfSight(bot, target);
        int weaponSlot = -1;
        if (weaponId != null && !weaponId.isBlank()) {
            Item explicit = WorkSupport.resolveItem(weaponId);
            if (explicit == null) {
                result = IntentResult.failed(intent, "UNKNOWN_WEAPON:" + weaponId);
                return;
            }
            weaponSlot = findItemSlot(bot.getInventory(), explicit);
            if (weaponSlot < 0) {
                result = IntentResult.failed(intent, "MISSING_WEAPON:" + weaponId);
                return;
            }
        } else {
            if (initDistSqr >= 20.25 && initDistSqr <= 484.0 && initHasLos) {
                weaponSlot = InventoryPolicy.findBestRangedWeaponSlot(bot);
            }
            if (weaponSlot < 0) {
                weaponSlot = InventoryPolicy.findBestWeaponSlot(bot.getInventory());
            }
        }
        boolean alreadyHoldingWeapon = weaponSlot >= 0 && weaponSlot == bot.getInventory().selected;
        if (weaponSlot >= 0) {
            if (!acquireAndSelectSlot(bot, weaponSlot, MAINHAND_ATTACK_OWNER)) {
                BodyResourceLock lock = owner.resourceLock();
                result = IntentResult.failed(intent, "MAINHAND_BUSY:"
                        + (lock != null ? lock.ownerOf(BodyResourceLock.Slot.MAINHAND) : "unknown"));
                return;
            }
            // Keep the weapon equipped in mainhand even after combat finishes.
            savedMainhandSlot = bot.getInventory().selected;
            combatWeaponSlot = bot.getInventory().selected;
        } else {
            combatWeaponSlot = -1;
        }
        targetEntityId = target.getId();
        lastTargetName = target.getName().getString();
        lastTargetDeathPos = target.position();
        lastAttackTargetHp = (target instanceof LivingEntity lv) ? lv.getHealth() : -1.0f;
        ResourceLocation typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType());
        mountedEntityKey = "entity:" + typeKey;
        if (owner.highlightEngine() != null) {
            owner.highlightEngine().watch(bot, List.of(mountedEntityKey), 64);
        }

        boolean weaponReadyNow = alreadyHoldingWeapon
                && (!(bot.getMainHandItem().getItem() instanceof TieredItem)
                || bot.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE) > 1.5);
        attackWarmupTicks = weaponReadyNow ? (bot.tickCount - 1) : bot.tickCount;
        attackSwings = 0;
        totalCombatHits = 0;
        combatLootSweepTicks = 0;
        combatPlaceEnabled = level.dimension() == net.minecraft.world.level.Level.NETHER
                || target.getBlockY() > bot.getBlockY() + 1;
        lastCombatPursuitPos = bot.position();
        combatPursuitStallTicks = 0;
        combatTargetStallCount = 0;
        lastCombatGoToPos = null;
        driver.allowWork(true, combatPlaceEnabled);

        ItemStack heldInit = bot.getMainHandItem();
        boolean initRangedHold = initHasLos && initDistSqr <= 256.0
                && InventoryPolicy.classifyRangedWeapon(heldInit, weaponId != null && !weaponId.isBlank()) != InventoryPolicy.RangedMode.NONE
                && InventoryPolicy.hasRangedAmmoOrEnergy(bot, heldInit);
        double reachSqr = target instanceof net.minecraft.world.entity.FlyingMob ? 18.49 : MELEE_REACH_SQR;
        if (!initRangedHold && !EntityTargetResolver.canMeleeHit(bot, target, reachSqr)) {
            if (target instanceof net.minecraft.world.entity.FlyingMob && target.getY() - bot.getY() > 3.0) {
                if (target instanceof LivingEntity living) BodyLook.faceEntity(bot, living);
            } else {
                walkingStarted = true;
                nextMoveRetryTick = 12;
                bot.setSprinting(true);
                driver.followEntity(target, 1);
            }
        } else if (target instanceof LivingEntity living) {
            BodyLook.faceEntity(bot, living);
        }
    }

    private void tickAttackEntity(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        if (combatLootSweepTicks > 0) {
            stopRangedCharging(bot);
            tickCombatLootSweep(intent, bot, driver, level);
            return;
        }
        if (rangedCooldownTicks > 0) {
            rangedCooldownTicks--;
        }
        Entity target = level.getEntity(targetEntityId);
        if (target == bot || !EntityTargetResolver.isCombatTargetAlive(target)) {
            stopRangedCharging(bot);
            if (attackSwings > 0) {
                totalCombatHits += attackSwings;
                attackSwings = 0;
                tickCombatLootSweep(intent, bot, driver, level);
                return;
            }
            Entity next = EntityTargetResolver.resolveTargetEntity(
                    bot, level, entityQuery, unreachableCombatTargetIds,
                    id -> owner.safety() != null && owner.safety().isCombatImmuneIgnored(id, level.getGameTime()));
            if (next != null && next != bot && EntityTargetResolver.isCombatTargetAlive(next)) {
                targetEntityId = next.getId();
                target = next;
                walkingStarted = false;
                combatPursuitStallTicks = 0;
                combatTargetStallCount = 0;
                lastCombatGoToPos = null;
                consecutiveNoDamageHits = 0;
                pendingDamageCheck = false;
                lastAttackTargetHp = (next instanceof LivingEntity lv) ? lv.getHealth() : -1.0f;
            } else {
                driver.stop();
                releaseMainhandLock(bot);
                if (killedCount > 0) {
                    syncInventory(bot);
                    int remainingEntities = EntityTargetResolver.countRemainingMatchingEntities(
                            bot, level, mountedEntityKey, entityQuery);
                    String targetLabel = (lastTargetName.isEmpty() ? "target" : lastTargetName)
                            + (killedCount > 1 ? " x" + killedCount : "");
                    result = IntentResult.succeeded(intent, "defeated " + targetLabel
                            + " (hits=" + totalCombatHits
                            + (mountedEntityKey.isEmpty() ? "" : "; 已自动挂载=" + mountedEntityKey)
                            + "; 本次拾取=" + summarizeCollectedCombatLoot(bot)
                            + "; 64格内剩余同类=" + remainingEntities + ")");
                } else {
                    result = IntentResult.failed(intent, "TARGET_LOST");
                }
                return;
            }
        }

        lastTargetName = target.getName().getString();
        lastTargetDeathPos = target.position();

        // Delayed immunity detection for ranged hits and periodic HP change reset (BUG-15).
        if (target instanceof LivingEntity lvTarget) {
            if (lastAttackTargetHp > 0.0f && lvTarget.getHealth() < lastAttackTargetHp - 0.01f) {
                lastAttackTargetHp = lvTarget.getHealth();
                consecutiveNoDamageHits = 0;
                pendingDamageCheck = false;
            } else if (pendingDamageCheck && ++pendingDamageCheckTicks >= 8) {
                pendingDamageCheck = false;
                consecutiveNoDamageHits++;
                int limit = lastAttackWasRanged ? 4 : 3;
                if (consecutiveNoDamageHits >= limit) {
                    stopRangedCharging(bot);
                    if (owner.safety() != null) {
                        owner.safety().markCombatImmune(target.getUUID(), level.getGameTime());
                    }
                    driver.stop();
                    releaseMainhandLock(bot);
                    syncInventory(bot);
                    result = IntentResult.failed(intent, "TARGET_IMMUNE: " + lastTargetName
                            + " 连续" + consecutiveNoDamageHits + "次攻击未造成伤害(hp="
                            + Math.round(lvTarget.getHealth() * 10.0f) / 10.0f + ")");
                    return;
                }
            }
        }

        boolean isFlyingTarget = target instanceof net.minecraft.world.entity.FlyingMob;
        double reachSqr = isFlyingTarget ? 18.49 : MELEE_REACH_SQR;
        double distSqr = bot.distanceToSqr(target);
        double dist = Math.sqrt(distSqr);
        boolean hasLos = EntityTargetResolver.hasCombatLineOfSight(bot, target);
        boolean inMeleeReach = EntityTargetResolver.withinEntityReach(bot, target, reachSqr) && hasLos;
        boolean flyingOverhead = isFlyingTarget && target.getY() - bot.getY() > 3.0;

        // Ranged-first selection when beyond melee range or flying overhead with ammo/charge ready.
        int rangedSlot = -1;
        InventoryPolicy.RangedMode rangedMode = InventoryPolicy.RangedMode.NONE;
        boolean explicitWeapon = weaponId != null && !weaponId.isBlank();
        if (explicitWeapon) {
            int expSlot = resolveCombatWeaponSlot(bot);
            if (expSlot >= 0) {
                ItemStack expStack = bot.getInventory().getItem(expSlot);
                InventoryPolicy.RangedMode m = InventoryPolicy.classifyRangedWeapon(expStack, true);
                if (m != InventoryPolicy.RangedMode.NONE && hasLos && dist <= 24.0
                        && InventoryPolicy.hasRangedAmmoOrEnergy(bot, expStack)) {
                    rangedSlot = expSlot;
                    rangedMode = m;
                }
            }
        } else if ((dist >= 4.5 || flyingOverhead) && dist <= 22.0 && hasLos) {
            rangedSlot = InventoryPolicy.findBestRangedWeaponSlot(bot);
            if (rangedSlot >= 0) {
                rangedMode = InventoryPolicy.classifyRangedWeapon(bot.getInventory().getItem(rangedSlot), false);
            }
        }

        if (rangedSlot >= 0 && rangedMode != InventoryPolicy.RangedMode.NONE) {
            boolean holdDistance = dist <= 16.0;
            if (holdDistance) {
                if (walkingStarted) {
                    driver.stop();
                    walkingStarted = false;
                }
            } else {
                bot.setSprinting(true);
                if (!walkingStarted || (!driver.isPathing() && walkTicks >= nextMoveRetryTick)) {
                    walkingStarted = true;
                    nextMoveRetryTick = walkTicks + 12;
                    driver.followEntity(target, 1);
                }
            }
            if (bot.getInventory().selected != rangedSlot) {
                stopRangedCharging(bot);
                if (acquireAndSelectSlot(bot, rangedSlot, MAINHAND_ATTACK_OWNER)) {
                    combatWeaponSlot = bot.getInventory().selected;
                    savedMainhandSlot = bot.getInventory().selected;
                    rangedCooldownTicks = Math.max(rangedCooldownTicks, 1);
                }
            } else if (!driver.isMining()) {
                Vec3 aimPoint = target.getBoundingBox().getCenter().add(
                        0.0,
                        rangedMode == InventoryPolicy.RangedMode.CHARGE_RELEASE ? Math.min(1.5, dist * 0.05) : 0.0,
                        0.0);
                BodyLook.facePoint(bot, aimPoint);
                ItemStack heldRanged = bot.getMainHandItem();
                if (rangedMode == InventoryPolicy.RangedMode.INSTANT_USE) {
                    if (rangedCooldownTicks <= 0) {
                        if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
                        lastAttackTargetHp = (target instanceof LivingEntity lv) ? lv.getHealth() : -1.0f;
                        pendingDamageCheck = lastAttackTargetHp > 0.0f;
                        pendingDamageCheckTicks = 0;
                        lastAttackWasRanged = true;
                        bot.gameMode.useItem(bot, level, heldRanged, InteractionHand.MAIN_HAND);
                        bot.swing(InteractionHand.MAIN_HAND, true);
                        rangedCooldownTicks = 8;
                        attackSwings++;
                        combatPursuitStallTicks = 0;
                        combatTargetStallCount = 0;
                    }
                } else {
                    if (!rangedCharging && rangedCooldownTicks <= 0) {
                        if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
                        bot.startUsingItem(InteractionHand.MAIN_HAND);
                        rangedCharging = true;
                        rangedChargeTicks = 0;
                        rangedDesiredChargeTicks = (heldRanged.getItem() instanceof CrossbowItem)
                                ? CrossbowItem.getChargeDuration(heldRanged, bot) + 2 : 20;
                    } else if (rangedCharging && ++rangedChargeTicks >= rangedDesiredChargeTicks) {
                        lastAttackTargetHp = (target instanceof LivingEntity lv) ? lv.getHealth() : -1.0f;
                        pendingDamageCheck = lastAttackTargetHp > 0.0f;
                        pendingDamageCheckTicks = 0;
                        lastAttackWasRanged = true;
                        bot.releaseUsingItem();
                        rangedCharging = false;
                        rangedCooldownTicks = 6;
                        attackSwings++;
                        combatPursuitStallTicks = 0;
                        combatTargetStallCount = 0;
                    }
                }
            }
            if (!EntityTargetResolver.isCombatTargetAlive(target)) {
                stopRangedCharging(bot);
                lastTargetDeathPos = target.position();
                totalCombatHits += attackSwings;
                attackSwings = 0;
                tickCombatLootSweep(intent, bot, driver, level);
                return;
            }
            if (++walkTicks >= MAX_COMBAT_TICKS) {
                stopRangedCharging(bot);
                driver.stop();
                releaseMainhandLock(bot);
                syncInventory(bot);
                int hits = totalCombatHits + attackSwings;
                String hp = (target instanceof LivingEntity living)
                        ? " hp=" + (Math.round(living.getHealth() * 10.0f) / 10.0f) + "/" + Math.round(living.getMaxHealth())
                        : "";
                result = IntentResult.succeeded(intent, "ranged attacked " + lastTargetName
                        + (killedCount > 0 ? " (killed=" + killedCount + ")" : "")
                        + " (shots=" + hits + hp
                        + "; 已自动挂载=" + mountedEntityKey
                        + "; 本次拾取=" + summarizeCollectedCombatLoot(bot) + ")");
            }
            return;
        }
        stopRangedCharging(bot);
        if (shouldFaceCombatTarget(driver.isMining(), inMeleeReach, driver.isPathing(), flyingOverhead, distSqr, hasLos)) {
            if (target instanceof LivingEntity living) {
                BodyLook.faceEntity(bot, living);
            } else {
                BodyLook.smoothLook(bot, target.getBoundingBox().getCenter());
            }
        }

        if (flyingOverhead) {
            // Stand ground looking up with charged weapon waiting for the Phantom to dive into reach.
            if (walkingStarted) {
                driver.stop();
                walkingStarted = false;
            }
        } else if (!inMeleeReach || distSqr > 4.8) {
            bot.setSprinting(true);
            if (!driver.isMining()) {
                driver.allowWork(true, combatPlaceEnabled);
            }
            if (driver.isMining() || driver.isPillaring()) {
                combatPursuitStallTicks = 0;
                combatTargetStallCount = 0;
                lastCombatPursuitPos = bot.position();
            } else if (lastCombatPursuitPos == null || bot.position().distanceToSqr(lastCombatPursuitPos) >= 0.25) {
                combatPursuitStallTicks = 0;
                combatTargetStallCount = 0;
                lastCombatGoToPos = null;
                lastCombatPursuitPos = bot.position();
            } else if (++combatPursuitStallTicks >= 45) {
                combatPursuitStallTicks = 0;
                combatTargetStallCount++;
                if (combatTargetStallCount >= 2 && attackSwings == 0) {
                    unreachableCombatTargetIds.add(targetEntityId);
                    Entity alt = EntityTargetResolver.resolveTargetEntity(bot, level, entityQuery, unreachableCombatTargetIds);
                    if (alt != null && alt != bot && EntityTargetResolver.isCombatTargetAlive(alt)) {
                        targetEntityId = alt.getId();
                        lastTargetName = alt.getName().getString();
                        lastTargetDeathPos = alt.position();
                        combatTargetStallCount = 0;
                        lastCombatGoToPos = null;
                        walkingStarted = false;
                        driver.stopFollow();
                        driver.clearCustomGoal();
                        combatPlaceEnabled = level.dimension() == net.minecraft.world.level.Level.NETHER
                                || alt.getBlockY() > bot.getBlockY() + 1;
                        driver.allowWork(true, combatPlaceEnabled);
                        nextMoveRetryTick = walkTicks + 12;
                        walkingStarted = true;
                        bot.setSprinting(true);
                        driver.followEntity(alt, 1);
                        return;
                    }
                }
                combatPlaceEnabled = true;
                driver.allowWork(true, true);
                driver.stopFollow();
                BlockPos targetBlockPos = target.blockPosition();
                if (!driver.isPathing() || lastCombatGoToPos == null || lastCombatGoToPos.distSqr(targetBlockPos) > 4.0) {
                    lastCombatGoToPos = targetBlockPos;
                    driver.goToNear(targetBlockPos.getX(), targetBlockPos.getY(), targetBlockPos.getZ(), 2);
                }
                walkingStarted = true;
                nextMoveRetryTick = walkTicks + 35;
            }
            if (!walkingStarted || (!driver.isPathing() && walkTicks >= nextMoveRetryTick)) {
                walkingStarted = true;
                nextMoveRetryTick = walkTicks + 12;
                driver.followEntity(target, 1);
            }
        } else if (walkingStarted && distSqr <= 2.25) {
            driver.stop();
            walkingStarted = false;
        }

        boolean slotSwitchedForWeapon = false;
        if (inMeleeReach && !driver.isMining()) {
            int desiredWeaponSlot = resolveCombatWeaponSlot(bot);
            if (desiredWeaponSlot >= 0 && desiredWeaponSlot != bot.getInventory().selected) {
                if (acquireAndSelectSlot(bot, desiredWeaponSlot, MAINHAND_ATTACK_OWNER)) {
                    combatWeaponSlot = bot.getInventory().selected;
                    savedMainhandSlot = bot.getInventory().selected;
                    attackWarmupTicks = bot.tickCount;
                    slotSwitchedForWeapon = true;
                }
            }
        }

        boolean weaponAttributesReady = !(bot.getMainHandItem().getItem() instanceof TieredItem)
                || bot.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE) > 1.5;
        boolean targetVulnerable = !(target instanceof LivingEntity livingTarget) || livingTarget.invulnerableTime <= 10;
        float minCharge = isFlyingTarget ? 0.85f : 1.0f;
        if (inMeleeReach && !driver.isMining() && !slotSwitchedForWeapon && weaponAttributesReady && targetVulnerable
                && bot.tickCount > attackWarmupTicks && bot.getAttackStrengthScale(0.0f) >= minCharge) {
            if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
            float meleeHpBefore = (target instanceof LivingEntity lvMelee) ? lvMelee.getHealth() : -1.0f;
            bot.attack(target);
            bot.swing(InteractionHand.MAIN_HAND, true);
            attackSwings++;
            combatPursuitStallTicks = 0;
            combatTargetStallCount = 0;
            if (target instanceof LivingEntity lvAfter && meleeHpBefore > 0.0f) {
                lastAttackWasRanged = false;
                if (lvAfter.getHealth() < meleeHpBefore - 0.01f) {
                    lastAttackTargetHp = lvAfter.getHealth();
                    consecutiveNoDamageHits = 0;
                    pendingDamageCheck = false;
                } else {
                    consecutiveNoDamageHits++;
                    if (consecutiveNoDamageHits >= 3) {
                        if (owner.safety() != null) {
                            owner.safety().markCombatImmune(target.getUUID(), level.getGameTime());
                        }
                        driver.stop();
                        releaseMainhandLock(bot);
                        syncInventory(bot);
                        result = IntentResult.failed(intent, "TARGET_IMMUNE: " + lastTargetName
                                + " 连续3次近战未造成伤害(hp="
                                + Math.round(lvAfter.getHealth() * 10.0f) / 10.0f + ")");
                        return;
                    }
                }
            }
            if (!EntityTargetResolver.isCombatTargetAlive(target)) {
                lastTargetDeathPos = target.position();
                totalCombatHits += attackSwings;
                attackSwings = 0;
                tickCombatLootSweep(intent, bot, driver, level);
                return;
            }
        }

        if (++walkTicks >= MAX_COMBAT_TICKS) {
            driver.stop();
            releaseMainhandLock(bot);
            syncInventory(bot);
            int hits = totalCombatHits + attackSwings;
            if (hits > 0 || killedCount > 0) {
                String hp = (EntityTargetResolver.isCombatTargetAlive(target) && target instanceof LivingEntity living)
                        ? " hp=" + (Math.round(living.getHealth() * 10.0f) / 10.0f) + "/" + Math.round(living.getMaxHealth())
                        : "";
                result = IntentResult.succeeded(intent, "attacked " + lastTargetName
                        + (killedCount > 0 ? " (killed=" + killedCount + ")" : "")
                        + " (hits=" + hits + hp
                        + "; 已自动挂载=" + mountedEntityKey
                        + "; 本次拾取=" + summarizeCollectedCombatLoot(bot) + ")");
            } else {
                result = IntentResult.failed(intent, "OUT_OF_REACH entity " + lastTargetName
                        + " (dist=" + String.format(Locale.ROOT, "%.1f", Math.sqrt(distSqr))
                        + ", dy=" + (target.getBlockY() - bot.getBlockY())
                        + ", los=" + hasLos + ")");
            }
        }
    }

    private void tickCombatLootSweep(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        if (combatLootSweepTicks == 0) {
            killedCount++;
            driver.stopFollow();
        }
        Vec3 lootCenter = lastTargetDeathPos != null ? lastTargetDeathPos : bot.position();
        List<net.minecraft.world.entity.item.ItemEntity> nearbyDrops = level.getEntitiesOfClass(
                net.minecraft.world.entity.item.ItemEntity.class,
                bot.getBoundingBox().inflate(7.0),
                drop -> drop.isAlive() && !drop.getItem().isEmpty()
                        && (drop.position().distanceToSqr(lootCenter) <= 36.0
                                || drop.distanceToSqr(bot) <= 25.0)
                        && io.github.amcp.InventoryPolicy.shouldCollectDrop(bot, drop));
        for (net.minecraft.world.entity.item.ItemEntity drop : nearbyDrops) {
            if (drop.distanceToSqr(bot) <= 6.25) {
                drop.setNoPickUpDelay();
                drop.playerTouch(bot);
            }
        }
        List<net.minecraft.world.entity.item.ItemEntity> remainingDrops = new ArrayList<>();
        net.minecraft.world.entity.item.ItemEntity nearestDrop = null;
        double nearestDistSqr = Double.MAX_VALUE;
        for (net.minecraft.world.entity.item.ItemEntity drop : nearbyDrops) {
            if (drop.isAlive() && !drop.getItem().isEmpty()) {
                remainingDrops.add(drop);
                double d = drop.distanceToSqr(bot);
                if (d < nearestDistSqr) {
                    nearestDistSqr = d;
                    nearestDrop = drop;
                }
            }
        }
        if (nearestDrop != null && (combatLootSweepTicks == 0 || (!driver.isPathing() && combatLootSweepTicks % 8 == 0))) {
            BlockPos dropPos = nearestDrop.blockPosition();
            walkingStarted = true;
            bot.setSprinting(true);
            driver.goTo(dropPos.getX(), dropPos.getY(), dropPos.getZ(), 0);
        }
        combatLootSweepTicks++;
        if (combatLootSweepTicks >= COMBAT_LOOT_SWEEP_TICKS || (combatLootSweepTicks >= 4 && remainingDrops.isEmpty())) {
            if (killedCount < targetKillGoal) {
                Entity next = EntityTargetResolver.resolveTargetEntity(bot, level, entityQuery, unreachableCombatTargetIds);
                if (next != null && next != bot && EntityTargetResolver.isCombatTargetAlive(next)) {
                    targetEntityId = next.getId();
                    lastTargetName = next.getName().getString();
                    lastTargetDeathPos = next.position();
                    combatLootSweepTicks = 0;
                    combatPursuitStallTicks = 0;
                    combatTargetStallCount = 0;
                    lastCombatGoToPos = null;
                    walkTicks = 0;
                    walkingStarted = true;
                    nextMoveRetryTick = 12;
                    bot.setSprinting(true);
                    driver.followEntity(next, 1);
                    return;
                }
            }
            if (walkingStarted) {
                driver.stop();
                walkingStarted = false;
            }
            releaseMainhandLock(bot);
            syncInventory(bot);
            int remainingEntities = EntityTargetResolver.countRemainingMatchingEntities(
                    bot, level, mountedEntityKey, entityQuery);
            String targetLabel = (lastTargetName.isEmpty() ? "target" : lastTargetName)
                    + (killedCount > 1 ? " x" + killedCount : "");
            result = IntentResult.succeeded(intent, "defeated " + targetLabel
                    + " (hits=" + (totalCombatHits + attackSwings)
                    + (mountedEntityKey.isEmpty() ? "" : "; 已自动挂载=" + mountedEntityKey)
                    + "; 本次拾取=" + summarizeCollectedCombatLoot(bot)
                    + "; 64格内剩余同类=" + remainingEntities + ")");
        }
    }

    /** Parses an optional {@code *N} / {@code xN} kill-goal suffix from a combat target query (clamped 1..6). */
    public static int parseKillGoal(String rawQuery) {
        return CombatMath.parseKillGoal(rawQuery);
    }

    private void parseEntityQueryAndKillGoal() {
        targetKillGoal = parseKillGoal(entityQuery);
        if (entityQuery == null) return;
        String raw = entityQuery.strip();
        int starIdx = Math.max(raw.lastIndexOf('*'), raw.lastIndexOf('×'));
        if (starIdx < 0) {
            int lowerX = raw.toLowerCase(Locale.ROOT).lastIndexOf(" x");
            if (lowerX > 0) starIdx = lowerX + 1;
        }
        if (starIdx > 0 && starIdx < raw.length() - 1) {
            String numPart = raw.substring(starIdx + 1).strip();
            if (CombatMath.isSignedInt(numPart) && Integer.parseInt(numPart) >= 1) {
                entityQuery = raw.substring(0, starIdx).strip();
            }
        }
    }

    private void autoMountQueryIfSpecific(ServerPlayer bot, String rawQuery) {
        if (owner.highlightEngine() == null || rawQuery == null) return;
        String clean = rawQuery.strip().toLowerCase(Locale.ROOT);
        if (clean.startsWith("entity:")) clean = clean.substring("entity:".length()).strip();
        String alias = EntityTargetResolver.normalizeEntityAlias(clean);
        if (alias.isEmpty() || "auto".equals(alias) || "nearest".equals(alias)
                || "hostile".equals(alias) || "monster".equals(alias)
                || "animal".equals(alias) || "food".equals(alias) || "hunt".equals(alias)) {
            return;
        }
        mountedEntityKey = "entity:" + (alias.contains(":") ? alias : "minecraft:" + alias);
        owner.highlightEngine().watch(bot, List.of(mountedEntityKey), 64);
    }

    private static java.util.Map<String, Integer> snapshotInventoryCounts(ServerPlayer bot) {
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        if (bot == null) return counts;
        Inventory inv = bot.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) continue;
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            String id = "minecraft".equals(key.getNamespace()) ? key.getPath() : key.toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        return counts;
    }

    private String summarizeCollectedCombatLoot(ServerPlayer bot) {
        java.util.Map<String, Integer> after = snapshotInventoryCounts(bot);
        List<String> gained = new ArrayList<>();
        for (var entry : after.entrySet()) {
            int before = combatStartInventory.getOrDefault(entry.getKey(), 0);
            int diff = entry.getValue() - before;
            if (diff > 0) {
                gained.add(entry.getKey() + " +" + diff + "(现有" + entry.getValue() + ")");
            }
        }
        return gained.isEmpty() ? "无新掉落物" : String.join(", ", gained);
    }

    private void beginInteractEntity(Intent intent, ServerPlayer bot, PuppetDriver driver) {
        if (!(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        Entity target = EntityTargetResolver.resolveTargetEntity(bot, level, entityQuery);
        if (target == null) {
            result = IntentResult.failed(intent, "NO_TARGET_ENTITY:" + (entityQuery == null ? "" : entityQuery));
            return;
        }
        targetEntityId = target.getId();
        if (EntityTargetResolver.withinEntityReach(bot, target, ENTITY_INTERACT_REACH_SQR)) {
            result = performEntityInteract(intent, bot, target, level);
            return;
        }
        walkingStarted = true;
        nextMoveRetryTick = 20;
        driver.goTo(target.getBlockX(), target.getBlockY(), target.getBlockZ(), 2);
    }

    private void tickInteractEntity(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        if (entityInteractCollecting) {
            tickEntityInteractCollect(intent, bot, driver, level);
            return;
        }
        Entity target = level.getEntity(targetEntityId);
        if (target == null || !target.isAlive() || target == bot) {
            result = IntentResult.failed(intent, "TARGET_LOST");
            return;
        }
        if (EntityTargetResolver.withinEntityReach(bot, target, ENTITY_INTERACT_REACH_SQR)) {
            if (walkingStarted) {
                driver.stop();
                walkingStarted = false;
            }
            result = performEntityInteract(intent, bot, target, level);
            return;
        }
        if (++walkTicks >= MAX_WALK_TICKS) {
            driver.stop();
            result = IntentResult.failed(intent, "OUT_OF_REACH entity " + target.getName().getString());
            return;
        }
        if (walkTicks >= nextMoveRetryTick) {
            nextMoveRetryTick = walkTicks + 20;
            driver.goTo(target.getBlockX(), target.getBlockY(), target.getBlockZ(), 2);
        }
    }

    private IntentResult performEntityInteract(Intent intent, ServerPlayer bot, Entity target, ServerLevel level) {
        if (itemId != null && !itemId.isBlank()) {
            Item wanted = WorkSupport.resolveItem(itemId);
            if (wanted == null) {
                return IntentResult.failed(intent, "UNKNOWN_ITEM:" + itemId);
            }
            int slot = findItemSlot(bot.getInventory(), wanted);
            if (slot < 0) {
                return IntentResult.failed(intent, "MISSING_ITEM:" + itemId);
            }
            if (!acquireAndSelectSlot(bot, slot, MAINHAND_ENTITY_OWNER)) {
                BodyResourceLock lock = owner.resourceLock();
                return IntentResult.failed(intent, "MAINHAND_BUSY:"
                        + (lock != null ? lock.ownerOf(BodyResourceLock.Slot.MAINHAND) : "unknown"));
            }
        }
        Map<String, Integer> invBefore = snapshotInventoryCounts(bot);
        Set<UUID> dropsBefore = new HashSet<>();
        AABB lootBox = target.getBoundingBox().inflate(4.5);
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, lootBox, d -> d.isAlive())) {
            dropsBefore.add(drop.getUUID());
        }
        InteractionResult res;
        Map<String, Integer> invAfter;
        try {
            if (target instanceof LivingEntity living) {
                BodyLook.faceEntity(bot, living);
            } else {
                BodyLook.facePoint(bot, target.getBoundingBox().getCenter());
            }
            if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
            bot.swing(InteractionHand.MAIN_HAND, true);
            res = bot.interactOn(target, InteractionHand.MAIN_HAND);
            syncInventory(bot);
            invAfter = snapshotInventoryCounts(bot);
        } finally {
            releaseMainhandLock(bot);
        }
        if (bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu) {
            BodyResourceLock lock = owner.resourceLock();
            if (lock != null && !lock.tryAcquire(BodyResourceLock.Slot.MENU, MENU_OPEN_LOCK_OWNER, BodyResourceLock.PRIORITY_INTENT)) {
                AmcpContainer.close(bot);
                return IntentResult.failed(intent, "MENU_BUSY:" + lock.ownerOf(BodyResourceLock.Slot.MENU));
            }
            persistentMenuActive = true;
            persistentMenuPos = target.blockPosition().immutable();
            return IntentResult.succeeded(intent, "interacted entity " + target.getName().getString()
                    + " -> " + MenuInspectionSupport.formatMenuState(bot, bot.containerMenu, persistentMenuPos));
        }
        List<ItemEntity> newDrops = level.getEntitiesOfClass(ItemEntity.class, target.getBoundingBox().inflate(4.5),
                drop -> drop.isAlive() && !drop.getItem().isEmpty() && !dropsBefore.contains(drop.getUUID()));
        if (!newDrops.isEmpty()) {
            entityInteractCollecting = true;
            entityInteractCollectTicks = 0;
            entityInteractLootCenter = target.position();
            entityInteractTargetName = target.getName().getString();
            entityInteractResult = res;
            entityInteractInvBefore.clear();
            entityInteractInvBefore.putAll(invBefore);
            entityInteractDropIds.clear();
            for (ItemEntity drop : newDrops) {
                entityInteractDropIds.add(drop.getUUID());
            }
            return null;
        }
        String delta = formatInventoryDelta(invBefore, invAfter);
        if (!res.consumesAction() && delta.isEmpty()) {
            return IntentResult.failed(intent, "INTERACT_NO_EFFECT: "
                    + target.getName().getString() + " (result=" + res + ")");
        }
        return IntentResult.succeeded(intent, "interacted with " + target.getName().getString()
                + " (result=" + res + (delta.isEmpty() ? "" : ", delta=" + delta) + ")");
    }

    private void tickEntityInteractCollect(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        AABB searchBox = entityInteractLootCenter != null
                ? AABB.ofSize(entityInteractLootCenter, 12.0, 6.0, 12.0)
                : bot.getBoundingBox().inflate(6.0);
        List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class, searchBox,
                drop -> drop.isAlive() && !drop.getItem().isEmpty()
                        && entityInteractDropIds.contains(drop.getUUID())
                        && io.github.amcp.InventoryPolicy.shouldCollectDrop(bot, drop));
        for (ItemEntity drop : drops) {
            if (entityInteractCollectTicks >= 10 && !drop.hasPickUpDelay() && drop.distanceToSqr(bot) <= 6.25) {
                drop.playerTouch(bot);
            }
        }
        List<ItemEntity> remaining = new ArrayList<>();
        ItemEntity nearest = null;
        double nearestDistSqr = Double.MAX_VALUE;
        for (ItemEntity drop : drops) {
            if (drop.isAlive() && !drop.getItem().isEmpty()) {
                remaining.add(drop);
                double d = drop.distanceToSqr(bot);
                if (d < nearestDistSqr) {
                    nearestDistSqr = d;
                    nearest = drop;
                }
            }
        }
        if (remaining.isEmpty() || ++entityInteractCollectTicks >= ENTITY_INTERACT_COLLECT_TICKS) {
            if (walkingStarted) {
                driver.stop();
                walkingStarted = false;
            }
            syncInventory(bot);
            String finalDelta = formatInventoryDelta(entityInteractInvBefore, snapshotInventoryCounts(bot));
            entityInteractCollecting = false;
            result = IntentResult.succeeded(intent, "interacted with " + entityInteractTargetName
                    + " (result=" + entityInteractResult
                    + (finalDelta.isEmpty() ? "" : ", delta=" + finalDelta) + ")");
            return;
        }
        if (nearest != null && (entityInteractCollectTicks == 1 || !driver.isPathing() || entityInteractCollectTicks % 6 == 0)) {
            BlockPos dropPos = nearest.blockPosition();
            int targetY = Math.min(dropPos.getY(), bot.getBlockY());
            walkingStarted = true;
            driver.goTo(dropPos.getX(), targetY, dropPos.getZ(), 1);
        }
    }

    private static String formatInventoryDelta(Map<String, Integer> before, Map<String, Integer> after) {
        List<String> gained = new ArrayList<>();
        List<String> lost = new ArrayList<>();
        for (var entry : after.entrySet()) {
            int diff = entry.getValue() - before.getOrDefault(entry.getKey(), 0);
            if (diff > 0) gained.add(entry.getKey() + "+" + diff);
        }
        for (var entry : before.entrySet()) {
            int diff = after.getOrDefault(entry.getKey(), 0) - entry.getValue();
            if (diff < 0) lost.add(entry.getKey() + diff);
        }
        List<String> parts = new ArrayList<>(gained.size() + lost.size());
        parts.addAll(gained);
        parts.addAll(lost);
        return String.join(", ", parts);
    }

    /** Pure-JVM combat candidate score: penalizes tall vertical offsets and favors wounded, aggroed, visible targets. */
    public static double scoreCombatCandidate(double dist, double dyAbs, boolean wounded,
                                              boolean targetingBot, boolean hasLos) {
        return CombatMath.scoreCombatCandidate(dist, dyAbs, wounded, targetingBot, hasLos);
    }

    /**
     * Only override look direction for combat once in melee reach, idle, or clearly unoccluded close-up;
     * otherwise Baritone owns rotation so it can aim at and mine blocking walls.
     */
    public static boolean shouldFaceCombatTarget(boolean mining, boolean inMeleeReach, boolean pathing,
                                                 boolean flyingOverhead, double distSqr, boolean hasLos) {
        if (mining) return false;
        if (inMeleeReach || flyingOverhead || !pathing) return true;
        return distSqr <= 20.25 && hasLos;
    }

    private int resolveCombatWeaponSlot(ServerPlayer bot) {
        if (weaponId != null && !weaponId.isBlank()) {
            Item explicit = WorkSupport.resolveItem(weaponId);
            return explicit == null ? -1 : findItemSlot(bot.getInventory(), explicit);
        }
        int best = io.github.amcp.InventoryPolicy.findBestWeaponSlot(bot.getInventory());
        return best >= 0 ? best : combatWeaponSlot;
    }

    /** Squared Euclidean distance from point {@code (px,py,pz)} to the nearest surface point of an AABB. */
    public static double distanceToBoxSqr(double px, double py, double pz,
                                          double minX, double minY, double minZ,
                                          double maxX, double maxY, double maxZ) {
        return CombatMath.distanceToBoxSqr(px, py, pz, minX, minY, minZ, maxX, maxY, maxZ);
    }

    // ---- Generic Menu Interaction ----

    private void beginOpenMenu(Intent intent) {
        if (targetPos == null) {
            result = IntentResult.failed(intent, "NO_TARGET");
            return;
        }
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null && !lock.tryAcquire(BodyResourceLock.Slot.MENU, MENU_OPEN_LOCK_OWNER, BodyResourceLock.PRIORITY_INTENT)) {
            result = IntentResult.failed(intent, "MENU_BUSY:" + lock.ownerOf(BodyResourceLock.Slot.MENU));
        }
    }

    private Status tickOpenMenu(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        if (!level.isLoaded(targetPos)) {
            releaseOpenMenuLock();
            result = IntentResult.failed(intent, "UNLOADED at " + targetPos.toShortString());
            return Status.FINISHED;
        }
        double dist = bot.getEyePosition().distanceTo(Vec3.atCenterOf(targetPos));
        if (dist > CONTAINER_APPROACH_REACH) {
            if (!walkingStarted || (walkTicks >= nextMoveRetryTick && !driver.isPathing())) {
                walkingStarted = true;
                nextMoveRetryTick = walkTicks + 20;
                driver.goTo(targetPos.getX(), targetPos.getY(), targetPos.getZ(), 2);
            }
            if (++walkTicks < MAX_CONTAINER_WALK_TICKS) {
                return Status.RUNNING;
            }
            driver.stop();
            releaseOpenMenuLock();
            result = IntentResult.failed(intent, "OUT_OF_REACH at " + targetPos.toShortString());
            return Status.FINISHED;
        }
        if (walkingStarted) {
            driver.stop();
            walkingStarted = false;
        }
        BlockState state = level.getBlockState(targetPos);
        if (state.isAir()) {
            releaseOpenMenuLock();
            result = IntentResult.failed(intent, "TARGET_AIR at " + targetPos.toShortString());
            return Status.FINISHED;
        }
        Vec3 center = Vec3.atCenterOf(targetPos);
        BodyLook.smoothLook(bot, center);
        if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
        bot.swing(InteractionHand.MAIN_HAND, true);
        BlockHitResult hit = new BlockHitResult(center, Direction.UP, targetPos, false);
        bot.gameMode.useItemOn(bot, level, bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        if (bot.containerMenu == null || bot.containerMenu == bot.inventoryMenu) {
            releaseOpenMenuLock();
            result = IntentResult.failed(intent, "NO_MENU_OPENED at " + targetPos.toShortString()
                    + " (" + BuiltInRegistries.BLOCK.getKey(state.getBlock()) + ")");
            return Status.FINISHED;
        }
        persistentMenuActive = true;
        persistentMenuPos = targetPos.immutable();
        rememberOpenMenuContainerIfApplicable(bot, level, targetPos);
        result = IntentResult.succeeded(intent, MenuInspectionSupport.formatMenuState(bot, bot.containerMenu, persistentMenuPos));
        return Status.FINISHED;
    }

    private void rememberOpenMenuContainerIfApplicable(ServerPlayer bot, ServerLevel level, BlockPos pos) {
        if (pos == null || level == null || !AmcpContainer.isAnyContainer(level, pos)) {
            return;
        }
        java.util.Map<String, Integer> memSummary = AmcpContainer.isLootrContainer(level, pos)
                ? AmcpContainer.summarizeOpenMenuSlots(bot)
                : AmcpContainer.peekContents(level, pos);
        owner.rememberContainer(level.dimension().location().toString(), pos, memSummary);
    }

    private IntentResult executeClickMenuSlot(Intent intent, ServerPlayer bot) {
        AbstractContainerMenu menu = bot.containerMenu;
        if (menu == null || menu == bot.inventoryMenu) {
            closePersistentMenu(bot);
            return IntentResult.failed(intent, "NO_OPEN_MENU");
        }
        if (!menu.stillValid(bot)) {
            closePersistentMenu(bot);
            return IntentResult.failed(intent, "MENU_NO_LONGER_VALID");
        }
        ClickType clickType = MenuInspectionSupport.parseClickType(clickTypeName);
        if (clickType == null) {
            return IntentResult.failed(intent, "INVALID_CLICK_TYPE:" + clickTypeName);
        }
        if (clickSlot != AbstractContainerMenu.SLOT_CLICKED_OUTSIDE && !menu.isValidSlotIndex(clickSlot)) {
            return IntentResult.failed(intent, "INVALID_SLOT:" + clickSlot + " (0.." + (menu.slots.size() - 1) + ")");
        }
        menu.clicked(clickSlot, clickButton, clickType, bot);
        menu.broadcastChanges();
        syncInventory(bot);
        if (persistentMenuPos != null && bot.level() instanceof ServerLevel sl) {
            rememberOpenMenuContainerIfApplicable(bot, sl, persistentMenuPos);
        }
        if (bot.containerMenu == null || bot.containerMenu == bot.inventoryMenu) {
            closePersistentMenu(bot);
            return IntentResult.succeeded(intent, "clicked slot " + clickSlot + " (" + clickType + ") -> menu closed");
        }
        return IntentResult.succeeded(intent, "clicked slot " + clickSlot + " (" + clickType + ") -> "
                + MenuInspectionSupport.formatMenuState(bot, bot.containerMenu, persistentMenuPos));
    }

    private IntentResult executeClickMenuButton(Intent intent, ServerPlayer bot) {
        AbstractContainerMenu menu = bot.containerMenu;
        if (menu == null || menu == bot.inventoryMenu) {
            closePersistentMenu(bot);
            return IntentResult.failed(intent, "NO_OPEN_MENU");
        }
        if (!menu.stillValid(bot)) {
            closePersistentMenu(bot);
            return IntentResult.failed(intent, "MENU_NO_LONGER_VALID");
        }
        boolean handled = menu.clickMenuButton(bot, clickButton);
        menu.broadcastChanges();
        syncInventory(bot);
        if (persistentMenuPos != null && bot.level() instanceof ServerLevel sl) {
            rememberOpenMenuContainerIfApplicable(bot, sl, persistentMenuPos);
        }
        if (bot.containerMenu == null || bot.containerMenu == bot.inventoryMenu) {
            closePersistentMenu(bot);
            return IntentResult.succeeded(intent, "clicked menu button " + clickButton + " (handled=" + handled + ") -> menu closed");
        }
        return IntentResult.succeeded(intent, "clicked menu button " + clickButton + " (handled=" + handled + ") -> "
                + MenuInspectionSupport.formatMenuState(bot, bot.containerMenu, persistentMenuPos));
    }

    private void beginUseItem(Intent intent, ServerPlayer bot) {
        useItemApproachRetries = 0;
        String rawItem = itemId == null ? "" : itemId.strip();
        if (targetPos == null && !rawItem.isEmpty()) {
            Inventory inv = bot.getInventory();
            Item wanted = WorkSupport.resolveItem(rawItem);
            boolean carriedInInv = wanted != null
                    && (bot.getOffhandItem().getItem() == wanted || findItemSlot(inv, wanted) >= 0);
            boolean explicitBag = wanted != null && io.github.amcp.ModpackPlayerBridge.isBackpackItem(wanted);
            if (!carriedInInv || explicitBag) {
                BodyResourceLock lock = owner.resourceLock();
                if (lock == null || lock.tryAcquire(BodyResourceLock.Slot.MENU, MENU_OPEN_LOCK_OWNER, BodyResourceLock.PRIORITY_INTENT)) {
                    if (io.github.amcp.ModpackPlayerBridge.tryOpenPortableMenu(bot, rawItem)) {
                        persistentMenuActive = true;
                        persistentMenuPos = null;
                        result = IntentResult.succeeded(intent, "opened portable menu -> "
                                + MenuInspectionSupport.formatMenuState(bot, bot.containerMenu, null));
                        return;
                    }
                    releaseOpenMenuLock();
                }
            }
        }
        if (!rawItem.isEmpty()) {
            Item wanted = WorkSupport.resolveItem(rawItem);
            if (wanted == null) {
                result = IntentResult.failed(intent, "UNKNOWN_ITEM:" + rawItem);
                return;
            }
            boolean inOffhand = bot.getOffhandItem().getItem() == wanted;
            int slot = findItemSlot(bot.getInventory(), wanted);
            if (!inOffhand && slot < 0) {
                result = IntentResult.failed(intent, "MISSING_ITEM:" + rawItem);
                return;
            }
        }
    }

    private Status tickUseItem(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        if (targetPos != null) {
            if (!level.isLoaded(targetPos)) {
                result = IntentResult.failed(intent, "UNLOADED at " + targetPos.toShortString());
                return Status.FINISHED;
            }
            double dist = bot.getEyePosition().distanceTo(Vec3.atCenterOf(targetPos));
            boolean fluidScoop = isFluidScoopTarget(level, bot, targetPos);
            Vec3 fluidAim = fluidScoop ? findFluidScoopAimPoint(level, bot, targetPos) : null;
            if (dist > INTERACT_REACH || (fluidScoop && fluidAim == null)) {
                boolean pathSearching = driver.baritone() != null
                        && driver.baritone().getPathingBehavior().getInProgress().isPresent();
                if (!walkingStarted || (walkTicks >= nextMoveRetryTick && !driver.isPathing() && !pathSearching)) {
                    walkingStarted = true;
                    nextMoveRetryTick = walkTicks + 25;
                    boolean isFluidTarget = !level.getFluidState(targetPos).isEmpty();
                    int attempt = useItemApproachRetries++;
                    if (attempt == 0 && !isFluidTarget) {
                        driver.goTo(targetPos.getX(), targetPos.getY(), targetPos.getZ(), 2);
                    } else if (attempt <= 1) {
                        driver.goTo(targetPos.getX(), targetPos.getY(), targetPos.getZ(), 3);
                    } else {
                        driver.goToNear(targetPos.getX(), targetPos.getY(), targetPos.getZ(), 3);
                    }
                }
                if (++walkTicks < MAX_WALK_TICKS) {
                    return Status.RUNNING;
                }
                driver.stop();
                result = IntentResult.failed(intent, "OUT_OF_REACH at " + targetPos.toShortString());
                return Status.FINISHED;
            }
            if (walkingStarted) {
                driver.stop();
                walkingStarted = false;
            }
        }

        boolean offhand = "offhand".equalsIgnoreCase(handMode) || "off".equalsIgnoreCase(handMode);
        InteractionHand useHand = offhand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        String rawItem = itemId == null ? "" : itemId.strip();
        if (!rawItem.isEmpty()) {
            Item wanted = WorkSupport.resolveItem(rawItem);
            if (wanted == null) {
                result = IntentResult.failed(intent, "UNKNOWN_ITEM:" + rawItem);
                return Status.FINISHED;
            }
            Inventory inv = bot.getInventory();
            if (offhand) {
                if (bot.getOffhandItem().getItem() != wanted) {
                    int idx = findItemSlot(inv, wanted);
                    if (idx < 0) {
                        result = IntentResult.failed(intent, "MISSING_ITEM:" + rawItem);
                        return Status.FINISHED;
                    }
                    ItemStack prev = bot.getOffhandItem().copy();
                    ItemStack moved = inv.removeItem(idx, inv.getItem(idx).getCount());
                    bot.setItemSlot(EquipmentSlot.OFFHAND, moved);
                    if (!prev.isEmpty()) inv.add(prev);
                    syncInventory(bot);
                }
            } else {
                int idx = findItemSlot(inv, wanted);
                if (idx < 0) {
                    result = IntentResult.failed(intent, "MISSING_ITEM:" + rawItem);
                    return Status.FINISHED;
                }
                if (!acquireAndSelectSlot(bot, idx, MAINHAND_USE_OWNER)) {
                    BodyResourceLock lock = owner.resourceLock();
                    result = IntentResult.failed(intent, "MAINHAND_BUSY:"
                            + (lock != null ? lock.ownerOf(BodyResourceLock.Slot.MAINHAND) : "unknown"));
                    return Status.FINISHED;
                }
            }
        }

        BodyResourceLock lock = owner.resourceLock();
        boolean acquiredSneak = false;
        boolean prevSneak = bot.isShiftKeyDown();
        if (sneakOnUse && (lock == null || lock.tryAcquire(BodyResourceLock.Slot.SNEAK, SNEAK_USE_OWNER, BodyResourceLock.PRIORITY_INTENT))) {
            acquiredSneak = true;
            bot.setShiftKeyDown(true);
        }

        BlockPos aimPos = targetPos;
        Map<String, Integer> invBefore = snapshotInventoryCounts(bot);
        Map<String, Integer> invAfter = invBefore;
        Set<UUID> dropsBefore = aimPos != null ? MenuInspectionSupport.snapshotNearbyDropIds(level, aimPos, 3.0) : Set.of();
        List<String> newDrops = List.of();
        BlockState blockBefore = null;
        BlockState blockAfter = null;
        ItemStack afterHeld = ItemStack.EMPTY;
        InteractionResult actionResult = InteractionResult.PASS;
        String usedName = "empty_hand";
        String fluidError = null;
        try {
            ItemStack held = bot.getItemInHand(useHand);
            usedName = held.isEmpty() ? "empty_hand" : BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
            if (aimPos != null && !held.isEmpty() && (held.is(Items.BUCKET) || held.is(Items.GLASS_BOTTLE))) {
                FluidState fs = level.getFluidState(aimPos);
                if (!fs.isEmpty() && !fs.isSource()) {
                    BlockPos source = findNearbyFluidSource(level, bot, aimPos, held.is(Items.GLASS_BOTTLE), fs);
                    if (source != null) {
                        aimPos = source;
                    } else {
                        fluidError = "FLOWING_FLUID_NOT_SOURCE: " + aimPos.toShortString()
                                + " 是流动流体而非静止源头，空桶只能舀静止水源/岩浆源";
                    }
                }
            }
            if (fluidError == null) {
                blockBefore = aimPos == null ? null : level.getBlockState(aimPos);
                bot.swing(useHand, true);
                if (aimPos != null) {
                    Vec3 aimVec = Vec3.atCenterOf(aimPos);
                    if (!held.isEmpty() && (held.is(Items.BUCKET) || held.is(Items.GLASS_BOTTLE))) {
                        Vec3 bestFluidAim = findFluidScoopAimPoint(level, bot, aimPos);
                        if (bestFluidAim != null) {
                            aimVec = bestFluidAim;
                        }
                    }
                    BodyLook.facePoint(bot, aimVec);
                    BlockHitResult hit = new BlockHitResult(aimVec, Direction.UP, aimPos, false);
                    actionResult = bot.gameMode.useItemOn(bot, level, held, useHand, hit);
                    if (!actionResult.consumesAction()) {
                        ItemStack heldNow = bot.getItemInHand(useHand);
                        if (!heldNow.isEmpty()) {
                            BodyLook.facePoint(bot, aimVec);
                            InteractionResult itemResult = bot.gameMode.useItem(bot, level, heldNow, useHand);
                            if (itemResult.consumesAction() || actionResult == InteractionResult.PASS) {
                                actionResult = itemResult;
                            }
                        }
                    }
                } else {
                    actionResult = bot.gameMode.useItem(bot, level, held, useHand);
                }
                syncInventory(bot);
                afterHeld = bot.getItemInHand(useHand).copy();
                invAfter = snapshotInventoryCounts(bot);
                blockAfter = aimPos == null ? null : level.getBlockState(aimPos);
                if (aimPos != null) {
                    newDrops = MenuInspectionSupport.collectNewNearbyDrops(level, aimPos, 3.0, dropsBefore);
                }
            }
        } finally {
            if (acquiredSneak) {
                bot.setShiftKeyDown(prevSneak);
                if (lock != null) lock.release(BodyResourceLock.Slot.SNEAK, SNEAK_USE_OWNER);
            }
            releaseMainhandLock(bot);
            syncInventory(bot);
        }

        if (fluidError != null) {
            result = IntentResult.failed(intent, fluidError);
            return Status.FINISHED;
        }
        if (bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu) {
            if (lock == null || lock.tryAcquire(BodyResourceLock.Slot.MENU, MENU_OPEN_LOCK_OWNER, BodyResourceLock.PRIORITY_INTENT)) {
                persistentMenuActive = true;
                persistentMenuPos = aimPos == null ? null : aimPos.immutable();
                result = IntentResult.succeeded(intent, "used " + usedName + " -> "
                        + MenuInspectionSupport.formatMenuState(bot, bot.containerMenu, persistentMenuPos));
                return Status.FINISHED;
            }
            AmcpContainer.close(bot);
        }
        String invDelta = formatInventoryDelta(invBefore, invAfter);
        boolean blockChanged = aimPos != null && blockBefore != null && blockAfter != null && !blockAfter.equals(blockBefore);
        if (!actionResult.consumesAction() && invDelta.isEmpty() && !blockChanged && newDrops.isEmpty()) {
            result = IntentResult.failed(intent, "USE_ITEM_NO_EFFECT: " + usedName
                    + (aimPos != null ? " on " + aimPos.toShortString() : "")
                    + " (result=" + actionResult + ")");
            return Status.FINISHED;
        }
        String afterLabel = afterHeld.isEmpty() ? "empty"
                : BuiltInRegistries.ITEM.getKey(afterHeld.getItem()) + "*" + afterHeld.getCount();
        String blockSuffix = blockChanged ? ", block=" + MenuInspectionSupport.formatBlockStateDiff(blockBefore, blockAfter) : "";
        String dropsSuffix = newDrops.isEmpty() ? "" : ", newDrops=" + newDrops;
        result = IntentResult.succeeded(intent, "used " + usedName + " (result=" + actionResult
                + ", handAfter=" + afterLabel + (invDelta.isEmpty() ? "" : ", delta=" + invDelta)
                + blockSuffix + dropsSuffix + ")");
        return Status.FINISHED;
    }

    private static BlockPos findNearbyFluidSource(ServerLevel level, ServerPlayer bot, BlockPos origin,
                                                  boolean waterOnly, FluidState reference) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        Vec3 eye = bot.getEyePosition();
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos cand = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(cand)) continue;
                    FluidState candFs = level.getFluidState(cand);
                    if (!candFs.isSource()) continue;
                    boolean sameFluid = waterOnly ? candFs.is(Fluids.WATER) : candFs.is(reference.getType());
                    if (!sameFluid) continue;
                    if (eye.distanceTo(Vec3.atCenterOf(cand)) > INTERACT_REACH) continue;
                    double d = cand.distSqr(origin);
                    if (d < bestDist) {
                        bestDist = d;
                        best = cand.immutable();
                    }
                }
            }
        }
        return best;
    }

    /** Classifies the semantic role of a single non-player container GUI slot safely without mutating state. */
    public static String classifyContainerSlotRole(Slot slot) {
        return MenuInspectionSupport.classifyContainerSlotRole(slot);
    }

    /** Compresses contiguous non-player slot roles into compact ranges (e.g. {@code 0:OUTPUT, 1-9:CRAFT}). */
    public static String summarizeContainerSlotRoles(AbstractContainerMenu menu, ServerPlayer bot) {
        return MenuInspectionSupport.summarizeContainerSlotRoles(menu, bot);
    }

    private void releaseOpenMenuLock() {
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null) {
            lock.release(BodyResourceLock.Slot.MENU, MENU_OPEN_LOCK_OWNER);
        }
    }

    // ---- Shared Mainhand Lock Helpers ----

    private boolean acquireAndSelectSlot(ServerPlayer bot, int invSlot, String ownerTag) {
        if (bot == null || invSlot < 0 || invSlot >= 36) return false;
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null && "safety.combat".equals(lock.ownerOf(BodyResourceLock.Slot.MAINHAND))
                && owner.safety() != null) {
            owner.safety().yieldMainhandForIntent(bot);
        }
        if (lock != null && !lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, ownerTag, BodyResourceLock.PRIORITY_INTENT)) {
            return false;
        }
        activeMainhandOwner = ownerTag;
        Inventory inv = bot.getInventory();
        if (savedMainhandSlot < 0) {
            savedMainhandSlot = inv.selected;
        }
        if (invSlot < 9) {
            inv.selected = invSlot;
        } else {
            int dest = findSafeHotbarSlot(inv);
            ItemStack prev = inv.getItem(dest);
            inv.setItem(dest, inv.getItem(invSlot));
            inv.setItem(invSlot, prev);
            inv.selected = dest;
        }
        syncInventory(bot);
        return true;
    }

    private void stopRangedCharging(ServerPlayer bot) {
        if (rangedCharging && bot != null && bot.isUsingItem()) {
            bot.stopUsingItem();
        }
        rangedCharging = false;
        rangedChargeTicks = 0;
    }

    private void releaseMainhandLock(ServerPlayer bot) {
        stopRangedCharging(bot);
        BodyResourceLock lock = owner.resourceLock();
        if (bot != null && savedMainhandSlot >= 0 && savedMainhandSlot < 9) {
            if (lock == null || activeMainhandOwner == null
                    || lock.isHeldBy(BodyResourceLock.Slot.MAINHAND, activeMainhandOwner)) {
                bot.getInventory().selected = savedMainhandSlot;
                syncInventory(bot);
            }
        }
        savedMainhandSlot = -1;
        if (lock != null && activeMainhandOwner != null) {
            lock.release(BodyResourceLock.Slot.MAINHAND, activeMainhandOwner);
        }
        activeMainhandOwner = null;
    }

    private static int findSafeHotbarSlot(Inventory inv) {
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).isEmpty()) return i;
        }
        for (int i = 0; i < 9; i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem() != Items.WATER_BUCKET
                    && !ModpackRegistryAdapter.isEdibleFood(s)
                    && !ModpackRegistryAdapter.isToolOrWeapon(s)) {
                return i;
            }
        }
        return inv.selected;
    }

    // ---- Container Operations ----

    private static boolean isContainerOp(String op) {
        return "read_container".equals(op) || "take_container".equals(op) || "store_container".equals(op);
    }

    private static Set<String> parseProtectedItems(Intent intent) {
        Object raw = intent == null ? null : intent.args().get("protectedItems");
        if (!(raw instanceof Collection<?> col) || col.isEmpty()) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        for (Object item : col) {
            if (item != null) out.add(String.valueOf(item));
        }
        return Set.copyOf(out);
    }

    private void beginContainerOp(Intent intent, ServerPlayer bot) {
        if (targetPos == null) {
            result = IntentResult.failed(intent, "NO_TARGET");
            return;
        }
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null && !lock.tryAcquire(BodyResourceLock.Slot.MENU, MENU_LOCK_OWNER, BodyResourceLock.PRIORITY_INTENT)) {
            result = IntentResult.failed(intent, "MENU_BUSY:" + lock.ownerOf(BodyResourceLock.Slot.MENU));
        }
    }

    private Status tickContainerOp(Intent intent, ServerPlayer bot, PuppetDriver driver, ServerLevel level) {
        if (holdingMenuOpen) {
            containerHoldTicks--;
            boolean menuGone = bot.isRemoved() || !bot.isAlive()
                    || bot.containerMenu == null || bot.containerMenu == bot.inventoryMenu;
            boolean tooFar = bot.getEyePosition().distanceToSqr(Vec3.atCenterOf(targetPos)) > 25.0;
            if (containerHoldTicks <= 0 || menuGone || tooFar) {
                IntentResult done = pendingContainerResult != null
                        ? pendingContainerResult : IntentResult.succeeded(intent, "ok");
                closeContainerMenu(bot);
                result = done;
                return Status.FINISHED;
            }
            BodyLook.smoothLook(bot, Vec3.atCenterOf(targetPos));
            return Status.RUNNING;
        }

        if (!level.isLoaded(targetPos)) {
            closeContainerMenu(bot);
            result = IntentResult.failed(intent, "那个位置还没有加载");
            return Status.FINISHED;
        }

        double dist = bot.getEyePosition().distanceTo(Vec3.atCenterOf(targetPos));
        if (dist > CONTAINER_APPROACH_REACH || !AmcpContainer.canReach(bot, targetPos)) {
            if (!walkingStarted || (walkTicks >= nextMoveRetryTick && !driver.isPathing())) {
                walkingStarted = true;
                nextMoveRetryTick = walkTicks + 20;
                driver.goTo(targetPos.getX(), targetPos.getY(), targetPos.getZ(), 2);
            }
            if (++walkTicks < MAX_CONTAINER_WALK_TICKS) {
                return Status.RUNNING;
            }
        }
        if (walkingStarted) {
            driver.stop();
            walkingStarted = false;
        }

        AmcpContainer.close(bot);
        if ("read_container".equals(op)) {
            AmcpContainer.ReadOutcome outcome = AmcpContainer.readContainerReport(bot, targetPos, true);
            return finishOrHoldContainer(intent, bot, outcome.ok(), outcome.dimension(), outcome.contents(), outcome.message());
        }
        boolean store = "store_container".equals(op);
        AmcpContainer.TransferOutcome outcome = store
                ? AmcpContainer.storeInto(bot, targetPos, itemId, count, true, protectedItems)
                : AmcpContainer.withdrawFrom(bot, targetPos, itemId, count, true);
        return finishOrHoldContainer(intent, bot, outcome.ok(), outcome.dimension(), outcome.remaining(), outcome.message());
    }

    private Status finishOrHoldContainer(Intent intent, ServerPlayer bot, boolean ok,
                                         String dimension, java.util.Map<String, Integer> memorySummary,
                                         String message) {
        if (ok) {
            owner.rememberContainer(dimension, targetPos, memorySummary);
            if (bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu) {
                holdingMenuOpen = true;
                containerHoldTicks = CONTAINER_LID_HOLD_TICKS;
                pendingContainerResult = IntentResult.succeeded(intent, message);
                BodyLook.smoothLook(bot, Vec3.atCenterOf(targetPos));
                return Status.RUNNING;
            }
        }
        closeContainerMenu(bot);
        result = ok ? IntentResult.succeeded(intent, message) : IntentResult.failed(intent, message);
        return Status.FINISHED;
    }

    private void closeContainerMenu(ServerPlayer bot) {
        if (bot != null && bot.containerMenu != null && bot.containerMenu != bot.inventoryMenu) {
            AmcpContainer.close(bot);
        }
        holdingMenuOpen = false;
        containerHoldTicks = 0;
        pendingContainerResult = null;
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null) {
            lock.release(BodyResourceLock.Slot.MENU, MENU_LOCK_OWNER);
        }
    }

    private boolean isFluidScoopTarget(ServerLevel level, ServerPlayer bot, BlockPos pos) {
        if (level == null || bot == null || pos == null || level.getFluidState(pos).isEmpty()) {
            return false;
        }
        String raw = itemId == null ? "" : itemId.strip();
        if (!raw.isEmpty()) {
            Item wanted = WorkSupport.resolveItem(raw);
            return wanted == Items.BUCKET || wanted == Items.GLASS_BOTTLE;
        }
        ItemStack held = ("offhand".equalsIgnoreCase(handMode) || "off".equalsIgnoreCase(handMode))
                ? bot.getOffhandItem()
                : bot.getMainHandItem();
        return held.is(Items.BUCKET) || held.is(Items.GLASS_BOTTLE);
    }

    private static Vec3 findFluidScoopAimPoint(ServerLevel level, ServerPlayer bot, BlockPos fluidPos) {
        if (level == null || bot == null || fluidPos == null) {
            return null;
        }
        Vec3 eye = bot.getEyePosition();
        double x = fluidPos.getX();
        double y = fluidPos.getY();
        double z = fluidPos.getZ();
        Vec3[] candidates = new Vec3[]{
                new Vec3(x + 0.50, y + 0.85, z + 0.50),
                new Vec3(x + 0.50, y + 0.50, z + 0.50),
                new Vec3(x + 0.25, y + 0.85, z + 0.50),
                new Vec3(x + 0.75, y + 0.85, z + 0.50),
                new Vec3(x + 0.50, y + 0.85, z + 0.25),
                new Vec3(x + 0.50, y + 0.85, z + 0.75)
        };
        for (Vec3 pt : candidates) {
            if (eye.distanceTo(pt) > INTERACT_REACH) {
                continue;
            }
            BlockHitResult hit = level.clip(new ClipContext(
                    eye, pt, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, bot));
            if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(fluidPos)) {
                return pt;
            }
        }
        return null;
    }

    @Override
    public IntentResult evaluate(Intent intent) {
        if (result != null) return result;
        return IntentResult.unknown(intent, "no result");
    }

    private void reset() {
        current = null;
        op = "";
        itemId = null;
        slotMode = null;
        handMode = null;
        sneakOnUse = false;
        count = 1;
        protectedItems = Set.of();
        targetPos = null;
        bedFootPos = null;
        speakerName = null;
        entityQuery = null;
        weaponId = null;
        targetEntityId = -1;
        attackWarmupTicks = 0;
        attackSwings = 0;
        totalCombatHits = 0;
        combatLootSweepTicks = 0;
        targetKillGoal = 1;
        killedCount = 0;
        mountedEntityKey = "";
        combatStartInventory.clear();
        lastTargetDeathPos = null;
        lastTargetName = "";
        combatWeaponSlot = -1;
        lastCombatPursuitPos = null;
        combatPursuitStallTicks = 0;
        combatTargetStallCount = 0;
        lastCombatGoToPos = null;
        unreachableCombatTargetIds.clear();
        combatPlaceEnabled = false;
        rangedCharging = false;
        rangedChargeTicks = 0;
        rangedDesiredChargeTicks = 0;
        rangedCooldownTicks = 0;
        consecutiveNoDamageHits = 0;
        lastAttackTargetHp = -1.0f;
        pendingDamageCheck = false;
        pendingDamageCheckTicks = 0;
        lastAttackWasRanged = false;
        clickSlot = 0;
        clickButton = 0;
        clickTypeName = null;
        walkTicks = 0;
        nextMoveRetryTick = 0;
        useItemApproachRetries = 0;
        walkingStarted = false;
        holdingMenuOpen = false;
        containerHoldTicks = 0;
        pendingContainerResult = null;
        eatingActive = false;
        eatTicks = 0;
        eatingItemName = "";
        savedMainhandSlot = -1;
        activeMainhandOwner = null;
        entityInteractCollecting = false;
        entityInteractCollectTicks = 0;
        entityInteractLootCenter = null;
        entityInteractTargetName = "";
        entityInteractResult = InteractionResult.PASS;
        entityInteractInvBefore.clear();
        entityInteractDropIds.clear();
        result = null;
    }
}
