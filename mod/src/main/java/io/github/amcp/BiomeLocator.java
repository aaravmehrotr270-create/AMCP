package io.github.amcp;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Read-only nearest biome discovery & Chinese localization for autonomous gathering and navigation.
 * Uses pure BiomeSource noise sampling on captured snapshots so searches can execute off the server thread
 * without blocking world ticks or touching chunks.
 */
public final class BiomeLocator {
    private static final int FAST_SEARCH_RADIUS = 1200;
    private static final int SEARCH_RADIUS = 3200;
    private static final int SUMMARY_RADIUS = 1024;
    private static final int HORIZONTAL_STEP = 48;
    private static final int FALLBACK_HORIZONTAL_STEP = 96;
    private static final int SUMMARY_HORIZONTAL_STEP = 64;
    private static final int VERTICAL_STEP = 64;
    private static final long CACHE_TTL_MS = 60_000L;
    private static final int MAX_CACHE_ENTRIES = 64;
    private static final long SYNC_SERVER_BUDGET_MS = 120L;
    private static final long ASYNC_BUDGET_MS = 1200L;

    public record SearchSnapshot(BiomeSource biomeSource,
                                 Climate.Sampler sampler,
                                 ResourceLocation dimensionId,
                                 int minY,
                                 int maxY,
                                 BlockPos origin,
                                 String currentBiomeId) {
    }

    private record CachedMatch(Optional<BiomeMatch> match, long cachedAtMs) {
    }

    private static final Map<String, CachedMatch> FIND_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_CACHE_ENTRIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedMatch> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    public record BiomeMatch(String biomeId, String zhName, BlockPos pos, int distanceBlocks, String direction) {
    }

    private BiomeLocator() {
    }

    /** Fast server-thread snapshot (< 0.05 ms) enabling zero-blocking off-thread biome queries. */
    public static SearchSnapshot captureSnapshot(ServerLevel level, BlockPos origin) {
        if (level == null || origin == null) return null;
        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        String currentId = biomeIdOf(level.getBiome(origin));
        return new SearchSnapshot(source, sampler, level.dimension().location(),
                level.getMinBuildHeight(), level.getMaxBuildHeight(), origin.immutable(), currentId);
    }

    public static Optional<BiomeMatch> findClosest(ServerLevel level, BlockPos origin, String query) {
        SearchSnapshot snap = captureSnapshot(level, origin);
        return snap == null ? Optional.empty() : findClosest(snap, query, SYNC_SERVER_BUDGET_MS);
    }

    public static Optional<BiomeMatch> findClosest(SearchSnapshot snap, String query) {
        return findClosest(snap, query, ASYNC_BUDGET_MS);
    }

    public static Optional<BiomeMatch> findClosest(SearchSnapshot snap, String query, long budgetMs) {
        if (snap == null || snap.origin() == null || snap.biomeSource() == null) return Optional.empty();
        BlockPos origin = snap.origin();
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        String cacheKey = snap.dimensionId() + "|"
                + (origin.getX() >> 6) + "," + (origin.getZ() >> 6) + "|" + q;
        long nowMs = System.currentTimeMillis();
        CachedMatch cached = FIND_CACHE.get(cacheKey);
        if (cached != null && nowMs - cached.cachedAtMs() < CACHE_TTL_MS) {
            return cached.match().map(m -> {
                int dist = (int) Math.round(Math.hypot(m.pos().getX() - origin.getX(), m.pos().getZ() - origin.getZ()));
                return new BiomeMatch(m.biomeId(), m.zhName(), m.pos(), dist, directionTo(origin, m.pos()));
            });
        }

        boolean surfaceOnly = !isCaveBiomeQuery(q);
        Pair<BlockPos, Holder<Biome>> found;
        if (q.contains("云杉") || q.contains("针叶") || q.contains("spruce") || q.contains("taiga")) {
            found = findProgressive(snap, h -> h.is(BiomeTags.IS_TAIGA), surfaceOnly, budgetMs);
            if (found == null) {
                found = findProgressive(snap, h -> h.is(Biomes.GROVE), surfaceOnly, budgetMs);
            }
        } else {
            Predicate<Holder<Biome>> predicate = predicateForQuery(query);
            if (predicate == null) return Optional.empty();
            found = findProgressive(snap, predicate, surfaceOnly, budgetMs);
        }
        Optional<BiomeMatch> result;
        if (found == null) {
            result = Optional.empty();
        } else {
            BlockPos pos = found.getFirst();
            String id = biomeIdOf(found.getSecond());
            int dist = (int) Math.round(Math.hypot(pos.getX() - origin.getX(), pos.getZ() - origin.getZ()));
            result = Optional.of(new BiomeMatch(id, zhNameFor(id), pos, dist, directionTo(origin, pos)));
        }
        FIND_CACHE.put(cacheKey, new CachedMatch(result, nowMs));
        return result;
    }

