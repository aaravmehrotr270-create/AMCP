package io.github.amcp.exec;

import com.player2.playerengine.automaton.api.utils.RotationUtils;
import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;
import io.github.amcp.PuppetDriver;
import io.github.amcp.TerrainSafetyProbe;
import io.github.amcp.snapshot.EventKind;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Kind.MOVE: goto, come and follow. The postcondition is a world fact — inside
 * the requested radius and on ground (or inside the follow band) — never "the
 * path process stopped". Follow has a 2-5 block band so it stops when close and
 * resumes when the host moves (§11.6); a goal with no progress backs up once
 * before the deadline reports honestly.
 */
public final class MoveActuator implements Actuator {
    private static final double FOLLOW_STOP = 2.0;
    private static final double FOLLOW_RESUME = 5.0;
    private static final int STUCK_BACKUP_TICKS = 60;

    public enum FollowBand { FOLLOW, HOLD, STOP }

    /** Pure band rule, so the hysteresis can be tested without a path engine. */
    public static FollowBand followBand(double distance) {
        if (distance <= FOLLOW_STOP) return FollowBand.STOP;
        if (distance >= FOLLOW_RESUME) return FollowBand.FOLLOW;
        return FollowBand.HOLD;
    }

    private final CharacterContext owner;
    private Intent current;
    private BlockPos goal;
    private int radius = 2;
    private ServerPlayer followTarget;
    private IntentResult failure;
    private double bestDistance = Double.MAX_VALUE;
    private Vec3 lastFollowPos;
    private int noProgressTicks;
    private boolean backedUp;
    private int pitHoldTicks;
    private int recoveryResumeTicks;
    private int miningStallTicks;
    private long lastProgressTick;
    private boolean placeEnabledForClimb;
    private boolean pausedForCombat;
    private boolean relaxedToGoalNear;

    public MoveActuator(CharacterContext owner) {
        this.owner = owner;
    }

    /** True while an active travel/follow intent made meaningful progress within the last 10s. */
    public boolean isMakingProgress() {
        return current != null && failure == null
                && (goal != null || followTarget != null)
                && (owner.tick() - lastProgressTick <= 200L);
    }

    /** Current Euclidean distance to the active move goal, or -1 when idle/unready. */
    public double distanceToGoal() {
        ServerPlayer body = owner.body();
        if (goal == null || body == null) return -1.0;
        return Math.sqrt(body.position().distanceToSqr(Vec3.atCenterOf(goal)));
    }

    @Override
    public Intent.Kind kind() {
        return Intent.Kind.MOVE;
    }

