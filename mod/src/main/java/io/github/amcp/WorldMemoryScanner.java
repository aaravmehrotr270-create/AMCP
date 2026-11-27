package io.github.amcp;

import io.github.amcp.memory.ContainerMemory;
import io.github.amcp.memory.MemoryStore;
import io.github.amcp.memory.PlaceMemory;
import io.github.amcp.snapshot.EventJournal;
import io.github.amcp.snapshot.EventKind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SpawnerBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Periodically scans loaded surroundings on the server thread to refresh per-character
 * World Memory (beds, workstations, containers, unopened loot chests, Tier-S blocks)
 * and prune removed landmarks. Time-sliced at most 2 chunks per tick to avoid server stalls.
 */
public final class WorldMemoryScanner {
    private static final int SCAN_RADIUS = 24;
    private static final int VERTICAL_RADIUS = 10;
    private static final double PRUNE_RADIUS_SQR = 32.0 * 32.0;
    private static final int MAX_TRACKED_KEYS = 256;
    private static final int CHUNKS_PER_TICK = 2;

    private record ScanContext(String dim,
                               BlockPos center,
                               BlockPos respawnPos,
                               long nowMs,
                               Map<String, PlaceMemory> existingPlaces,
                               Set<BlockPos> knownContainers,
                               Set<BlockPos> seenBeds) {
    }

    private final CharacterContext owner;
    private final Set<String> announcedPois = new LinkedHashSet<>();
    private final Set<String> announcedDropKeys = new LinkedHashSet<>();
    private final Deque<ChunkPos> pendingChunks = new ArrayDeque<>();
    private ScanContext activeScan;
    private long nextScanTick;
    private long lastFullScanTick = Long.MIN_VALUE / 2;
    private BlockPos lastScanCenter;

    public WorldMemoryScanner(CharacterContext owner) {
        this.owner = owner;
    }