    private static boolean isCaveBiomeQuery(String q) {
        return q.contains("lush") || q.contains("dripstone") || q.contains("deep_dark")
                || q.contains("cave") || q.contains("洞") || q.contains("繁茂") || q.contains("深暗");
    }

    private static Pair<BlockPos, Holder<Biome>> findProgressive(SearchSnapshot snap,
                                                                 Predicate<Holder<Biome>> predicate,
                                                                 boolean surfaceOnly,
                                                                 long budgetMs) {
        long halfBudget = Math.max(40L, budgetMs / 2L);
        Pair<BlockPos, Holder<Biome>> fast = findClosestNoiseBiome(
                snap, FAST_SEARCH_RADIUS, HORIZONTAL_STEP, VERTICAL_STEP, surfaceOnly, predicate, halfBudget);
        if (fast != null) {
            return fast;
        }
        return findClosestNoiseBiome(
                snap, SEARCH_RADIUS, FALLBACK_HORIZONTAL_STEP, VERTICAL_STEP, surfaceOnly, predicate, halfBudget);
    }

    private static Pair<BlockPos, Holder<Biome>> findClosestNoiseBiome(SearchSnapshot snap,
                                                                       int radius,
                                                                       int horizontalStep,
                                                                       int verticalStep,
                                                                       boolean surfaceOnly,
                                                                       Predicate<Holder<Biome>> predicate,
                                                                       long budgetMs) {
        Set<Holder<Biome>> candidates = snap.biomeSource().possibleBiomes().stream()
                .filter(predicate)
                .collect(Collectors.toUnmodifiableSet());
        if (candidates.isEmpty()) {
            return null;
        }
        BlockPos origin = snap.origin();
        int stepCount = Math.floorDiv(radius, horizontalStep);
        int surfaceY = Mth.clamp(Math.max(64, origin.getY()), snap.minY() + 1, snap.maxY() - 1);
        int[] ySamples = surfaceOnly
                ? new int[]{surfaceY}
                : Mth.outFromOrigin(origin.getY(), snap.minY() + 1, snap.maxY(), verticalStep).toArray();
        int[] qySamples = new int[ySamples.length];
        for (int i = 0; i < ySamples.length; i++) {
            qySamples[i] = QuartPos.fromBlock(ySamples[i]);
        }

        long deadlineNanos = System.nanoTime() + Math.max(10L, budgetMs) * 1_000_000L;
        int iter = 0;
        try {
            for (BlockPos.MutableBlockPos offset : BlockPos.spiralAround(BlockPos.ZERO, stepCount, Direction.EAST, Direction.SOUTH)) {
                if ((++iter & 255) == 0 && System.nanoTime() > deadlineNanos) {
                    break;
                }
                int bx = origin.getX() + offset.getX() * horizontalStep;
                int bz = origin.getZ() + offset.getZ() * horizontalStep;
                int qx = QuartPos.fromBlock(bx);
                int qz = QuartPos.fromBlock(bz);
                for (int i = 0; i < ySamples.length; i++) {
                    Holder<Biome> holder = snap.biomeSource().getNoiseBiome(qx, qySamples[i], qz, snap.sampler());
                    if (candidates.contains(holder)) {
                        return Pair.of(new BlockPos(bx, ySamples[i], bz), holder);
                    }
                }
            }
        } catch (RuntimeException error) {
            AMCP.LOG.warn("[AMCP] noise biome search failed: {}", error.toString());
        }
        return null;
    }

    public static String describeFromMatch(ServerLevel level, BlockPos origin, String query,
                                           Optional<BiomeMatch> match) {
        String currentId = level != null && origin != null ? biomeIdOf(level.getBiome(origin)) : "unknown";
        return describeFromMatch(currentId, origin, query, match);
    }

