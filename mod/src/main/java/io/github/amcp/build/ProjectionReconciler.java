package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import com.player2.playerengine.structureprotection.PlayerPlacedBlockStore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Projection-volume reconciliation and site obstruction scans against live world blocks.
 */
final class ProjectionReconciler {
    private ProjectionReconciler() {
    }

    static int countObstructingBlocks(Level level, IStaticSchematic schematic, Vec3i origin) {
        if (level == null || schematic == null || origin == null) return 0;
        int obstructing = 0;
        for (int y = 0; y < schematic.heightY(); y++) {
            for (int z = 0; z < schematic.lengthZ(); z++) {
                for (int x = 0; x < schematic.widthX(); x++) {
                    var desired = schematic.getDirect(x, y, z);
                    if (desired == null) continue;
                    BlockPos pos = new BlockPos(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    var current = level.getBlockState(pos);
                    if (BlockStateMatcher.statesMatch(current, desired)) continue;
                    if (BlockStateMatcher.isNatural(current)) continue;
                    obstructing++;
                }
            }
        }
        return obstructing;
    }

    static int countUnbreakableObstructingBlocks(Level level, IStaticSchematic schematic, Vec3i origin) {
        if (level == null || schematic == null || origin == null) return 0;
        int unbreakable = 0;
        for (int y = 0; y < schematic.heightY(); y++) {
            for (int z = 0; z < schematic.lengthZ(); z++) {
                for (int x = 0; x < schematic.widthX(); x++) {
                    var desired = schematic.getDirect(x, y, z);
                    BlockPos pos = new BlockPos(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    var current = level.getBlockState(pos);
                    if (BlockStateMatcher.statesMatch(current, desired)) continue;
                    if (current.getDestroySpeed(level, pos) < 0.0f) unbreakable++;
                }
            }
        }
        return unbreakable;
    }

    static BuildAnalyzer.VolumeCheckResult reconcileProjectionVolume(
            IStaticSchematic schematic, Level level, Vec3i origin) {
        if (schematic == null || level == null || origin == null) {
            return new BuildAnalyzer.VolumeCheckResult(0, 0, 0, 0, 0, 0, null, null);
        }
        int totalRequired = 0;
        int matched = 0;
        int structuralMissing = 0;
        int lightMissing = 0;
        int wrongOrInconsistent = 0;
        int unprotected = 0;
        BlockPos firstWrong = null;
        BlockPos firstMissing = null;
        PlayerPlacedBlockStore store = PlayerPlacedBlockStore.get();
        String dim = level.dimension().location().toString();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        int w = schematic.widthX();
        int h = schematic.heightY();
        int l = schematic.lengthZ();
        for (int y = 0; y < h; y++) {
            for (int z = 0; z < l; z++) {
                for (int x = 0; x < w; x++) {
                    cursor.set(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    BlockState desired = schematic.getDirect(x, y, z);
                    BlockState current = level.getBlockState(cursor);
                    boolean desiredEmpty = desired == null || BlockStateMatcher.isIgnoredSchematicDecoration(desired);
                    if (desiredEmpty) {
                        if (!current.isAir() && store != null && store.remove(dim, cursor)) unprotected++;
                        continue;
                    }
                    totalRequired++;
                    if (BlockStateMatcher.statesMatch(current, desired)) {
                        matched++;
                        if (store != null) store.add(dim, cursor);
                        continue;
                    }
                    if (!current.isAir()) {
                        wrongOrInconsistent++;
                        if (firstWrong == null) firstWrong = cursor.immutable();
                        if (store != null && store.remove(dim, cursor)) unprotected++;
                    } else if (store != null && store.remove(dim, cursor)) {
                        unprotected++;
                    }
                    boolean isLight = BuildVerifier.isLight(desired);
                    if (isLight) {
                        lightMissing++;
                        if (firstMissing == null) firstMissing = cursor.immutable();
                    } else {
                        structuralMissing++;
                        if (firstMissing == null || BuildVerifier.isLight(
                                schematic.getDirect(
                                        firstMissing.getX() - origin.getX(),
                                        firstMissing.getY() - origin.getY(),
                                        firstMissing.getZ() - origin.getZ()))) {
                            firstMissing = cursor.immutable();
                        }
                    }
                }
            }
        }
        return new BuildAnalyzer.VolumeCheckResult(
                totalRequired, matched, structuralMissing, lightMissing,
                wrongOrInconsistent, unprotected, firstWrong, firstMissing);
    }
}
