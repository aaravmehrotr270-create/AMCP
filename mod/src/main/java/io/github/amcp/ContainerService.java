package io.github.amcp;

import io.github.amcp.exec.InteractActuator;
import io.github.amcp.snapshot.Snapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Per-character container inspection, transfer, pure pre-work space checks,
 * and nearby container discovery routed through {@link InteractActuator} ({@link Intent.Kind#INTERACT}).
 */
public final class ContainerService {
    @FunctionalInterface
    public interface IntentAwaiter {
        IntentResult await(UUID id, long timeoutMs);
    }

    private final CharacterContext owner;
    private final ServerQueryBridge queryBridge;
    private final Supplier<Snapshot> snapshotSupplier;
    private final Supplier<Set<String>> protectedBuildItemsSupplier;
    private final Function<Intent, IntentResult> submitter;
    private final IntentAwaiter intentAwaiter;
    private final BiConsumer<UUID, String> intentCanceller;
    private final Runnable clearResumableFollow;

    public ContainerService(CharacterContext owner,
                            ServerQueryBridge queryBridge,
                            Supplier<Snapshot> snapshotSupplier,
                            Supplier<Set<String>> protectedBuildItemsSupplier,
                            Function<Intent, IntentResult> submitter,
                            IntentAwaiter intentAwaiter,
                            BiConsumer<UUID, String> intentCanceller,
                            Runnable clearResumableFollow) {
        this.owner = owner;
        this.queryBridge = queryBridge;
        this.snapshotSupplier = snapshotSupplier;
        this.protectedBuildItemsSupplier = protectedBuildItemsSupplier;
        this.submitter = submitter;
        this.intentAwaiter = intentAwaiter;
        this.intentCanceller = intentCanceller;
        this.clearResumableFollow = clearResumableFollow;
    }

    /** Mind thread: synchronous read-only map lookup for memory verification (§11.8). */
    public Map<String, Integer> readContainer(BlockPos pos) {
        ServerPlayer bot = owner.body();
        if (pos == null || bot == null) return null;
        BlockPos immutable = pos.immutable();
        AmcpContainer.ReadOutcome outcome = queryBridge.await(bot.getServer(), "readContainer:" + immutable.toShortString(),
                () -> {
                    ServerPlayer current = owner.body();
                    if (current == null) return null;
                    return AmcpContainer.readContainerReport(current, immutable, false);
                }, 3_000L, null);
        return outcome != null && outcome.ok() ? outcome.contents() : null;
    }

    /** Mind-facing container read via atomic INTERACT actuator with lid-open hold and MENU lock. */
    public String readContainerAt(int x, int y, int z) {
        return runContainerInteract("read_container", x, y, z, null, 0, Set.of(),
                "读取容器(" + x + "," + y + "," + z + ")超时");
    }

    public String takeFromContainerAt(int x, int y, int z, String item, int count) {
        return transferContainerAt(x, y, z, false, item, count);
    }

    public String storeInContainerAt(int x, int y, int z, String item, int count) {
        return transferContainerAt(x, y, z, true, item, count);
    }

    private String transferContainerAt(int x, int y, int z, boolean store, String item, int count) {
        String resolvedQuery = normalizeContainerQuery(item);
        Set<String> extraProtected = store ? protectedBuildItemsSupplier.get() : Set.of();
        String op = store ? "store_container" : "take_container";
        String timeoutMsg = (store ? "向容器" : "从容器") + "(" + x + "," + y + "," + z + ")存取物品超时";
        return runContainerInteract(op, x, y, z, resolvedQuery, count, extraProtected, timeoutMsg);
    }

    private String runContainerInteract(String op, int x, int y, int z,
                                        String itemQuery, int count,
                                        Set<String> extraProtected, String timeoutMsg) {
        ServerPlayer bot = owner.body();
        if (bot == null) return "身体还没准备好";
        BlockPos pos = new BlockPos(x, y, z);
        var server = bot.getServer();
        if (server != null && server.isSameThread()) {
            return InteractActuator.performContainerSync(owner, op, pos, itemQuery, count, extraProtected);
        }
        clearResumableFollow.run();
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("op", op);
        args.put("x", x);
        args.put("y", y);
        args.put("z", z);
        if (itemQuery != null && !itemQuery.isBlank()) args.put("item", itemQuery);
        args.put("count", count);
        if (extraProtected != null && !extraProtected.isEmpty()) {
            args.put("protectedItems", Set.copyOf(extraProtected));
        }
        Intent intent = Intent.command(Intent.Kind.INTERACT, "mind." + op, 75, args,
                "container " + op + " at " + x + "," + y + "," + z,
                Intent.deadlineFor(Intent.Kind.INTERACT, owner.tick()));
        IntentResult accepted = submitter.apply(intent);
        if (accepted == null) return timeoutMsg;
        if (!accepted.isAccepted()) {
            return extractContainerMessage(accepted, timeoutMsg);
        }
        IntentResult done = intentAwaiter.await(accepted.intentId(), 25_000L);
        if (done == null) {
            intentCanceller.accept(accepted.intentId(), "container_timeout");
            return timeoutMsg;
        }
        return extractContainerMessage(done, timeoutMsg);
    }

    private static String extractContainerMessage(IntentResult res, String fallback) {
        if (res == null) return fallback;
        if (res.status() == IntentResult.Status.SUCCEEDED && !res.evidence().isBlank()) {
            return res.evidence();
        }
        if (!res.reason().isBlank()) {
            return res.reason();
        }
        String summary = res.summary();
        return summary == null || summary.isBlank() ? fallback : summary;
    }

    private String normalizeContainerQuery(String item) {
        if (item == null || item.isBlank()) return "all";
        String trimmed = item.strip();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if ("*".equals(lower) || "all".equals(lower) || "全部".equals(lower) || "所有".equals(lower)) {
            return "all";
        }
        if ("surplus".equals(lower) || "非必要".equals(lower) || "杂物".equals(lower)) {
            return "surplus";
        }
        PuppetDriver driver = owner.driver();
        StringBuilder out = new StringBuilder();
        for (String token : trimmed.split("[,，\\s]+")) {
            if (token.isBlank()) continue;
            if (!out.isEmpty()) out.append(',');
            String tokLower = token.toLowerCase(Locale.ROOT);
            int colon = tokLower.indexOf(':');
            if (colon > 0) {
                String prefix = tokLower.substring(0, colon + 1);
                String rest = token.substring(colon + 1);
                if (prefix.equals("input:") || prefix.equals("fuel:") || prefix.equals("output:")
                        || prefix.matches("slot\\d+:")) {
                    out.append(prefix);
                    if ("*".equals(rest) || "all".equalsIgnoreCase(rest)) {
                        out.append('*');
                    } else {
                        out.append(ItemResolver.resolve(rest, driver));
                    }
                    continue;
                }
            }
            out.append(ItemResolver.resolve(token, driver));
        }
        return out.isEmpty() ? "all" : out.toString();
    }

    public String ensureInventorySpaceForCollection(String targetItemQuery) {
        return ensureInventorySpace(targetItemQuery);
    }

    public String ensureInventorySpaceForWork(String targetItemQuery) {
        return ensureInventorySpace(targetItemQuery);
    }

    private String ensureInventorySpace(String targetItemQuery) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return null;
        String resolvedTarget = targetItemQuery == null || targetItemQuery.isBlank()
                ? null : ItemResolver.resolve(targetItemQuery, owner.driver());
        Set<String> protectedIds = new LinkedHashSet<>();
        if (resolvedTarget != null && !resolvedTarget.isBlank()) {
            protectedIds.add(resolvedTarget);
        }
        protectedIds.addAll(protectedBuildItemsSupplier.get());

        record SpaceProbe(int freeSlots, boolean hasRoom, BlockPos chestPos, String surplusSummary) {}
        SpaceProbe probe = queryBridge.await(body.getServer(), "probeCollectionSpace", () -> {
            ServerPlayer current = owner.body();
            if (current == null || !(current.level() instanceof ServerLevel lvl)) {
                return null;
            }
            ServerPlayerInventory.of(current);
            int free = InventoryPolicy.freeMainSlots(current);
            boolean room = resolvedTarget == null
                    ? free >= 1
                    : InventoryPolicy.hasRoomForCollection(current, resolvedTarget, 1);
            BlockPos chest = findNearestContainerAround(lvl, current.blockPosition(), 24, 6);
            var store = owner.memory();
            if (chest == null && store != null) {
                String dim = lvl.dimension().location().toString();
                double bestSq = 48.0 * 48.0;
                for (var mem : store.containers()) {
                    if (!dim.equals(mem.dimension())) continue;
                    BlockPos p = new BlockPos(mem.x(), mem.y(), mem.z());
                    if (!AmcpContainer.isStorageContainer(lvl, p)) continue;
                    double d = p.distSqr(current.blockPosition());
                    if (d < bestSq) {
                        bestSq = d;
                        chest = p.immutable();
                    }
                }
            }
            String surplus = InventoryPolicy.summarizeNonEssentialStacks(current, protectedIds);
            return new SpaceProbe(free, room, chest, surplus);
        }, 3_000L, null);

        if (probe == null) return null;
        if (probe.freeSlots() >= 1 || (resolvedTarget != null && probe.hasRoom())) {
            return null;
        }
        String chestHint = probe.chestPos() == null
                ? "附近48格内未找到可用箱子"
                : "已知最近箱子在(" + probe.chestPos().toShortString() + ")";
        String surplusHint = probe.surplusSummary().isBlank()
                ? ""
                : "，可存走非必要物品: " + probe.surplusSummary();
        return "INVENTORY_FULL: 背包已满(free=0/36)，请优先把多余/重要但暂用不上的物品放进模组背包（"
                + chestHint + surplusHint
                + "）：首选 storage(\"backpack\", \"store\", \"surplus\", 0, \"\") 存入随身背囊；无用的纯垃圾可用 storage(\"backpack\", \"trash\", 物品ID, 数量, \"\") 销毁，其次再存箱或 gear(\"drop\", ...)";
    }

    /** §11.9: containers currently visible around the body, with coordinates. */
    public String nearbyContainers() {
        Map<BlockPos, String> found = new LinkedHashMap<>();
        Snapshot view = snapshotSupplier.get();
        ServerPlayer current = owner.body();
        if (current != null && current.getServer() != null) {
            Map<BlockPos, String> scanned = queryBridge.await(
                    current.getServer(), "nearbyContainers", () -> {
                        Map<BlockPos, String> map = new LinkedHashMap<>();
                        ServerPlayer bot = owner.body();
                        if (bot == null || !(bot.level() instanceof ServerLevel sl)) {
                            return map;
                        }
                        Set<BlockPos> knownContainers = new java.util.HashSet<>();
                        var memory = owner.memory();
                        if (memory != null) {
                            String dim = sl.dimension().location().toString();
                            for (var c : memory.containers()) {
                                if (dim.equals(c.dimension())) {
                                    knownContainers.add(new BlockPos(c.x(), c.y(), c.z()));
                                }
                            }
                        }
                        if (view != null && view.terrain() != null) {
                            for (var block : view.terrain().notableBlocks()) {
                                BlockPos pos = block.pos();
                                if (AmcpContainer.isAnyContainer(sl, pos)) {
                                    String label = block.block();
                                    if (AmcpContainer.isUnopenedLootContainer(sl, pos, bot)
                                            && !knownContainers.contains(pos)) {
                                        label += "[未探索!]";
                                    }
                                    map.put(pos.immutable(), label);
                                }
                            }
                        }
                        BlockPos center = bot.blockPosition();
                        int chunkMinX = (center.getX() - 24) >> 4;
                        int chunkMaxX = (center.getX() + 24) >> 4;
                        int chunkMinZ = (center.getZ() - 24) >> 4;
                        int chunkMaxZ = (center.getZ() + 24) >> 4;
                        for (int cx = chunkMinX; cx <= chunkMaxX; cx++) {
                            for (int cz = chunkMinZ; cz <= chunkMaxZ; cz++) {
                                if (!sl.hasChunk(cx, cz)) continue;
                                var chunk = sl.getChunk(cx, cz);
                                for (var entry : chunk.getBlockEntities().entrySet()) {
                                    BlockPos pos = entry.getKey();
                                    if (pos.distSqr(center) > 24.0 * 24.0) continue;
                                    if (AmcpContainer.isAnyContainer(sl, pos)) {
                                        String id = BuiltInRegistries.BLOCK
                                                .getKey(sl.getBlockState(pos).getBlock()).toString();
                                        if (AmcpContainer.isUnopenedLootContainer(sl, pos, bot)
                                                && !knownContainers.contains(pos)) {
                                            id += "[未探索!]";
                                        }
                                        map.put(pos.immutable(), id);
                                    }
                                }
                            }
                        }
                        return map;
                    }, 2_000L, Map.of());
            for (var e : scanned.entrySet()) {
                found.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        if (found.isEmpty()) return view == null ? "还没有世界状态" : "附近没有看到容器";
        Vec3 origin = current != null ? current.position()
                : (view != null && view.self() != null ? view.self().pos() : Vec3.ZERO);
        var sorted = found.entrySet().stream()
                .sorted(Comparator.comparingDouble(e -> e.getKey().getCenter().distanceToSqr(origin)))
                .limit(12)
                .toList();
        StringBuilder out = new StringBuilder("附近容器:");
        for (var e : sorted) {
            double d = Math.sqrt(e.getKey().getCenter().distanceToSqr(origin));
            out.append(' ').append(e.getValue()).append('@')
                    .append(e.getKey().getX()).append(',').append(e.getKey().getY())
                    .append(',').append(e.getKey().getZ())
                    .append("(d=").append(Math.round(d * 10) / 10.0).append(')');
        }
        return out.toString();
    }

    public static BlockPos findNearestContainerAround(ServerLevel level, BlockPos center, int horiz, int vert) {
        if (level == null || center == null) return null;
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(
                center.offset(-horiz, -vert, -horiz), center.offset(horiz, vert, horiz))) {
            if (!AmcpContainer.isStorageContainer(level, p)) continue;
            double d = p.distSqr(center);
            if (d < bestDist) {
                bestDist = d;
                best = p.immutable();
            }
        }
        return best;
    }

    public void reset() {
        ServerPlayer body = owner.body();
        if (body != null && body.containerMenu != null && body.containerMenu != body.inventoryMenu) {
            AmcpContainer.close(body);
        }
    }
}
