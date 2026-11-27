package io.github.amcp;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.PumpkinBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure read-only local terrain safety & environmental probe. Computes adjacent
 * lava/fire/cliff hazards, safe standing footholds, lighting warnings, and
 * structured local summaries without reading unvisited off-chunk cheats.
 */
public final class TerrainSafetyProbe {

    public enum Hazard {
        SAFE,
        LAVA,
        LAVA_ADJACENT,
        FIRE_OR_MAGMA,
        POWDER_SNOW,
        DROP_CLIFF,
        FALLING_ROOF,
        UNLOADED
    }

    public record TargetSafety(
            BlockPos target,
            Hazard hazard,
            BlockPos hazardPos,
            BlockPos safeStand,
            int lightLevel,
            boolean buried
    ) {
        public boolean isSevereHazard() {
            return hazard == Hazard.LAVA
                    || hazard == Hazard.LAVA_ADJACENT
                    || hazard == Hazard.FIRE_OR_MAGMA
                    || hazard == Hazard.POWDER_SNOW
                    || hazard == Hazard.DROP_CLIFF;
        }
    }

    private TerrainSafetyProbe() {
    }

    public static BlockPos findAdjacentLava(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return null;
        if (level.isLoaded(pos) && isLavaState(level.getBlockState(pos))) {
            return pos.immutable();
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (Direction dir : Direction.values()) {
            cursor.setWithOffset(pos, dir);
            if (level.isLoaded(cursor) && isLavaState(level.getBlockState(cursor))) {
                return cursor.immutable();
            }
        }
        return null;
    }

    public static boolean isLavaState(BlockState state) {
        if (state == null) return false;
        return state.is(Blocks.LAVA)
                || (!state.getFluidState().isEmpty() && state.getFluidState().is(FluidTags.LAVA));
    }

    public static boolean isLavaOrFireHazard(BlockState state) {
        if (state == null) return false;
        return isLavaState(state)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.POWDER_SNOW);
    }

    public static boolean isBuried(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return false;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (Direction dir : Direction.values()) {
            cursor.setWithOffset(pos, dir);
            if (!level.isLoaded(cursor)) return false;
            BlockState st = level.getBlockState(cursor);
            if (!st.blocksMotion()) {
                return false;
            }
        }
        return true;
    }

    public static boolean isSafeStandPos(ServerLevel level, BlockPos standPos) {
        if (level == null || standPos == null) return false;
        BlockPos floorPos = standPos.below();
        BlockPos headPos = standPos.above();
        if (!level.isLoaded(floorPos) || !level.isLoaded(standPos) || !level.isLoaded(headPos)) {
            return false;
        }
        BlockState floor = level.getBlockState(floorPos);
        BlockState feet = level.getBlockState(standPos);
        BlockState head = level.getBlockState(headPos);
        if (!floor.blocksMotion() || isLavaOrFireHazard(floor)) return false;
        if (feet.blocksMotion() || isLavaOrFireHazard(feet)) return false;
        if (head.blocksMotion() || isLavaOrFireHazard(head)) return false;
        if (!feet.getFluidState().isEmpty() && feet.getFluidState().is(FluidTags.LAVA)) return false;
        if (findAdjacentLava(level, standPos) != null || findAdjacentLava(level, headPos) != null) {
            return false;
        }
        return true;
    }

