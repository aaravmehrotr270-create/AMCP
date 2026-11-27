package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Layer-slice batch selection, partial-inventory wave construction, and filtered
 * schematic view windowing.
 */
final class LayerBatchPlanner {
    private record LayerScan(Map<String, Integer> missing, int structuralBlocks) {
    }

    private record PartialPassResult(int picked, boolean complete) {
    }

    private LayerBatchPlanner() {
    }

    static BuildAnalyzer.LayerBatch selectNextLayerBatch(IStaticSchematic schematic, Level level,
                                                         Vec3i origin, int maxStacks) {
        if (schematic == null) return null;
        int cap = Math.max(1, maxStacks);
        int width = schematic.widthX();
        int height = schematic.heightY();
        int length = schematic.lengthZ();
        int totalSchematicBlocks = 0;

        int startY = -1;
        int lastIncompleteY = -1;
        Map<String, Integer> firstReq = new TreeMap<>();
        for (int y = 0; y < height; y++) {
            LayerScan layerScan = scanStructuralLayer(schematic, level, origin, y);
            totalSchematicBlocks += layerScan.structuralBlocks();
            if (!layerScan.missing().isEmpty()) {
                if (startY < 0) {
                    startY = y;
                    firstReq = layerScan.missing();
                }
                lastIncompleteY = y;
            }
        }
        if (startY < 0) return null;

        if (MaterialEstimator.stacksRequired(MaterialEstimator.normalizeForProcurement(firstReq, Map.of())) > cap) {
            Map<String, Integer> partialReq = new TreeMap<>();
            int endZ = 0;
            int endX = 0;
            boolean pickedAny = false;
            boolean truncated = false;
            outer:
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    var state = schematic.getDirect(x, startY, z);
                    if (!BlockStateMatcher.isStructuralSchematicCell(state) || alreadyMatches(level, origin, x, startY, z, state)) continue;
                    String id = BuiltInRegistries.ITEM.getKey(state.getBlock().asItem()).toString();
                    Map<String, Integer> candidate = new TreeMap<>(partialReq);
                    candidate.merge(id, 1, Integer::sum);
                    if (pickedAny && MaterialEstimator.stacksRequired(
                            MaterialEstimator.normalizeForProcurement(candidate, Map.of())) > cap) {
                        truncated = true;
                        break outer;
                    }
                    partialReq = candidate;
                    endZ = z;
                    endX = x;
                    pickedAny = true;
                }
            }
            boolean tail = !truncated && startY >= lastIncompleteY;
            return new BuildAnalyzer.LayerBatch(startY, startY, truncated ? endZ : -1, truncated ? endX : -1,
                    new MaterialPlan(partialReq, totalSchematicBlocks), tail);
        }

        Map<String, Integer> accReq = new TreeMap<>(firstReq);
        int endY = startY;
        for (int y = startY + 1; y < height; y++) {
            Map<String, Integer> layerReq = scanStructuralLayer(schematic, level, origin, y).missing();
            if (layerReq.isEmpty()) {
                endY = y;
                continue;
            }
            Map<String, Integer> merged = new TreeMap<>(accReq);
            for (var e : layerReq.entrySet()) {
                merged.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            if (MaterialEstimator.stacksRequired(MaterialEstimator.normalizeForProcurement(merged, Map.of())) <= cap) {
                accReq = merged;
                endY = y;
            } else {
                break;
            }
        }
        return new BuildAnalyzer.LayerBatch(startY, endY, -1, -1,
                new MaterialPlan(accReq, totalSchematicBlocks), endY >= lastIncompleteY);
    }

    private static LayerScan scanStructuralLayer(IStaticSchematic schematic, Level level,
                                                   Vec3i origin, int y) {
        Map<String, Integer> layerReq = new TreeMap<>();
        int totalBlocks = 0;
        int width = schematic.widthX();
        int length = schematic.lengthZ();
        for (int z = 0; z < length; z++) {
            for (int x = 0; x < width; x++) {
                var state = schematic.getDirect(x, y, z);
                if (!BlockStateMatcher.isStructuralSchematicCell(state)) continue;
                totalBlocks++;
                if (alreadyMatches(level, origin, x, y, z, state)) continue;
                String id = BuiltInRegistries.ITEM.getKey(state.getBlock().asItem()).toString();
                layerReq.merge(id, 1, Integer::sum);
            }
        }
        return new LayerScan(layerReq, totalBlocks);
    }

    static BuildAnalyzer.BatchSelection evaluateBuildMaterials(
            IStaticSchematic schematic, Level level, Vec3i origin,
            MaterialPlan worldMaterials, MaterialPlan savedBillPlan,
            Map<String, Integer> inventory, int batchStackLimit) {
        Map<String, Integer> have = inventory == null ? Map.of() : inventory;
        MaterialPlan bill = worldMaterials != null ? worldMaterials
                : (schematic != null ? MaterialEstimator.analyze(schematic, level, origin, true)
                : new MaterialPlan(Map.of(), 0));
        boolean oversized = MaterialEstimator.exceedsInventoryCapacity(bill)
                || (savedBillPlan != null && MaterialEstimator.exceedsInventoryCapacity(savedBillPlan));
        boolean multiMaterial = bill.required() != null && bill.required().size() >= 2;
        Map<String, Integer> fullMissing = MaterialEstimator.missing(
                savedBillPlan != null && !oversized ? savedBillPlan : bill, have);

        if (!oversized) {
            if (fullMissing.isEmpty()) {
                return new BuildAnalyzer.BatchSelection(null, Map.of(), "", true);
            }
            if (!multiMaterial) {
                return new BuildAnalyzer.BatchSelection(null, fullMissing, "", false);
            }
        }
        BuildAnalyzer.LayerBatch batch = selectNextLayerBatch(schematic, level, origin, batchStackLimit);
        if (batch == null) {
            Map<String, Integer> fallbackMissing = savedBillPlan != null
                    ? MaterialEstimator.missing(savedBillPlan, have) : fullMissing;
            return new BuildAnalyzer.BatchSelection(null, fallbackMissing, "", fallbackMissing.isEmpty());
        }
        Map<String, Integer> batchMissing = MaterialEstimator.missing(batch.materials(), have);
        if (batchMissing.isEmpty()) {
            return new BuildAnalyzer.BatchSelection(batch, Map.of(), batch.label(), true);
        }
        BuildAnalyzer.LayerBatch partial = selectPartialBuildableBatch(schematic, level, origin, have);
        if (partial != null) {
            return new BuildAnalyzer.BatchSelection(partial, Map.of(), partial.label(), true);
        }
        return new BuildAnalyzer.BatchSelection(batch, batchMissing, batch.label(), false);
    }

    static BuildAnalyzer.LayerBatch selectPartialBuildableBatch(
            IStaticSchematic schematic, Level level, Vec3i origin, Map<String, Integer> availableItems) {
        if (schematic == null || availableItems == null || availableItems.isEmpty()) return null;
        int width = schematic.widthX();
        int height = schematic.heightY();
        int length = schematic.lengthZ();
        int startY = -1;
        for (int y = 0; y < height && startY < 0; y++) {
            for (int z = 0; z < length && startY < 0; z++) {
                for (int x = 0; x < width; x++) {
                    BlockState state = schematic.getDirect(x, y, z);
                    if (!BlockStateMatcher.isStructuralSchematicCell(state) || alreadyMatches(level, origin, x, y, z, state)) continue;
                    startY = y;
                    break;
                }
            }
        }
        if (startY < 0) return null;

        Map<String, Integer> pool = new HashMap<>(availableItems);
        BitSet bits = new BitSet(Math.max(1, width * length * (height - startY)));
        Map<String, Integer> partialReq = new TreeMap<>();
        int pickedTotal = 0;
        int firstPickedY = -1;
        int endY = startY;

        for (int y = startY; y < height; y++) {
            PartialPassResult structural = pickPartialLayerPass(schematic, level, origin, y, startY,
                    width, length, pool, bits, partialReq, false);
            PartialPassResult wall = pickPartialLayerPass(schematic, level, origin, y, startY,
                    width, length, pool, bits, partialReq, true);
            int pickedInLayer = structural.picked() + wall.picked();
            pickedTotal += pickedInLayer;
            if (pickedInLayer > 0) {
                if (firstPickedY < 0) firstPickedY = y;
                endY = y;
                break;
            } else if (!structural.complete()) {
                break;
            }
        }
        if (pickedTotal == 0 || firstPickedY < 0) return null;
        BitSet finalBits = bits;
        if (firstPickedY > startY) {
            int layerStride = width * length;
            int bitShift = (firstPickedY - startY) * layerStride;
            finalBits = new BitSet(Math.max(1, layerStride * (endY - firstPickedY + 1)));
            for (int i = bits.nextSetBit(bitShift); i >= 0; i = bits.nextSetBit(i + 1)) {
                finalBits.set(i - bitShift);
            }
        }
        return new BuildAnalyzer.LayerBatch(firstPickedY, endY, -1, -1,
                new MaterialPlan(partialReq, pickedTotal), false,
                new BuildAnalyzer.LayerBatch.CellMask(width, length, firstPickedY, endY, finalBits));
    }

    private static PartialPassResult pickPartialLayerPass(
            IStaticSchematic schematic, Level level, Vec3i origin,
            int y, int startY, int width, int length,
            Map<String, Integer> pool, BitSet bits, Map<String, Integer> partialReq, boolean wallPass) {
        int picked = 0;
        boolean complete = true;
        for (int z = 0; z < length; z++) {
            for (int x = 0; x < width; x++) {
                BlockState state = schematic.getDirect(x, y, z);
                if (!BlockStateMatcher.isStructuralSchematicCell(state) || isWallAttached(state) != wallPass) continue;
                if (alreadyMatches(level, origin, x, y, z, state)) continue;
                String paid = tryConsumePlacementPayment(pool, state);
                if (paid != null) {
                    bits.set(x + width * (z + length * (y - startY)));
                    partialReq.merge(paid, 1, Integer::sum);
                    picked++;
                } else {
                    complete = false;
                }
            }
        }
        return new PartialPassResult(picked, complete);
    }

    private static boolean alreadyMatches(Level level, Vec3i origin, int x, int y, int z, BlockState state) {
        if (level == null || origin == null) return false;
        BlockPos pos = new BlockPos(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
        return BlockStateMatcher.statesMatch(level.getBlockState(pos), state);
    }

    private static String tryConsumePlacementPayment(Map<String, Integer> pool, BlockState state) {
        String id = BuiltInRegistries.ITEM.getKey(state.getBlock().asItem()).toString();
        if (consumeOne(pool, id)) return id;
        if (BlockStateMatcher.isDirtOrGrass(state.getBlock())) {
            for (String alt : BlockStateMatcher.dirtEquivalentsFor(id)) {
                if (consumeOne(pool, alt)) return alt;
            }
        }
        Block unstripped = BlockStateMatcher.unstrippedBlockCounterpart(state.getBlock());
        if (unstripped != null) {
            String alt = BuiltInRegistries.ITEM.getKey(unstripped.asItem()).toString();
            if (consumeOne(pool, alt)) return alt;
        }
        return null;
    }

    private static boolean consumeOne(Map<String, Integer> pool, String id) {
        int have = pool.getOrDefault(id, 0);
        if (have <= 0) return false;
        pool.put(id, have - 1);
        return true;
    }

    private static boolean isWallAttached(BlockState state) {
        if (state == null) return false;
        Block block = state.getBlock();
        if (block instanceof WallSignBlock || block instanceof SignBlock
                || block instanceof WallHangingSignBlock || block instanceof CeilingHangingSignBlock
                || block instanceof FaceAttachedHorizontalDirectionalBlock
                || block instanceof WallTorchBlock || block instanceof TorchBlock
                || block instanceof LanternBlock || block instanceof WallBannerBlock
                || block instanceof BannerBlock || block instanceof LadderBlock
                || block instanceof TripWireHookBlock || block instanceof BushBlock
                || block instanceof CarpetBlock || block instanceof BasePressurePlateBlock
                || block instanceof DoorBlock || block instanceof TrapDoorBlock) {
            return true;
        }
        return state.hasProperty(BlockStateProperties.ATTACH_FACE)
                && state.getValue(BlockStateProperties.ATTACH_FACE) == AttachFace.WALL;
    }

    private static boolean isAlreadyBuiltInFull(IStaticSchematic full, int x, int y, int z, BlockState currentState) {
        if (currentState == null || currentState.isAir()) return false;
        if (!full.inSchematic(x, y, z, currentState)) return false;
        BlockState target = full.getDirect(x, y, z);
        if (target == null || target.isAir() || BlockStateMatcher.isIgnoredSchematicDecoration(target)) return false;
        return BlockStateMatcher.statesMatch(currentState, target);
    }

    static IStaticSchematic windowSchematic(IStaticSchematic full, BuildAnalyzer.LayerBatch batch) {
        if (full == null || batch == null) return full;
        int cappedHeight = Math.min(full.heightY(), batch.endLayerY() + 1);
        return new IStaticSchematic() {
            @Override
            public BlockState getDirect(int x, int y, int z) {
                if (!batch.containsCell(x, y, z)) return Blocks.AIR.defaultBlockState();
                BlockState s = full.getDirect(x, y, z);
                return BlockStateMatcher.isIgnoredSchematicDecoration(s) ? Blocks.AIR.defaultBlockState() : s;
            }

            @Override
            public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approxPlaceable) {
                if (!batch.containsCell(x, y, z)) {
                    return isAlreadyBuiltInFull(full, x, y, z, current) ? current : Blocks.AIR.defaultBlockState();
                }
                BlockState s = full.getDirect(x, y, z);
                if (BlockStateMatcher.isIgnoredSchematicDecoration(s)) return Blocks.AIR.defaultBlockState();
                return full.desiredState(x, y, z, current, approxPlaceable);
            }

            @Override
            public boolean inSchematic(int x, int y, int z, BlockState currentState) {
                if (!full.inSchematic(x, y, z, currentState)) return false;
                if (BlockStateMatcher.isIgnoredSchematicDecoration(full.getDirect(x, y, z))) return false;
                return batch.containsCell(x, y, z) || isAlreadyBuiltInFull(full, x, y, z, currentState);
            }

            @Override public void reset() { full.reset(); }
            @Override public int widthX() { return full.widthX(); }
            @Override public int heightY() { return cappedHeight; }
            @Override public int lengthZ() { return full.lengthZ(); }
        };
    }
}
