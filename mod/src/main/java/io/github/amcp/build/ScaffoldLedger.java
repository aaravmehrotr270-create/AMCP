package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CakeBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.RedStoneWireBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BellAttachType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Ledger for throwaway blocks. Teardown is LIFO by height, then distance from
 * the build centre, with a support/fall guard before each removal.
 */
public final class ScaffoldLedger {
    private final Map<BlockPos, Long> placed = new LinkedHashMap<>();
    private final Map<BlockPos, Long> removed = new LinkedHashMap<>();
    private final List<BlockPos> lostPositions = new ArrayList<>();
    private int recovered;
    private int lost;

    public void record(BlockPos pos, long tick) {
        if (pos != null) placed.put(pos.immutable(), tick);
    }

    public void restorePlaced(List<BlockPos> positions, long tick) {
        if (positions != null) {
            for (BlockPos pos : positions) {
                if (pos != null) placed.put(pos.immutable(), tick);
            }
        }
    }

    public void clear() {
        placed.clear();
        removed.clear();
        lostPositions.clear();
        recovered = 0;
        lost = 0;
    }

    public int placedCount() {
        return placed.size();
    }

    public int remainingCount() {
        return placed.size() - removed.size();
    }

    public int recoveredCount() {
        return recovered;
    }

    public int lostCount() {
        return lost;
    }

    public List<BlockPos> lostPositions() {
        return List.copyOf(lostPositions);
    }

    /** Ledger positions still holding any block in the world (teardown truth, §9.4 T4). */
    public List<BlockPos> leftInWorld(ServerLevel level) {
        List<BlockPos> left = new ArrayList<>();
        if (level == null) return left;
        for (BlockPos pos : placed.keySet()) {
            if (removed.containsKey(pos)) continue;
            if (!level.getBlockState(pos).isAir()) left.add(pos);
        }
        return left;
    }

    /** A scaffold that could not be removed after its retry budget is LOST, not skipped. */
    public void markLost(BlockPos pos) {
        if (pos == null || !placed.containsKey(pos) || removed.containsKey(pos)) return;
        removed.put(pos.immutable(), 0L);
        lostPositions.add(pos.immutable());
        lost++;
    }

    public List<BlockPos> placedPositions() {
        return List.copyOf(placed.keySet());
    }

    public List<BlockPos> remainingPositions() {
        List<BlockPos> pending = new ArrayList<>(placed.keySet());
        pending.removeAll(removed.keySet());
        return pending;
    }

    /** Height descending, then distance from centre. */
    public List<BlockPos> teardownOrder(BlockPos centre) {
        List<BlockPos> pending = new ArrayList<>(placed.keySet());
        pending.removeAll(removed.keySet());
        pending.sort(Comparator
                .comparingInt((BlockPos pos) -> pos.getY()).reversed()
                .thenComparingDouble(pos -> centre == null ? 0 : pos.distSqr(centre)));
        return pending;
    }