    public static String describeFromMatch(String currentBiomeId, BlockPos origin, String query,
                                           Optional<BiomeMatch> match) {
        if (origin == null) return "not ready";
        String currentId = currentBiomeId == null ? "unknown" : currentBiomeId;
        StringBuilder out = new StringBuilder();
        out.append("当前群系: ").append(zhNameFor(currentId)).append('(').append(currentId).append(") @ ")
                .append(origin.getX()).append(',').append(origin.getY()).append(',').append(origin.getZ());
        String cleaned = query == null ? "" : query.strip();
        if (match != null && match.isPresent()) {
            BiomeMatch m = match.get();
            out.append("\n最近目标群系: ").append(m.zhName()).append('(').append(m.biomeId()).append(')')
                    .append(" 坐标=").append(m.pos().getX()).append(',').append(m.pos().getY()).append(',').append(m.pos().getZ())
                    .append(" 距离=").append(m.distanceBlocks()).append("格 方位=").append(m.direction());
        } else {
            out.append('\n').append(SEARCH_RADIUS).append("格内未找到匹配群系: ").append(cleaned);
        }
        return out.toString();
    }

    public static String describe(ServerLevel level, BlockPos origin, String query) {
        SearchSnapshot snap = captureSnapshot(level, origin);
        return snap == null ? "not ready" : describe(snap, query, SYNC_SERVER_BUDGET_MS);
    }

    public static String describe(SearchSnapshot snap, String query) {
        return describe(snap, query, ASYNC_BUDGET_MS);
    }

    public static String describe(SearchSnapshot snap, String query, long budgetMs) {
        if (snap == null || snap.origin() == null || snap.biomeSource() == null) return "not ready";
        BlockPos origin = snap.origin();
        String currentId = snap.currentBiomeId();
        String cleaned = query == null ? "" : query.strip();
        String lower = cleaned.toLowerCase(Locale.ROOT);
        boolean listAll = cleaned.isEmpty() || lower.contains("附近") || lower.contains("周围")
                || lower.equals("nearby") || lower.equals("all") || lower.contains("群系");

        if (!listAll) {
            Optional<BiomeMatch> match = findClosest(snap, cleaned, budgetMs);
            return describeFromMatch(currentId, origin, cleaned, match);
        }

        StringBuilder out = new StringBuilder();
        out.append("当前群系: ").append(zhNameFor(currentId)).append('(').append(currentId).append(") @ ")
                .append(origin.getX()).append(',').append(origin.getY()).append(',').append(origin.getZ());

        Map<String, BiomeMatch> distinct = new LinkedHashMap<>();
        int surfaceY = Mth.clamp(Math.max(64, origin.getY()), snap.minY() + 1, snap.maxY() - 1);
        int qy = QuartPos.fromBlock(surfaceY);
        int stepCount = Math.floorDiv(SUMMARY_RADIUS, SUMMARY_HORIZONTAL_STEP);
        long deadlineNanos = System.nanoTime() + Math.min(250L, Math.max(40L, budgetMs)) * 1_000_000L;
        int iter = 0;
        try {
            for (BlockPos.MutableBlockPos offset : BlockPos.spiralAround(BlockPos.ZERO, stepCount, Direction.EAST, Direction.SOUTH)) {
                if ((++iter & 127) == 0 && System.nanoTime() > deadlineNanos) {
                    break;
                }
                int bx = origin.getX() + offset.getX() * SUMMARY_HORIZONTAL_STEP;
                int bz = origin.getZ() + offset.getZ() * SUMMARY_HORIZONTAL_STEP;
                Holder<Biome> holder = snap.biomeSource().getNoiseBiome(
                        QuartPos.fromBlock(bx), qy, QuartPos.fromBlock(bz), snap.sampler());
                String id = biomeIdOf(holder);
                if (id.equals(currentId) || "unknown".equals(id)) continue;
                int dist = (int) Math.round(Math.hypot(bx - origin.getX(), bz - origin.getZ()));
                BlockPos samplePos = new BlockPos(bx, surfaceY, bz);
                distinct.computeIfAbsent(id, k -> new BiomeMatch(
                        id, zhNameFor(id), samplePos, dist, directionTo(origin, samplePos)));
                if (distinct.size() >= 6) {
                    break;
                }
            }
        } catch (RuntimeException error) {
            AMCP.LOG.warn("[AMCP] nearby biome summary failed: {}", error.toString());
        }

        if (distinct.isEmpty()) {
            out.append("\n附近").append(SUMMARY_RADIUS).append("格内未发现其他明显不同的群系。");
            return out.toString();
        }
        out.append("\n附近其他群系:");
        distinct.values().stream()
                .sorted(java.util.Comparator.comparingInt(BiomeMatch::distanceBlocks))
                .limit(6)
                .forEach(m -> out.append("\n- ").append(m.zhName()).append('(').append(m.biomeId()).append(')')
                        .append(" @ ").append(m.pos().getX()).append(',').append(m.pos().getY()).append(',').append(m.pos().getZ())
                        .append(" 距离=").append(m.distanceBlocks()).append("格 方位=").append(m.direction()));
        return out.toString();
    }