    @Override
    public void start(Intent intent) {
        current = intent;
        goal = null;
        followTarget = null;
        failure = null;
        bestDistance = Double.MAX_VALUE;
        lastFollowPos = null;
        noProgressTicks = 0;
        backedUp = false;
        pitHoldTicks = 0;
        recoveryResumeTicks = 0;
        miningStallTicks = 0;
        lastProgressTick = owner.tick();
        placeEnabledForClimb = false;
        pausedForCombat = false;
        relaxedToGoalNear = false;
        PuppetDriver driver = owner.driver();
        ServerPlayer body = owner.body();
        if (driver == null || body == null) {
            failure = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        driver.restoreFollowFall();
        String playerName = stringArg(intent, "player");
        if (playerName != null) {
            ServerPlayer target = findPlayer(body, playerName);
            if (target == null) {
                failure = IntentResult.failed(intent, "NO_TARGET");
                return;
            }
            followTarget = target;
            driver.allowWork(true, false);
            driver.allowFollowFall(5);
            driver.setFollowRadius(2);
            driver.follow(target);
            return;
        }
        int x = intArg(intent, "x", Integer.MIN_VALUE);
        int y = intArg(intent, "y", Integer.MIN_VALUE);
        int z = intArg(intent, "z", Integer.MIN_VALUE);
        if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE || z == Integer.MIN_VALUE) {
            failure = IntentResult.failed(intent, "NO_TARGET");
            return;
        }
        radius = Math.max(0, intArg(intent, "radius", 2));
        goal = new BlockPos(x, y, z);
        if (!intent.isAmbient() && "mind.goto".equals(intent.source())
                && body.level() instanceof ServerLevel sl) {
            TerrainSafetyProbe.TargetSafety safety = TerrainSafetyProbe.assessTarget(sl, goal, body.blockPosition());
            if (safety.isSevereHazard()) {
                if (safety.safeStand() != null) {
                    goal = safety.safeStand();
                    radius = Math.min(radius, 1);
                } else {
                    failure = IntentResult.failed(intent,
                            "UNSAFE_TARGET: " + TerrainSafetyProbe.describeHazard(safety)
                                    + "（附近无安全落脚点，请先处理危险或换目标）");
                    return;
                }
            }
        }
        if (driver.isInPowderSnow()) {
            placeEnabledForClimb = true;
            driver.allowWork(true, true);
            if (!driver.startPitEscape()) {
                driver.goTo(goal.getX(), goal.getY(), goal.getZ(), radius);
            }
        } else if (goal.getY() > body.blockPosition().getY() && driver.findOneBlockPitRim() != null) {
            placeEnabledForClimb = true;
            driver.allowWork(true, true);
            driver.startPitEscape();
        } else if (goal.getY() >= body.blockPosition().getY() + 4
                || body.level().dimension() == net.minecraft.world.level.Level.NETHER
                || (goal.getY() >= body.blockPosition().getY() + 2
                        && driver.isTrappedInVerticalPit(goal.getY()))) {
            placeEnabledForClimb = true;
            driver.allowWork(true, true);
            driver.goTo(goal.getX(), goal.getY(), goal.getZ(), radius);
        } else {
            driver.allowWork(true, false);
            driver.goTo(goal.getX(), goal.getY(), goal.getZ(), radius);
        }
    }

