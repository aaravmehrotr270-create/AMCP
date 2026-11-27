package io.github.amcp.build;

import com.player2.playerengine.automaton.api.process.IBuilderProcess;
import com.player2.playerengine.automaton.api.schematic.ISchematic;
import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import io.github.amcp.AMCP;
import io.github.amcp.PuppetDriver;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Owns Stage.PREPARE obstruction scanning, clearing via Baritone, stall detection,
 * and foreign-block detection/reroute from LAYERS/LIGHT/VERIFY back to PREPARE.
 */
final class BuildSiteCleaner {
    private boolean prepareStarted;
    private int prepareScanCooldown;
    private int cachedPrepareRemaining = -1;
    private int lastPrepareRemaining = -1;
    private int prepareStallTicks;
    private double bestPrepareDistSq = Double.MAX_VALUE;
    private int foreignClearCycles;
    private List<BlockPos> cachedPrepareTargets = List.of();

    int foreignClearCycles() { return foreignClearCycles; }
    int cachedPrepareRemaining() { return cachedPrepareRemaining; }
    void markNotStarted() { prepareStarted = false; }

    void onProjectionRefreshed() {
        foreignClearCycles = 0;
        resetTracking();
    }

    void resetTracking() {
        prepareStarted = false;
        prepareScanCooldown = 0;
        cachedPrepareRemaining = -1;
        lastPrepareRemaining = 0;
        prepareStallTicks = 0;
        bestPrepareDistSq = Double.MAX_VALUE;
    }

    void beginForeignClearCycle() {
        foreignClearCycles++;
        resetTracking();
        lastPrepareRemaining = -1;
    }