    public static Predicate<Holder<Biome>> predicateForQuery(String query) {
        if (query == null || query.isBlank()) return h -> true;
        String q = query.strip().toLowerCase(Locale.ROOT);
        // Strict explicit namespaced or snake_case biome IDs before broad keyword buckets (BUG-09).
        if (q.contains(":")) {
            return h -> {
                String full = fullBiomeIdOf(h);
                if (full.equals(q)) return true;
                return !q.startsWith("minecraft:") && full.contains(q);
            };
        }
        if (!"dark_oak".equals(q) && q.indexOf('_') >= 0 && q.indexOf(' ') < 0) {
            return h -> {
                String path = biomeIdOf(h);
                return path.equals(q) || path.contains(q);
            };
        }
        if (q.contains("桦") || q.contains("birch")) {
            return h -> h.is(Biomes.BIRCH_FOREST) || h.is(Biomes.OLD_GROWTH_BIRCH_FOREST)
                    || biomeIdOf(h).contains("birch");
        }
        if (q.contains("黑森") || q.contains("深色橡") || q.contains("dark_oak") || q.contains("dark_forest")) {
            return h -> h.is(Biomes.DARK_FOREST) || biomeIdOf(h).contains("dark_forest");
        }
        if (q.contains("云杉") || q.contains("针叶") || q.contains("spruce") || q.contains("taiga")) {
            return h -> h.is(BiomeTags.IS_TAIGA) || h.is(Biomes.GROVE);
        }
        if (q.contains("丛林") || q.contains("竹") || q.contains("jungle") || q.contains("bamboo")) {
            return h -> h.is(BiomeTags.IS_JUNGLE);
        }
        if (q.contains("樱花") || q.contains("cherry")) {
            return h -> h.is(Biomes.CHERRY_GROVE);
        }
        if (q.contains("金合欢") || q.contains("热带草原") || q.contains("acacia") || q.contains("savanna")) {
            return h -> h.is(BiomeTags.IS_SAVANNA);
        }
        if (q.contains("红树") || q.contains("沼泽") || q.contains("mangrove") || q.contains("swamp")
                || q.contains("clay") || q.contains("黏土")) {
            return h -> h.is(Biomes.SWAMP) || h.is(Biomes.MANGROVE_SWAMP);
        }
        if (q.contains("森") || q.contains("树") || q.contains("林") || q.contains("木")
                || q.contains("oak") || q.contains("log") || q.contains("wood") || q.contains("forest")) {
            return h -> h.is(BiomeTags.IS_FOREST) || h.is(BiomeTags.IS_TAIGA)
                    || h.is(BiomeTags.IS_JUNGLE) || h.is(BiomeTags.IS_SAVANNA)
                    || h.is(Biomes.CHERRY_GROVE) || h.is(Biomes.WOODED_BADLANDS);
        }
        if (q.contains("沙滩") || q.contains("海滩") || q.contains("beach")) {
            return h -> h.is(BiomeTags.IS_BEACH);
        }
        if (q.contains("沙漠") || q.contains("沙") || q.contains("desert") || q.contains("sand")
                || q.contains("glass") || q.contains("玻璃")) {
            return h -> h.is(Biomes.DESERT) || h.is(BiomeTags.IS_BEACH) || h.is(BiomeTags.IS_RIVER);
        }
        if (q.contains("河") || q.contains("river")) {
            return h -> h.is(BiomeTags.IS_RIVER);
        }
        if (q.contains("海") || q.contains("ocean")) {
            return h -> h.is(BiomeTags.IS_OCEAN);
        }
        if (q.contains("恶地") || q.contains("陶瓦") || q.contains("红沙") || q.contains("badlands") || q.contains("mesa")) {
            return h -> h.is(BiomeTags.IS_BADLANDS);
        }
        if (q.contains("雪") || q.contains("冰") || q.contains("snow") || q.contains("ice")) {
            return h -> h.is(Biomes.SNOWY_PLAINS) || h.is(Biomes.ICE_SPIKES)
                    || h.is(Biomes.SNOWY_TAIGA) || h.is(Biomes.GROVE)
                    || h.is(Biomes.FROZEN_RIVER) || h.is(Biomes.FROZEN_PEAKS);
        }
        if (q.contains("山") || q.contains("峰") || q.contains("石") || q.contains("mountain")
                || q.contains("peak") || q.contains("stone")) {
            return h -> h.is(BiomeTags.IS_MOUNTAIN) || biomeIdOf(h).contains("peaks")
                    || biomeIdOf(h).contains("hills");
        }
        if (q.contains("平原") || q.contains("草地") || q.contains("plains")) {
            return h -> h.is(Biomes.PLAINS) || h.is(Biomes.SUNFLOWER_PLAINS) || h.is(Biomes.MEADOW);
        }
        if (q.contains("蘑菇") || q.contains("mushroom")) {
            return h -> h.is(Biomes.MUSHROOM_FIELDS);
        }
        String token = q.startsWith("minecraft:") ? q.substring("minecraft:".length()) : q;
        return h -> biomeIdOf(h).contains(token);
    }