    /**
     * Execution teardown order: Y descending (peels vertical pillars top-down one
     * block at a time), and within each Y layer peels horizontal bridges from their
     * exposed tips back toward solid/non-scaffold anchors so the body can retreat
     * one block before mining each horizontal step.
     */
    public List<BlockPos> teardownOrderForExecution(ServerLevel level, BlockPos centre, BlockPos botFeet) {
        List<BlockPos> pending = remainingPositions();
        if (pending.isEmpty()) return pending;
        Set<BlockPos> pendingSet = new HashSet<>(pending);
        Map<Integer, List<BlockPos>> byY = new HashMap<>();
        for (BlockPos p : pending) {
            byY.computeIfAbsent(p.getY(), k -> new ArrayList<>()).add(p);
        }
        List<Integer> ys = new ArrayList<>(byY.keySet());
        ys.sort(Comparator.reverseOrder());

        BlockPos foothold = botFeet != null ? botFeet : centre;
        List<BlockPos> ordered = new ArrayList<>(pending.size());
        for (int y : ys) {
            List<BlockPos> layer = byY.get(y);
            Set<BlockPos> layerSet = new HashSet<>(layer);
            Map<BlockPos, Integer> anchorDist = new HashMap<>();
            Queue<BlockPos> queue = new ArrayDeque<>();
            if (level != null) {
                for (BlockPos p : layer) {
                    if (isAnchoredScaffold(level, p, pendingSet)) {
                        anchorDist.put(p, 0);
                        queue.add(p);
                    }
                }
            }
            while (!queue.isEmpty()) {
                BlockPos cur = queue.poll();
                int nextDist = anchorDist.get(cur) + 1;
                for (Direction dir : Direction.Plane.HORIZONTAL) {
                    BlockPos nb = cur.relative(dir);
                    if (layerSet.contains(nb) && !anchorDist.containsKey(nb)) {
                        anchorDist.put(nb, nextDist);
                        queue.add(nb);
                    }
                }
            }
            // BFS from the bot's current foothold so connected horizontal bridges ALWAYS peel
            // from the block farthest from the foothold back toward the bot (never cutting off far blocks).
            Map<BlockPos, Integer> footholdScore = new HashMap<>();
            if (foothold != null) {
                Queue<BlockPos> fhQueue = new ArrayDeque<>();
                for (BlockPos p : layer) {
                    if (Math.abs(p.getX() - foothold.getX()) <= 1
                            && Math.abs(p.getY() - foothold.getY()) <= 1
                            && Math.abs(p.getZ() - foothold.getZ()) <= 1) {
                        int init = (p.getX() == foothold.getX() && p.getZ() == foothold.getZ()) ? 0 : 1;
                        Integer prev = footholdScore.get(p);
                        if (prev == null || init < prev) {
                            footholdScore.put(p, init);
                            fhQueue.add(p);
                        }
                    }
                }
                while (!fhQueue.isEmpty()) {
                    BlockPos cur = fhQueue.poll();
                    int next = footholdScore.get(cur) + 1;
                    for (Direction dir : Direction.Plane.HORIZONTAL) {
                        BlockPos nb = cur.relative(dir);
                        if (layerSet.contains(nb)) {
                            Integer prev = footholdScore.get(nb);
                            if (prev == null || next < prev) {
                                footholdScore.put(nb, next);
                                fhQueue.add(nb);
                            }
                        }
                    }
                }
                for (BlockPos p : layer) {
                    footholdScore.computeIfAbsent(p,
                            k -> 10000 + (int) Math.min(90000L, Math.round(Math.sqrt(k.distSqr(foothold)))));
                }
            }
            boolean standingOnExposedTip = foothold != null
                    && layerSet.contains(foothold.below())
                    && anchorDist.getOrDefault(foothold.below(), 0) > 0;
            layer.sort(standingOnExposedTip
                    ? Comparator
                            .comparingInt((BlockPos p) -> anchorDist.getOrDefault(p, Integer.MAX_VALUE)).reversed()
                            .thenComparing(Comparator.comparingInt(
                                    (BlockPos p) -> footholdScore.getOrDefault(p, 0)).reversed())
                            .thenComparing(Comparator.comparingDouble(
                                    (BlockPos p) -> foothold != null ? p.distSqr(foothold) : 0.0).reversed())
                            .thenComparing(Comparator.comparingLong(
                                    (BlockPos p) -> placed.getOrDefault(p, 0L)).reversed())
                    : Comparator
                            .comparingInt((BlockPos p) -> footholdScore.getOrDefault(
                                    p, anchorDist.getOrDefault(p, Integer.MAX_VALUE))).reversed()
                            .thenComparing(Comparator.comparingInt(
                                    (BlockPos p) -> anchorDist.getOrDefault(p, Integer.MAX_VALUE)).reversed())
                            .thenComparing(Comparator.comparingDouble(
                                    (BlockPos p) -> foothold != null ? p.distSqr(foothold) : 0.0).reversed())
                            .thenComparing(Comparator.comparingLong(
                                    (BlockPos p) -> placed.getOrDefault(p, 0L)).reversed()));
            ordered.addAll(layer);
        }
        return ordered;
    }

