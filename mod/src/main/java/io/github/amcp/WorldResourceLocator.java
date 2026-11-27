package io.github.amcp;

import com.mojang.datafixers.util.Pair;
import io.github.amcp.build.BuildAnalyzer;
import io.github.amcp.memory.ContainerMemory;
import io.github.amcp.memory.MemoryStore;
import io.github.amcp.snapshot.InventoryReport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.StructureTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.structure.Structure;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * World-wide resource retrieval service for the AI mind:
 * combines real inventory, remembered chests, loaded blocks/entities,
 * 3200-block biome discovery, and bounded cached structure lookup into one
 * actionable multi-source report so the AI can plan instead of wandering blindly.
 */
public final class WorldResourceLocator {
    private static final int LOCAL_BLOCK_RADIUS = 40;
    private static final int LOCAL_BLOCK_VERT = 16;
    private static final int STRUCTURE_SEARCH_STAGE_ONE_CHUNKS = 16; // 256 blocks
    private static final int STRUCTURE_SEARCH_CHUNKS = 24; // 384 blocks
    private static final long STRUCTURE_HIT_TTL_MS = 300_000L;
    private static final long STRUCTURE_MISS_TTL_MS = 60_000L;
    private static final int MAX_STRUCTURE_CACHE = 128;

    private record CachedStructure(BlockPos pos, long expiresAtMs) {
    }

    private static final Map<String, CachedStructure> STRUCTURE_CACHE = new ConcurrentHashMap<>();

    private WorldResourceLocator() {
    }

