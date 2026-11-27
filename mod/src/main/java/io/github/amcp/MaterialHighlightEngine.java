package io.github.amcp;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Per-character unlimited multi-material highlight/radar engine (Vx4).
 *
 * The AI mounts any set of needed/uncommon items, blocks, #tags, or entity types;
 * this engine maintains a palette-accelerated loaded-chunk radar + entity/drop sweep
 * and returns sorted real coordinates (and feeds &lt;HIGHLIGHT_RADAR&gt;).
 */
public final class MaterialHighlightEngine {
    public static final int DEFAULT_RADIUS = 32;
    public static final int MIN_RADIUS = 8;
    public static final int MAX_RADIUS = 64;
    public static final List<String> DEFAULT_AUTO_TARGETS = List.of("#c:ores", "#waystones:*");
    private static final int IMMEDIATE_SCAN_RADIUS = 32;
    private static final int MAX_CACHED_BLOCKS_PER_TARGET = 48;
    private static final int CHUNKS_PER_TICK = 1;
    private static final long RESCAN_COOLDOWN_TICKS = 400L;
    private static final long CHUNK_REUSE_TICKS = 300L;

    private static final class WatchEntry {
        final ModpackRegistryAdapter.TargetSpec spec;
        final Map<BlockPos, Long> cachedBlocks = new LinkedHashMap<>();

        WatchEntry(ModpackRegistryAdapter.TargetSpec spec) {
            this.spec = spec;
        }
    }

    private final Map<String, WatchEntry> watchlist = new LinkedHashMap<>();
    private final Deque<ChunkPos> pendingChunks = new ArrayDeque<>();
    private final Set<ChunkPos> queuedChunkSet = new LinkedHashSet<>();
    private final Map<ChunkPos, Long> scannedChunkTicks = new LinkedHashMap<>();

    private int activeRadius = DEFAULT_RADIUS;
    private BlockPos lastScanCenter;
    private String lastMountedDimension;
    private long nextRescanTick;
    private volatile String cachedRadarSummary = "";

    public synchronized String watch(ServerPlayer bot, List<String> rawTargets, int radius) {
        if (rawTargets == null || rawTargets.isEmpty()) {
            return "请至少指定一种要高亮挂载的材料（支持物品ID、方块ID、#标签 或 entity:实体名）";
        }
        int clamped = radius <= 0 ? DEFAULT_RADIUS : Math.max(MIN_RADIUS, Math.min(radius, MAX_RADIUS));
        this.activeRadius = Math.max(this.activeRadius, clamped);

        List<String> added = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        boolean addedNewTarget = false;
        for (String raw : rawTargets) {
            if (raw == null || raw.isBlank()) continue;
            ModpackRegistryAdapter.TargetSpec spec = ModpackRegistryAdapter.resolveTargetSpec(raw);
            if (spec.isEmpty()) {
                invalid.add(raw.strip());
                continue;
            }
            if (watchlist.putIfAbsent(spec.canonicalKey(), new WatchEntry(spec)) == null) {
                addedNewTarget = true;
            }
            added.add(spec.canonicalKey());
        }
        if (added.isEmpty()) {
            return "未能解析任何高亮目标: " + String.join(", ", invalid);
        }
        if (addedNewTarget) {
            scannedChunkTicks.clear();
        }

        if (bot != null && bot.level() instanceof ServerLevel level) {
            BlockPos center = bot.blockPosition();
            if (hasBlockWatchers()) {
                scanLocalImmediate(level, center, Math.min(this.activeRadius, IMMEDIATE_SCAN_RADIUS), level.getGameTime());
                enqueueChunksAround(center, this.activeRadius, level.getGameTime(), true);
            }
            refreshRadarSummary(bot);
            String queryText = renderHits(bot, null, 4, true);
            String warn = invalid.isEmpty() ? "" : "\n未识别跳过: " + String.join(", ", invalid);
            return "高亮引擎已挂载 " + added.size() + " 项（当前共追踪 " + watchlist.size()
                    + " 项，半径 " + this.activeRadius + " 格）:\n" + queryText + warn;
        }
        refreshRadarSummary(bot);
        return "高亮引擎已挂载 " + String.join(", ", added) + "（当前共 " + watchlist.size() + " 项）";
    }