    private static boolean isAnchoredScaffold(ServerLevel level, BlockPos pos, Set<BlockPos> pendingScaffolds) {
        BlockPos below = pos.below();
        var belowState = level.getBlockState(below);
        if (!belowState.isAir() && !belowState.canBeReplaced() && !pendingScaffolds.contains(below)) {
            return true;
        }
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos side = pos.relative(dir);
            var sideState = level.getBlockState(side);
            if (!sideState.isAir() && !sideState.canBeReplaced() && !pendingScaffolds.contains(side)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Drops ledger entries inside the schematic that were subsequently replaced by
     * real matching schematic blocks in later build layers.
     */
    public int pruneReplacedBySchematic(ServerLevel level, Vec3i origin, IStaticSchematic schematic) {
        if (level == null || origin == null || schematic == null) return 0;
        int w = schematic.widthX();
        int h = schematic.heightY();
        int l = schematic.lengthZ();
        List<BlockPos> toPrune = new ArrayList<>();
        for (BlockPos pos : placed.keySet()) {
            if (removed.containsKey(pos)) continue;
            int rx = pos.getX() - origin.getX();
            int ry = pos.getY() - origin.getY();
            int rz = pos.getZ() - origin.getZ();
            if (rx < 0 || ry < 0 || rz < 0 || rx >= w || ry >= h || rz >= l) continue;
            var desired = schematic.getDirect(rx, ry, rz);
            if (desired == null || BuildAnalyzer.isIgnoredSchematicDecoration(desired)) continue;
            if (BuildAnalyzer.statesMatch(level.getBlockState(pos), desired)) {
                toPrune.add(pos);
            }
        }
        for (BlockPos p : toPrune) {
            placed.remove(p);
        }
        return toPrune.size();
    }

    /**
     * Filters persisted scaffold positions to loaded blocks that are still non-air
     * and have not been replaced by the schematic's target block.
     */
    public static List<BlockPos> filterLiveScaffolds(
            List<io.github.amcp.memory.BuildPlanMemory.Pos> saved,
            ServerLevel level, Vec3i origin, IStaticSchematic schematic) {
        if (saved == null || saved.isEmpty()) return List.of();
        List<BlockPos> out = new ArrayList<>();
        for (var entry : saved) {
            BlockPos pos = new BlockPos(entry.x(), entry.y(), entry.z());
            if (!out.contains(pos) && isLiveScaffold(pos, level, origin, schematic)) {
                out.add(pos);
            }
        }
        return out;
    }

    private static boolean isLiveScaffold(
            BlockPos pos, ServerLevel level, Vec3i origin, IStaticSchematic schematic) {
        if (level == null || !level.isLoaded(pos)) return true;
        BlockState current = level.getBlockState(pos);
        if (current.isAir()) return false;
        if (origin != null && schematic != null) {
            int rx = pos.getX() - origin.getX();
            int ry = pos.getY() - origin.getY();
            int rz = pos.getZ() - origin.getZ();
            if (rx >= 0 && ry >= 0 && rz >= 0
                    && rx < schematic.widthX() && ry < schematic.heightY() && rz < schematic.lengthZ()) {
                var desired = schematic.getDirect(rx, ry, rz);
                if (desired != null && !BuildAnalyzer.isIgnoredSchematicDecoration(desired)
                        && BuildAnalyzer.statesMatch(current, desired)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * True only for gravity-affected or floor-dependent blocks that would break or fall
     * if their supporting block underneath were removed. Self-supporting roof/wall blocks
     * (planks, stairs, slabs, logs, stone) return false so interior throwaways beneath them
     * can be cleared from inside without disturbing the roof.
     */
    public static boolean needsSupportBelow(BlockState aboveState) {
        if (aboveState == null || aboveState.isAir() || aboveState.is(Blocks.BARRIER)) {
            return false;
        }
        Block block = aboveState.getBlock();
        if (block instanceof FallingBlock
                || block instanceof CarpetBlock
                || block instanceof DoorBlock
                || block instanceof BasePressurePlateBlock
                || block instanceof BaseRailBlock
                || block instanceof BushBlock
                || block instanceof SnowLayerBlock
                || block instanceof RedStoneWireBlock
                || block instanceof DiodeBlock
                || block instanceof StandingSignBlock
                || block instanceof BannerBlock
                || block instanceof BedBlock
                || block instanceof CakeBlock
                || block instanceof FlowerPotBlock
                || block instanceof ScaffoldingBlock
                || block instanceof SugarCaneBlock
                || block instanceof BambooStalkBlock
                || block instanceof CactusBlock) {
            return true;
        }
        if (block instanceof BaseTorchBlock
                && !(block instanceof WallTorchBlock)
                && !(block instanceof RedstoneWallTorchBlock)) {
            return true;
        }
        if (block instanceof LanternBlock) {
            return aboveState.hasProperty(LanternBlock.HANGING) && !aboveState.getValue(LanternBlock.HANGING);
        }
        if (block instanceof FaceAttachedHorizontalDirectionalBlock) {
            return aboveState.hasProperty(FaceAttachedHorizontalDirectionalBlock.FACE)
                    && aboveState.getValue(FaceAttachedHorizontalDirectionalBlock.FACE) == AttachFace.FLOOR;
        }
        if (block instanceof BellBlock) {
            return aboveState.hasProperty(BellBlock.ATTACHMENT)
                    && aboveState.getValue(BellBlock.ATTACHMENT) == BellAttachType.FLOOR;
        }
        return false;
    }

    public boolean canRemove(ServerLevel level, BlockPos pos, ServerPlayer bot) {
        if (pos == null || !placed.containsKey(pos) || removed.containsKey(pos)) return false;
        // Do not remove a piece that currently supports a gravity or floor-attached block still needed.
        // Another throwaway above is fine: LIFO order takes it down first.
        // Self-supporting roof/wall blocks above do not prevent mining interior scaffolds underneath.
        BlockPos above = pos.above();
        var aboveState = level.getBlockState(above);
        if (!placed.containsKey(above) && needsSupportBelow(aboveState)) {
            return false;
        }
        if (bot != null) {
            BlockPos feet = bot.blockPosition();
            if (feet.equals(pos) || feet.below().equals(pos)) {
                // LIFO descent: breaking the step under the body drops it exactly
                // one block. Refuse only when there is nothing to land on.
                return !level.getBlockState(pos.below()).isAir();
            }
        }
        return true;
    }

    /** Real player-mode break; returns whether the ledger recorded a removal. */
    public boolean remove(ServerLevel level, BlockPos pos, ServerPlayer bot) {
        if (!canRemove(level, pos, bot)) return false;
        Item item = level.getBlockState(pos).getBlock().asItem();
        int countBefore = bot.getInventory().countItem(item);
        boolean broken = bot.gameMode.destroyBlock(pos);
        if (!broken) return false;
        removed.put(pos.immutable(), level.getGameTime());
        // Collect this drop now so teardown recovery is the real item, not a
        // duplicate synthesized beside a still-live ItemEntity.
        io.github.amcp.ServerPlayerInteractionManager.collectDropsAt(level, pos, bot);
        int countAfter = bot.getInventory().countItem(item);
        if (countAfter > countBefore) {
            recovered++;
        } else {
            // Recovered item placed in inventory (survival drop collection)
            if (bot.getInventory().add(new ItemStack(item))) {
                recovered++;
            } else {
                lost++;
            }
        }
        return true;
    }

    public void markRemoved(BlockPos pos, boolean recovered) {
        if (pos == null || !placed.containsKey(pos)) return;
        removed.put(pos.immutable(), 0L);
        if (recovered) {
            this.recovered++;
        } else {
            lostPositions.add(pos.immutable());
            this.lost++;
        }
    }
}
