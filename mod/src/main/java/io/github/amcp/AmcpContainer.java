package io.github.amcp;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import net.neoforged.neoforge.items.wrapper.SidedInvWrapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 容器层：机器人眼里没有"第几格"，只有"这个东西有多少"。
 *
 * 这是和 Baritone/AltoClef 最大的差别——那类实现会把槽位暴露出去，
 * 而模型不需要知道物品栏第 12 格是铁锭。它只需要"我有 5 个铁锭"和
 * "那个箱子里有面包"。
 *
 * 解析顺序:
 *   先按距离与多点视线检测校验可达性，再通过真实 useItemOn 打开菜单并优先从打开的菜单读取
 *   (兼容原版箱子/木桶及 Lootr 等按玩家独立生成战利品的容器)，最后兜底 NeoForge Capabilities.ItemHandler.BLOCK。
 */
public final class AmcpContainer {

    private AmcpContainer() {
    }

    // ------------------------------------------------------------ 查询

    /** 机器人背包的聚合清单：物品 id → 数量。 */
    public static Map<String, Integer> inventorySummary(ServerPlayer player) {
        Map<String, Integer> out = new TreeMap<>();
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            add(out, inv.getItem(i));
        }
        return out;
    }

    /** Semantic slot role for sided/functional machines (WorldlyContainer / NeoForge IItemHandler). */
    public enum SlotRole { ALL, INPUT, FUEL, OUTPUT }

    private record ParsedQuery(SlotRole role, String cleanQuery) {}

    /** Structured result of one server-thread container read attempt. */
    public record ReadOutcome(boolean ok, String dimension,
                              Map<String, Integer> contents, String message) {
    }

    /** Structured result of one server-thread container withdraw/store attempt. */
    public record TransferOutcome(boolean ok, String dimension,
                                  Map<String, Integer> moved,
                                  Map<String, Integer> remaining, String message) {
    }

    /** 某个方块的容器里有什么。必须先够得着且看得见，再真的打开读、关掉（§11.9）。 */
    public static Map<String, Integer> containerSummary(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null || !canReach(player, pos)) {
            return null;
        }
        return readReachableSummary(player, pos, false);
    }

    /**
     * Diagnostic container read for the mind's readContainer tool: explains why
     * a container could not be opened (too far, blocked by a wall, or not a
     * container) instead of returning a bare null.
     */
    public static ReadOutcome readContainerReport(ServerPlayer player, BlockPos pos) {
        return readContainerReport(player, pos, false);
    }

    /**
     * Same as {@link #readContainerReport(ServerPlayer, BlockPos)}, optionally leaving
     * the container menu open so clients see the chest/barrel open animation before closing.
     */
    public static ReadOutcome readContainerReport(ServerPlayer player, BlockPos pos, boolean keepOpen) {
        String dim = player != null && player.level() != null
                ? player.level().dimension().location().toString() : "";
        String precheck = checkContainerReachAndLos(player, pos, false);
        if (precheck != null) {
            return new ReadOutcome(false, dim, null, precheck);
        }
        ContainerSnapshot snap = readReachableSnapshot(player, pos, keepOpen);
        if (snap == null) {
            return new ReadOutcome(false, dim, null,
                    "(" + pos.toShortString() + ") 不是可打开的容器");
        }
        Map<String, Integer> summary = snap.summary();
        String machineInfo = player.level() instanceof ServerLevel sl && isMachineContainer(sl, pos)
                ? formatMachineBreakdown(sl, pos) : "";
        if (summary.isEmpty()) {
            return new ReadOutcome(true, dim, summary,
                    "容器(" + pos.toShortString() + ")是空的（0 件物品）" + machineInfo);
        }
        String valueNotes = ModpackSalienceEngine.annotateContainerStacks(player, snap.stacks());
        return new ReadOutcome(true, dim, summary,
                "容器(" + pos.toShortString() + ")里有: " + render(summary) + machineInfo + valueNotes);
    }

    private record ContainerSnapshot(Map<String, Integer> summary, List<ItemStack> stacks) {
    }

    private static Map<String, Integer> readReachableSummary(ServerPlayer player, BlockPos pos, boolean keepOpen) {
        ContainerSnapshot snap = readReachableSnapshot(player, pos, keepOpen);
        return snap == null ? null : snap.summary();
    }

    private static ContainerSnapshot readReachableSnapshot(ServerPlayer player, BlockPos pos, boolean keepOpen) {
        Map<String, Integer> out = new TreeMap<>();
        List<ItemStack> stacks = new ArrayList<>();
        BodyLook.smoothLook(player, Vec3.atCenterOf(pos));
        if (player.isShiftKeyDown()) player.setShiftKeyDown(false);
        player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
        boolean opened = openAt(player, pos);
        if (opened && player.containerMenu != null
                && player.containerMenu != player.inventoryMenu) {
            for (var slot : player.containerMenu.slots) {
                if (slot.container != player.getInventory()) {
                    ItemStack st = slot.getItem();
                    add(out, st);
                    if (!st.isEmpty()) {
                        stacks.add(st.copy());
                    }
                }
            }
            if (!keepOpen) {
                close(player);
            }
            return new ContainerSnapshot(out, stacks);
        }
        close(player);
        // A block entity that did not open a menu is still read only after the
        // same reach and line-of-sight check above.
        ServerLevel level = player.serverLevel();
        IItemHandler handler = handlerAt(player, pos);
        if (handler != null) {
            for (int i = 0; i < handler.getSlots(); i++) {
                ItemStack st = handler.getStackInSlot(i);
                add(out, st);
                if (!st.isEmpty()) {
                    stacks.add(st.copy());
                }
            }
            return new ContainerSnapshot(out, stacks);
        }
        Map<String, Integer> sided = sidedCapabilityContents(level, pos);
        return sided != null ? new ContainerSnapshot(sided, List.of()) : null;
    }

    /** Reach plus multi-point face line of sight (§11.9: never read a chest through a solid wall). */
    public static boolean canReach(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) return false;
        Vec3 eye = player.getEyePosition();
        Vec3 center = Vec3.atCenterOf(pos);
        if (eye.distanceToSqr(center) > 4.5 * 4.5) return false;
        if (isClearRay(player, pos, eye, center)) {
            return true;
        }
        Vec3 top = new Vec3(pos.getX() + 0.5, pos.getY() + 0.85, pos.getZ() + 0.5);
        if (isClearRay(player, pos, eye, top)) {
            return true;
        }
        for (Direction dir : Direction.values()) {
            double towardEye = (eye.x - center.x) * dir.getStepX()
                    + (eye.y - center.y) * dir.getStepY()
                    + (eye.z - center.z) * dir.getStepZ();
            if (towardEye <= -0.25) continue;
            Vec3 facePoint = new Vec3(
                    center.x + dir.getStepX() * 0.48,
                    center.y + dir.getStepY() * 0.48,
                    center.z + dir.getStepZ() * 0.48);
            if (isClearRay(player, pos, eye, facePoint)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isClearRay(ServerPlayer player, BlockPos pos, Vec3 eye, Vec3 targetPoint) {
        var hit = raycastTo(player, pos, eye, targetPoint);
        return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS
                || hit.getBlockPos().equals(pos);
    }

    private static net.minecraft.world.phys.BlockHitResult raycastTo(
            ServerPlayer player, BlockPos pos, Vec3 eye, Vec3 center) {
        return player.level().clip(new net.minecraft.world.level.ClipContext(eye, center,
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE, player));
    }

    /** Real useItemOn (with empty-hand useWithoutItem fallback), so Lootr/mod chests always open reliably. */
    public static boolean openAt(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) return false;
        Vec3 eye = player.getEyePosition();
        var side = net.minecraft.core.Direction.getNearest(
                eye.x - (pos.getX() + 0.5), eye.y - (pos.getY() + 0.5),
                eye.z - (pos.getZ() + 0.5));
        var hit = new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(pos), side, pos,
                false);
        ServerLevel level = (ServerLevel) player.level();
        boolean consumed = player.gameMode.useItemOn(player, level,
                player.getMainHandItem(), net.minecraft.world.InteractionHand.MAIN_HAND, hit)
                .consumesAction();
        if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
            return true;
        }
        var state = level.getBlockState(pos);
        var without = state.useWithoutItem(level, player, hit);
        return consumed || without.consumesAction()
                || (player.containerMenu != null && player.containerMenu != player.inventoryMenu);
    }

    public static void close(ServerPlayer player) {
        if (player != null && player.containerMenu != null
                && player.containerMenu != player.inventoryMenu) {
            player.closeContainer();
        }
    }

    // ------------------------------------------------------------ 搬运

    /**
     * Withdraw matching item(s) from a reachable, visible container at {@code pos}
     * (supporting wildcards "*"/"all"/"全部" and comma-separated item IDs).
     */
    public static TransferOutcome withdrawFrom(ServerPlayer player, BlockPos pos,
                                               String itemQuery, int maxCount) {
        return withdrawFrom(player, pos, itemQuery, maxCount, false);
    }

    /** Withdraw matching item(s), optionally keeping the container open briefly for lid animation. */
    public static TransferOutcome withdrawFrom(ServerPlayer player, BlockPos pos,
                                               String itemQuery, int maxCount, boolean keepOpen) {
        String dim = player != null ? player.level().dimension().location().toString() : "";
        String precheck = checkContainerAccessible(player, pos);
        if (precheck != null) {
            return new TransferOutcome(false, dim, Map.of(), null, precheck);
        }
        ServerLevel level = player.serverLevel();
        boolean lootr = isLootrContainer(level, pos);
        ParsedQuery parsed = parseRoleQuery(itemQuery);
        List<IItemHandler> handlers = lootr ? List.of() : handlersForWithdraw(player, level, pos, parsed.role());
        var filter = parseItemFilter(parsed.cleanQuery());
        int limit = maxCount <= 0 ? Integer.MAX_VALUE : maxCount;
        BodyLook.smoothLook(player, Vec3.atCenterOf(pos));
        if (player.isShiftKeyDown()) player.setShiftKeyDown(false);
        player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
        openAt(player, pos);

        boolean hasOpenMenu = player.containerMenu != null && player.containerMenu != player.inventoryMenu;
        if (handlers.isEmpty() && !hasOpenMenu) {
            close(player);
            return new TransferOutcome(false, dim, Map.of(), null,
                    "(" + pos.toShortString() + ") 不是可拿取物品的容器");
        }

        Map<String, Integer> moved = new LinkedHashMap<>();
        int totalMoved = 0;
        boolean inventoryBlocked = false;
        BlockEntity be = level.getBlockEntity(pos);
        for (IItemHandler handler : handlers) {
            if (totalMoved >= limit || inventoryBlocked) break;
            int[] slotOrder = slotOrderForWithdraw(be, handler, parsed.role());
            for (int slot : slotOrder) {
                if (totalMoved >= limit || inventoryBlocked) break;
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty()) continue;
                String id = idOf(stack);
                if (filter != null && !filter.contains(id)) continue;
                int fit = InventoryPolicy.maxInsertable(player, stack);
                if (fit <= 0) {
                    inventoryBlocked = true;
                    break;
                }
                int wantHere = (int) Math.min((long) stack.getCount(),
                        Math.min((long) fit, (long) (limit - totalMoved)));
                if (wantHere <= 0) break;
                ItemStack taken = handler.extractItem(slot, wantHere, false);
                if (taken.isEmpty()) continue;
                int originalCount = taken.getCount();
                player.getInventory().add(taken);
                int placedCount = originalCount - taken.getCount();
                if (!taken.isEmpty()) {
                    handler.insertItem(slot, taken, false);
                    inventoryBlocked = true;
                }
                if (placedCount > 0) {
                    moved.merge(id, placedCount, Integer::sum);
                    totalMoved += placedCount;
                }
            }
        }
        if (totalMoved == 0 && !inventoryBlocked && hasOpenMenu) {
            for (var slot : player.containerMenu.slots) {
                if (totalMoved >= limit || inventoryBlocked) break;
                if (slot.container == player.getInventory()) continue;
                ItemStack stack = slot.getItem();
                if (stack.isEmpty() || !slot.mayPickup(player)) continue;
                String id = idOf(stack);
                if (filter != null && !filter.contains(id)) continue;
                int fit = InventoryPolicy.maxInsertable(player, stack);
                if (fit <= 0) {
                    inventoryBlocked = true;
                    break;
                }
                int wantHere = (int) Math.min((long) stack.getCount(),
                        Math.min((long) fit, (long) (limit - totalMoved)));
                if (wantHere <= 0) break;
                ItemStack taken = slot.remove(wantHere);
                if (taken.isEmpty()) continue;
                int originalCount = taken.getCount();
                player.getInventory().add(taken);
                int placedCount = originalCount - taken.getCount();
                if (!taken.isEmpty()) {
                    ItemStack leftover = slot.safeInsert(taken);
                    if (!leftover.isEmpty()) {
                        player.drop(leftover, false, true);
                    }
                    inventoryBlocked = true;
                }
                if (placedCount > 0) {
                    slot.onTake(player, stack.copyWithCount(placedCount));
                    slot.setChanged();
                    moved.merge(id, placedCount, Integer::sum);
                    totalMoved += placedCount;
                }
            }
            if (totalMoved > 0) {
                player.containerMenu.broadcastChanges();
            }
        }
        if (totalMoved > 0) {
            syncPlayerInventory(player);
        }
        Map<String, Integer> remaining = collectContainerSummary(level, player, pos);
        if (!keepOpen) {
            close(player);
        }

        if (moved.isEmpty()) {
            String extra = inventoryBlocked ? "（背包已满，放不下了）"
                    : (remaining.isEmpty() ? "（容器是空的）" : "（容器内现有: " + render(remaining) + "）");
            String msg = "容器(" + pos.toShortString() + ")没有拿取到匹配的物品" + extra;
            return new TransferOutcome(!inventoryBlocked, dim, moved, remaining, msg);
        }
        StringBuilder sb = new StringBuilder("已从容器(").append(pos.toShortString())
                .append(")取出: ").append(render(moved));
        if (inventoryBlocked) sb.append("（背包已满，其余留在容器中）");
        sb.append(remaining.isEmpty() ? "；容器已空" : "；容器内剩余: " + render(remaining));
        return new TransferOutcome(true, dim, moved, remaining, sb.toString());
    }

    /** Store matching item(s) from the player's inventory into a reachable container. */
    public static TransferOutcome storeInto(ServerPlayer player, BlockPos pos,
                                            String itemQuery, int maxCount) {
        return storeInto(player, pos, itemQuery, maxCount, false);
    }

    /** Store matching item(s), optionally keeping the container open briefly for lid animation. */
    public static TransferOutcome storeInto(ServerPlayer player, BlockPos pos,
                                            String itemQuery, int maxCount, boolean keepOpen) {
        return storeInto(player, pos, itemQuery, maxCount, keepOpen, Set.of());
    }

    /**
     * Store matching item(s) into a reachable container. Bulk wildcards ("all" /
     * "surplus") strictly preserve essential tools, weapons, armor, food, torches,
     * and any {@code extraProtectedIds}. Machine containers route fuel vs input via
     * NeoForge sided {@link IItemHandler} capabilities.
     */
    public static TransferOutcome storeInto(ServerPlayer player, BlockPos pos,
                                            String itemQuery, int maxCount, boolean keepOpen,
                                            Set<String> extraProtectedIds) {
        String dim = player != null ? player.level().dimension().location().toString() : "";
        String precheck = checkContainerAccessible(player, pos);
        if (precheck != null) {
            return new TransferOutcome(false, dim, Map.of(), null, precheck);
        }
        ServerLevel level = player.serverLevel();
        boolean lootr = isLootrContainer(level, pos);
        ParsedQuery parsed = parseRoleQuery(itemQuery);
        IItemHandler baseHandler = lootr ? null : handlerAt(player, pos);
        boolean machine = !lootr && isMachineContainer(level, pos);
        var filter = parseItemFilter(parsed.cleanQuery());
        boolean bulkStore = filter == null;
        int limit = maxCount <= 0 ? Integer.MAX_VALUE : maxCount;
        BodyLook.smoothLook(player, Vec3.atCenterOf(pos));
        if (player.isShiftKeyDown()) player.setShiftKeyDown(false);
        player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
        openAt(player, pos);

        boolean hasOpenMenu = player.containerMenu != null && player.containerMenu != player.inventoryMenu;
        if (baseHandler == null && !machine && sidedCapabilityContents(level, pos) == null && !hasOpenMenu) {
            close(player);
            return new TransferOutcome(false, dim, Map.of(), null,
                    "(" + pos.toShortString() + ") 不是可存放物品的容器");
        }

        Map<String, Integer> moved = new LinkedHashMap<>();
        int totalMoved = 0;
        boolean skippedProtected = false;
        boolean matchedAny = false;
        InventoryPolicy.BulkStoreTracker bulkTracker = bulkStore
                ? InventoryPolicy.BulkStoreTracker.forPlayer(player) : null;
        var inv = player.getInventory();
        int slotLimit = bulkStore ? inv.items.size() : inv.getContainerSize();
        for (int slot = 0; slot < slotLimit && totalMoved < limit; slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack.isEmpty()) continue;
            int allowedCount = stack.getCount();
            if (bulkStore) {
                allowedCount = bulkTracker.storableCount(stack, extraProtectedIds);
                if (allowedCount <= 0) {
                    skippedProtected = true;
                    continue;
                }
                if (allowedCount < stack.getCount()) {
                    skippedProtected = true;
                }
            }
            String id = idOf(stack);
            if (filter != null && !filter.contains(id)) continue;
            matchedAny = true;
            int wantHere = (int) Math.min((long) allowedCount, (long) (limit - totalMoved));
            if (wantHere <= 0) break;
            ItemStack offer = stack.copyWithCount(wantHere);
            ItemStack leftover = (baseHandler != null || machine)
                    ? insertForStore(level, pos, baseHandler, machine, parsed.role(), offer)
                    : offer;
            if (!leftover.isEmpty() && baseHandler == null && !machine && hasOpenMenu) {
                leftover = insertIntoMenu(player, leftover);
            }
            int n = wantHere - leftover.getCount();
            if (n > 0) {
                stack.shrink(n);
                moved.merge(id, n, Integer::sum);
                totalMoved += n;
            }
        }
        if (totalMoved > 0) {
            if (hasOpenMenu) {
                player.containerMenu.broadcastChanges();
            }
            syncPlayerInventory(player);
        }
        Map<String, Integer> remaining = collectContainerSummary(level, player, pos);
        if (!keepOpen) {
            close(player);
        }

        boolean hasExtraProtected = extraProtectedIds != null && !extraProtectedIds.isEmpty();
        String keptWhat = hasExtraProtected
                ? "随身套件(工具/食物/水桶/常备原木与垫脚方块)与建造材料"
                : "随身套件(工具/食物/水桶/常备原木与垫脚方块)";
        if (moved.isEmpty()) {
            String note = skippedProtected
                    ? "未能向容器(" + pos.toShortString() + ")存入非必要物品（已保留" + keptWhat + "，或箱子已满）"
                    : (matchedAny
                            ? "未能向容器(" + pos.toShortString() + ")存入物品（容器已满或拒绝该物品槽位）"
                            : "未能向容器(" + pos.toShortString() + ")存入物品（主背包没有对应物品；若物品在随身背囊中请先 storage(\"backpack\",\"take\",...) 取出）");
            return new TransferOutcome(false, dim, moved, remaining, note);
        }
        String protectedNote = skippedProtected ? "（已保留" + keptWhat + "）" : "";
        return new TransferOutcome(true, dim, moved, remaining,
                "已向容器(" + pos.toShortString() + ")存入: " + render(moved)
                        + protectedNote
                        + "；容器内现有: " + render(remaining));
    }

    private static ItemStack insertIntoMenu(ServerPlayer player, ItemStack offer) {
        if (player == null || player.containerMenu == null || offer.isEmpty()) return offer;
        ItemStack remaining = offer;
        for (int pass = 0; pass < 2 && !remaining.isEmpty(); pass++) {
            for (var slot : player.containerMenu.slots) {
                if (remaining.isEmpty()) break;
                if (slot.container == player.getInventory()) continue;
                if (!slot.mayPlace(remaining)) continue;
                ItemStack existing = slot.getItem();
                if (pass == 0) {
                    if (existing.isEmpty() || !ItemStack.isSameItemSameComponents(existing, remaining)) {
                        continue;
                    }
                } else if (!existing.isEmpty()) {
                    continue;
                }
                remaining = slot.safeInsert(remaining);
                slot.setChanged();
            }
        }
        return remaining;
    }

    private static String checkContainerAccessible(ServerPlayer player, BlockPos pos) {
        return checkContainerReachAndLos(player, pos, true);
    }

    private static String checkContainerReachAndLos(ServerPlayer player, BlockPos pos, boolean checkChestBlocked) {
        if (player == null || pos == null) return "身体还没准备好";
        if (!player.level().isLoaded(pos)) return "那个位置还没有加载";
        Vec3 eye = player.getEyePosition();
        Vec3 center = Vec3.atCenterOf(pos);
        double distSq = eye.distanceToSqr(center);
        if (distSq > 4.5 * 4.5) {
            double dist = Math.sqrt(distSq);
            return "够不着容器(" + pos.toShortString() + ")，距离 "
                    + String.format(java.util.Locale.ROOT, "%.1f", dist)
                    + " 格（超过 4.5 格），先用 goto 走近";
        }
        if (!canReach(player, pos)) {
            var hit = raycastTo(player, pos, eye, center);
            String blocker = hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS
                    ? BuiltInRegistries.BLOCK.getKey(
                            player.level().getBlockState(hit.getBlockPos()).getBlock()).getPath()
                    : "障碍物";
            return "看不见容器(" + pos.toShortString() + ")，中间被 " + blocker + " 挡住了";
        }
        if (checkChestBlocked && player.level() instanceof ServerLevel serverLevel) {
            var state = serverLevel.getBlockState(pos);
            if (state.getBlock() instanceof net.minecraft.world.level.block.ChestBlock
                    && net.minecraft.world.level.block.ChestBlock.isChestBlockedAt(serverLevel, pos)) {
                return "箱子(" + pos.toShortString() + ")上方被实体方块压住了，打不开";
            }
        }
        return null;
    }

    private static ParsedQuery parseRoleQuery(String itemQuery) {
        if (itemQuery == null || itemQuery.isBlank()) return new ParsedQuery(SlotRole.ALL, "");
        String trimmed = itemQuery.strip();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("output:")) {
            return new ParsedQuery(SlotRole.OUTPUT, trimmed.substring("output:".length()).strip());
        }
        if (lower.startsWith("input:")) {
            return new ParsedQuery(SlotRole.INPUT, trimmed.substring("input:".length()).strip());
        }
        if (lower.startsWith("fuel:")) {
            return new ParsedQuery(SlotRole.FUEL, trimmed.substring("fuel:".length()).strip());
        }
        return new ParsedQuery(SlotRole.ALL, trimmed);
    }

    private static Set<String> parseItemFilter(String itemQuery) {
        if (itemQuery == null || itemQuery.isBlank()) return null;
        String trimmed = itemQuery.strip().toLowerCase(Locale.ROOT);
        if ("*".equals(trimmed) || "all".equals(trimmed) || "surplus".equals(trimmed)
                || "全部".equals(trimmed) || "所有".equals(trimmed)
                || "非必要".equals(trimmed) || "杂物".equals(trimmed)) {
            return null;
        }
        Set<String> set = new LinkedHashSet<>();
        for (String token : trimmed.split("[,，\\s]+")) {
            if (!token.isBlank()) {
                set.add(normalizeId(token));
            }
        }
        return set.isEmpty() ? null : set;
    }

    // ------------------------------------------------------------ 内部

    private static IItemHandler handlerAt(ServerPlayer player, BlockPos pos) {
        return player == null ? null : handlerAt(player.serverLevel(), pos);
    }

    private static IItemHandler handlerAt(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) {
            return null;
        }
        var state = level.getBlockState(pos);
        if (state.getBlock() instanceof net.minecraft.world.level.block.ChestBlock chest) {
            var chestContainer = net.minecraft.world.level.block.ChestBlock.getContainer(
                    chest, state, level, pos, false);
            if (chestContainer != null) {
                return new InvWrapper(chestContainer);
            }
        }
        IItemHandler cap = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
        if (cap != null) return cap;
        if (level.getBlockEntity(pos) instanceof Container container) {
            return new InvWrapper(container);
        }
        return null;
    }

    private static IItemHandler sidedHandler(ServerLevel level, BlockPos pos, Direction side) {
        if (level == null || pos == null || !level.isLoaded(pos)) return null;
        IItemHandler cap = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, side);
        if (cap != null) return cap;
        if (level.getBlockEntity(pos) instanceof WorldlyContainer wc) {
            return new SidedInvWrapper(wc, side);
        }
        return null;
    }

    private static List<IItemHandler> handlersForWithdraw(ServerPlayer player, ServerLevel level,
                                                            BlockPos pos, SlotRole role) {
        List<IItemHandler> out = new ArrayList<>();
        IItemHandler base = handlerAt(player, pos);
        if (role == SlotRole.OUTPUT) {
            addIfNonNull(out, sidedHandler(level, pos, Direction.DOWN));
            if (out.isEmpty()) addIfNonNull(out, base);
            return out;
        }
        if (role == SlotRole.INPUT) {
            addIfNonNull(out, sidedHandler(level, pos, Direction.UP));
            if (out.isEmpty()) addIfNonNull(out, base);
            return out;
        }
        if (role == SlotRole.FUEL) {
            addIfNonNull(out, sidedHandler(level, pos, Direction.NORTH));
            if (out.isEmpty()) addIfNonNull(out, base);
            return out;
        }
        if (isMachineContainer(level, pos)) {
            addIfNonNull(out, sidedHandler(level, pos, Direction.DOWN));
            if (base != null && !out.contains(base)) out.add(base);
            if (out.isEmpty()) {
                addIfNonNull(out, sidedHandler(level, pos, Direction.UP));
                addIfNonNull(out, sidedHandler(level, pos, Direction.NORTH));
            }
            return out;
        }
        addIfNonNull(out, base);
        return out;
    }

    private static int[] slotOrderForWithdraw(BlockEntity be, IItemHandler handler, SlotRole role) {
        int n = handler.getSlots();
        if (be instanceof AbstractFurnaceBlockEntity && role == SlotRole.ALL && n == 3) {
            return new int[]{2, 0, 1};
        }
        if (be instanceof WorldlyContainer wc && role == SlotRole.ALL) {
            List<Integer> order = new ArrayList<>(n);
            Set<Integer> seen = new LinkedHashSet<>();
            for (int s : wc.getSlotsForFace(Direction.DOWN)) {
                if (s >= 0 && s < n && seen.add(s)) order.add(s);
            }
            for (int s = 0; s < n; s++) {
                if (seen.add(s)) order.add(s);
            }
            return order.stream().mapToInt(Integer::intValue).toArray();
        }
        int[] order = new int[n];
        for (int i = 0; i < n; i++) order[i] = i;
        return order;
    }

    private static ItemStack insertForStore(ServerLevel level, BlockPos pos, IItemHandler baseHandler,
                                            boolean machine, SlotRole role, ItemStack offer) {
        if (!machine) {
            return baseHandler == null ? offer : insertInto(baseHandler, offer);
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (role == SlotRole.FUEL) {
            IItemHandler fuel = sidedHandler(level, pos, Direction.NORTH);
            return fuel == null ? offer : insertInto(fuel, offer);
        }
        if (role == SlotRole.INPUT) {
            IItemHandler input = sidedHandler(level, pos, Direction.UP);
            return input == null ? offer : insertInto(input, offer);
        }
        if (be instanceof AbstractFurnaceBlockEntity furnace) {
            boolean routeFuel = isLikelyFuelForFurnace(level, furnace, offer);
            IItemHandler primary = sidedHandler(level, pos, routeFuel ? Direction.NORTH : Direction.UP);
            IItemHandler secondary = sidedHandler(level, pos, routeFuel ? Direction.UP : Direction.NORTH);
            ItemStack rem = primary == null ? offer : insertInto(primary, offer);
            if (!rem.isEmpty() && secondary != null) {
                rem = insertInto(secondary, rem);
            }
            return rem;
        }
        IItemHandler up = sidedHandler(level, pos, Direction.UP);
        ItemStack rem = up == null ? offer : insertInto(up, offer);
        if (!rem.isEmpty()) {
            IItemHandler side = sidedHandler(level, pos, Direction.NORTH);
            if (side != null) rem = insertInto(side, rem);
        }
        if (!rem.isEmpty() && baseHandler != null) {
            rem = insertInto(baseHandler, rem);
        }
        return rem;
    }

    private static boolean isLikelyFuelForFurnace(ServerLevel level, AbstractFurnaceBlockEntity furnace, ItemStack stack) {
        if (stack.isEmpty() || !AbstractFurnaceBlockEntity.isFuel(stack)) return false;
        if (stack.is(Items.COAL) || stack.is(Items.CHARCOAL) || stack.is(Items.COAL_BLOCK)
                || stack.is(Items.BLAZE_ROD) || stack.is(Items.LAVA_BUCKET)
                || stack.is(Items.DRIED_KELP_BLOCK)) {
            return true;
        }
        if (!furnace.getItem(0).isEmpty()) {
            return true;
        }
        return level.getRecipeManager()
                .getRecipeFor(RecipeType.SMELTING, new SingleRecipeInput(stack), level)
                .isEmpty();
    }

    private static Map<String, Integer> collectContainerSummary(ServerLevel level, ServerPlayer player, BlockPos pos) {
        if (isLootrContainer(level, pos) && player != null && player.containerMenu != null
                && player.containerMenu != player.inventoryMenu) {
            return summarizeOpenMenuSlots(player);
        }
        IItemHandler handler = handlerAt(player, pos);
        if (handler != null) {
            Map<String, Integer> remaining = new TreeMap<>();
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                add(remaining, handler.getStackInSlot(slot));
            }
            return remaining;
        }
        Map<String, Integer> sided = sidedCapabilityContents(level, pos);
        if (sided != null) {
            return sided;
        }
        if (player != null && player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
            return summarizeOpenMenuSlots(player);
        }
        return new TreeMap<>();
    }

    /** Summarizes the currently open non-player container menu slots into an item-count map. */
    public static Map<String, Integer> summarizeOpenMenuSlots(ServerPlayer player) {
        Map<String, Integer> menuSummary = new TreeMap<>();
        if (player == null || player.containerMenu == null || player.containerMenu == player.inventoryMenu) {
            return menuSummary;
        }
        for (var slot : player.containerMenu.slots) {
            if (slot.container != player.getInventory()) {
                add(menuSummary, slot.getItem());
            }
        }
        return menuSummary;
    }

    /** True when the block or block entity belongs to Lootr (per-player loot instances). */
    public static boolean isLootrContainer(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return false;
        String ns = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).getNamespace();
        if ("lootr".equalsIgnoreCase(ns)) return true;
        BlockEntity be = level.getBlockEntity(pos);
        return be != null && be.getClass().getName().toLowerCase(Locale.ROOT).contains("lootr");
    }

    private static Map<String, Integer> sidedCapabilityContents(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return null;
        Map<String, Integer> out = new TreeMap<>();
        boolean foundAny = false;
        for (Direction dir : new Direction[]{Direction.UP, Direction.NORTH, Direction.DOWN}) {
            IItemHandler h = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, dir);
            if (h != null) {
                foundAny = true;
                for (int i = 0; i < h.getSlots(); i++) {
                    add(out, h.getStackInSlot(i));
                }
            }
        }
        return foundAny ? out : null;
    }

    /** Formats directional machine slot summary; skips storage containers and undifferentiated faces (UX-02). */
    public static String formatMachineBreakdown(ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof AbstractFurnaceBlockEntity furnace) {
            boolean lit = level.getBlockState(pos).hasProperty(BlockStateProperties.LIT)
                    && level.getBlockState(pos).getValue(BlockStateProperties.LIT);
            return " [熔炉槽位: 原料=" + stackLabel(furnace.getItem(0))
                    + ", 燃料=" + stackLabel(furnace.getItem(1))
                    + ", 成品=" + stackLabel(furnace.getItem(2))
                    + ", 燃烧中=" + lit + "]";
        }
        if (isStorageContainer(level, pos)) {
            return "";
        }
        String up = faceSummary(sidedHandler(level, pos, Direction.UP));
        String side = faceSummary(sidedHandler(level, pos, Direction.NORTH));
        String down = faceSummary(sidedHandler(level, pos, Direction.DOWN));
        String firstNonNull = null;
        boolean hasDistinctFace = false;
        for (String summary : new String[]{up, side, down}) {
            if (summary == null) continue;
            if (firstNonNull == null) {
                firstNonNull = summary;
            } else if (!firstNonNull.equals(summary)) {
                hasDistinctFace = true;
                break;
            }
        }
        if (firstNonNull == null || !hasDistinctFace) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendFaceLabel(sb, "输入(UP)", up);
        appendFaceLabel(sb, "侧面(SIDE)", side);
        appendFaceLabel(sb, "输出(DOWN)", down);
        return sb.isEmpty() ? "" : " [机器槽位: " + sb + "]";
    }

    private static String faceSummary(IItemHandler handler) {
        if (handler == null) return null;
        Map<String, Integer> map = new TreeMap<>();
        for (int i = 0; i < handler.getSlots(); i++) {
            add(map, handler.getStackInSlot(i));
        }
        return map.isEmpty() ? "空" : render(map);
    }

    private static void appendFaceLabel(StringBuilder sb, String label, String rendered) {
        if (rendered == null) return;
        if (!sb.isEmpty()) sb.append(", ");
        sb.append(label).append('=').append(rendered);
    }

    private static String stackLabel(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "空";
        return strip(idOf(stack)) + " x" + stack.getCount();
    }

    private static void syncPlayerInventory(ServerPlayer player) {
        if (player == null) return;
        ServerPlayerInventory.of(player).syncSelection();
        player.inventoryMenu.broadcastChanges();
        if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
            player.containerMenu.broadcastChanges();
        }
    }

    private static void addIfNonNull(List<IItemHandler> list, IItemHandler handler) {
        if (handler != null && !list.contains(handler)) {
            list.add(handler);
        }
    }

    /** True for storage chests, barrels, shulker boxes, Lootr chests, and modpack storage containers (never furnaces/workstations). */
    public static boolean isStorageContainer(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return false;
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) return false;
        if (be instanceof net.minecraft.world.level.block.entity.ChestBlockEntity
                || be instanceof net.minecraft.world.level.block.entity.BarrelBlockEntity
                || be instanceof net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity) {
            return true;
        }
        var block = level.getBlockState(pos).getBlock();
        if (ModpackPlayerBridge.isPlayerGraveBlock(block)
                || ModpackRegistryAdapter.workstationShortName(block) != null
                || be instanceof AbstractFurnaceBlockEntity
                || be instanceof BrewingStandBlockEntity) {
            return false;
        }
        if (be instanceof net.minecraft.world.RandomizableContainer) {
            return true;
        }
        if ((be instanceof net.minecraft.world.MenuProvider || be instanceof Container)
                && hasStorageContainerNameHint(block, be)) {
            return true;
        }
        return false;
    }

    private static boolean hasStorageContainerNameHint(net.minecraft.world.level.block.Block block, BlockEntity be) {
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
        String ns = key.getNamespace().toLowerCase(Locale.ROOT);
        String path = key.getPath().toLowerCase(Locale.ROOT);
        String cls = be.getClass().getName().toLowerCase(Locale.ROOT);
        String combined = ns + ":" + path + " " + cls;
        return combined.contains("lootr") || path.contains("chest") || path.contains("barrel")
                || path.contains("shulker") || path.contains("crate") || path.contains("urn")
                || path.contains("drawer") || path.contains("cabinet") || path.contains("locker")
                || path.contains("basket") || path.contains("vault") || path.equals("decorated_pot");
    }

    /** True for unopened vanilla loot-table containers or unopened Lootr chests (never unpacks loot tables; preserves §11.9). */
    public static boolean isUnopenedLootContainer(ServerLevel level, BlockPos pos) {
        return isUnopenedLootContainer(level, pos, null);
    }

    /**
     * Same as {@link #isUnopenedLootContainer(ServerLevel, BlockPos)}, checking per-player Lootr
     * opener state when {@code viewer} is provided so another player's opening does not hide loot from {@code viewer}.
     */
    public static boolean isUnopenedLootContainer(ServerLevel level, BlockPos pos, ServerPlayer viewer) {
        if (level == null || pos == null || !level.isLoaded(pos)) return false;
        BlockEntity be = level.getBlockEntity(pos);
        // Check Lootr per-player openers BEFORE RandomizableContainer because Lootr containers
        // implement RandomizableContainer and keep getLootTable() != null for other players.
        if (isLootrContainer(level, pos) && be != null) {
            if (viewer != null) {
                Set<UUID> openers = LootrCompat.actualOpeners(be);
                if (openers != null) {
                    return !openers.contains(viewer.getUUID());
                }
            }
            Boolean opened = LootrCompat.hasBeenOpened(be);
            return opened == null || !opened;
        }
        if (be instanceof net.minecraft.world.RandomizableContainer rc && rc.getLootTable() != null) {
            return true;
        }
        return false;
    }

    private static final class LootrCompat {
        private static final Map<Class<?>, java.lang.reflect.Method> HAS_BEEN_OPENED_METHODS =
                new java.util.concurrent.ConcurrentHashMap<>();
        private static final Map<Class<?>, java.lang.reflect.Method> GET_ACTUAL_OPENERS_METHODS =
                new java.util.concurrent.ConcurrentHashMap<>();
        private static final java.lang.reflect.Method SENTINEL_NONE;

        static {
            try {
                SENTINEL_NONE = Object.class.getMethod("toString");
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }

        static Boolean hasBeenOpened(BlockEntity be) {
            if (be == null) return null;
            java.lang.reflect.Method m = HAS_BEEN_OPENED_METHODS.computeIfAbsent(be.getClass(), cls -> {
                try {
                    return cls.getMethod("hasBeenOpened");
                } catch (NoSuchMethodException ignored) {
                    return SENTINEL_NONE;
                }
            });
            if (m == SENTINEL_NONE) return null;
            try {
                Object res = m.invoke(be);
                return res instanceof Boolean b ? b : null;
            } catch (ReflectiveOperationException ignored) {
                return null;
            }
        }

        @SuppressWarnings("unchecked")
        static Set<UUID> actualOpeners(BlockEntity be) {
            if (be == null) return null;
            java.lang.reflect.Method m = GET_ACTUAL_OPENERS_METHODS.computeIfAbsent(be.getClass(), cls -> {
                try {
                    return cls.getMethod("getActualOpeners");
                } catch (NoSuchMethodException ignored) {
                    return SENTINEL_NONE;
                }
            });
            if (m == SENTINEL_NONE) return null;
            try {
                Object res = m.invoke(be);
                if (res instanceof Set<?> set) {
                    return (Set<UUID>) set;
                }
            } catch (ReflectiveOperationException | ClassCastException ignored) {
            }
            return null;
        }
    }

    /** True for furnaces, blast furnaces, smokers, brewing stands, WorldlyContainers, and NeoForge sided machines. */
    public static boolean isMachineContainer(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return false;
        if (isStorageContainer(level, pos)) return false;
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof AbstractFurnaceBlockEntity
                || be instanceof BrewingStandBlockEntity
                || be instanceof WorldlyContainer) {
            return true;
        }
        return level.getCapability(Capabilities.ItemHandler.BLOCK, pos, Direction.DOWN) != null
                || level.getCapability(Capabilities.ItemHandler.BLOCK, pos, Direction.UP) != null;
    }

    /** True for any storage container, functional machine, or NeoForge IItemHandler block. */
    public static boolean isAnyContainer(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return false;
        return isStorageContainer(level, pos)
                || isMachineContainer(level, pos)
                || level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null) != null
                || level.getBlockEntity(pos) instanceof Container;
    }

    /** Read-only summary of a furnace/machine block entity's current inventory slots. */
    public static Map<String, Integer> machineContents(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return Map.of();
        IItemHandler base = handlerAt(level, pos);
        if (base != null) {
            Map<String, Integer> out = new TreeMap<>();
            for (int i = 0; i < base.getSlots(); i++) {
                add(out, base.getStackInSlot(i));
            }
            return out;
        }
        Map<String, Integer> sided = sidedCapabilityContents(level, pos);
        return sided != null ? sided : Map.of();
    }

    /** Non-intrusive read-only summary of any chest, barrel, shulker, or furnace without opening animations. */
    public static Map<String, Integer> peekContents(ServerLevel level, BlockPos pos) {
        return machineContents(level, pos);
    }

    private static ItemStack insertInto(IItemHandler handler, ItemStack stack) {
        ItemStack remaining = stack;
        for (int slot = 0; slot < handler.getSlots() && !remaining.isEmpty(); slot++) {
            remaining = handler.insertItem(slot, remaining, false);
        }
        return remaining;
    }

    private static void add(Map<String, Integer> out, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        out.merge(idOf(stack), stack.getCount(), Integer::sum);
    }

    private static String idOf(ItemStack stack) {
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return key.toString();
    }

    private static boolean matches(ItemStack stack, String itemId) {
        if (itemId == null || itemId.isBlank()) return false;
        return idOf(stack).equals(normalizeId(itemId.strip().toLowerCase(Locale.ROOT)));
    }

    /** 把聚合结果渲染成一行文本，给模型看。 */
    public static String render(Map<String, Integer> summary) {
        if (summary == null) {
            return "这个方块打不开（不是容器）";
        }
        if (summary.isEmpty()) {
            return "空的";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : summary.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append(strip(e.getKey())).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** minecraft:stone → stone，模型不需要每次都读命名空间。 */
    private static String strip(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }

    /** 把模型给的 "stone" 还原成 "minecraft:stone"。 */
    public static String normalizeId(String raw) {
        if (raw == null) return "minecraft:air";
        return raw.contains(":") ? raw : "minecraft:" + raw;
    }
}