    public synchronized String unwatch(ServerPlayer bot, List<String> rawTargets) {
        if (watchlist.isEmpty()) {
            cachedRadarSummary = "";
            return "高亮引擎当前没有挂载任何目标";
        }
        boolean clearAll = rawTargets == null || rawTargets.isEmpty();
        if (!clearAll) {
            for (String s : rawTargets) {
                if (s == null) continue;
                String t = s.strip().toLowerCase(Locale.ROOT);
                if ("*".equals(t) || "all".equals(t) || "全部".equals(t)) {
                    clearAll = true;
                    break;
                }
            }
        }
        if (clearAll) {
            int prev = watchlist.size();
            reset();
            return "已清空高亮引擎全部 " + prev + " 个挂载目标";
        }
        List<String> removed = new ArrayList<>();
        for (String raw : rawTargets) {
            if (raw == null || raw.isBlank()) continue;
            String clean = raw.strip();
            if (watchlist.remove(clean) != null) {
                removed.add(clean);
                continue;
            }
            ModpackRegistryAdapter.TargetSpec spec = ModpackRegistryAdapter.resolveTargetSpec(clean);
            if (!spec.canonicalKey().isBlank() && watchlist.remove(spec.canonicalKey()) != null) {
                removed.add(spec.canonicalKey());
                continue;
            }
            String lower = clean.toLowerCase(Locale.ROOT);
            String matchedKey = null;
            for (var e : watchlist.entrySet()) {
                if (e.getKey().equalsIgnoreCase(clean) || e.getValue().spec.displayName().equalsIgnoreCase(clean)
                        || e.getKey().endsWith(":" + lower)) {
                    matchedKey = e.getKey();
                    break;
                }
            }
            if (matchedKey != null) {
                watchlist.remove(matchedKey);
                removed.add(matchedKey);
            }
        }
        refreshRadarSummary(bot);
        if (removed.isEmpty()) {
            return "高亮引擎未找到匹配目标，当前仍在追踪: " + String.join(", ", watchlist.keySet());
        }
        return "已取消高亮挂载: " + String.join(", ", removed)
                + (watchlist.isEmpty() ? "（追踪列表已清空）" : "；剩余: " + String.join(", ", watchlist.keySet()));
    }

    public synchronized String query(ServerPlayer bot, String optionalFilter, int maxPerTarget) {
        if (watchlist.isEmpty()) {
            return "高亮引擎当前为空，请先用 highlightWatch 挂载需要查找的材料/标签/实体";
        }
        if (bot == null || !(bot.level() instanceof ServerLevel level)) {
            return "高亮引擎等待世界就绪（已挂载: " + String.join(", ", watchlist.keySet()) + "）";
        }
        int limit = maxPerTarget <= 0 ? 6 : Math.max(1, Math.min(maxPerTarget, 16));
        pruneStaleBlocks(level, bot.blockPosition(), level.getGameTime());
        if (pendingChunks.size() > 0 && cachedBlockTotal() == 0) {
            scanLocalImmediate(level, bot.blockPosition(), Math.min(activeRadius, IMMEDIATE_SCAN_RADIUS), level.getGameTime());
        }
        refreshRadarSummary(bot);
        return renderHits(bot, optionalFilter, limit, true);
    }

    /** Quietly mounts targets into the watchlist without blocking on an immediate full local scan. */
    public synchronized int watchQuiet(ServerPlayer bot, List<String> rawTargets, int radius) {
        if (rawTargets == null || rawTargets.isEmpty()) return 0;
        int clamped = radius <= 0 ? DEFAULT_RADIUS : Math.max(MIN_RADIUS, Math.min(radius, MAX_RADIUS));
        this.activeRadius = Math.max(this.activeRadius, clamped);

        int addedCount = 0;
        for (String raw : rawTargets) {
            if (raw == null || raw.isBlank()) continue;
            ModpackRegistryAdapter.TargetSpec spec = ModpackRegistryAdapter.resolveTargetSpec(raw);
            if (spec.isEmpty()) continue;
            if (watchlist.putIfAbsent(spec.canonicalKey(), new WatchEntry(spec)) == null) {
                addedCount++;
            }
        }
        if (addedCount > 0) {
            scannedChunkTicks.clear();
            if (bot != null && bot.level() instanceof ServerLevel level && hasBlockWatchers()) {
                enqueueChunksAround(bot.blockPosition(), this.activeRadius, level.getGameTime(), true);
            }
            refreshRadarSummary(bot);
        }
        return addedCount;
    }