    public void tick(long nowTicks) {
        ServerPlayer body = owner.body();
        MemoryStore store = owner.memory();
        if (body == null || !body.isAlive() || store == null
                || !(body.level() instanceof ServerLevel level)) {
            pendingChunks.clear();
            activeScan = null;
            return;
        }
        if (!pendingChunks.isEmpty() && activeScan != null && activeScan.dim().equals(level.dimension().location().toString())) {
            int budget = CHUNKS_PER_TICK;
            while (budget-- > 0 && !pendingChunks.isEmpty()) {
                ChunkPos cp = pendingChunks.pollFirst();
                scanSingleChunk(store, level, activeScan, cp, nowTicks);
            }
            if (pendingChunks.isEmpty()) {
                activeScan = null;
            }
            return;
        }
        if (nowTicks < nextScanTick) return;
        PuppetDriver driver = owner.driver();
        if (driver != null && driver.isPathing() && nowTicks - lastFullScanTick < 300L) {
            nextScanTick = nowTicks + 40L;
            return;
        }
        nextScanTick = nowTicks + 100L;
        BlockPos center = body.blockPosition();
        if (lastScanCenter != null && center.distSqr(lastScanCenter) < 4.0
                && nowTicks - lastFullScanTick < 200L) {
            return;
        }
        lastScanCenter = center.immutable();
        lastFullScanTick = nowTicks;
        String dim = level.dimension().location().toString();
        long nowMs = System.currentTimeMillis();
        BlockPos respawnPos = body.getRespawnPosition();

        pruneMissingMemories(store, level, dim, center, body);
        scanValuableDrops(level, body, center, nowTicks);

        Map<String, PlaceMemory> existingPlaces = new HashMap<>();
        for (var p : store.places()) {
            if (p != null && p.name() != null) {
                existingPlaces.put(p.name(), p);
            }
        }
        activeScan = new ScanContext(dim, center.immutable(), respawnPos, nowMs,
                existingPlaces, knownContainerPositions(store, dim), new HashSet<>());
        pendingChunks.clear();
        int cMinX = (center.getX() - SCAN_RADIUS) >> 4;
        int cMaxX = (center.getX() + SCAN_RADIUS) >> 4;
        int cMinZ = (center.getZ() - SCAN_RADIUS) >> 4;
        int cMaxZ = (center.getZ() + SCAN_RADIUS) >> 4;
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                pendingChunks.addLast(new ChunkPos(cx, cz));
            }
        }
        int initialBudget = CHUNKS_PER_TICK;
        while (initialBudget-- > 0 && !pendingChunks.isEmpty()) {
            scanSingleChunk(store, level, activeScan, pendingChunks.pollFirst(), nowTicks);
        }
        if (pendingChunks.isEmpty()) {
            activeScan = null;
        }
    }

    private static Set<BlockPos> knownContainerPositions(MemoryStore store, String dim) {
        Set<BlockPos> known = new HashSet<>();
        for (var c : store.containers()) {
            if (dim.equals(c.dimension())) {
                known.add(new BlockPos(c.x(), c.y(), c.z()));
            }
        }
        return known;
    }

    private static void pruneMissingMemories(MemoryStore store, ServerLevel level,
                                             String dim, BlockPos center, ServerPlayer viewer) {
        Set<BlockPos> knownContainers = knownContainerPositions(store, dim);
        for (var p : store.places()) {
            if (!dim.equals(p.dimension()) || p.kind() == null) continue;
            BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
            if (!level.isLoaded(pos) || pos.distSqr(center) > PRUNE_RADIUS_SQR) continue;
            var liveState = level.getBlockState(pos);
            Block block = liveState.getBlock();
            if (p.kind().startsWith("bed")) {
                if (!(block instanceof BedBlock)) {
                    store.forgetPlace(p.name());
                }
            } else if (p.kind().startsWith("workstation:")) {
                String actualWorkstation = ModpackRegistryAdapter.workstationShortName(level, pos, liveState);
                String expectedWorkstation = p.kind().substring("workstation:".length());
                if (!expectedWorkstation.equals(actualWorkstation)) {
                    store.forgetPlace(p.name());
                }
            } else if ("poi:unexplored_chest".equals(p.kind())) {
                if (liveState.isAir()
                        || !AmcpContainer.isAnyContainer(level, pos)
                        || knownContainers.contains(pos)
                        || !AmcpContainer.isUnopenedLootContainer(level, pos, viewer)) {
                    store.forgetPlace(p.name());
                }
            } else if ("poi:modpack_block".equals(p.kind())) {
                if (liveState.isAir()
                        || ModpackSalienceEngine.classifyBlock(level, pos, liveState, level.getBlockEntity(pos))
                        != ModpackSalienceEngine.SalienceTier.TIER_S) {
                    store.forgetPlace(p.name());
                }
            }
        }
        for (var c : store.containers()) {
            if (!dim.equals(c.dimension())) continue;
            BlockPos pos = new BlockPos(c.x(), c.y(), c.z());
            if (level.isLoaded(pos) && pos.distSqr(center) <= PRUNE_RADIUS_SQR
                    && !AmcpContainer.isAnyContainer(level, pos)) {
                store.forgetContainer(dim, c.x(), c.y(), c.z());
            }
        }
    }

    private void scanSingleChunk(MemoryStore store, ServerLevel level, ScanContext ctx,
                                 ChunkPos cp, long nowTicks) {
        if (!level.hasChunk(cp.x, cp.z)) return;
        LevelChunk chunk = level.getChunkSource().getChunkNow(cp.x, cp.z);
        if (chunk == null) return;

        BlockPos center = ctx.center();
        String dim = ctx.dim();
        long nowMs = ctx.nowMs();
        Map<String, PlaceMemory> existingPlaces = ctx.existingPlaces();
        Set<BlockPos> knownContainers = ctx.knownContainers();
        Set<BlockPos> seenBeds = ctx.seenBeds();
        BlockPos respawnPos = ctx.respawnPos();
        int minY = Math.max(level.getMinBuildHeight(), center.getY() - VERTICAL_RADIUS);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, center.getY() + VERTICAL_RADIUS);
        int minSec = level.getMinSection();
        int rSq = SCAN_RADIUS * SCAN_RADIUS;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        // 1. Containers & BlockEntity workstations (O(#blockEntities), never scans stone/dirt)
        for (BlockPos pos : chunk.getBlockEntities().keySet()) {
            if (pos.distSqr(center) > rSq) continue;
            if (AmcpContainer.isAnyContainer(level, pos)) {
                if (AmcpContainer.isUnopenedLootContainer(level, pos, owner.body())) {
                    if (!knownContainers.contains(pos)) {
                        String blockId = BuiltInRegistries.BLOCK
                                .getKey(level.getBlockState(pos).getBlock()).toString();
                        String name = "未探索容器@" + pos.toShortString();
                        rememberPlaceIfChanged(store, existingPlaces, new PlaceMemory(
                                name, dim, pos.getX(), pos.getY(), pos.getZ(),
                                "poi:unexplored_chest", nowMs));
                        String poiKey = dim + ":chest:" + pos.toShortString();
                        if (rememberBounded(announcedPois, poiKey)) {
                            emitDiscovery(nowTicks, "discover_chest:" + pos.toShortString(),
                                    "附近发现未探索战利品容器 " + blockId + " @(" + pos.toShortString()
                                            + ")，可用 readContainer 查看模组战利品/补给");
                        }
                    }
                } else {
                    var contents = AmcpContainer.peekContents(level, pos);
                    if (contents != null) {
                        store.rememberContainer(new ContainerMemory(
                                dim, pos.getX(), pos.getY(), pos.getZ(), contents, nowMs));
                    }
                }
            } else {
                BlockState state = chunk.getBlockState(pos);
                BlockEntity be = chunk.getBlockEntity(pos);
                String ws = ModpackRegistryAdapter.workstationShortName(level, pos, state);
                if (ws != null) {
                    String name = ws + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
                    rememberPlaceIfChanged(store, existingPlaces, new PlaceMemory(
                            name, dim, pos.getX(), pos.getY(), pos.getZ(),
                            "workstation:" + ws, nowMs));
                }
                maybeRecordTierSBlock(store, existingPlaces, level, dim, center, pos, state, be, ws != null, nowMs, nowTicks);
            }
        }

        // 2. Beds & non-BE workstations/Tier-S landmarks (palette-pruned per 16x16x16 section)
        LevelChunkSection[] sections = chunk.getSections();
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        for (int si = 0; si < sections.length; si++) {
            int secBottomY = (minSec + si) << 4;
            int secTopY = secBottomY + 15;
            if (secTopY < minY || secBottomY > maxY) continue;
            LevelChunkSection sec = sections[si];
            if (sec == null || sec.hasOnlyAir() || !sec.maybeHas(WorldMemoryScanner::isLandmarkCandidate)) {
                continue;
            }
            for (int ly = 0; ly < 16; ly++) {
                int wy = secBottomY + ly;
                if (wy < minY || wy > maxY) continue;
                for (int lz = 0; lz < 16; lz++) {
                    int wz = baseZ + lz;
                    if (Math.abs(wz - center.getZ()) > SCAN_RADIUS) continue;
                    for (int lx = 0; lx < 16; lx++) {
                        int wx = baseX + lx;
                        if (Math.abs(wx - center.getX()) > SCAN_RADIUS) continue;
                        BlockState state = sec.getBlockState(lx, ly, lz);
                        if (state.isAir()) continue;
                        Block block = state.getBlock();
                        if (block instanceof BedBlock) {
                            cursor.set(wx, wy, wz);
                            BlockPos head = BedSupport.bedHeadAt(level, cursor);
                            if (head != null && seenBeds.add(head)) {
                                boolean isRespawn = head.equals(respawnPos);
                                String name = (isRespawn ? "绑定床@" : "床@")
                                        + head.getX() + "," + head.getY() + "," + head.getZ();
                                rememberPlaceIfChanged(store, existingPlaces, new PlaceMemory(
                                        name, dim, head.getX(), head.getY(), head.getZ(),
                                        isRespawn ? "bed_respawn" : "bed", nowMs));
                            }
                        } else if (!state.hasBlockEntity()) {
                            String ws = ModpackRegistryAdapter.workstationShortName(block);
                            if (ws != null) {
                                String name = ws + "@" + wx + "," + wy + "," + wz;
                                rememberPlaceIfChanged(store, existingPlaces, new PlaceMemory(
                                        name, dim, wx, wy, wz,
                                        "workstation:" + ws, nowMs));
                            }
                            cursor.set(wx, wy, wz);
                            maybeRecordTierSBlock(store, existingPlaces, level, dim, center, cursor, state,
                                    null, ws != null, nowMs, nowTicks);
                        }
                    }
                }
            }
        }
    }

    private static void rememberPlaceIfChanged(MemoryStore store, Map<String, PlaceMemory> existingPlaces,
                                               PlaceMemory place) {
        PlaceMemory prev = existingPlaces.get(place.name());
        if (prev != null
                && Objects.equals(prev.dimension(), place.dimension())
                && prev.x() == place.x()
                && prev.y() == place.y()
                && prev.z() == place.z()
                && Objects.equals(prev.kind(), place.kind())) {
            return;
        }
        store.rememberPlace(place);
        existingPlaces.put(place.name(), place);
    }

    private void maybeRecordTierSBlock(MemoryStore store, Map<String, PlaceMemory> existingPlaces,
                                       ServerLevel level, String dim,
                                       BlockPos center, BlockPos pos, BlockState state,
                                       BlockEntity be, boolean alreadyWorkstation,
                                       long nowMs, long nowTicks) {
        if (state.getBlock() instanceof BedBlock) return;
        if (ModpackSalienceEngine.classifyBlock(level, pos, state, be)
                != ModpackSalienceEngine.SalienceTier.TIER_S) {
            return;
        }
        ResourceLocation blockKey = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String ns = blockKey.getNamespace();
        String path = blockKey.getPath().toLowerCase(Locale.ROOT);
        boolean isModded = !"minecraft".equals(ns);
        boolean notable = isModded
                || state.getBlock() instanceof SpawnerBlock
                || state.getBlock() == Blocks.ENCHANTING_TABLE
                || path.contains("altar");
        if (!notable) return;
        if (!alreadyWorkstation) {
            String name = "关键方块:" + blockKey.getPath() + "@" + pos.toShortString();
            rememberPlaceIfChanged(store, existingPlaces, new PlaceMemory(
                    name, dim, pos.getX(), pos.getY(), pos.getZ(),
                    "poi:modpack_block", nowMs));
        }
        if (pos.distSqr(center) <= 20.0 * 20.0) {
            String poiKey = dim + ":block:" + pos.toShortString();
            if (rememberBounded(announcedPois, poiKey)) {
                emitDiscovery(nowTicks, "discover_block:" + pos.toShortString(),
                        "附近发现特殊/模组关键方块 " + blockKey + " @(" + pos.toShortString()
                                + ")，可用 interactAt(\"inspect\"/\"use\") 或 surveyArea(32) 进一步确认");
            }
        }
    }

    private void scanValuableDrops(ServerLevel level, ServerPlayer body, BlockPos center, long nowTicks) {
        AABB box = new AABB(center).inflate(16.0);
        for (ItemEntity ie : level.getEntitiesOfClass(ItemEntity.class, box,
                e -> e.isAlive() && !e.getItem().isEmpty())) {
            ItemStack st = ie.getItem();
            String tag = ModpackSalienceEngine.describeItemValueTag(body, st);
            if (tag.isEmpty()) continue;
            ResourceLocation itemKey = BuiltInRegistries.ITEM.getKey(st.getItem());
            String dropKey = itemKey + "#" + ie.getId();
            if (rememberBounded(announcedDropKeys, dropKey)) {
                BlockPos p = ie.blockPosition();
                emitDiscovery(nowTicks, "valuable_drop:" + dropKey,
                        "发现高价值掉落物 " + itemKey + "x" + st.getCount() + " " + tag + " @(" + p.toShortString() + ")");
            }
        }
    }

    private void emitDiscovery(long nowTicks, String eventType, String detail) {
        EventJournal journal = owner.journal();
        if (journal == null) return;
        journal.append(nowTicks, EventKind.ITEM_DROPPED_NEARBY, detail, Map.of("type", eventType));
    }

    private static boolean rememberBounded(Set<String> tracked, String key) {
        if (!tracked.add(key)) return false;
        while (tracked.size() > MAX_TRACKED_KEYS) {
            Iterator<String> it = tracked.iterator();
            if (!it.hasNext()) break;
            it.next();
            it.remove();
        }
        return true;
    }

    static boolean isLandmarkCandidate(BlockState state) {
        if (state == null || state.isAir()) return false;
        Block block = state.getBlock();
        if (block == Blocks.BOOKSHELF) return false;
        if (block instanceof BedBlock || ModpackRegistryAdapter.workstationShortName(block) != null) {
            return true;
        }
        if (ModpackSalienceEngine.classifyBlock(null, null, state, null)
                == ModpackSalienceEngine.SalienceTier.TIER_S) {
            return true;
        }
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
        return !"minecraft".equals(key.getNamespace())
                && key.getPath().toLowerCase(Locale.ROOT).contains("bookshelf");
    }

    public void reset() {
        announcedPois.clear();
        announcedDropKeys.clear();
        pendingChunks.clear();
        activeScan = null;
        nextScanTick = 0L;
        lastFullScanTick = Long.MIN_VALUE / 2;
        lastScanCenter = null;
    }
}
