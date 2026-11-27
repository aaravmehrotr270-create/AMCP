package io.github.amcp.build;

import com.player2.playerengine.automaton.api.process.IBuilderProcess;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.process.BuilderProcess;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import io.github.amcp.AMCP;
import io.github.amcp.PuppetDriver;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Owns Stage.TEARDOWN and mid-session scaffold teardown before restock/pause:
 * safely retreats from horizontal bridges and steps down pillars while reclaiming scaffolds.
 */
final class BuildTeardownController {
    private final ScaffoldLedger scaffoldLedger;
    private final int teardownRetries;
    private final Map<BlockPos, Integer> teardownAttempts = new HashMap<>();
    private final Set<BlockPos> helperPillars = new HashSet<>();
    private List<BlockPos> teardownList;
    private int teardownIndex;
    private BlockPos teardownMoveGoal;
    private int teardownMoveTicks;
    private double bestTeardownDistSq = Double.MAX_VALUE;
    private boolean pillarFallbackActive;
    private BuildPlan.Stage teardownReturnStage;

    BuildTeardownController(ScaffoldLedger scaffoldLedger, int teardownRetries) {
        this.scaffoldLedger = scaffoldLedger;
        this.teardownRetries = teardownRetries;
    }

    void prepareDirectEntry() {
        helperPillars.clear();
        teardownList = null;
        teardownIndex = 0;
        resetStep();
    }

    void resetStep() {
        teardownMoveGoal = null;
        teardownMoveTicks = 0;
        bestTeardownDistSq = Double.MAX_VALUE;
        pillarFallbackActive = false;
    }

    void syncBaritoneThrowawaysToLedger(ServerLevel level, PuppetDriver driver) {
        if (driver == null || driver.baritone() == null || level == null) return;
        for (long packed : driver.baritone().settings().placedThrowawayBlockPositions) {
            BlockPos pos = BlockPos.of(packed);
            if (!level.isLoaded(pos) || level.getBlockState(pos).isAir()) continue;
            if (!scaffoldLedger.remainingPositions().contains(pos)) {
                scaffoldLedger.record(pos, level.getGameTime());
            }
        }
    }

    boolean startMidSessionIfNeeded(BuildPlan plan, ServerLevel level, PuppetDriver driver,
                                    IBuilderProcess builder, BuildPlan.Stage returnStage) {
        if (driver == null || level == null || plan == null
                || !plan.stages().contains(BuildPlan.Stage.TEARDOWN)) {
            return false;
        }
        syncBaritoneThrowawaysToLedger(level, driver);
        if (plan.schematic() != null && plan.origin() != null) {
            scaffoldLedger.pruneReplacedBySchematic(level, plan.origin(), plan.schematic());
        }
        if (scaffoldLedger.remainingCount() <= 0) return false;
        if (builder != null && builder.isActive()) builder.onLostControl();
        teardownReturnStage = returnStage;
        prepareDirectEntry();
        AMCP.LOG.info("[AMCP] tearing down {} throwaway blocks before returning to {}",
                scaffoldLedger.remainingCount(), returnStage);
        return true;
    }