    /** Automatically mounts default modpack radar targets on world join or dimension change. */
    public synchronized int ensureDefaultWatchlist(ServerPlayer bot) {
        if (bot == null || !(bot.level() instanceof ServerLevel level)) return 0;
        String dimId = level.dimension().location().toString();
        if (dimId.equals(lastMountedDimension)) return 0;
        if (lastMountedDimension != null) {
            for (WatchEntry entry : watchlist.values()) {
                entry.cachedBlocks.clear();
            }
            pendingChunks.clear();
            queuedChunkSet.clear();
            scannedChunkTicks.clear();
            lastScanCenter = null;
        }
        lastMountedDimension = dimId;
        return watchQuiet(bot, DEFAULT_AUTO_TARGETS, DEFAULT_RADIUS);
    }

    public synchronized void tick(ServerPlayer bot, long serverTick) {
        tick(bot, serverTick, false);
    }

    public synchronized void tick(ServerPlayer bot, long serverTick, boolean deferChunkScan) {
        if (watchlist.isEmpty() || bot == null || !(bot.level() instanceof ServerLevel level)) {
            if (watchlist.isEmpty() && !cachedRadarSummary.isEmpty()) cachedRadarSummary = "";
            return;
        }
        BlockPos center = bot.blockPosition();
        boolean trackBlocks = hasBlockWatchers();
        if (trackBlocks) {
            if (lastScanCenter == null || center.distSqr(lastScanCenter) >= 100.0
                    || (pendingChunks.isEmpty() && serverTick >= nextRescanTick)) {
                enqueueChunksAround(center, activeRadius, serverTick, false);
                nextRescanTick = serverTick + RESCAN_COOLDOWN_TICKS;
            }
            int scanned = 0;
            if (!deferChunkScan) {
                while (!pendingChunks.isEmpty() && scanned < CHUNKS_PER_TICK) {
                    ChunkPos cp = pendingChunks.pollFirst();
                    queuedChunkSet.remove(cp);
                    if (cp == null || !level.hasChunk(cp.x, cp.z)) continue;
                    LevelChunk chunk = level.getChunkSource().getChunkNow(cp.x, cp.z);
                    if (chunk != null) {
                        scanChunk(level, chunk, center, activeRadius, serverTick);
                        scannedChunkTicks.put(cp, serverTick);
                    }
                    scanned++;
                }
            }
            if (serverTick % 40L == 0L || (pendingChunks.isEmpty() && scanned > 0)) {
                pruneStaleBlocks(level, center, serverTick);
                refreshRadarSummary(bot);
            }
        } else {
            pendingChunks.clear();
            queuedChunkSet.clear();
            if (serverTick % 40L == 0L) {
                refreshRadarSummary(bot);
            }
        }
    }

    public synchronized BlockPos nearestBlockHit(ServerPlayer bot, String targetQuery) {
        if (bot == null || !(bot.level() instanceof ServerLevel level) || targetQuery == null || targetQuery.isBlank()) {
            return null;
        }
        ModpackRegistryAdapter.TargetSpec spec = ModpackRegistryAdapter.resolveTargetSpec(targetQuery);
        if (spec.isEmpty()) return null;
        WatchEntry existing = watchlist.get(spec.canonicalKey());
        if (existing != null) {
            pruneEntry(level, existing, bot.blockPosition());
            BlockPos best = closestBlock(existing, bot.position());
            if (best != null) return best;
        }
        // Bounded immediate local probe without altering persistent watchlist if not watched yet.
        WatchEntry temp = new WatchEntry(spec);
        scanImmediateForSingle(level, bot.blockPosition(), Math.min(24, activeRadius), temp, level.getGameTime());
        return closestBlock(temp, bot.position());
    }

    public synchronized String radarSummary() {
        return cachedRadarSummary;
    }

    /** Immediately drops a broken/updated block coordinate so radar and highlightQuery never lag behind edits. */
    public synchronized void invalidateBlock(BlockPos pos) {
        invalidateBlock(null, null, pos);
    }

    /** Immediately drops a broken/updated block coordinate and refreshes radarSummary if level/bot provided. */
    public synchronized void invalidateBlock(ServerLevel level, ServerPlayer bot, BlockPos pos) {
        if (pos == null || watchlist.isEmpty()) return;
        boolean changed = false;
        for (WatchEntry entry : watchlist.values()) {
            if (entry.cachedBlocks.remove(pos) != null) {
                changed = true;
            }
        }
        if (changed) {
            if (bot != null && (level != null || bot.level() instanceof ServerLevel)) {
                refreshRadarSummary(bot);
            } else {
                nextRescanTick = 0L;
            }
        }
    }