    public static BlockPos findNearestSafeStand(ServerLevel level, BlockPos target, BlockPos botPos, int searchRadius) {
        if (level == null || target == null) return null;
        int r = Math.max(1, Math.min(searchRadius, 4));
        BlockPos origin = botPos != null ? botPos : target;
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos.MutableBlockPos candidate = new BlockPos.MutableBlockPos();
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    candidate.set(target.getX() + dx, target.getY() + dy, target.getZ() + dz);
                    if (candidate.distSqr(target) > 20.25) continue;
                    if (!isSafeStandPos(level, candidate)) continue;
                    double d = candidate.distSqr(origin);
                    if (d < bestDist) {
                        bestDist = d;
                        best = candidate.immutable();
                    }
                }
            }
        }
        return best;
    }

    public static TargetSafety assessTarget(ServerLevel level, BlockPos target, BlockPos botPos) {
        if (level == null || target == null || !level.isLoaded(target)) {
            return new TargetSafety(target, Hazard.UNLOADED, null, null, 0, false);
        }
        BlockState targetState = level.getBlockState(target);
        boolean buried = isBuried(level, target);
        int light = level.getMaxLocalRawBrightness(target);
        BlockPos safeStand = findNearestSafeStand(level, target, botPos, 3);

        if (isLavaState(targetState)) {
            return new TargetSafety(target, Hazard.LAVA, target.immutable(), safeStand, light, buried);
        }
        if (targetState.is(Blocks.POWDER_SNOW)) {
            return new TargetSafety(target, Hazard.POWDER_SNOW, target.immutable(), safeStand, light, buried);
        }
        if (isLavaOrFireHazard(targetState)) {
            return new TargetSafety(target, Hazard.FIRE_OR_MAGMA, target.immutable(), safeStand, light, buried);
        }
        BlockPos adjLava = findAdjacentLava(level, target);
        if (adjLava != null) {
            return new TargetSafety(target, Hazard.LAVA_ADJACENT, adjLava, safeStand, light, buried);
        }
        // Check adjacent lava around standing headroom when target is walkable floor/air.
        BlockPos aboveLava = targetState.blocksMotion() ? null : findAdjacentLava(level, target.above());
        if (aboveLava != null) {
            return new TargetSafety(target, Hazard.LAVA_ADJACENT, aboveLava, safeStand, light, buried);
        }
        if (!targetState.blocksMotion()) {
            BlockPos dropHazard = detectUnsafeDropOrFloor(level, target);
            if (dropHazard != null) {
                Hazard kind = isLavaOrFireHazard(level.getBlockState(dropHazard))
                        ? Hazard.LAVA_ADJACENT : Hazard.DROP_CLIFF;
                return new TargetSafety(target, kind, dropHazard, safeStand, light, buried);
            }
        } else {
            BlockPos roofPos = target.above();
            if (level.isLoaded(roofPos) && level.getBlockState(roofPos).getBlock() instanceof FallingBlock) {
                return new TargetSafety(target, Hazard.FALLING_ROOF, roofPos.immutable(), safeStand, light, buried);
            }
        }
        return new TargetSafety(target, Hazard.SAFE, null, safeStand, light, buried);
    }

    private static BlockPos detectUnsafeDropOrFloor(ServerLevel level, BlockPos standTarget) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int airDepth = 0;
        for (int dy = 1; dy <= 4; dy++) {
            cursor.set(standTarget.getX(), standTarget.getY() - dy, standTarget.getZ());
            if (!level.isLoaded(cursor)) return null;
            BlockState below = level.getBlockState(cursor);
            if (isLavaOrFireHazard(below)) {
                return cursor.immutable();
            }
            if (below.blocksMotion()) {
                return airDepth >= 3 ? cursor.immutable() : null;
            }
            airDepth++;
        }
        return airDepth >= 3 ? standTarget.below(3) : null;
    }

    /**
     * Checks whether breaking {@code pos} immediately exposes lava or creates a dangerous drop under the bot's feet.
     * Returns null when safe to break; otherwise returns a concise Chinese reason string.
     */
    public static String isUnsafeToBreak(ServerLevel level, BlockPos pos, ServerPlayer bot) {
        if (level == null || pos == null || !level.isLoaded(pos)) {
            return "目标位置未加载";
        }
        BlockPos lava = findAdjacentLava(level, pos);
        if (lava != null) {
            return "邻近岩浆@" + lava.toShortString();
        }
        BlockPos up = pos.above();
        if (level.isLoaded(up) && level.getBlockState(up).getBlock() instanceof FallingBlock) {
            BlockPos sandLava = findAdjacentLava(level, up.above());
            if (sandLava != null) {
                return "上方落砂伴随岩浆@" + sandLava.toShortString();
            }
        }
        if (bot != null && pos.equals(bot.blockPosition().below())) {
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            int drop = 0;
            for (int dy = 1; dy <= 4; dy++) {
                cursor.set(pos.getX(), pos.getY() - dy, pos.getZ());
                if (!level.isLoaded(cursor)) break;
                BlockState st = level.getBlockState(cursor);
                if (isLavaOrFireHazard(st)) {
                    return "脚下正下方存在岩浆/高温@" + cursor.toShortString();
                }
                if (st.blocksMotion()) break;
                drop++;
            }
            if (drop >= 3) {
                return "脚下正下方悬空落差>=" + (drop + 1) + "格";
            }
        }
        return null;
    }

    public static String describeHazard(TargetSafety safety) {
        if (safety == null) return "位置状态未知";
        String where = safety.hazardPos() != null ? "@" + safety.hazardPos().toShortString() : "";
        return switch (safety.hazard()) {
            case LAVA -> "目标本身是岩浆" + where;
            case LAVA_ADJACENT -> "紧邻岩浆" + where;
            case FIRE_OR_MAGMA -> "火焰/岩浆块" + where;
            case POWDER_SNOW -> "细雪陷阱" + where;
            case DROP_CLIFF -> "深坑/悬崖落差" + where;
            case FALLING_ROOF -> "上方有落砂/沙砾" + where;
            case UNLOADED -> "区块未加载";
            case SAFE -> "安全";
        };
    }

    public static String formatBriefTag(TargetSafety safety) {
        if (safety == null) return "";
        List<String> tags = new ArrayList<>();
        if (safety.isSevereHazard()) {
            tags.add("高危:" + describeHazard(safety));
        } else if (safety.hazard() == Hazard.FALLING_ROOF) {
            tags.add("落砂风险");
        }
        if (safety.buried()) {
            tags.add("埋矿");
        }
        if (safety.safeStand() != null) {
            tags.add("安全站位@" + safety.safeStand().getX() + ","
                    + safety.safeStand().getY() + "," + safety.safeStand().getZ());
        } else if (safety.isSevereHazard()) {
            tags.add("无近距安全落脚点");
        }
        if (safety.lightLevel() <= 1) {
            tags.add("暗光" + safety.lightLevel());
        }
        return tags.isEmpty() ? "" : "[" + String.join(", ", tags) + "]";
    }

    private record OreCluster(String id, int count, BlockPos nearest, double distSq, boolean buried, boolean nearLava) {
    }

    public static String scanLocalArea(ServerPlayer bot, int radius) {
        if (bot == null || !(bot.level() instanceof ServerLevel level)) {
            return "身体未就绪";
        }
        int r = radius <= 0 ? 8 : Math.max(4, Math.min(radius, 12));
        BlockPos origin = bot.blockPosition();
        int blockLight = level.getBrightness(LightLayer.BLOCK, origin);
        int rawLight = level.getMaxLocalRawBrightness(origin);
        boolean sky = level.canSeeSky(origin);
        int torches = bot.getInventory().countItem(Items.TORCH) + bot.getInventory().countItem(Items.SOUL_TORCH);
        TargetSafety selfSafety = assessTarget(level, origin, origin);

        List<String> lavaHits = new ArrayList<>();
        List<String> fireMagmaHits = new ArrayList<>();
        List<String> cliffHits = new ArrayList<>();
        List<BlockPos> safeStands = new ArrayList<>();
        List<String> containers = new ArrayList<>();

        Map<String, List<BlockPos>> oreGroups = new LinkedHashMap<>();
        Map<String, List<BlockPos>> logGroups = new LinkedHashMap<>();
        List<String> foodSources = new ArrayList<>();

        int minY = Math.max(level.getMinBuildHeight(), origin.getY() - r);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, origin.getY() + r);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int dy = minY - origin.getY(); dy <= maxY - origin.getY(); dy++) {
            int wy = origin.getY() + dy;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    cursor.set(origin.getX() + dx, wy, origin.getZ() + dz);
                    if (!level.isLoaded(cursor)) continue;
                    BlockState st = level.getBlockState(cursor);
                    if (st.isAir()) continue;

                    if (isLavaState(st)) {
                        if (lavaHits.size() < 6) {
                            lavaHits.add(cursor.getX() + "," + cursor.getY() + "," + cursor.getZ());
                        }
                        continue;
                    }
                    if (isLavaOrFireHazard(st)) {
                        if (fireMagmaHits.size() < 6) {
                            fireMagmaHits.add(shortId(st.getBlock()) + "@" + cursor.getX() + "," + cursor.getY() + "," + cursor.getZ());
                        }
                        continue;
                    }

                    if (isOreBlock(st)) {
                        String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
                        oreGroups.computeIfAbsent(id, k -> new ArrayList<>()).add(cursor.immutable());
                    } else if (ModpackRegistryAdapter.isLogBlock(st)) {
                        String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
                        logGroups.computeIfAbsent(id, k -> new ArrayList<>()).add(cursor.immutable());
                    } else if (foodSources.size() < 6 && isMatureFoodCrop(st)) {
                        foodSources.add(shortId(st.getBlock()) + "(作物)@" + cursor.getX() + "," + cursor.getY() + "," + cursor.getZ());
                    }

                    BlockEntity be = st.hasBlockEntity() ? level.getBlockEntity(cursor) : null;
                    if (be instanceof Container && containers.size() < 6) {
                        containers.add(shortId(st.getBlock()) + "@" + cursor.getX() + "," + cursor.getY() + "," + cursor.getZ());
                    }
                }
            }
        }

        // Sample standable & cliff spots within horizontal radius <= min(6, r).
        int sr = Math.min(6, r);
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -sr; dx <= sr; dx++) {
                for (int dz = -sr; dz <= sr; dz++) {
                    if (dx == 0 && dz == 0 && dy == 0) continue;
                    cursor.set(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                    if (!level.isLoaded(cursor)) continue;
                    if (isSafeStandPos(level, cursor)) {
                        if (safeStands.size() < 8) {
                            safeStands.add(cursor.immutable());
                        }
                    } else if (cliffHits.size() < 4 && !level.getBlockState(cursor).blocksMotion()) {
                        BlockPos drop = detectUnsafeDropOrFloor(level, cursor);
                        if (drop != null && !isLavaOrFireHazard(level.getBlockState(drop))) {
                            cliffHits.add(cursor.getX() + "," + cursor.getY() + "," + cursor.getZ());
                        }
                    }
                }
            }
        }
        safeStands.sort(Comparator.comparingDouble(p -> p.distSqr(origin)));

        List<OreCluster> ores = new ArrayList<>();
        for (var entry : oreGroups.entrySet()) {
            List<BlockPos> list = entry.getValue();
            list.sort(Comparator.comparingDouble(p -> p.distSqr(origin)));
            BlockPos nearest = list.get(0);
            boolean buried = isBuried(level, nearest);
            boolean nearLava = findAdjacentLava(level, nearest) != null;
            ores.add(new OreCluster(entry.getKey(), list.size(), nearest, nearest.distSqr(origin), buried, nearLava));
        }
        ores.sort(Comparator.comparingDouble(OreCluster::distSq));

        List<String> trees = new ArrayList<>();
        List<Map.Entry<String, List<BlockPos>>> logEntries = new ArrayList<>(logGroups.entrySet());
        logEntries.sort(Comparator.comparingDouble(e -> e.getValue().stream()
                .mapToDouble(p -> p.distSqr(origin)).min().orElse(Double.MAX_VALUE)));
        for (int i = 0; i < Math.min(4, logEntries.size()); i++) {
            var entry = logEntries.get(i);
            List<BlockPos> list = entry.getValue();
            list.sort(Comparator.comparingDouble(p -> p.distSqr(origin)));
            BlockPos nearest = list.get(0);
            trees.add(entry.getKey() + "*" + list.size() + "@" + nearest.getX() + "," + nearest.getY() + "," + nearest.getZ());
        }

        List<String> mobs = new ArrayList<>();
        List<String> drops = new ArrayList<>();
        for (Entity e : level.getEntities(bot, bot.getBoundingBox().inflate(r), Entity::isAlive)) {
            if (e instanceof ItemEntity drop && !drop.getItem().isEmpty()) {
                if (drops.size() < 6) {
                    drops.add(BuiltInRegistries.ITEM.getKey(drop.getItem().getItem()).getPath()
                            + "*" + drop.getItem().getCount() + "@" + drop.blockPosition().toShortString());
                }
                if (foodSources.size() < 8 && drop.getItem().has(DataComponents.FOOD)) {
                    foodSources.add(BuiltInRegistries.ITEM.getKey(drop.getItem().getItem()).getPath()
                            + "*" + drop.getItem().getCount() + "(掉落)@" + drop.blockPosition().toShortString());
                }
            } else if (e instanceof Mob mob && mob.getType().getCategory() == MobCategory.MONSTER && mobs.size() < 6) {
                mobs.add(mob.getName().getString() + "@" + mob.blockPosition().toShortString());
            } else if (e instanceof Animal animal && foodSources.size() < 8) {
                if (animal instanceof TamableAnimal tame && tame.isTame()) continue;
                if (!animal.getType().getCategory().isFriendly()) continue;
                foodSources.add(animal.getName().getString() + "@" + animal.blockPosition().toShortString());
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
                "【局部安全详查 r=%d】脚下=%s | 光照 raw=%d block=%d sky=%s | 火把=%d%s%n",
                r,
                selfSafety.hazard() == Hazard.SAFE ? "安全" : describeHazard(selfSafety),
                rawLight, blockLight, sky, torches,
                (rawLight == 0 && !sky && torches == 0) ? " [警告: 当前全黑且无火把]" : ""));

        if (!lavaHits.isEmpty() || !fireMagmaHits.isEmpty() || !cliffHits.isEmpty()) {
            sb.append("- 危险:");
            if (!lavaHits.isEmpty()) sb.append(" 岩浆=").append(lavaHits);
            if (!fireMagmaHits.isEmpty()) sb.append(" 高温/陷阱=").append(fireMagmaHits);
            if (!cliffHits.isEmpty()) sb.append(" 深坑边缘=").append(cliffHits);
            sb.append('\n');
        } else {
            sb.append("- 危险: 半径 ").append(r).append(" 格内未发现岩浆/火/悬崖\n");
        }

        if (!safeStands.isEmpty()) {
            int show = Math.min(4, safeStands.size());
            List<String> standLabels = new ArrayList<>(show);
            for (int i = 0; i < show; i++) {
                BlockPos sp = safeStands.get(i);
                standLabels.add(sp.getX() + "," + sp.getY() + "," + sp.getZ());
            }
            sb.append("- 最近安全落脚点: ").append(standLabels).append('\n');
        }

        if (!ores.isEmpty()) {
            sb.append("- 矿物:");
            int shown = Math.min(6, ores.size());
            for (int i = 0; i < shown; i++) {
                OreCluster oc = ores.get(i);
                BlockPos stand = findNearestSafeStand(level, oc.nearest(), origin, 3);
                sb.append(' ').append(oc.id()).append("*").append(oc.count())
                        .append("@").append(oc.nearest().getX()).append(",").append(oc.nearest().getY()).append(",").append(oc.nearest().getZ())
                        .append("[").append(oc.buried() ? "埋矿" : "露空")
                        .append(oc.nearLava() ? ",邻近岩浆!" : "")
                        .append(stand != null ? ",站位=" + stand.getX() + "," + stand.getY() + "," + stand.getZ() : "")
                        .append("]");
            }
            sb.append('\n');
        }

        if (!trees.isEmpty()) sb.append("- 树木: ").append(trees).append('\n');
        if (!foodSources.isEmpty()) sb.append("- 食物来源: ").append(foodSources).append('\n');
        if (!containers.isEmpty()) sb.append("- 容器: ").append(containers).append('\n');
        if (!mobs.isEmpty()) sb.append("- 敌对生物: ").append(mobs).append('\n');
        if (!drops.isEmpty()) sb.append("- 掉落物: ").append(drops).append('\n');
        return sb.toString().stripTrailing();
    }

    private static boolean isMatureFoodCrop(BlockState state) {
        Block b = state.getBlock();
        if (b instanceof CropBlock crop) return crop.isMaxAge(state);
        if (b instanceof SweetBerryBushBlock) return state.getValue(SweetBerryBushBlock.AGE) >= 2;
        return b == Blocks.MELON || b instanceof PumpkinBlock;
    }

    private static boolean isOreBlock(BlockState state) {
        return ModpackRegistryAdapter.isOreBlock(state);
    }

    private static String shortId(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).getPath();
    }
}