    BuildResult tickPrepare(BuildPlan plan, IBuilderProcess builder, ServerLevel level,
                            ServerPlayer bot, PuppetDriver driver, BuildVerifier verifier,
                            BuildAnalyzer.LayerBatch activeBatch,
                            Predicate<BlockPos> isScaffoldPos,
                            BuildUnreachableNavigator unreachableNav,
                            Runnable unlockVolumeBreaking, Runnable onStageComplete,
                            Runnable onFailCleanup,
                            int placed, int total, int mismatched) {
        if (bot == null || builder == null) {
            onStageComplete.run();
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        if (unreachableNav.isActive()) {
            BuildResult retryRes = unreachableNav.tick(BuildPlan.Stage.PREPARE, plan, level, bot, driver,
                    placed, total, mismatched, 0, cachedPrepareRemaining,
                    "SITE_OBSTRUCTED", () -> prepareStarted = false, onFailCleanup);
            if (retryRes != null) return retryRes;
        }
        unlockVolumeBreaking.run();
        int remainingClear = cachedPrepareRemaining;
        boolean shouldScan = !prepareStarted || !builder.isActive()
                || prepareScanCooldown <= 0 || remainingClear < 0;
        if (shouldScan) {
            List<BlockPos> toClear = findBlocksToClearInBbox(plan, level, activeBatch, isScaffoldPos);
            cachedPrepareTargets = toClear;
            remainingClear = toClear.size();
            cachedPrepareRemaining = remainingClear;
            prepareScanCooldown = remainingClear > 1 && builder.isActive() ? 10
                    : (remainingClear == 1 && builder.isActive() ? 3 : 0);
        } else {
            prepareScanCooldown--;
        }
        if (remainingClear == 0) {
            if (prepareStarted && builder.isActive()) builder.onLostControl();
            resetTracking();
            unreachableNav.reset();
            if (verifier != null) {
                if (activeBatch != null) verifier.sweepLayerRange(activeBatch.startLayerY(), activeBatch.endLayerY());
                else for (int l = 0; l < verifier.height(); l++) verifier.sweepOneLayerNow();
            }
            onStageComplete.run();
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        double distSq = distSqToBbox(bot, plan);
        if (distSq + 1.0 < bestPrepareDistSq) {
            bestPrepareDistSq = distSq;
            prepareStallTicks = 0;
        }
        if (lastPrepareRemaining < 0 || remainingClear < lastPrepareRemaining) {
            lastPrepareRemaining = remainingClear;
            prepareStallTicks = 0;
            unreachableNav.onProgressMade();
        } else if (driver == null || !driver.isMining()) {
            boolean travelingToSite = distSq > 36.0 && driver != null && driver.isPathing();
            if (!travelingToSite) prepareStallTicks++;
        }
        if (!prepareStarted) {
            AMCP.LOG.info("[AMCP] PREPARE stage: clearing {} obstructing block(s) in projection {}",
                    remainingClear, plan.schematicId());
            startPrepareClear(plan, builder, driver, activeBatch);
        } else if (builder.isPaused()) {
            if (builder.isPausedForMissingMaterials()) {
                builder.resume();
                return BuildResult.running(plan.schematicId(), placed, total, mismatched);
            }
            BlockPos unreach = builder.unreachableTargetPos();
            if (unreach != null && driver != null && unreachableNav.canRetry(unreach)) {
                AMCP.LOG.info("[AMCP] PREPARE retrying unreachable target ({},{},{}) within reach radius",
                        unreach.getX(), unreach.getY(), unreach.getZ());
                prepareStarted = false;
                unreachableNav.beginRetry(unreach, level, bot, driver, builder);
                return BuildResult.running(plan.schematicId(), placed, total, mismatched);
            }
            if (unreach != null && !unreachableNav.canRetry(unreach)) {
                if (builder.isActive()) builder.onLostControl();
                onFailCleanup.run();
                Map<String, Integer> detail = new LinkedHashMap<>();
                detail.put("obstructing_blocks", remainingClear);
                detail.put("pos:" + unreach.getX() + "," + unreach.getY() + "," + unreach.getZ(), 1);
                String reason = "SITE_OBSTRUCTED unreachable=" + unreach.getX() + "," + unreach.getY() + "," + unreach.getZ();
                if (ScaffoldPlanner.findDisposableBlock(bot) == null) {
                    reason += " NO_THROWAWAY_BLOCKS";
                    detail.put("throwaway_blocks", 16);
                }
                return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(),
                        placed, total, mismatched, detail, reason);
            }
            if (unreach == null) builder.resume();
        } else if (!builder.isActive()) {
            startPrepareClear(plan, builder, driver, activeBatch);
        }
        if (prepareStallTicks > 400) {
            BlockPos unreach = unreachableNav.failedTarget() != null ? unreachableNav.failedTarget()
                    : (builder.unreachableTargetPos() != null ? builder.unreachableTargetPos()
                    : (cachedPrepareTargets.isEmpty() ? null : cachedPrepareTargets.get(0)));
            if (builder.isActive()) builder.onLostControl();
            onFailCleanup.run();
            Map<String, Integer> detail = new LinkedHashMap<>();
            detail.put("obstructing_blocks", remainingClear);
            String reason = "SITE_OBSTRUCTED";
            if (unreach != null) {
                detail.put("pos:" + unreach.getX() + "," + unreach.getY() + "," + unreach.getZ(), 1);
                reason += " unreachable=" + unreach.getX() + "," + unreach.getY() + "," + unreach.getZ();
            }
            if (ScaffoldPlanner.findDisposableBlock(bot) == null) {
                reason += " NO_THROWAWAY_BLOCKS";
                detail.put("throwaway_blocks", 16);
            }
            return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(),
                    placed, total, mismatched, detail, reason);
        }
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    List<BlockPos> findBlocksToClearInBbox(BuildPlan plan, ServerLevel level,
                                           BuildAnalyzer.LayerBatch activeBatch,
                                           Predicate<BlockPos> isScaffoldPos) {
        return findForeignBlocksInBbox(plan.schematic(), plan.origin(), level, activeBatch, isScaffoldPos);
    }

    /** Returns breakable non-air blocks inside the schematic bbox that do not match the schematic (and are not tracked scaffolds). */
    static List<BlockPos> findForeignBlocksInBbox(IStaticSchematic schematic, Vec3i origin, ServerLevel level,
                                                  BuildAnalyzer.LayerBatch activeBatch,
                                                  Predicate<BlockPos> isScaffoldPos) {
        List<BlockPos> out = new ArrayList<>();
        if (schematic == null || origin == null || level == null) return out;
        int minY = activeBatch != null ? Math.max(0, activeBatch.startLayerY()) : 0;
        int maxY = activeBatch != null ? Math.min(schematic.heightY() - 1, activeBatch.endLayerY())
                : schematic.heightY() - 1;
        for (int y = maxY; y >= minY; y--) {
            for (int z = 0; z < schematic.lengthZ(); z++) {
                for (int x = 0; x < schematic.widthX(); x++) {
                    if (activeBatch != null && !activeBatch.containsCell(x, y, z)) continue;
                    BlockPos pos = new BlockPos(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    if (isScaffoldPos != null && isScaffoldPos.test(pos)) continue;
                    var current = level.getBlockState(pos);
                    if (current.isAir() || !current.getFluidState().isEmpty()) continue;
                    if (current.getDestroySpeed(level, pos) < 0.0f) continue;
                    var desired = schematic.getDirect(x, y, z);
                    if (!BuildAnalyzer.statesMatch(current, desired)) out.add(pos);
                }
            }
        }
        return out;
    }

    private void startPrepareClear(BuildPlan plan, IBuilderProcess builder,
                                   PuppetDriver driver, BuildAnalyzer.LayerBatch activeBatch) {
        if (builder == null || plan.schematic() == null) return;
        if (driver != null) {
            var settings = driver.baritone().settings();
            settings.buildInLayers.set(true);
            settings.layerOrder.set(true);
            settings.startAtLayer.set(1);
            settings.skipFailedLayers.set(true);
            driver.allowWork(true, true);
        }
        builder.build("prepare:" + plan.schematicId(), new ClearSiteSchematic(plan, activeBatch), plan.origin());
        builder.setAuthoritativeSchematic(plan.schematic());
        prepareStarted = true;
    }

    private static double distSqToBbox(ServerPlayer bot, BuildPlan plan) {
        if (bot == null || plan == null || plan.schematic() == null || plan.origin() == null) return 0.0;
        BlockPos p = bot.blockPosition();
        Vec3i o = plan.origin();
        int minX = o.getX(), maxX = minX + Math.max(1, plan.schematic().widthX()) - 1;
        int minY = o.getY(), maxY = minY + Math.max(1, plan.schematic().heightY()) - 1;
        int minZ = o.getZ(), maxZ = minZ + Math.max(1, plan.schematic().lengthZ()) - 1;
        int dx = p.getX() < minX ? minX - p.getX() : (p.getX() > maxX ? p.getX() - maxX : 0);
        int dy = p.getY() < minY ? minY - p.getY() : (p.getY() > maxY ? p.getY() - maxY : 0);
        int dz = p.getZ() < minZ ? minZ - p.getZ() : (p.getZ() > maxZ ? p.getZ() - maxZ : 0);
        return (double) dx * dx + (double) dy * dy + (double) dz * dz;
    }

    private record ClearSiteSchematic(BuildPlan plan, BuildAnalyzer.LayerBatch activeBatch) implements ISchematic {
        @Override
        public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approxPlaceable) {
            if (activeBatch != null && !activeBatch.containsCell(x, y, z)) {
                return current != null ? current : Blocks.AIR.defaultBlockState();
            }
            var want = plan.schematic().getDirect(x, y, z);
            if (current != null && !current.getFluidState().isEmpty()
                    && (want == null || want.isAir() || BuildAnalyzer.isIgnoredSchematicDecoration(want))) {
                return current;
            }
            if (want == null || BuildAnalyzer.isIgnoredSchematicDecoration(want)) return Blocks.AIR.defaultBlockState();
            if (current != null && !current.isAir() && BuildAnalyzer.statesMatch(current, want)) return current;
            return Blocks.AIR.defaultBlockState();
        }

        @Override public int widthX() { return plan.schematic().widthX(); }
        @Override public int heightY() {
            return activeBatch != null
                    ? Math.min(plan.schematic().heightY(), activeBatch.endLayerY() + 1)
                    : plan.schematic().heightY();
        }
        @Override public int lengthZ() { return plan.schematic().lengthZ(); }
    }
}