    public static String locate(ServerPlayer bot, ServerLevel level, MemoryStore memory,
                                String rawQuery, String resolvedItemId) {
        if (bot == null || level == null) return "身体还没准备好";
        BlockPos origin = bot.blockPosition();
        String query = rawQuery == null ? "" : rawQuery.strip();
        String cleanId = normalizeItemId(resolvedItemId != null && !resolvedItemId.isBlank()
                ? resolvedItemId : query);
        String unstripped = BuildAnalyzer.unstrippedItemCounterpart(cleanId);
        if (unstripped != null) {
            cleanId = unstripped;
        }
        boolean wasStripped = unstripped != null
                || query.contains("去皮")
                || query.toLowerCase(Locale.ROOT).contains("stripped_");
        String shortId = cleanId.startsWith("minecraft:")
                ? cleanId.substring("minecraft:".length()) : cleanId;

        StringBuilder out = new StringBuilder();
        out.append("全图资源检索[").append(query.isBlank() ? shortId : query)
                .append(" -> ").append(cleanId).append("]");
        if (wasStripped) {
            out.append("（提示：去皮原木无需直接寻找/合成，只需收集同类型未去皮原木 ").append(shortId).append(" + 1 把斧头，建造时自动去皮）");
        }
        out.append("\n当前坐标: ").append(origin.toShortString());

        // 1. Real inventory count
        ResourceLocation rl = ResourceLocation.tryParse(cleanId);
        Item item = rl == null ? null : BuiltInRegistries.ITEM.getOptional(rl).orElse(null);
        int carried = (item != null && item != Items.AIR) ? InventoryReport.count(bot, item) : 0;
        out.append("\n- 背包现有: ").append(shortId).append("=").append(carried);

        // 2. Remembered containers & nearby functional machines
        List<String> chestHits = findInChests(memory, origin, cleanId, shortId);
        if (!chestHits.isEmpty()) {
            out.append("\n- 已知箱子库存: ").append(String.join("; ", chestHits));
        } else {
            out.append("\n- 已知箱子库存: 记忆中暂无（可用 containers() + readContainer 查看附近未知箱子）");
        }
        List<String> machineHits = findInNearbyMachines(bot, level, origin, cleanId, shortId);
        if (!machineHits.isEmpty()) {
            out.append("\n- 附近功能方块/熔炉库存: ").append(String.join("; ", machineHits))
                    .append("（可直接用 storage(\"chest\", \"take\", ...) 或 craft 取出）");
        }

        // 3. Loaded local blocks & entities within 40-64 blocks
        List<Block> targetBlocks = targetBlocksFor(item, shortId, query);
        BlockScan localBlocks = scanLocalBlocks(level, origin, targetBlocks);
        if (localBlocks.count > 0 && localBlocks.nearest != null) {
            int d = distHoriz(origin, localBlocks.nearest);
            String foundBlockId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(localBlocks.nearest).getBlock()).toString();
            out.append("\n- 附近已加载方块(").append(LOCAL_BLOCK_RADIUS).append("格内): 找到 ")
                    .append(localBlocks.count).append(" 个，最近在 ")
                    .append(localBlocks.nearest.toShortString())
                    .append("（方块=").append(foundBlockId)
                    .append("，距离=").append(d).append("格，方位=")
                    .append(BiomeLocator.directionTo(origin, localBlocks.nearest)).append("）");
        } else if ("oak_log".equals(shortId) || "log".equals(shortId) || query.contains("原木") || query.contains("木头")) {
            BlockScan anyLogs = scanLocalTagBlocks(level, origin, net.minecraft.tags.BlockTags.LOGS);
            if (anyLogs.count > 0 && anyLogs.nearest != null) {
                int d = distHoriz(origin, anyLogs.nearest);
                String modLogId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(anyLogs.nearest).getBlock()).toString();
                out.append("\n- 附近已加载方块(").append(LOCAL_BLOCK_RADIUS).append("格内): 虽无原版橡木，但找到 ")
                        .append(anyLogs.count).append(" 个通用/模组原木(#minecraft:logs)，最近为 ")
                        .append(modLogId).append(" @ ").append(anyLogs.nearest.toShortString())
                        .append("（距离=").append(d).append("格，可直接调 collect(\"").append(modLogId)
                        .append("\", 16) 或 collect(\"log\", 16) 砍伐并用于合成木板/工作台/木棍！）");
                localBlocks = anyLogs;
            } else {
                out.append("\n- 附近已加载方块(").append(LOCAL_BLOCK_RADIUS).append("格内): 0 个");
            }
        } else {
            out.append("\n- 附近已加载方块(").append(LOCAL_BLOCK_RADIUS).append("格内): 0 个");
        }

        String entityLine = scanNearbyEntities(bot, level, origin, item, shortId, query);
        if (!entityLine.isBlank()) {
            out.append("\n- 附近相关实体/掉落物: ").append(entityLine);
        }

        // 4. World-wide Biome search (up to 3200 blocks)
        String biomeQuery = biomeQueryFor(shortId, query);
        if (!biomeQuery.isBlank()) {
            String currentBiome = BiomeLocator.biomeIdOf(level.getBiome(origin));
            Optional<BiomeLocator.BiomeMatch> biomeMatch = BiomeLocator.findClosest(level, origin, biomeQuery);
            out.append("\n- 当前群系: ").append(BiomeLocator.zhNameFor(currentBiome))
                    .append('(').append(currentBiome).append(')');
            if (biomeMatch.isPresent()) {
                BiomeLocator.BiomeMatch m = biomeMatch.get();
                out.append("；最近产出群系: ").append(m.zhName()).append('(').append(m.biomeId())
                        .append(") @ ").append(m.pos().getX()).append(',').append(m.pos().getY())
                        .append(',').append(m.pos().getZ())
                        .append("（距离=").append(m.distanceBlocks()).append("格，方位=")
                        .append(m.direction()).append("）");
            } else {
                out.append("；3200格内未找到明显产出群系");
            }
        }

        // 5. Bounded cached structure search only when local blocks & entities both missed (up to 384 blocks)
        boolean foundLocally = localBlocks.count > 0 || !entityLine.isBlank();
        List<String> structures = foundLocally
                ? List.of()
                : locateRelevantStructures(level, origin, shortId, query);
        if (!structures.isEmpty()) {
            out.append("\n- 附近相关结构(384格内): ").append(String.join("; ", structures));
        }

        // 6. Actionable planning guidance
        out.append("\n- 规划建议: ");
        if (!machineHits.isEmpty()) {
            out.append("附近熔炉/机器内已有相关成品或原料，可直接用 storage(\"chest\", \"take\", ...) 或 craft 取出；");
        }
        if (!chestHits.isEmpty()) {
            out.append("可先去已知箱子用 storage(\"chest\", \"take\", ...) 拿取；");
        }
        if (localBlocks.count > 0 && localBlocks.nearest != null) {
            out.append("附近已有目标方块，可直接 collect(\"")
                    .append(shortId).append("\", 32) 分批采集。");
        } else if (!biomeQuery.isBlank()) {
            out.append("附近没有该资源方块！不要在原地打转或直接大数量 collect，请先调 goToBiome(\"")
                    .append(biomeQuery).append("\") 或分步 goto 朝目标群系坐标推进，到达后再 collect(\"")
                    .append(shortId).append("\", 32)。");
        } else if (!structures.isEmpty()) {
            out.append("可调 goto 前往最近结构坐标收集箱子/方块或与村民交易。");
        } else {
            out.append("可尝试地下矿洞挖掘、熔炼/合成（craft）或向玩家确认。");
        }
        return out.toString();
    }

    private static List<String> findInChests(MemoryStore memory, BlockPos origin,
                                             String fullId, String shortId) {
        if (memory == null) return List.of();
        List<String> hits = new ArrayList<>();
        for (ContainerMemory cm : memory.containers()) {
            if (cm.contents() == null || cm.contents().isEmpty()) continue;
            int qty = cm.contents().getOrDefault(fullId,
                    cm.contents().getOrDefault(shortId, 0));
            if (qty > 0) {
                BlockPos cp = new BlockPos(cm.x(), cm.y(), cm.z());
                hits.add(shortId + "x" + qty + "@" + cm.x() + "," + cm.y() + "," + cm.z()
                        + "(d=" + distHoriz(origin, cp) + ")");
            }
        }
        return hits;
    }

    private static List<String> findInNearbyMachines(ServerPlayer bot, ServerLevel level, BlockPos origin,
                                                     String fullId, String shortId) {
        List<String> hits = new ArrayList<>();
        int cx0 = origin.getX() >> 4;
        int cz0 = origin.getZ() >> 4;
        String rawSmeltId = switch (shortId) {
            case "glass", "glass_pane" -> "minecraft:sand";
            case "stone" -> "minecraft:cobblestone";
            case "iron_ingot" -> "minecraft:raw_iron";
            case "gold_ingot" -> "minecraft:raw_gold";
            case "charcoal" -> "minecraft:oak_log";
            default -> null;
        };
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                var chunk = level.getChunkSource().getChunkNow(cx0 + dx, cz0 + dz);
                if (chunk == null) continue;
                for (var entry : chunk.getBlockEntities().entrySet()) {
                    BlockPos pos = entry.getKey();
                    if (pos.distSqr(origin) > 32.0 * 32.0) continue;
                    if (!AmcpContainer.isMachineContainer(level, pos)) continue;
                    if (!pos.closerThan(origin, 12.0) && !Visibility.blockVisible(bot, pos)) continue;
                    Map<String, Integer> contents = AmcpContainer.machineContents(level, pos);
                    if (contents.isEmpty()) continue;
                    int qty = contents.getOrDefault(fullId, contents.getOrDefault(shortId, 0));
                    int rawQty = rawSmeltId == null ? 0 : contents.getOrDefault(rawSmeltId, 0);
                    if (qty > 0 || rawQty > 0) {
                        StringBuilder note = new StringBuilder();
                        if (qty > 0) note.append(shortId).append('x').append(qty);
                        if (rawQty > 0) {
                            if (!note.isEmpty()) note.append('+');
                            note.append("待烧原料(").append(rawSmeltId.replace("minecraft:", ""))
                                    .append("x").append(rawQty).append(')');
                        }
                        hits.add(note + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ()
                                + "(d=" + distHoriz(origin, pos) + ")");
                    }
                }
            }
        }
        return hits;
    }

    private record BlockScan(int count, BlockPos nearest) {
    }

    private static BlockScan scanLocalBlocks(ServerLevel level, BlockPos origin, List<Block> targets) {
        if (targets.isEmpty()) return new BlockScan(0, null);
        Set<Block> targetSet = new HashSet<>(targets);
        Predicate<BlockState> matcher = s -> !s.isAir() && targetSet.contains(s.getBlock());
        return scanLocalSections(level, origin, matcher);
    }

    private static String scanNearbyEntities(ServerPlayer bot, ServerLevel level, BlockPos origin,
                                             Item item, String shortId, String rawQuery) {
        List<String> notes = new ArrayList<>();
        if (item != null) {
            List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class,
                    bot.getBoundingBox().inflate(32.0),
                    e -> e.isAlive() && e.getItem().getItem() == item);
            if (!drops.isEmpty()) {
                ItemEntity nearest = drops.stream()
                        .min(Comparator.comparingDouble(e -> e.distanceToSqr(bot)))
                        .orElse(null);
                if (nearest != null) {
                    notes.add("掉落物x" + drops.size() + "@" + nearest.blockPosition().toShortString());
                }
            }
        }
        String q = (shortId + " " + (rawQuery == null ? "" : rawQuery)).toLowerCase(Locale.ROOT);
        boolean wantFood = q.contains("food") || q.contains("eat") || q.contains("meat")
                || q.contains("bread") || q.contains("肉") || q.contains("食") || q.contains("饥")
                || (item != null && item.components().has(DataComponents.FOOD));
        if (wantFood) {
            List<ItemEntity> foodDrops = level.getEntitiesOfClass(ItemEntity.class,
                    bot.getBoundingBox().inflate(32.0),
                    e -> e.isAlive() && e.getItem().has(DataComponents.FOOD));
            if (!foodDrops.isEmpty()) {
                foodDrops.sort(Comparator.comparingDouble(e -> e.distanceToSqr(bot)));
                ItemEntity nearestFood = foodDrops.get(0);
                notes.add("可食掉落物(" + BuiltInRegistries.ITEM.getKey(nearestFood.getItem().getItem()).getPath()
                        + "*" + nearestFood.getItem().getCount() + ")@" + nearestFood.blockPosition().toShortString());
            }
            List<Animal> animals = level.getEntitiesOfClass(Animal.class,
                    bot.getBoundingBox().inflate(48.0),
                    a -> a.isAlive() && a.getType().getCategory().isFriendly()
                            && !(a instanceof TamableAnimal tame && tame.isTame()));
            if (!animals.isEmpty()) {
                animals.sort(Comparator.comparingDouble(a -> a.distanceToSqr(bot)));
                Animal nearestAnimal = animals.get(0);
                notes.add("可狩猎动物(" + animals.size() + "只，最近"
                        + nearestAnimal.getName().getString() + "@" + nearestAnimal.blockPosition().toShortString() + ")");
            }
        }
        if (shortId.contains("wool") || shortId.contains("carpet") || shortId.contains("bed")
                || shortId.contains("mutton")) {
            List<Sheep> sheep = level.getEntitiesOfClass(Sheep.class, bot.getBoundingBox().inflate(48.0), Entity::isAlive);
            if (!sheep.isEmpty()) notes.add("羊(" + sheep.size() + "只，最近@" + sheep.get(0).blockPosition().toShortString() + ")");
        }
        if (shortId.contains("leather") || shortId.contains("book") || shortId.contains("beef")) {
            List<Cow> cows = level.getEntitiesOfClass(Cow.class, bot.getBoundingBox().inflate(48.0), Entity::isAlive);
            if (!cows.isEmpty()) notes.add("牛(" + cows.size() + "头，最近@" + cows.get(0).blockPosition().toShortString() + ")");
        }
        if (shortId.contains("villager") || shortId.contains("emerald") || shortId.contains("book")) {
            List<Villager> villagers = level.getEntitiesOfClass(Villager.class, bot.getBoundingBox().inflate(64.0), Entity::isAlive);
            if (!villagers.isEmpty()) notes.add("村民(" + villagers.size() + "位)");
        }
        return String.join(", ", notes);
    }

    private static List<String> locateRelevantStructures(ServerLevel level, BlockPos origin,
                                                         String shortId, String rawQuery) {
        Map<String, TagKey<Structure>> candidates = new LinkedHashMap<>();
        String q = (shortId + " " + rawQuery).toLowerCase(Locale.ROOT);
        if (q.contains("spruce") || q.contains("云杉") || q.contains("针叶") || q.contains("taiga")) {
            candidates.put("针叶林村庄", StructureTags.ON_TAIGA_VILLAGE_MAPS);
        }
        if (q.contains("village") || q.contains("村") || q.contains("bed") || q.contains("book")
                || q.contains("hay") || q.contains("carrot") || q.contains("potato")
                || q.contains("wheat") || q.contains("bell") || q.contains("wool")
                || q.contains("loom") || q.contains("cartography") || q.contains("fletching")
                || q.contains("grindstone") || q.contains("stonecutter") || q.contains("villager")) {
            candidates.put("村庄", StructureTags.VILLAGE);
        }
        if (q.contains("dark_oak") || q.contains("深色橡") || q.contains("mansion") || q.contains("bookshelf")) {
            candidates.put("林地府邸", StructureTags.ON_WOODLAND_EXPLORER_MAPS);
        }
        if (q.contains("iron") || q.contains("rail") || q.contains("string") || q.contains("coal")
                || q.contains("mineshaft") || q.contains("矿井")) {
            candidates.put("废弃矿井", StructureTags.MINESHAFT);
        }
        if (q.contains("obsidian") || q.contains("gold") || q.contains("portal") || q.contains("netherrack")) {
            candidates.put("废弃传送门", StructureTags.RUINED_PORTAL);
        }
        if (q.contains("shipwreck") || q.contains("bamboo") || q.contains("paper") || q.contains("沉船")) {
            candidates.put("沉船", StructureTags.SHIPWRECK);
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        long nowMs = System.currentTimeMillis();
        String dimId = level.dimension().location().toString();
        String coarseCell = (origin.getX() >> 7) + "," + (origin.getZ() >> 7);
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, TagKey<Structure>> entry : candidates.entrySet()) {
            try {
                TagKey<Structure> tag = entry.getValue();
                String cacheKey = dimId + "|" + tag.location() + "|" + coarseCell;
                CachedStructure cached = STRUCTURE_CACHE.get(cacheKey);
                BlockPos found;
                if (cached != null && nowMs < cached.expiresAtMs()) {
                    found = cached.pos();
                } else {
                    found = level.findNearestMapStructure(
                            tag, origin, STRUCTURE_SEARCH_STAGE_ONE_CHUNKS, false);
                    if (found == null) {
                        found = level.findNearestMapStructure(
                                tag, origin, STRUCTURE_SEARCH_CHUNKS, false);
                    }
                    if (STRUCTURE_CACHE.size() >= MAX_STRUCTURE_CACHE) {
                        STRUCTURE_CACHE.clear();
                    }
                    long ttl = found != null ? STRUCTURE_HIT_TTL_MS : STRUCTURE_MISS_TTL_MS;
                    STRUCTURE_CACHE.put(cacheKey, new CachedStructure(
                            found == null ? null : found.immutable(), nowMs + ttl));
                }
                if (found != null) {
                    int dist = distHoriz(origin, found);
                    out.add(entry.getKey() + "@" + found.getX() + "," + found.getZ()
                            + "(距离=" + dist + "格,方位=" + BiomeLocator.directionTo(origin, found) + ")");
                }
            } catch (RuntimeException error) {
                AMCP.LOG.debug("[AMCP] structure lookup {} skipped: {}", entry.getKey(), error.toString());
            }
        }
        return out;
    }

    private static BlockScan scanLocalTagBlocks(ServerLevel level, BlockPos origin, net.minecraft.tags.TagKey<Block> tag) {
        return scanLocalSections(level, origin, s -> !s.isAir() && s.is(tag));
    }

    private static BlockScan scanLocalSections(ServerLevel level, BlockPos origin,
                                               Predicate<BlockState> matcher) {
        int count = 0;
        BlockPos bestPos = null;
        double bestDistSq = Double.MAX_VALUE;
        int minX = origin.getX() - LOCAL_BLOCK_RADIUS;
        int maxX = origin.getX() + LOCAL_BLOCK_RADIUS;
        int minY = Math.max(level.getMinBuildHeight(), origin.getY() - LOCAL_BLOCK_VERT);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, origin.getY() + LOCAL_BLOCK_VERT);
        int minZ = origin.getZ() - LOCAL_BLOCK_RADIUS;
        int maxZ = origin.getZ() + LOCAL_BLOCK_RADIUS;
        int minSec = level.getMinSection();
        int cMinX = minX >> 4;
        int cMaxX = maxX >> 4;
        int cMinZ = minZ >> 4;
        int cMaxZ = maxZ >> 4;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                LevelChunkSection[] sections = chunk.getSections();
                int baseX = chunk.getPos().getMinBlockX();
                int baseZ = chunk.getPos().getMinBlockZ();
                int lxStart = Math.max(0, minX - baseX);
                int lxEnd = Math.min(15, maxX - baseX);
                int lzStart = Math.max(0, minZ - baseZ);
                int lzEnd = Math.min(15, maxZ - baseZ);
                if (lxStart > lxEnd || lzStart > lzEnd) continue;
                for (int si = 0; si < sections.length; si++) {
                    int secBottomY = (minSec + si) << 4;
                    int secTopY = secBottomY + 15;
                    if (secTopY < minY || secBottomY > maxY) continue;
                    LevelChunkSection sec = sections[si];
                    if (sec == null || sec.hasOnlyAir() || !sec.maybeHas(matcher)) continue;
                    int lyStart = Math.max(0, minY - secBottomY);
                    int lyEnd = Math.min(15, maxY - secBottomY);
                    for (int ly = lyStart; ly <= lyEnd; ly++) {
                        int wy = secBottomY + ly;
                        for (int lz = lzStart; lz <= lzEnd; lz++) {
                            int wz = baseZ + lz;
                            for (int lx = lxStart; lx <= lxEnd; lx++) {
                                BlockState state = sec.getBlockState(lx, ly, lz);
                                if (state.isAir() || !matcher.test(state)) continue;
                                cursor.set(baseX + lx, wy, wz);
                                count++;
                                double dSq = origin.distSqr(cursor);
                                if (dSq < bestDistSq) {
                                    bestDistSq = dSq;
                                    bestPos = cursor.immutable();
                                }
                            }
                        }
                    }
                }
            }
        }
        return new BlockScan(count, bestPos);
    }

    private static List<Block> targetBlocksFor(Item item, String shortId, String rawQuery) {
        java.util.Set<Block> out = new java.util.LinkedHashSet<>();
        if (item instanceof BlockItem bi && bi.getBlock() != Blocks.AIR) {
            out.add(bi.getBlock());
        }
        String q = (shortId + " " + (rawQuery == null ? "" : rawQuery)).toLowerCase(Locale.ROOT);
        if (q.contains("grave") || q.contains("tombstone") || q.contains("坟墓") || q.contains("墓碑")) {
            for (Block b : BuiltInRegistries.BLOCK) {
                if (ModpackPlayerBridge.isPlayerGraveBlock(b)) {
                    out.add(b);
                }
            }
            return new ArrayList<>(out);
        }
        String specQuery = (rawQuery != null && !rawQuery.isBlank()) ? rawQuery : shortId;
        ModpackRegistryAdapter.TargetSpec spec = ModpackRegistryAdapter.resolveTargetSpec(specQuery);
        if (spec.isEmpty() && shortId != null && !shortId.isBlank() && !shortId.equalsIgnoreCase(specQuery)) {
            spec = ModpackRegistryAdapter.resolveTargetSpec(shortId);
        }
        if (!spec.isEmpty()) {
            out.addAll(spec.blocks());
            if (spec.blockTag() != null) {
                for (Holder<Block> holder : BuiltInRegistries.BLOCK.getTagOrEmpty(spec.blockTag())) {
                    if (holder.value() != Blocks.AIR) {
                        out.add(holder.value());
                    }
                }
            }
        }
        if ("coal".equals(shortId)) {
            out.add(Blocks.COAL_ORE);
            out.add(Blocks.DEEPSLATE_COAL_ORE);
        } else if ("iron_ingot".equals(shortId) || "raw_iron".equals(shortId)) {
            out.add(Blocks.IRON_ORE);
            out.add(Blocks.DEEPSLATE_IRON_ORE);
        } else if ("gold_ingot".equals(shortId) || "raw_gold".equals(shortId)) {
            out.add(Blocks.GOLD_ORE);
            out.add(Blocks.DEEPSLATE_GOLD_ORE);
        } else if ("diamond".equals(shortId)) {
            out.add(Blocks.DIAMOND_ORE);
            out.add(Blocks.DEEPSLATE_DIAMOND_ORE);
        } else if ("cobblestone".equals(shortId) || "stone".equals(shortId)) {
            out.add(Blocks.STONE);
            out.add(Blocks.COBBLESTONE);
        } else if ("glass".equals(shortId) || "glass_pane".equals(shortId) || "sandstone".equals(shortId)) {
            out.add(Blocks.SAND);
        } else if ("stick".equals(shortId) || shortId.endsWith("_planks")) {
            String prefix = shortId.endsWith("_planks")
                    ? shortId.substring(0, shortId.length() - "_planks".length()) : "oak";
            ResourceLocation logId = ResourceLocation.tryParse("minecraft:" + prefix + "_log");
            if (logId != null) {
                BuiltInRegistries.BLOCK.getOptional(logId).filter(b -> b != Blocks.AIR).ifPresent(out::add);
            }
        }
        return new ArrayList<>(out);
    }

    private static String biomeQueryFor(String shortId, String rawQuery) {
        if (shortId.contains("cherry") || rawQuery.contains("樱花")) return "cherry_grove";
        if (shortId.contains("spruce") || rawQuery.contains("云杉")) return "spruce";
        if (shortId.contains("birch") || rawQuery.contains("白桦")) return "birch";
        if (shortId.contains("dark_oak") || rawQuery.contains("深色橡")) return "dark_forest";
        if (shortId.contains("acacia") || rawQuery.contains("金合欢")) return "acacia";
        if (shortId.contains("mangrove") || rawQuery.contains("红树")) return "mangrove";
        if (shortId.contains("jungle") || shortId.contains("bamboo") || rawQuery.contains("竹")
                || rawQuery.contains("丛林")) return "jungle";
        if (shortId.contains("oak") || shortId.endsWith("_log")) return "forest";
        if ("sand".equals(shortId) || "glass".equals(shortId) || "glass_pane".equals(shortId)
                || shortId.contains("sandstone") || rawQuery.contains("沙")) return "sand";
        if ("red_sand".equals(shortId) || shortId.contains("terracotta") || rawQuery.contains("陶瓦")) return "badlands";
        if ("clay".equals(shortId) || "brick".equals(shortId) || rawQuery.contains("黏土")) return "swamp";
        if (shortId.contains("snow") || shortId.contains("ice") || rawQuery.contains("雪")) return "snow";
        if (BiomeLocator.predicateForQuery(rawQuery) != null && !rawQuery.isBlank()) return rawQuery;
        return "";
    }

    private static String normalizeItemId(String token) {
        if (token == null || token.isBlank()) return "minecraft:oak_log";
        String clean = token.strip().toLowerCase(Locale.ROOT);
        return clean.contains(":") ? clean : "minecraft:" + clean;
    }

    private static int distHoriz(BlockPos a, BlockPos b) {
        return (int) Math.round(Math.hypot(b.getX() - a.getX(), b.getZ() - a.getZ()));
    }
}
