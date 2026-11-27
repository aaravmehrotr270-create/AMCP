package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.BitSet;
import java.util.Map;
import java.util.Set;

/**
 * Public facade for schematic material analysis, layer batching, state matching,
 * and projection volume reconciliation. No world writes.
 */
public final class BuildAnalyzer {
    /** Reserve ~24 slots of the 36-slot backpack for tools, food, torches, scaffolding & spare items. */
    public static final int DEFAULT_BATCH_STACK_LIMIT = 12;

    /** One contiguous layer-slice (or sub-layer slice if one layer exceeds cargo capacity). */
    public record LayerBatch(
            int startLayerY,
            int endLayerY,
            int partialEndZ,
            int partialEndX,
            MaterialPlan materials,
            boolean includesTailOfSchematic,
            CellMask cellMask
    ) {
        public LayerBatch(int startLayerY, int endLayerY, int partialEndZ, int partialEndX,
                          MaterialPlan materials, boolean includesTailOfSchematic) {
            this(startLayerY, endLayerY, partialEndZ, partialEndX, materials, includesTailOfSchematic, null);
        }

        public record CellMask(int widthX, int lengthZ, int startY, int endY, BitSet bits) {
            public boolean get(int x, int y, int z) {
                if (bits == null || x < 0 || x >= widthX || z < 0 || z >= lengthZ || y < startY || y > endY) {
                    return false;
                }
                int idx = x + widthX * (z + lengthZ * (y - startY));
                return idx >= 0 && bits.get(idx);
            }
        }

        public boolean isPartialLayer() {
            return (partialEndZ >= 0 && partialEndX >= 0) || cellMask != null;
        }

        public boolean containsCell(int x, int y, int z) {
            if (y < startLayerY || y > endLayerY) return false;
            if (cellMask != null) return cellMask.get(x, y, z);
            if (y == endLayerY && isPartialLayer()) {
                return z < partialEndZ || (z == partialEndZ && x <= partialEndX);
            }
            return true;
        }

        public String label() {
            String range = startLayerY == endLayerY
                    ? "第" + (startLayerY + 1) + "层"
                    : "第" + (startLayerY + 1) + "~" + (endLayerY + 1) + "层";
            return isPartialLayer() ? range + "(部分)" : range;
        }
    }

    public record BatchSelection(LayerBatch batch, Map<String, Integer> missing, String batchLabel, boolean ready) {
    }

    /** Live world consistency snapshot across the schematic bounding box. */
    public record VolumeCheckResult(
            int totalRequired,
            int matched,
            int structuralMissing,
            int lightMissing,
            int wrongOrInconsistent,
            int unprotectedCount,
            BlockPos firstWrongPos,
            BlockPos firstMissingPos) {
        public boolean isComplete() {
            return structuralMissing == 0 && lightMissing == 0 && wrongOrInconsistent == 0;
        }

        public boolean needsStructuralRework() {
            return structuralMissing > 0 || wrongOrInconsistent > 0;
        }
    }

    private BuildAnalyzer() {
    }

    public static MaterialPlan analyze(IStaticSchematic schematic) { return MaterialEstimator.analyze(schematic, null, null, true); }
    public static MaterialPlan analyze(IStaticSchematic schematic, Level level, Vec3i origin) { return MaterialEstimator.analyze(schematic, level, origin, true); }
    public static MaterialPlan analyzeStructural(IStaticSchematic schematic, Level level, Vec3i origin) { return MaterialEstimator.analyze(schematic, level, origin, false); }
    public static MaterialPlan analyzeLights(IStaticSchematic schematic, Level level, Vec3i origin) { return MaterialEstimator.analyze(schematic, level, origin, MaterialEstimator.Scope.LIGHT_ONLY); }
    public static Map<String, Integer> missing(MaterialPlan plan, Map<String, Integer> inventory) { return MaterialEstimator.missing(plan, inventory); }
    public static Map<String, Integer> normalizeForProcurement(Map<String, Integer> items, Map<String, Integer> inventory) { return MaterialEstimator.normalizeForProcurement(items, inventory); }
    public static Map<String, Integer> estimateRawMaterials(Map<String, Integer> missingItems) { return MaterialEstimator.estimateRawMaterials(missingItems); }
    public static int stacksRequired(Map<String, Integer> items) { return MaterialEstimator.stacksRequired(items); }
    public static boolean exceedsInventoryCapacity(MaterialPlan plan) { return MaterialEstimator.exceedsInventoryCapacity(plan); }
    public static int availableBuildStacks(ServerPlayer bot) { return MaterialEstimator.availableBuildStacks(bot); }
    public static Set<String> directPlaceableItemIds(Map<String, Integer> bill) { return MaterialEstimator.directPlaceableItemIds(bill); }
    public static Set<String> expandProtectedWithRaw(Map<String, Integer> bill) { return MaterialEstimator.expandProtectedWithRaw(bill); }