    public synchronized int watchedCount() {
        return watchlist.size();
    }

    public synchronized void reset() {
        watchlist.clear();
        pendingChunks.clear();
        queuedChunkSet.clear();
        scannedChunkTicks.clear();
        activeRadius = DEFAULT_RADIUS;
        lastScanCenter = null;
        lastMountedDimension = null;
        nextRescanTick = 0L;
        cachedRadarSummary = "";
    }

    private boolean hasBlockWatchers() {
        for (WatchEntry entry : watchlist.values()) {
            if (!entry.spec.blocks().isEmpty() || entry.spec.blockTag() != null) {
                return true;
            }
        }
        return false;
    }

    private boolean hasEntityOrItemWatchers() {
        for (WatchEntry entry : watchlist.values()) {
            if (!entry.spec.entities().isEmpty() || !entry.spec.items().isEmpty() || entry.spec.itemTag() != null) {
                return true;
            }
        }
        return false;
    }

    private void enqueueChunksAround(BlockPos center, int radius, long gameTime, boolean forceRescan) {
        this.lastScanCenter = center.immutable();
        int cMinX = (center.getX() - radius) >> 4;
        int cMaxX = (center.getX() + radius) >> 4;
        int cMinZ = (center.getZ() - radius) >> 4;
        int cMaxZ = (center.getZ() + radius) >> 4;
        scannedChunkTicks.entrySet().removeIf(e -> gameTime - e.getValue() > 600L);
        List<ChunkPos> ordered = new ArrayList<>();
        int pcx = center.getX() >> 4;
        int pcz = center.getZ() >> 4;
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                ChunkPos cp = new ChunkPos(cx, cz);
                if (!forceRescan) {
                    Long lastTick = scannedChunkTicks.get(cp);
                    if (lastTick != null && gameTime - lastTick < CHUNK_REUSE_TICKS) {
                        continue;
                    }
                }
                ordered.add(cp);
            }
        }
        ordered.sort(Comparator.comparingInt(cp -> (cp.x - pcx) * (cp.x - pcx) + (cp.z - pcz) * (cp.z - pcz)));
        pendingChunks.clear();
        queuedChunkSet.clear();
        for (ChunkPos cp : ordered) {
            pendingChunks.addLast(cp);
            queuedChunkSet.add(cp);
        }
    }

    private void scanLocalImmediate(ServerLevel level, BlockPos center, int radius, long gameTime) {
        int cMinX = (center.getX() - radius) >> 4;
        int cMaxX = (center.getX() + radius) >> 4;
        int cMinZ = (center.getZ() - radius) >> 4;
        int cMaxZ = (center.getZ() + radius) >> 4;
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk != null) {
                    scanChunk(level, chunk, center, radius, gameTime);
                    scannedChunkTicks.put(chunk.getPos(), gameTime);
                }
            }
        }
    }

    private void scanImmediateForSingle(ServerLevel level, BlockPos center, int radius,
                                        WatchEntry entry, long gameTime) {
        int cMinX = (center.getX() - radius) >> 4;
        int cMaxX = (center.getX() + radius) >> 4;
        int cMinZ = (center.getZ() - radius) >> 4;
        int cMaxZ = (center.getZ() + radius) >> 4;
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk != null) {
                    scanChunkEntries(level, chunk, center, radius, List.of(entry),
                            entry.spec::matchesBlock, gameTime);
                }
            }
        }
    }

    private void scanChunk(ServerLevel level, LevelChunk chunk, BlockPos center, int radius, long gameTime) {
        if (watchlist.isEmpty()) return;
        List<WatchEntry> blockWatchers = new ArrayList<>();
        for (WatchEntry entry : watchlist.values()) {
            if (!entry.spec.blocks().isEmpty() || entry.spec.blockTag() != null) {
                blockWatchers.add(entry);
            }
        }
        if (blockWatchers.isEmpty()) return;
        Predicate<BlockState> anyMatcher = state -> {
            if (state == null || state.isAir()) return false;
            for (WatchEntry w : blockWatchers) {
                if (w.spec.matchesBlock(state)) return true;
            }
            return false;
        };
        scanChunkEntries(level, chunk, center, radius, blockWatchers, anyMatcher, gameTime);
    }

    private static void scanChunkEntries(ServerLevel level, LevelChunk chunk, BlockPos center, int radius,
                                         List<WatchEntry> entries, Predicate<BlockState> anyMatcher, long gameTime) {
        int rSq = radius * radius;
        int minY = Math.max(level.getMinBuildHeight(), center.getY() - radius);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, center.getY() + radius);
        int minSec = level.getMinSection();
        LevelChunkSection[] sections = chunk.getSections();
        int baseX = chunk.getPos().getMinBlockX();
        int baseZ = chunk.getPos().getMinBlockZ();
        for (int si = 0; si < sections.length; si++) {
            int secBottomY = (minSec + si) << 4;
            int secTopY = secBottomY + 15;
            if (secTopY < minY || secBottomY > maxY) continue;
            LevelChunkSection sec = sections[si];
            if (sec == null || sec.hasOnlyAir() || !sec.maybeHas(anyMatcher)) continue;
            for (int ly = 0; ly < 16; ly++) {
                int wy = secBottomY + ly;
                if (wy < minY || wy > maxY) continue;
                int dy = wy - center.getY();
                int dySq = dy * dy;
                for (int lz = 0; lz < 16; lz++) {
                    int wz = baseZ + lz;
                    int dz = wz - center.getZ();
                    int dyzSq = dySq + dz * dz;
                    if (dyzSq > rSq) continue;
                    for (int lx = 0; lx < 16; lx++) {
                        int wx = baseX + lx;
                        int dx = wx - center.getX();
                        if (dx * dx + dyzSq > rSq) continue;
                        BlockState state = sec.getBlockState(lx, ly, lz);
                        if (state.isAir()) continue;
                        for (WatchEntry entry : entries) {
                            if (entry.spec.matchesBlock(state)) {
                                BlockPos imm = new BlockPos(wx, wy, wz);
                                entry.cachedBlocks.put(imm, gameTime);
                                trimCachedBlocks(entry, center);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void trimCachedBlocks(WatchEntry entry, BlockPos center) {
        if (entry.cachedBlocks.size() <= MAX_CACHED_BLOCKS_PER_TARGET * 2) return;
        List<BlockPos> sorted = new ArrayList<>(entry.cachedBlocks.keySet());
        sorted.sort(Comparator.comparingDouble(p -> p.distSqr(center)));
        Map<BlockPos, Long> kept = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(MAX_CACHED_BLOCKS_PER_TARGET, sorted.size()); i++) {
            BlockPos p = sorted.get(i);
            kept.put(p, entry.cachedBlocks.get(p));
        }
        entry.cachedBlocks.clear();
        entry.cachedBlocks.putAll(kept);
    }

    private void pruneStaleBlocks(ServerLevel level, BlockPos center, long gameTime) {
        for (WatchEntry entry : watchlist.values()) {
            pruneEntry(level, entry, center);
        }
    }

    private void pruneEntry(ServerLevel level, WatchEntry entry, BlockPos center) {
        double maxDistSq = (double) (activeRadius + 12) * (activeRadius + 12);
        var it = entry.cachedBlocks.entrySet().iterator();
        while (it.hasNext()) {
            BlockPos pos = it.next().getKey();
            if (pos.distSqr(center) > maxDistSq || !level.isLoaded(pos)) {
                it.remove();
                continue;
            }
            if (!entry.spec.matchesBlock(level.getBlockState(pos))) {
                it.remove();
            }
        }
    }

    private int cachedBlockTotal() {
        int n = 0;
        for (WatchEntry e : watchlist.values()) n += e.cachedBlocks.size();
        return n;
    }

    private static BlockPos closestBlock(WatchEntry entry, Vec3 origin) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : entry.cachedBlocks.keySet()) {
            double d = p.getCenter().distanceToSqr(origin);
            if (d < bestDist) {
                bestDist = d;
                best = p;
            }
        }
        return best;
    }

    private record Hit(String kind, BlockPos pos, double dist, String label) {
    }

    private String renderHits(ServerPlayer bot, String optionalFilter, int limit, boolean includeSafety) {
        ServerLevel level = bot.serverLevel();
        Vec3 eye = bot.position();
        List<Entity> nearbyEntities;
        if (hasEntityOrItemWatchers()) {
            AABB box = bot.getBoundingBox().inflate(activeRadius);
            nearbyEntities = level.getEntities(bot, box, Entity::isAlive);
        } else {
            nearbyEntities = List.of();
        }

        String filter = optionalFilter == null ? "" : optionalFilter.strip().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        int shownTargets = 0;
        boolean sawLiveEntity = false;
        for (WatchEntry entry : watchlist.values()) {
            if (!filter.isBlank()
                    && !entry.spec.canonicalKey().toLowerCase(Locale.ROOT).contains(filter)
                    && !entry.spec.displayName().toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            shownTargets++;
            List<Hit> hits = collectSortedHits(level, entry, eye, nearbyEntities);
            sb.append("- ").append(entry.spec.canonicalKey());
            if (hits.isEmpty()) {
                sb.append(": 半径 ").append(activeRadius).append(" 格内暂未发现\n");
                continue;
            }
            sb.append(" (最近").append(Math.min(limit, hits.size())).append('/').append(hits.size()).append("): ");
            int count = Math.min(limit, hits.size());
            for (int i = 0; i < count; i++) {
                if (i > 0) sb.append(", ");
                Hit h = hits.get(i);
                if (h.kind.startsWith("ENTITY")) sawLiveEntity = true;
                sb.append(h.kind).append('@').append(h.pos.getX()).append(',').append(h.pos.getY())
                        .append(',').append(h.pos.getZ());
                if ("DROP".equals(h.kind) && h.label != null && !h.label.isEmpty()) {
                    sb.append('[').append(h.label).append(']');
                }
                sb.append("(d=").append(Math.round(h.dist * 10.0) / 10.0).append(')');
                if (includeSafety && "BLOCK".equals(h.kind)) {
                    String tag = TerrainSafetyProbe.formatBriefTag(
                            TerrainSafetyProbe.assessTarget(level, h.pos, bot.blockPosition()));
                    if (!tag.isEmpty()) {
                        sb.append(tag);
                    }
                }
            }
            sb.append('\n');
        }
        if (shownTargets == 0) {
            return "当前高亮列表不含匹配 \"" + optionalFilter + "\" 的目标；已挂载: "
                    + String.join(", ", watchlist.keySet());
        }
        if (sawLiveEntity) {
            sb.append("[提示: 活体生物(ENTITY)会实时移动，切勿用 goto 走去它的旧坐标！直接调 attackEntity(\"生物名\", \"\")（或 \"生物名*数量\" 连续狩猎多只），系统会在 64 格内实时追踪移动中的生物并自动拾取返回掉落物]");
        }
        return sb.toString().stripTrailing();
    }

    private static List<Hit> collectSortedHits(ServerLevel level, WatchEntry entry, Vec3 origin,
                                               List<Entity> nearbyEntities) {
        List<Hit> hits = new ArrayList<>();
        var it = entry.cachedBlocks.keySet().iterator();
        while (it.hasNext()) {
            BlockPos p = it.next();
            if (level != null && (!level.isLoaded(p) || !entry.spec.matchesBlock(level.getBlockState(p)))) {
                it.remove();
                continue;
            }
            double d = Math.sqrt(p.getCenter().distanceToSqr(origin));
            hits.add(new Hit("BLOCK", p, d, entry.spec.canonicalKey()));
        }
        for (Entity e : nearbyEntities) {
            if (entry.spec.matchesEntity(e)) {
                String tag;
                String label;
                if (e instanceof net.minecraft.world.entity.item.ItemEntity drop && !drop.getItem().isEmpty()) {
                    String itemPath = net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getKey(drop.getItem().getItem()).getPath();
                    tag = "DROP";
                    label = itemPath + "*" + drop.getItem().getCount();
                } else {
                    tag = "ENTITY";
                    label = e.getName().getString();
                }
                double d = Math.sqrt(e.position().distanceToSqr(origin));
                hits.add(new Hit(tag, e.blockPosition(), d, label));
            }
        }
        hits.sort(Comparator.comparingDouble(Hit::dist));
        return hits;
    }

    private void refreshRadarSummary(ServerPlayer bot) {
        if (watchlist.isEmpty() || bot == null || !(bot.level() instanceof ServerLevel)) {
            cachedRadarSummary = "";
            return;
        }
        cachedRadarSummary = renderHits(bot, null, 3, false);
    }

    public static List<String> parseTargetList(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : raw.split("[,，;；\\n]+")) {
            String trimmed = part.strip();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }
}