    @Override
    public Status tick() {
        if (failure != null) return Status.FINISHED;
        ServerPlayer body = owner.body();
        if (body == null) return Status.FINISHED;
        PuppetDriver combatCheckDriver = owner.driver();
        boolean combatActive = (owner.safety() != null && owner.safety().isCombatRunnerActive())
                || (combatCheckDriver != null && combatCheckDriver.isControllerCombatActive());
        if (combatActive && (followTarget != null || goal != null)) {
            if (!pausedForCombat) {
                pausedForCombat = true;
                if (combatCheckDriver != null) {
                    combatCheckDriver.clearCustomGoal();
                    if (followTarget != null) {
                        combatCheckDriver.stopFollow();
                    }
                }
            }
            noProgressTicks = 0;
            miningStallTicks = 0;
            lastProgressTick = owner.tick();
            return Status.RUNNING;
        }
        if (pausedForCombat) {
            pausedForCombat = false;
            noProgressTicks = 0;
            miningStallTicks = 0;
            lastProgressTick = owner.tick();
            lastFollowPos = body.position();
            if (followTarget != null) {
                bestDistance = Double.MAX_VALUE;
            } else if (goal != null && combatCheckDriver != null) {
                bestDistance = Math.sqrt(body.position().distanceToSqr(Vec3.atCenterOf(goal)));
                combatCheckDriver.allowWork(true, placeEnabledForClimb);
                combatCheckDriver.goTo(goal.getX(), goal.getY(), goal.getZ(), radius);
            }
        }
        if (followTarget != null) {
            if (!followTarget.isAlive() || followTarget.level() != body.level()) {
                failure = IntentResult.failed(current, "NO_TARGET");
                return Status.FINISHED;
            }
            PuppetDriver driver = owner.driver();
            if (pitHoldTicks > 0) {
                pitHoldTicks--;
                return Status.RUNNING;
            }
            double distance = Math.sqrt(followTarget.distanceToSqr(body));
            double dy = Math.abs(followTarget.getY() - body.getY());
            if (driver != null) {
                if (distance < 1.3 && driver.findOneBlockPitRim() != null) {
                    driver.stopFollow();
                    driver.allowWork(true, true);
                    driver.startPitEscape();
                    pitHoldTicks = 25;
                    noProgressTicks = 0;
                    bestDistance = Double.MAX_VALUE;
                    return Status.RUNNING;
                }
                FollowBand effective = dy >= 1.8 ? FollowBand.FOLLOW : followBand(distance);
                switch (effective) {
                    case STOP -> {
                        driver.stopFollow();
                        noProgressTicks = 0;
                        bestDistance = Double.MAX_VALUE;
                        lastFollowPos = body.position();
                        lastProgressTick = owner.tick();
                    }
                    case FOLLOW -> {
                        if (dy >= 4.0) {
                            driver.prepareWaterBucketForFollow();
                        }
                        if (!placeEnabledForClimb && followTarget.getY() - body.getY() >= 2.0
                                && (driver.isInPowderSnow()
                                || driver.isTrappedInVerticalPit(followTarget.blockPosition().getY())
                                || noProgressTicks >= 25)) {
                            placeEnabledForClimb = true;
                            driver.allowWork(true, true);
                        }
                        driver.follow(followTarget);
                        Vec3 currentPos = body.position();
                        boolean movedEnough = lastFollowPos != null
                                && currentPos.distanceToSqr(lastFollowPos) >= 0.25;
                        if (isMiningOrPillaringMakingProgress(driver, body)) {
                            noProgressTicks = 0;
                            lastProgressTick = owner.tick();
                        } else if (movedEnough || distance + 0.5 < bestDistance) {
                            bestDistance = Math.min(bestDistance, distance);
                            lastFollowPos = currentPos;
                            noProgressTicks = 0;
                            lastProgressTick = owner.tick();
                        } else if (!driver.isPathing() && ++noProgressTicks > STUCK_BACKUP_TICKS) {
                            noProgressTicks = 0;
                            bestDistance = distance;
                            lastFollowPos = currentPos;
                            driver.allowWork(true, true);
                            if (driver.startPitEscape()) {
                                pitHoldTicks = 25;
                            } else {
                                driver.backUp();
                                pitHoldTicks = 20;
                            }
                        } else if (driver.isPathing() && dy < 1.8 && ++noProgressTicks > STUCK_BACKUP_TICKS * 3) {
                            noProgressTicks = 0;
                            lastFollowPos = currentPos;
                            driver.allowWork(true, true);
                            if (driver.startPitEscape()) {
                                pitHoldTicks = 25;
                            } else {
                                driver.backUp();
                                pitHoldTicks = 20;
                            }
                        }
                    }
                    case HOLD -> {
                        noProgressTicks = 0;
                        lastFollowPos = body.position();
                        lastProgressTick = owner.tick();
                    }
                }
            }
            // A follow intent stays alive inside the band until it is told to stop.
            return Status.RUNNING;
        }
        if (goal != null) {
            double limit = radius + 0.75;
            double distance = Math.sqrt(body.position().distanceToSqr(Vec3.atCenterOf(goal)));
            boolean targetOccupied = body.level().getBlockState(goal).blocksMotion();
            double eyeDistSq = body.getEyePosition().distanceToSqr(Vec3.atCenterOf(goal));
            PuppetDriver driver = owner.driver();
            var activeGoal = (driver != null && driver.baritone() != null)
                    ? driver.baritone().getCustomGoalProcess().getGoal()
                    : null;
            boolean relaxedGoalFallback = (targetOccupied || relaxedToGoalNear)
                    && distance <= limit
                    && activeGoal != null
                    && activeGoal.getClass() == com.player2.playerengine.automaton.api.pathing.goals.GoalNear.class;
            boolean inWaterAtGoal = (body.isInWater() || body.isEyeInFluid(net.minecraft.tags.FluidTags.WATER))
                    && body.level().getFluidState(goal).is(net.minecraft.tags.FluidTags.WATER);
            boolean arrived = (body.onGround() || inWaterAtGoal)
                    && (driver == null || !driver.isPlannedClutchFall())
                    && (relaxedGoalFallback
                            || ((distance <= limit || (targetOccupied && eyeDistSq <= 16.0))
                                    && isUnoccludedArrival(body, goal, radius, limit, targetOccupied)));
            if (!arrived) {
                if (recoveryResumeTicks > 0) {
                    if (--recoveryResumeTicks == 0 && driver != null) {
                        if (backedUp && !relaxedToGoalNear) {
                            relaxedToGoalNear = true;
                            driver.goToNear(goal.getX(), goal.getY(), goal.getZ(), Math.max(radius, 3));
                        } else {
                            driver.goTo(goal.getX(), goal.getY(), goal.getZ(), radius);
                        }
                        bestDistance = distance;
                        noProgressTicks = 0;
                        miningStallTicks = 0;
                    }
                } else {
                    boolean activeWork = isMiningOrPillaringMakingProgress(driver, body);
                    boolean closer = distance + 0.5 < bestDistance;
                    if (activeWork || closer) {
                        bestDistance = Math.min(bestDistance, distance);
                        if (closer || lastFollowPos == null
                                || body.position().distanceToSqr(lastFollowPos) >= 0.25) {
                            lastFollowPos = body.position();
                        }
                        noProgressTicks = 0;
                        lastProgressTick = owner.tick();
                    } else if (driver != null && driver.isPathing()
                            && (lastFollowPos == null || body.position().distanceToSqr(lastFollowPos) >= 0.64)) {
                        lastFollowPos = body.position();
                        noProgressTicks = 0;
                        lastProgressTick = owner.tick();
                    } else if (driver != null && !placeEnabledForClimb
                            && (noProgressTicks >= 40
                                || (goal.getY() >= body.blockPosition().getY() + 2
                                        && (driver.isInPowderSnow()
                                        || driver.isTrappedInVerticalPit(goal.getY())
                                        || noProgressTicks >= 25))
                                || ((body.isInWater() || body.isEyeInFluid(net.minecraft.tags.FluidTags.WATER))
                                    && noProgressTicks >= 30))) {
                        placeEnabledForClimb = true;
                        noProgressTicks = 0;
                        driver.allowWork(true, true);
                        driver.goTo(goal.getX(), goal.getY(), goal.getZ(), radius);
                    } else {
                        boolean searching = driver != null && driver.baritone() != null
                                && driver.baritone().getPathingBehavior().getInProgress().isPresent();
                        boolean steepClimbOrTunnel = Math.abs(goal.getY() - body.blockPosition().getY()) >= 10;
                        int stallLimit = (driver != null && (driver.isPathing() || searching || steepClimbOrTunnel))
                                ? STUCK_BACKUP_TICKS * 2 : STUCK_BACKUP_TICKS;
                        if (++noProgressTicks > stallLimit) {
                            if (current.isAmbient()) {
                                return Status.FINISHED;
                            }
                            if (!backedUp) {
                                if (radius < 3 && driver != null) {
                                    radius = 3;
                                    placeEnabledForClimb = true;
                                    noProgressTicks = 0;
                                    driver.allowWork(true, true);
                                    driver.goTo(goal.getX(), goal.getY(), goal.getZ(), radius);
                                    return Status.RUNNING;
                                }
                                backedUp = true;
                                noProgressTicks = 0;
                                boolean recovering = false;
                                if (driver != null) {
                                    driver.allowWork(true, true);
                                    if (driver.startPitEscape()) {
                                        recoveryResumeTicks = 25;
                                        recovering = true;
                                    } else if (steepClimbOrTunnel && distance > 10.0) {
                                        double stepFrac = Math.min(0.5, 10.0 / distance);
                                        int midX = (int) Math.round(body.getX() + (goal.getX() + 0.5 - body.getX()) * stepFrac);
                                        int midY = (int) Math.round(body.getY() + (goal.getY() - body.getY()) * stepFrac);
                                        int midZ = (int) Math.round(body.getZ() + (goal.getZ() + 0.5 - body.getZ()) * stepFrac);
                                        BlockPos midPos = new BlockPos(midX, midY, midZ);
                                        boolean midUnsafe = body.level() instanceof ServerLevel sl
                                                && TerrainSafetyProbe.assessTarget(sl, midPos, body.blockPosition()).isSevereHazard();
                                        if (!midUnsafe) {
                                            driver.goToNear(midX, midY, midZ, 3);
                                            recoveryResumeTicks = 80;
                                            recovering = true;
                                        }
                                    }
                                    if (!recovering && driver.backUp()) {
                                        recoveryResumeTicks = 20;
                                        recovering = true;
                                    }
                                }
                                if (recovering) {
                                    owner.journal().append(owner.tick(), EventKind.PATH_STUCK,
                                            "no progress toward " + goal.getX() + "," + goal.getY() + ","
                                                    + goal.getZ() + " at " + Math.round(distance * 10) / 10.0
                                                    + " blocks; relocating within reachable radius",
                                            java.util.Map.of("goal", goal.toShortString(),
                                                    "distance", Math.round(distance * 10) / 10.0));
                                }
                            } else if (((driver == null || !driver.isPathing()) && !searching
                                    && noProgressTicks > STUCK_BACKUP_TICKS * 2)
                                    || noProgressTicks > STUCK_BACKUP_TICKS * 3) {
                                failure = IntentResult.failed(current, "UNREACHABLE at " + body.blockPosition().toShortString());
                                return Status.FINISHED;
                            }
                        }
                    }
                }
            }
            return arrived ? Status.FINISHED : Status.RUNNING;
        }
        return Status.FINISHED;
    }