    public static Block unstrippedBlockCounterpart(Block desiredBlock) { return BlockStateMatcher.unstrippedBlockCounterpart(desiredBlock); }
    public static String unstrippedItemCounterpart(String itemId) { return BlockStateMatcher.unstrippedItemCounterpart(itemId); }
    public static boolean requiresAxeForStripping(IStaticSchematic schematic) { return BlockStateMatcher.requiresAxeForStripping(schematic); }
    public static boolean isIgnoredSchematicDecoration(BlockState state) { return BlockStateMatcher.isIgnoredSchematicDecoration(state); }
    public static boolean requiresExactHorizontalFacing(BlockState state) { return BlockStateMatcher.requiresExactHorizontalFacing(state); }
    public static boolean isStructuralSchematicCell(BlockState state) { return BlockStateMatcher.isStructuralSchematicCell(state); }
    public static boolean isTransientOrNeighborProperty(Property<?> prop) { return BlockStateMatcher.isTransientOrNeighborProperty(prop); }
    public static boolean statesMatch(BlockState current, BlockState desired) { return BlockStateMatcher.statesMatch(current, desired); }
    public static boolean isDirtOrGrass(Block block) { return BlockStateMatcher.isDirtOrGrass(block); }
    public static boolean isDirtOrGrassId(String itemId) { return BlockStateMatcher.isDirtOrGrassId(itemId); }
    public static boolean isNatural(BlockState state) { return BlockStateMatcher.isNatural(state); }

    public static int countObstructingBlocks(Level level, IStaticSchematic schematic, Vec3i origin) { return ProjectionReconciler.countObstructingBlocks(level, schematic, origin); }
    public static int countUnbreakableObstructingBlocks(Level level, IStaticSchematic schematic, Vec3i origin) { return ProjectionReconciler.countUnbreakableObstructingBlocks(level, schematic, origin); }
    public static VolumeCheckResult reconcileProjectionVolume(IStaticSchematic schematic, Level level, Vec3i origin) { return ProjectionReconciler.reconcileProjectionVolume(schematic, level, origin); }

    public static LayerBatch selectNextLayerBatch(IStaticSchematic schematic, Level level, Vec3i origin, int maxStacks) {
        return LayerBatchPlanner.selectNextLayerBatch(schematic, level, origin, maxStacks);
    }
    public static BatchSelection evaluateBuildMaterials(IStaticSchematic schematic, Level level, Vec3i origin,
                                                      MaterialPlan worldMaterials, Map<String, Integer> inventory, int batchStackLimit) {
        return LayerBatchPlanner.evaluateBuildMaterials(schematic, level, origin, worldMaterials, null, inventory, batchStackLimit);
    }
    public static BatchSelection evaluateBuildMaterials(IStaticSchematic schematic, Level level, Vec3i origin,
                                                      MaterialPlan worldMaterials, MaterialPlan savedBillPlan,
                                                      Map<String, Integer> inventory, int batchStackLimit) {
        return LayerBatchPlanner.evaluateBuildMaterials(schematic, level, origin, worldMaterials, savedBillPlan, inventory, batchStackLimit);
    }
    public static LayerBatch selectPartialBuildableBatch(IStaticSchematic schematic, Level level, Vec3i origin, Map<String, Integer> availableItems) {
        return LayerBatchPlanner.selectPartialBuildableBatch(schematic, level, origin, availableItems);
    }
    public static IStaticSchematic windowSchematic(IStaticSchematic full, LayerBatch batch) {
        return LayerBatchPlanner.windowSchematic(full, batch);
    }
}
