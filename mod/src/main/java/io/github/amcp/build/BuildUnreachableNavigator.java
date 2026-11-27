package io.github.amcp.build;

import com.player2.playerengine.automaton.api.pathing.goals.Goal;
import com.player2.playerengine.automaton.api.process.IBuilderProcess;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.process.BuilderProcess;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import io.github.amcp.AMCP;
import io.github.amcp.PuppetDriver;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Shared unobstructed reach navigation retry state machine for PREPARE, LAYERS, and LIGHT
 * when Baritone pauses on an unreachable build or clear target.
 */
final class BuildUnreachableNavigator {
    private static final int MAX_ATTEMPTS_PER_POS = 2;

    private final Map<BlockPos, Integer> attemptsByPos = new HashMap<>();
    private BlockPos activeUnreachableRetry;
    private BlockPos failedUnreachablePos;
    private int unreachableRetryTicks;
    private double bestUnreachableDistSq = Double.MAX_VALUE;
    private boolean breakingTarget;
    private boolean noValidStands;

    void reset() {
        attemptsByPos.clear();
        activeUnreachableRetry = null;
        failedUnreachablePos = null;
        unreachableRetryTicks = 0;
        bestUnreachableDistSq = Double.MAX_VALUE;
        breakingTarget = false;
        noValidStands = false;
    }

    boolean isActive() { return activeUnreachableRetry != null; }
    BlockPos failedTarget() { return failedUnreachablePos; }

    boolean canRetry(BlockPos pos) {
        if (pos == null || activeUnreachableRetry != null || failedUnreachablePos != null) {
            return false;
        }
        return attemptsByPos.getOrDefault(pos.immutable(), 0) < MAX_ATTEMPTS_PER_POS;
    }

    void onProgressMade() {
        failedUnreachablePos = null;
        attemptsByPos.clear();
    }

    void beginRetry(BlockPos unreach, ServerLevel level, ServerPlayer bot,
                    PuppetDriver driver, IBuilderProcess builder) {
        BlockPos key = unreach.immutable();
        activeUnreachableRetry = key;
        unreachableRetryTicks = 0;
        double distSq = bot.getEyePosition().distanceToSqr(Vec3.atCenterOf(key));
        bestUnreachableDistSq = distSq;
        breakingTarget = level != null && !level.getBlockState(key).isAir()
                && !level.getBlockState(key).canBeReplaced();
        if (isWithinUnoccludedReach(level, bot, driver, distSq)) {
            // Already within unoccluded reach when Baritone paused: allow at most one
            // immediate retry before exhausting this coordinate so it cannot spin.
            attemptsByPos.put(key, MAX_ATTEMPTS_PER_POS);
        } else {
            attemptsByPos.merge(key, 1, Integer::sum);
        }
        noValidStands = false;
        if (builder != null) builder.onLostControl();
        startUnoccludedGoal(level, driver);
    }

    private void startUnoccludedGoal(ServerLevel level, PuppetDriver driver) {
        if (driver == null || activeUnreachableRetry == null) return;
        driver.allowWork(true, true);
        if (level == null || driver.baritone() == null) {
            driver.goTo(activeUnreachableRetry.getX(), activeUnreachableRetry.getY(),
                    activeUnreachableRetry.getZ(), 3);
            return;
        }
        BlockStateInterface bsi = new BlockStateInterface(level);
        Set<BetterBlockPos> validStands = breakingTarget
                ? BuilderProcess.computeUnoccludedBreakStands(activeUnreachableRetry, bsi, Map.of())
                : BuilderProcess.computeUnoccludedPlaceStands(activeUnreachableRetry, bsi, Map.of());
        if (validStands.isEmpty()) {
            noValidStands = true;
            return;
        }
        Goal goal = new BuilderProcess.GoalBreak(activeUnreachableRetry, validStands, Map.of());
        driver.baritone().getCustomGoalProcess().setGoalAndPath(goal);
    }

    private boolean isWithinUnoccludedReach(ServerLevel level, ServerPlayer bot, PuppetDriver driver, double distSq) {
        if (distSq > 20.25 || activeUnreachableRetry == null) return false;
        if (breakingTarget) {
            double reach = driver.baritone() != null
                    ? driver.baritone().getEntityContext().playerController().getBlockReachDistance()
                    : 4.5;
            return RotationUtils.reachable(bot, activeUnreachableRetry, reach).isPresent();
        }
        if (level == null) return true;
        return BuilderProcess.hasUnobstructedPlaceSightline(
                bot.blockPosition(), activeUnreachableRetry, new BlockStateInterface(level));
    }

    BuildResult tick(BuildPlan.Stage currentStage, BuildPlan plan, ServerLevel level,
                     ServerPlayer bot, PuppetDriver driver,
                     int placed, int total, int mismatched,
                     int lightMismatched, int cachedPrepareRemaining,
                     String failurePrefix, Runnable onArrived, Runnable onFailed) {
        if (activeUnreachableRetry == null) return null;
        if (bot == null || driver == null) {
            activeUnreachableRetry = null;
            unreachableRetryTicks = 0;
            return null;
        }
        double distSq = bot.getEyePosition().distanceToSqr(Vec3.atCenterOf(activeUnreachableRetry));
        unreachableRetryTicks++;
        if (distSq + 1.0 < bestUnreachableDistSq) {
            bestUnreachableDistSq = distSq;
        }
        if (isWithinUnoccludedReach(level, bot, driver, distSq)) {
            AMCP.LOG.info("[AMCP] {} reached previously unreachable target ({},{},{}) with clear reach",
                    currentStage, activeUnreachableRetry.getX(),
                    activeUnreachableRetry.getY(), activeUnreachableRetry.getZ());
            driver.clearCustomGoal();
            activeUnreachableRetry = null;
            failedUnreachablePos = null;
            unreachableRetryTicks = 0;
            noValidStands = false;
            onArrived.run();
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        boolean searching = driver.baritone() != null
                && driver.baritone().getPathingBehavior().getInProgress().isPresent();
        boolean settledStop = noValidStands || (!driver.isPathing() && !searching && unreachableRetryTicks > 25);
        if (unreachableRetryTicks > 360 || settledStop) {
            BlockPos target = activeUnreachableRetry;
            activeUnreachableRetry = null;
            unreachableRetryTicks = 0;
            noValidStands = false;
            failedUnreachablePos = target;
            onFailed.run();
            String reason = failurePrefix + " unreachable="
                    + target.getX() + "," + target.getY() + "," + target.getZ();
            Map<String, Integer> detailMap = new LinkedHashMap<>();
            detailMap.put("pos:" + target.getX() + "," + target.getY() + "," + target.getZ(), 1);
            if ("LIGHT_FAILED".equals(failurePrefix)) {
                detailMap.put("light_blocks", lightMismatched);
            } else if ("SITE_OBSTRUCTED".equals(failurePrefix)) {
                detailMap.put("obstructing_blocks", Math.max(1, cachedPrepareRemaining));
            }
            if (ScaffoldPlanner.findDisposableBlock(bot) == null) {
                reason += " NO_THROWAWAY_BLOCKS";
                detailMap.put("throwaway_blocks", 16);
            }
            return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(),
                    placed, total, mismatched, detailMap, reason);
        }
        if ((unreachableRetryTicks == 1 || (unreachableRetryTicks % 20 == 0 && !driver.isPathing() && !searching))
                && !noValidStands) {
            startUnoccludedGoal(level, driver);
        }
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }
}