    private static boolean isUnoccludedArrival(ServerPlayer body, BlockPos goal, int radius,
                                               double limit, boolean targetOccupied) {
        if (body.blockPosition().equals(goal)) return true;
        if (radius == 0 && body.position().distanceToSqr(Vec3.atCenterOf(goal)) <= 0.85 * 0.85) return true;
        if (targetOccupied) {
            return RotationUtils.reachable(body, goal, Math.max(4.5, limit + 1.5)).isPresent();
        }
        Vec3 targetCenter = Vec3.atCenterOf(goal);
        var eyeHit = body.level().clip(new ClipContext(
                body.getEyePosition(), targetCenter,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, body));
        return eyeHit.getType() == HitResult.Type.MISS;
    }

    private boolean isMiningOrPillaringMakingProgress(PuppetDriver driver, ServerPlayer body) {
        if (driver == null) {
            miningStallTicks = 0;
            return false;
        }
        if (driver.isPillaring()) {
            miningStallTicks = 0;
            return true;
        }
        if (!driver.isMining()) {
            miningStallTicks = 0;
            return false;
        }
        if (lastFollowPos == null || body.position().distanceToSqr(lastFollowPos) >= 0.25) {
            miningStallTicks = 0;
            return true;
        }
        int limit = body.isInWater() ? 80 : 180;
        return ++miningStallTicks <= limit;
    }