    BuildResult tickTeardown(BuildPlan plan, ServerLevel level, ServerPlayer bot,
                             PuppetDriver driver, IBuilderProcess builder,
                             BuildVerifier verifier,
                             Consumer<String> persistPlan,
                             Runnable saveAndDisableAllowPlace,
                             Runnable onMidSessionFinished,
                             int placed, int total, int mismatched) {
        saveAndDisableAllowPlace.run();
        if (teardownList == null) {
            scaffoldLedger.pruneReplacedBySchematic(level, plan.origin(), plan.schematic());
            BlockPos centre = new BlockPos(plan.origin().getX(), plan.origin().getY(), plan.origin().getZ());
            teardownList = (bot != null && driver != null)
                    ? scaffoldLedger.teardownOrderForExecution(level, centre, bot.blockPosition())
                    : scaffoldLedger.teardownOrder(centre);
            teardownIndex = 0;
            resetStep();
        }
        if (teardownIndex < teardownList.size()) {
            BlockPos targetPos = teardownList.get(teardownIndex);
            if (bot == null || driver == null) {
                boolean removed = bot != null
                        && scaffoldLedger.canRemove(level, targetPos, bot)
                        && scaffoldLedger.remove(level, targetPos, bot);
                if (removed) {
                    if (verifier != null) verifier.markDirty(targetPos);
                    teardownIndex++;
                    teardownAttempts.remove(targetPos);
                } else {
                    int attempts = teardownAttempts.merge(targetPos, 1, Integer::sum);
                    if (attempts >= teardownRetries) {
                        scaffoldLedger.markLost(targetPos);
                        teardownAttempts.remove(targetPos);
                        teardownIndex++;
                        AMCP.LOG.warn("[AMCP] scaffold LOST pos={} after {} attempts", targetPos, attempts);
                    }
                }
                return BuildResult.running(plan.schematicId(), placed, total, mismatched);
            }
            return tickActiveStep(plan, level, bot, driver, verifier,
                    targetPos, placed, total, mismatched);
        }
        if (scaffoldLedger.remainingCount() > 0) {
            scaffoldLedger.pruneReplacedBySchematic(level, plan.origin(), plan.schematic());
            BlockPos centre = new BlockPos(plan.origin().getX(), plan.origin().getY(), plan.origin().getZ());
            teardownList = (bot != null && driver != null)
                    ? scaffoldLedger.teardownOrderForExecution(level, centre, bot.blockPosition())
                    : scaffoldLedger.teardownOrder(centre);
            teardownIndex = 0;
            resetStep();
            if (teardownList.isEmpty()) {
                if (teardownReturnStage != null) {
                    return finishMidSession(plan, onMidSessionFinished, placed, total, mismatched);
                }
                persistPlan.accept("COMPLETED");
                return BuildResult.succeeded(plan.schematicId(), placed, total,
                        scaffoldLedger.recoveredCount(), scaffoldLedger.lostCount(), "TEARDOWN_DONE");
            }
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        if (teardownReturnStage != null) {
            return finishMidSession(plan, onMidSessionFinished, placed, total, mismatched);
        }
        for (BlockPos left : scaffoldLedger.leftInWorld(level)) {
            scaffoldLedger.markLost(left);
            AMCP.LOG.warn("[AMCP] scaffold still in world pos={}", left);
        }
        if (scaffoldLedger.lostCount() > 0) {
            persistPlan.accept("PARTIAL");
            Map<String, Integer> detail = new LinkedHashMap<>();
            detail.put("scaffoldLost", scaffoldLedger.lostCount());
            for (BlockPos p : scaffoldLedger.lostPositions()) {
                detail.put("pos:" + p.getX() + "," + p.getY() + "," + p.getZ(), 1);
            }
            AMCP.LOG.warn("[AMCP] teardown PARTIAL scaffoldLost={} positions={}",
                    scaffoldLedger.lostCount(), scaffoldLedger.lostPositions());
            return new BuildResult(BuildResult.Status.PARTIAL, plan.schematicId(),
                    placed, total, mismatched, detail,
                    scaffoldLedger.recoveredCount(), scaffoldLedger.lostCount(), "SCAFFOLD_LEFT");
        }
        persistPlan.accept("COMPLETED");
        return BuildResult.succeeded(plan.schematicId(), placed, total,
                scaffoldLedger.recoveredCount(), scaffoldLedger.lostCount(),
                "origin=" + plan.origin().getX() + "," + plan.origin().getY() + "," + plan.origin().getZ());
    }

    BuildPlan.Stage consumeReturnStage() {
        BuildPlan.Stage next = teardownReturnStage != null ? teardownReturnStage : BuildPlan.Stage.LAYERS;
        teardownReturnStage = null;
        return next;
    }

    private BuildResult finishMidSession(BuildPlan plan, Runnable onMidSessionFinished,
                                       int placed, int total, int mismatched) {
        onMidSessionFinished.run();
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    private BuildResult tickActiveStep(BuildPlan plan, ServerLevel level, ServerPlayer bot,
                                       PuppetDriver driver, BuildVerifier verifier,
                                       BlockPos targetPos, int placed, int total, int mismatched) {
        if (level.getBlockState(targetPos).isAir()) {
            scaffoldLedger.markRemoved(targetPos, true);
            if (verifier != null) verifier.markDirty(targetPos);
            teardownAttempts.remove(targetPos);
            teardownIndex++;
            resetStep();
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        BlockPos abovePos = targetPos.above();
        var aboveState = level.getBlockState(abovePos);
        boolean permanentTopObstruction = !scaffoldLedger.remainingPositions().contains(abovePos)
                && ScaffoldLedger.needsSupportBelow(aboveState);
        if (permanentTopObstruction) {
            int attempts = teardownAttempts.merge(targetPos, 1, Integer::sum);
            if (attempts >= teardownRetries) {
                scaffoldLedger.markLost(targetPos);
                teardownAttempts.remove(targetPos);
                teardownIndex++;
                resetStep();
                AMCP.LOG.warn("[AMCP] scaffold LOST pos={} (top obstructed)", targetPos);
            }
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }

        BlockPos feet = bot.blockPosition();
        boolean standingOnTarget = feet.equals(targetPos) || feet.below().equals(targetPos)
                || (Mth.floor(bot.getY() - 0.05) == targetPos.getY()
                && feet.getX() == targetPos.getX() && feet.getZ() == targetPos.getZ());
        boolean airBelowTarget = level.getBlockState(targetPos.below()).isAir()
                || level.getBlockState(targetPos.below()).canBeReplaced();
        boolean hasScaffoldBelow = scaffoldLedger.remainingPositions().contains(targetPos.below());

        if (standingOnTarget && airBelowTarget && !hasScaffoldBelow) {
            BlockPos retreatPos = findHorizontalRetreatStand(level, targetPos);
            if (retreatPos != null) {
                if (!retreatPos.equals(teardownMoveGoal)) {
                    teardownMoveGoal = retreatPos;
                    teardownMoveTicks = 0;
                    bestTeardownDistSq = bot.position().distanceToSqr(Vec3.atCenterOf(retreatPos));
                    driver.goTo(retreatPos.getX(), retreatPos.getY(), retreatPos.getZ(), 0);
                } else {
                    teardownMoveTicks++;
                    double d = bot.position().distanceToSqr(Vec3.atCenterOf(retreatPos));
                    if (d + 0.1 < bestTeardownDistSq) {
                        bestTeardownDistSq = d;
                    } else if (teardownMoveTicks % 20 == 0 && !driver.isPathing()) {
                        driver.goTo(retreatPos.getX(), retreatPos.getY(), retreatPos.getZ(), 0);
                    }
                    if (teardownMoveTicks > 120) {
                        scaffoldLedger.markLost(targetPos);
                        teardownAttempts.remove(targetPos);
                        teardownIndex++;
                        resetStep();
                        AMCP.LOG.warn("[AMCP] horizontal teardown retreat timeout pos={}", targetPos);
                    }
                }
                return BuildResult.running(plan.schematicId(), placed, total, mismatched);
            } else if (airBelowTarget && safeDropDepth(level, targetPos) > 3) {
                int attempts = teardownAttempts.merge(targetPos, 1, Integer::sum);
                if (attempts >= Math.max(teardownRetries, 10)) {
                    scaffoldLedger.markLost(targetPos);
                    teardownAttempts.remove(targetPos);
                    teardownIndex++;
                    resetStep();
                }
                return BuildResult.running(plan.schematicId(), placed, total, mismatched);
            }
        }

        double eyeDistSq = bot.getEyePosition().distanceToSqr(Vec3.atCenterOf(targetPos));
        double reach = driver.baritone().getEntityContext().playerController().getBlockReachDistance();
        boolean canReachNow = standingOnTarget
                || (eyeDistSq <= 20.25 && RotationUtils.reachable(bot, targetPos, reach).isPresent());
        if (!canReachNow) {
            boolean searching = driver.baritone().getPathingBehavior().getInProgress().isPresent();
            if (!targetPos.equals(teardownMoveGoal)) {
                teardownMoveGoal = targetPos;
                teardownMoveTicks = 0;
                bestTeardownDistSq = eyeDistSq;
                pillarFallbackActive = false;
                startUnoccludedTeardownApproach(level, driver, targetPos, false);
            } else {
                teardownMoveTicks++;
                if (eyeDistSq + 1.0 < bestTeardownDistSq) {
                    bestTeardownDistSq = eyeDistSq;
                    teardownMoveTicks = Math.min(teardownMoveTicks, 60);
                } else if (!driver.isPathing() && !searching && teardownMoveTicks >= 15
                        && !pillarFallbackActive && !helperPillars.contains(targetPos)) {
                    pillarFallbackActive = true;
                    driver.clearCustomGoal();
                    startUnoccludedTeardownApproach(level, driver, targetPos, true);
                } else if (teardownMoveTicks % 20 == 0 && !driver.isPathing() && !searching) {
                    if (pillarFallbackActive) {
                        driver.allowWork(true, true);
                        driver.goTo(targetPos.getX(), targetPos.getY(), targetPos.getZ(), 3);
                    } else {
                        startUnoccludedTeardownApproach(level, driver, targetPos, false);
                    }
                }
                int maxWaitTicks = (driver.isPathing() || searching) ? 400 : 120;
                if (teardownMoveTicks > maxWaitTicks) {
                    scaffoldLedger.markLost(targetPos);
                    teardownAttempts.remove(targetPos);
                    teardownIndex++;
                    resetStep();
                    AMCP.LOG.warn("[AMCP] teardown walk timeout pos={}", targetPos);
                }
            }
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }

        if (standingOnTarget && !bot.onGround()) {
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        if (driver.isPathing()) driver.clearCustomGoal();
        boolean removed = scaffoldLedger.canRemove(level, targetPos, bot)
                && scaffoldLedger.remove(level, targetPos, bot);
        if (removed) {
            if (verifier != null) verifier.markDirty(targetPos);
            teardownAttempts.remove(targetPos);
            syncBaritoneThrowawaysToLedger(level, driver);
            Set<BlockPos> newlyAdded = new HashSet<>(scaffoldLedger.remainingPositions());
            if (teardownList != null) newlyAdded.removeAll(teardownList);
            newlyAdded.remove(targetPos);
            driver.allowWork(true, false);
            if (!newlyAdded.isEmpty()) {
                helperPillars.addAll(newlyAdded);
            }
            driver.allowWork(true, false);
            BlockPos centre = new BlockPos(plan.origin().getX(), plan.origin().getY(), plan.origin().getZ());
            teardownList = scaffoldLedger.teardownOrderForExecution(level, centre, bot.blockPosition());
            teardownIndex = 0;
            resetStep();
        } else {
            int attempts = teardownAttempts.merge(targetPos, 1, Integer::sum);
            if (attempts >= Math.max(teardownRetries, 10)) {
                scaffoldLedger.markLost(targetPos);
                teardownAttempts.remove(targetPos);
                teardownIndex++;
                resetStep();
                AMCP.LOG.warn("[AMCP] scaffold LOST pos={} after {} attempts", targetPos, attempts);
            }
        }
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    private static void startUnoccludedTeardownApproach(
            ServerLevel level, PuppetDriver driver, BlockPos targetPos, boolean allowPillar) {
        driver.allowWork(true, allowPillar);
        Set<BetterBlockPos> validStands = BuilderProcess.computeUnoccludedBreakStands(
                targetPos, new BlockStateInterface(level), Map.of());
        if (validStands.isEmpty()) {
            driver.goTo(targetPos.getX(), targetPos.getY(), targetPos.getZ(), 3);
            return;
        }
        driver.baritone().getCustomGoalProcess().setGoalAndPath(
                new BuilderProcess.GoalBreak(targetPos, validStands, Map.of()));
    }

    private BlockPos findHorizontalRetreatStand(ServerLevel level, BlockPos targetPos) {
        Set<BlockPos> remaining = new HashSet<>(scaffoldLedger.remainingPositions());
        BlockPos best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int dy : new int[]{0, -1, 1}) {
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                BlockPos floor = targetPos.relative(dir).offset(0, dy, 0);
                BlockPos stand = floor.above();
                if (!isSafeStandCell(level, stand, floor)) continue;
                int score = (dy == 0 ? 100 : 10) + (remaining.contains(floor) ? 50 : 30);
                if (score > bestScore) {
                    bestScore = score;
                    best = stand;
                }
            }
        }
        return best;
    }

    private static boolean isSafeStandCell(ServerLevel level, BlockPos stand, BlockPos floor) {
        var floorState = level.getBlockState(floor);
        if (floorState.isAir() || floorState.canBeReplaced() || !floorState.getFluidState().isEmpty()) return false;
        var legState = level.getBlockState(stand);
        var headState = level.getBlockState(stand.above());
        return (legState.isAir() || legState.canBeReplaced()) && legState.getFluidState().isEmpty()
                && (headState.isAir() || headState.canBeReplaced()) && headState.getFluidState().isEmpty();
    }

    private static int safeDropDepth(ServerLevel level, BlockPos targetPos) {
        for (int d = 1; d <= 4; d++) {
            var st = level.getBlockState(targetPos.below(d));
            if (!st.isAir() && !st.canBeReplaced()) return d;
        }
        return 5;
    }
}