    public static String biomeIdOf(Holder<Biome> holder) {
        if (holder == null) return "unknown";
        return holder.unwrapKey()
                .map(key -> key.location().getPath())
                .orElse("unknown");
    }

    public static String fullBiomeIdOf(Holder<Biome> holder) {
        if (holder == null) return "unknown";
        return holder.unwrapKey()
                .map(key -> key.location().toString())
                .orElse("unknown");
    }

    public static String directionTo(BlockPos from, BlockPos to) {
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        if (dx == 0 && dz == 0) return "原地";
        double deg = Math.toDegrees(Math.atan2(dz, dx));
        if (deg >= -22.5 && deg < 22.5) return "东";
        if (deg >= 22.5 && deg < 67.5) return "东南";
        if (deg >= 67.5 && deg < 112.5) return "南";
        if (deg >= 112.5 && deg < 157.5) return "西南";
        if (deg >= 157.5 || deg < -157.5) return "西";
        if (deg >= -157.5 && deg < -112.5) return "西北";
        if (deg >= -112.5 && deg < -67.5) return "北";
        return "东北";
    }

    public static String zhNameFor(String id) {
        if (id == null) return "未知群系";
        return switch (id) {
            case "plains" -> "平原";
            case "sunflower_plains" -> "向日葵平原";
            case "meadow" -> "草甸";
            case "forest" -> "森林";
            case "flower_forest" -> "繁花森林";
            case "birch_forest" -> "白桦森林";
            case "old_growth_birch_forest" -> "原始白桦森林";
            case "dark_forest" -> "黑森林";
            case "taiga" -> "针叶林";
            case "snowy_taiga" -> "积雪针叶林";
            case "old_growth_pine_taiga" -> "原始松木针叶林";
            case "old_growth_spruce_taiga" -> "原始云杉针叶林";
            case "jungle" -> "丛林";
            case "sparse_jungle" -> "稀疏丛林";
            case "bamboo_jungle" -> "竹林";
            case "savanna" -> "热带草原";
            case "savanna_plateau" -> "热带高原";
            case "windswept_savanna" -> "风袭热带草原";
            case "cherry_grove" -> "樱花树林";
            case "desert" -> "沙漠";
            case "beach" -> "沙滩";
            case "snowy_beach" -> "积雪沙滩";
            case "stony_shore" -> "石岸";
            case "river" -> "河流";
            case "frozen_river" -> "冻河";
            case "ocean" -> "海洋";
            case "deep_ocean" -> "深海";
            case "cold_ocean" -> "冷水海洋";
            case "deep_cold_ocean" -> "冷水深海";
            case "lukewarm_ocean" -> "温水海洋";
            case "deep_lukewarm_ocean" -> "温水深海";
            case "warm_ocean" -> "暖水海洋";
            case "frozen_ocean" -> "冻洋";
            case "deep_frozen_ocean" -> "冰冻深海";
            case "swamp" -> "沼泽";
            case "mangrove_swamp" -> "红树林沼泽";
            case "badlands" -> "恶地";
            case "wooded_badlands" -> "疏林恶地";
            case "eroded_badlands" -> "风蚀恶地";
            case "snowy_plains" -> "积雪平原";
            case "ice_spikes" -> "冰刺平原";
            case "grove" -> "雪林";
            case "snowy_slopes" -> "积雪山坡";
            case "jagged_peaks" -> "尖峭山峰";
            case "frozen_peaks" -> "冰封山峰";
            case "stony_peaks" -> "裸岩山峰";
            case "windswept_hills" -> "风袭丘陵";
            case "windswept_forest" -> "风袭森林";
            case "windswept_gravelly_hills" -> "风袭沙砾丘陵";
            case "mushroom_fields" -> "蘑菇岛";
            default -> {
                ResourceLocation parsed = ResourceLocation.tryParse(id.contains(":") ? id : "minecraft:" + id);
                yield parsed == null ? id : parsed.getPath();
            }
        };
    }
}