    @Override
    public void stop(String reason) {
        PuppetDriver driver = owner.driver();
        if (driver != null) {
            driver.restoreFollowFall();
            if (!owner.building()) {
                driver.allowWork(true, false);
            }
        }
        goal = null;
        followTarget = null;
        miningStallTicks = 0;
        lastProgressTick = 0L;
        pausedForCombat = false;
        relaxedToGoalNear = false;
    }

    @Override
    public IntentResult evaluate(Intent intent) {
        if (failure != null) return failure;
        ServerPlayer body = owner.body();
        if (body == null) return IntentResult.failed(intent, "NOT_READY");
        if (followTarget != null) {
            if (!followTarget.isAlive()) return IntentResult.failed(intent, "NO_TARGET");
            return IntentResult.succeeded(intent, "distance="
                    + Math.round(followTarget.distanceTo(body) * 10) / 10.0);
        }
        if (goal == null) return IntentResult.failed(intent, "NO_TARGET");
        double distance = Math.sqrt(body.position().distanceToSqr(Vec3.atCenterOf(goal)));
        return IntentResult.succeeded(intent, "arrived at " + goal.getX() + ","
                + goal.getY() + "," + goal.getZ() + " distance="
                + Math.round(distance * 10) / 10.0);
    }

    private static ServerPlayer findPlayer(ServerPlayer body, String name) {
        if (body.getServer() == null) return null;
        for (ServerPlayer player : body.getServer().getPlayerList().getPlayers()) {
            if (player == body) continue;
            if (player.getName().getString().equalsIgnoreCase(name)) return player;
        }
        return null;
    }

    private static String stringArg(Intent intent, String key) {
        Object value = intent.args().get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int intArg(Intent intent, String key, int fallback) {
        Object value = intent.args().get(key);
        if (value instanceof Number number) return number.intValue();
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
