package io.github.amcp.embodiment;

import io.github.amcp.AMCP;
import io.github.amcp.BedSupport;
import io.github.amcp.BodyLook;
import io.github.amcp.Intent;
import io.github.amcp.IntentArbiter;
import io.github.amcp.InventoryPolicy;
import io.github.amcp.PuppetDriver;
import io.github.amcp.Visibility;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.phys.Vec3;

import java.util.Random;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Server-side gaze, reaction, gestures and habits; IDLE/SOCIAL priority,
 * always subordinate to work and safety (§14.1). One instance per character.
 */
public final class Embodiment {
    public static final float MAX_DEGREES_PER_TICK = 18.0f;
    public static final int HOST_GAZE_TICKS = 60;
    public static final int CROUCH_GREET_TICKS = 10;
    public static final int CROUCH_GREET_COOLDOWN_TICKS = 200;
    public static final int IDLE_WANDER_MIN_INTERVAL = 80;
    public static final int IDLE_WANDER_MAX_INTERVAL = 120;
    public static final float IDLE_WANDER_MAX_YAW = 15.0f;
    public static final float IDLE_WANDER_MAX_PITCH = 10.0f;
    public static final int NOD_TICKS = 12;
    public static final int POST_WORK_GAZE_HOLD_TICKS = 20;
    public static final double PERSONAL_SPACE = 1.2;

    private final Random rng = new Random();
    private final IntentArbiter arbiter;
    private final Supplier<PuppetDriver> driver;
    private final BooleanSupplier hasActiveBuild;
    private final LongSupplier serverTicks;
    private BooleanSupplier busySupplier = () -> false;
    private boolean greetingCrouching;
    private java.util.function.Consumer<Vec3> stepAside = position -> {
    };
    /** Host lookup seam; production uses the player list, tests supply a body. */
    private java.util.function.BiFunction<ServerPlayer, Double, ServerPlayer> hostFinder =
            BedSupport::nearestHost;
    private Supplier<String> hostActionSupplier = () -> "";
    private java.util.function.BiPredicate<BlockPos, net.minecraft.world.item.Item> itemPlacer =
            (pos, item) -> false;

    private String hostName;
    private long hostGazeUntil;
    private long crouchUntil;
    private long nextAllowedCrouchTick;
    private long nextIdleWanderTick;
    private float idleTargetYaw;
    private float idleTargetPitch;
    private long conversingUntil;
    private long thinkUntil;
    private float thinkYaw;
    private float thinkPitch;
    private long nodUntil;
    private float nodBasePitch;
    private long nextSpaceCheck;
    private long nextHabitCheck;
    private long nextTorchHabitTick;
    private long lastBusyTick = -1L;
    /** Which gaze case ran on the last tick; shown by /amcp debug. */
    private String lastGaze = "none";

    public Embodiment(IntentArbiter arbiter, Supplier<PuppetDriver> driver,
                      BooleanSupplier hasActiveBuild, LongSupplier serverTicks) {
        this.arbiter = arbiter;
        this.driver = driver;
        this.hasActiveBuild = hasActiveBuild;
        this.serverTicks = serverTicks;
    }

    public void onHostSpoke(String name) {
        if (!isIdle(null)) return;
        hostName = name;
        long now = serverTicks.getAsLong();
        hostGazeUntil = now + HOST_GAZE_TICKS;
    }

    /**
     * The reply just finished: a companion reacts *after* listening, not the
     * instant the host types (§11.3/§11.5). Crouch is subordinate and cooled down.
     */
    public void onReplyFinished() {
        if (!isIdle(null)) return;
        triggerCrouchGreet(serverTicks.getAsLong());
    }

    public boolean triggerCrouchGreet() {
        return triggerCrouchGreet(serverTicks.getAsLong());
    }

    /** Wire the body's "take a step to this spot" action (§11.5/§11.7). */
    public void setStepAside(java.util.function.Consumer<Vec3> action) {
        this.stepAside = action == null ? position -> {
        } : action;
    }

    /** Override only to reproduce a host in a test; production keeps the player list. */
    public void setHostFinder(
            java.util.function.BiFunction<ServerPlayer, Double, ServerPlayer> finder) {
        this.hostFinder = finder == null ? BedSupport::nearestHost : finder;
    }

    /** Recent host place/break supplier, used for §11.5 shoulder positioning. */
    public void setHostActionSupplier(Supplier<String> supplier) {
        this.hostActionSupplier = supplier == null ? () -> "" : supplier;
    }

    /** Real-item placement hook for §11.12 habits without coupling packages. */
    public void setItemPlacer(
            java.util.function.BiPredicate<BlockPos, net.minecraft.world.item.Item> placer) {
        this.itemPlacer = placer == null ? (pos, item) -> false : placer;
    }

    /** Extra busy gate (e.g. non-NORMAL safety or pending recovery/chest state). */
    public void setBusySupplier(BooleanSupplier busy) {
        this.busySupplier = busy == null ? () -> false : busy;
    }

    /** A reply is being spoken: keep the host in view when idle (§11.4). */
    public void onSpeechQueued() {
        if (!isIdle(null)) return;
        conversingUntil = serverTicks.getAsLong() + 60;
    }

    /** A short glance away while thinking, before a long answer when idle (§11.4). */
    public void onThinking(ServerPlayer bot) {
        if (bot == null || !isIdle(null)) return;
        long now = serverTicks.getAsLong();
        thinkUntil = now + 8 + rng.nextInt(12);
        thinkYaw = wrap(bot.getYRot() + (rng.nextBoolean() ? 1 : -1) * (15 + rng.nextInt(15)));
        thinkPitch = -15.0f - rng.nextInt(10);
    }

    /** Two quick pitch dips when agreeing, distinct from a crouch (§11.5). */
    public boolean nod(ServerPlayer bot) {
        if (bot == null || !isIdle(null)) return false;
        nodBasePitch = bot.getXRot();
        nodUntil = serverTicks.getAsLong() + NOD_TICKS;
        return true;
    }

    public boolean triggerCrouchGreet(long now) {
        if (!isIdle(null)) return false;
        if (now < nextAllowedCrouchTick) return false;
        crouchUntil = now + CROUCH_GREET_TICKS;
        nextAllowedCrouchTick = crouchUntil + CROUCH_GREET_COOLDOWN_TICKS;
        return true;
    }

    public static boolean isCrouching(ServerPlayer bot) {
        return bot != null && bot.isShiftKeyDown();
    }

    private PuppetDriver driverOr(PuppetDriver d) {
        return d != null ? d : driver.get();
    }

    public boolean isSubordinate(PuppetDriver pDriver) {
        return !isIdle(pDriver);
    }

    public boolean isIdle(PuppetDriver pDriver) {
        if (hasActiveBuild.getAsBoolean() || busySupplier.getAsBoolean()) return false;
        PuppetDriver d = driverOr(pDriver);
        if (d != null && (d.isMining() || d.isPathing() || d.isControllerBusy())) return false;
        var active = arbiter.active();
        return active == null || active.kind() == Intent.Kind.IDLE;
    }

    /** Strictly true only while completely IDLE; false during combat, mining, building, follow, or movement. */
    public boolean isHostGazeActive(PuppetDriver pDriver) {
        return isIdle(pDriver);
    }

    /** Strictly true only while completely IDLE; false during combat, mining, building, follow, or movement. */
    public boolean isAvoidanceActive(PuppetDriver pDriver) {
        return isIdle(pDriver);
    }

    public void tick(ServerPlayer bot, PuppetDriver pDriver) {
        if (bot == null || !bot.isAlive()) return;
        PuppetDriver driver = driverOr(pDriver);

        boolean idle = isIdle(driver);
        boolean isMining = driver != null && driver.isMining();
        long now = serverTicks.getAsLong();
        ServerPlayer nearHost = hostFinder.apply(bot, 12.0);
        boolean hostLooking = idle && nearHost != null && hostLookingAtMe(bot, nearHost);

        // 1. Gesture: crouch-greet, nod, all subordinate to work and safety.
        // Only clear shift-key if Embodiment itself started the greeting crouch,
        // so Baritone's sneaking during MovementPillar / BuilderProcess is never stomped.
        if (!idle || isMining) {
            if (greetingCrouching && bot.isShiftKeyDown()) {
                bot.setShiftKeyDown(false);
            }
            greetingCrouching = false;
            crouchUntil = 0;
            nodUntil = 0;
            hostGazeUntil = 0;
            conversingUntil = 0;
            thinkUntil = 0;
        } else if (now < crouchUntil) {
            bot.setShiftKeyDown(true);
            greetingCrouching = true;
        } else if (greetingCrouching) {
            if (bot.isShiftKeyDown()) {
                bot.setShiftKeyDown(false);
            }
            greetingCrouching = false;
        }

        if (bot.isSleeping()) {
            lastGaze = "sleeping";
            return;
        }

        // 2a. Sleep habit runs before personal-space dodging so adjacent beds
        // beside a sleeping host remain reachable across repeated night wakes.
        if (idle && tickSleepHabit(bot, nearHost, now)) {
            lastGaze = "sleep-habit";
            return;
        }
        boolean hostSleeping = nearHost != null && nearHost.isSleeping();

        // 2b. Personal space, host shoulder positioning, pit escape, and idle shifts (§11.5/§11.7)
        if (idle && !hostSleeping && now >= nextSpaceCheck
                && !hasCollectibleDropNearby(bot, 6.0)) {
            Vec3 target = null;
            if (nearHost != null) {
                if (bot.distanceToSqr(nearHost) < PERSONAL_SPACE * PERSONAL_SPACE) {
                    target = spaceTarget(bot, nearHost);
                } else if (hostWorking(nearHost) && inHostWorkCone(bot, nearHost)) {
                    target = shoulderTarget(bot, nearHost);
                }
            }
            if (target == null && bot.onGround()) {
                target = pitRimTarget(bot);
            }
            if (target != null) {
                stepAside.accept(target);
                nextSpaceCheck = now + 40;
            }
        }

        // 2c. Torch habit when exploring dark overhead-covered caves (§11.12)
        tickDarkTorchHabit(bot, now);

        // 3. Gaze, in strict priority order
        if (isMining) {
            BlockPos miningPos = driver.currentMiningPos();
            if (miningPos != null) {
                var reachable = com.player2.playerengine.automaton.api.utils.RotationUtils.reachable(bot, miningPos, 4.5);
                if (reachable.isPresent()) {
                    if (bot.isInWater()) {
                        com.player2.playerengine.automaton.behavior.LookBehavior.applyEntityRotation(
                                bot, reachable.get().getYaw(), reachable.get().getPitch(), 0.0F, 0.0F);
                    } else {
                        BodyLook.smoothLookAngles(bot, reachable.get().getYaw(), reachable.get().getPitch());
                    }
                } else if (!driver.isLookingAt(miningPos)) {
                    smoothLook(bot, Vec3.atCenterOf(miningPos));
                }
            }
            lastGaze = "mining";
            return;
        }
        if (!idle) {
            hostGazeUntil = 0;
            conversingUntil = 0;
            thinkUntil = 0;
            nodUntil = 0;
            lastBusyTick = now;
            idleTargetYaw = bot.getYRot();
            idleTargetPitch = bot.getXRot();
            nextIdleWanderTick = Math.max(nextIdleWanderTick, now + IDLE_WANDER_MIN_INTERVAL);
            lastGaze = "subordinate";
            return;
        }
        if (now < nodUntil) {
            applyNod(bot, now);
            lastGaze = "nod";
            return;
        }
        if (now < thinkUntil) {
            smoothLookAngles(bot, thinkYaw, thinkPitch);
            lastGaze = "thinking";
            return;
        }
        // Look-at-me reciprocity, and the host keeps the gaze while the reply is
        // being spoken, even if a passing mob appears (§11.4).
        if (nearHost != null) {
            boolean meet = hostLooking && bot.distanceToSqr(nearHost) <= 25.0;
            boolean talking = now < conversingUntil && bot.distanceToSqr(nearHost) <= 144.0;
            if (meet || talking) {
                smoothLook(bot, nearHost.getEyePosition());
                lastGaze = meet ? "host:meet" : "host:talk";
                return;
            }
        }
        Vec3 threatEye = nearestThreatEye(bot);
        if (threatEye != null) {
            smoothLook(bot, threatEye);
            lastGaze = "threat";
            return;
        }
        if (lastBusyTick >= 0 && (now - lastBusyTick) < POST_WORK_GAZE_HOLD_TICKS) {
            lastGaze = "settle";
            return;
        }
        // Do not stare from afar: a host inside 8 blocks is looked at, otherwise
        // the body falls through to idle behaviour (§11.4).
        if (nearHost != null && bot.distanceToSqr(nearHost) <= 64.0) {
            smoothLook(bot, nearHost.getEyePosition());
            lastGaze = "host:" + nearHost.getName().getString();
            return;
        }
        // "You look, I look too": follow the host's aim when nearby and idle.
        if (nearHost != null && !hostLooking && bot.distanceToSqr(nearHost) <= 64.0) {
            Vec3 view = nearHost.getViewVector(1.0f);
            smoothLook(bot, nearHost.getEyePosition().add(view.scale(8.0)));
            lastGaze = "hostview";
            return;
        }
        if (now >= nextIdleWanderTick) {
            nextIdleWanderTick = now + IDLE_WANDER_MIN_INTERVAL
                    + rng.nextInt(IDLE_WANDER_MAX_INTERVAL - IDLE_WANDER_MIN_INTERVAL + 1);
            float deltaYaw = (rng.nextFloat() * 2.0f - 1.0f) * IDLE_WANDER_MAX_YAW;
            float deltaPitch = (rng.nextFloat() * 2.0f - 1.0f) * IDLE_WANDER_MAX_PITCH;
            idleTargetYaw = wrap(bot.getYRot() + deltaYaw);
            idleTargetPitch = clamp(bot.getXRot() + deltaPitch, 30.0f);
            AMCP.LOG.info("[AMCP] idle wander target yaw={} pitch={}",
                    String.format(java.util.Locale.ROOT, "%.1f", idleTargetYaw),
                    String.format(java.util.Locale.ROOT, "%.1f", idleTargetPitch));
        }
        if (Math.abs(wrap(idleTargetYaw - bot.getYRot())) > 0.1f
                || Math.abs(idleTargetPitch - bot.getXRot()) > 0.1f) {
            smoothLookAngles(bot, idleTargetYaw, idleTargetPitch);
        }
        lastGaze = "idle";
    }

    /** Two quick pitch dips: down, back, down, back. */
    private void applyNod(ServerPlayer bot, long now) {
        long remaining = nodUntil - now;
        boolean dip = ((remaining / 3) % 2) == 0;
        float target = nodBasePitch + (dip ? 12.0f : 0.0f);
        smoothLookAngles(bot, bot.getYRot(), target);
    }

    /** The nearest standable spot at least two blocks from the host (or a 1-block pit rim), or null. */
    private static Vec3 spaceTarget(ServerPlayer bot, ServerPlayer host) {
        Vec3 away = bot.position().subtract(host.position());
        if (away.horizontalDistanceSqr() < 1.0e-6) away = new Vec3(1.0, 0.0, 0.0);
        double base = Math.atan2(away.z, away.x);
        double[] distances = {2.0, 1.5, 1.0};
        for (int dy : new int[]{0, 1}) {
            for (int i = 0; i < 8; i++) {
                double angle = base + (i % 2 == 0 ? 1 : -1) * ((i + 1) / 2) * (Math.PI / 4.0);
                for (double distance : distances) {
                    double x = host.getX() + Math.cos(angle) * distance;
                    double z = host.getZ() + Math.sin(angle) * distance;
                    BlockPos p = BlockPos.containing(x, bot.getY() + dy, z);
                    if (standable(bot, p)) return dy == 0 ? new Vec3(x, bot.getY(), z) : Vec3.atBottomCenterOf(p);
                }
            }
        }
        return null;
    }

    private boolean hostWorking(ServerPlayer host) {
        if (host.swinging) return true;
        String action = hostActionSupplier.get();
        return action != null && !action.isBlank();
    }

    /** True when standing in front of a mining/building host within 4.5 blocks (§11.5). */
    private static boolean inHostWorkCone(ServerPlayer bot, ServerPlayer host) {
        Vec3 toBot = bot.position().subtract(host.position());
        double distSq = toBot.horizontalDistanceSqr();
        if (distSq > 4.5 * 4.5) return false;
        if (distSq < 1.0e-4) return true;
        Vec3 fwd = host.getViewVector(1.0f);
        double fwdHoriz = Math.hypot(fwd.x, fwd.z);
        if (fwdHoriz < 1.0e-4) return false;
        double dot = (toBot.x * fwd.x + toBot.z * fwd.z) / (Math.sqrt(distSq) * fwdHoriz);
        return dot > 0.45;
    }

    /** Standable spot beside the host's shoulder, outside their forward aim cone (§11.5). */
    private static Vec3 shoulderTarget(ServerPlayer bot, ServerPlayer host) {
        Vec3 fwd = host.getViewVector(1.0f);
        double lookAngle = Math.atan2(fwd.z, fwd.x);
        double[] offsets = {
                Math.toRadians(110), Math.toRadians(-110),
                Math.toRadians(85), Math.toRadians(-85)
        };
        double[] distances = {2.2, 1.8, 2.8};
        for (double offset : offsets) {
            double angle = lookAngle + offset;
            for (double distance : distances) {
                double x = host.getX() + Math.cos(angle) * distance;
                double z = host.getZ() + Math.sin(angle) * distance;
                BlockPos p = BlockPos.containing(x, bot.getY(), z);
                if (standable(bot, p)) return new Vec3(x, bot.getY(), z);
            }
        }
        return null;
    }

    private static Vec3 pitRimTarget(ServerPlayer bot) {
        var level = bot.level();
        BlockPos feet = bot.blockPosition();
        var above2 = level.getBlockState(feet.above(2));
        if (!above2.isAir() && !above2.canBeReplaced()) return null;
        for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            var side = level.getBlockState(feet.relative(dir));
            if (side.isAir() || side.canBeReplaced()) return null;
        }
        for (var dir : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos rim = feet.above().relative(dir);
            if (standable(bot, rim)) return Vec3.atBottomCenterOf(rim);
        }
        return null;
    }

    private static boolean standable(ServerPlayer bot, BlockPos p) {
        return BedSupport.standable(bot, p);
    }

    /** Nearest real player in the same level within range, ignoring gaze rules. */
    public static ServerPlayer nearestHost(ServerPlayer bot, double range) {
        return BedSupport.nearestHost(bot, range);
    }

    /** Aim cone plus line of sight; the §11.1 rule reused for gaze priority. */
    private static boolean hostLookingAtMe(ServerPlayer bot, ServerPlayer host) {
        return Visibility.isLookingAt(host, bot);
    }

    /** Smoothly turn toward a target, capped at 18 degrees per tick. */
    public static void smoothLook(ServerPlayer bot, Vec3 target) {
        BodyLook.smoothLook(bot, target);
    }

    public static void smoothLookAngles(ServerPlayer bot, float wantedYaw, float wantedPitch) {
        BodyLook.smoothLookAngles(bot, wantedYaw, wantedPitch);
    }

    private static Vec3 nearestThreatEye(ServerPlayer bot) {
        if (!(bot.level() instanceof ServerLevel level)) return null;
        Mob nearest = null;
        double best = 12.0 * 12.0;
        for (Mob mob : level.getEntitiesOfClass(Mob.class,
                bot.getBoundingBox().inflate(12.0),
                e -> e.getType().getCategory() == MobCategory.MONSTER && e.isAlive())) {
            double distance = mob.distanceToSqr(bot);
            if (distance < best) {
                best = distance;
                nearest = mob;
            }
        }
        return nearest == null ? null : nearest.getEyePosition();
    }

    /** One line for /amcp debug: why gaze/gesture is or is not active right now. */
    public String debugState(ServerPlayer bot) {
        long now = serverTicks.getAsLong();
        String yaw = bot == null ? "-" : String.format(java.util.Locale.ROOT, "%.1f", bot.getYRot());
        String pitch = bot == null ? "-" : String.format(java.util.Locale.ROOT, "%.1f", bot.getXRot());
        return "yaw=" + yaw + " pitch=" + pitch
                + " gaze=" + lastGaze
                + " wanderIn=" + Math.max(0, nextIdleWanderTick - now)
                + " wanderTarget=" + String.format(java.util.Locale.ROOT, "%.1f/%.1f",
                        idleTargetYaw, idleTargetPitch)
                + " host=" + (hostName == null ? "none" : hostName)
                + " hostGazeLeft=" + Math.max(0, hostGazeUntil - now)
                + " conversingLeft=" + Math.max(0, conversingUntil - now)
                + " thinkingLeft=" + Math.max(0, thinkUntil - now)
                + " nodLeft=" + Math.max(0, nodUntil - now)
                + " crouching=" + (bot != null && bot.isShiftKeyDown())
                + " crouchLeft=" + Math.max(0, crouchUntil - now)
                + " idle=" + isIdle(null)
                + " subordinate=" + isSubordinate(null);
    }

    public void reset() {
        hostName = null;
        hostGazeUntil = 0;
        crouchUntil = 0;
        nextAllowedCrouchTick = 0;
        nextIdleWanderTick = 0;
        idleTargetYaw = 0;
        idleTargetPitch = 0;
        conversingUntil = 0;
        thinkUntil = 0;
        nodUntil = 0;
        nextSpaceCheck = 0;
        nextHabitCheck = 0;
        nextTorchHabitTick = 0;
        lastBusyTick = -1L;
        lastGaze = "none";
    }

    /** Avoid dodging away when collectible drops/gifts are nearby waiting for pickup. */
    private static boolean hasCollectibleDropNearby(ServerPlayer bot, double radius) {
        if (!(bot.level() instanceof ServerLevel level)) return false;
        for (var item : level.getEntitiesOfClass(
                net.minecraft.world.entity.item.ItemEntity.class,
                bot.getBoundingBox().inflate(radius),
                net.minecraft.world.entity.item.ItemEntity::isAlive)) {
            if (!InventoryPolicy.shouldCollectDrop(bot, item)) continue;
            if (Visibility.entityVisible(bot, item)) return true;
        }
        return false;
    }

    /** §11.12: sleep in a nearby spare bed when the host sleeps. */
    private boolean tickSleepHabit(ServerPlayer bot, ServerPlayer nearHost, long now) {
        if (nearHost == null || !nearHost.isSleeping() || now < nextHabitCheck) {
            return false;
        }
        nextHabitCheck = now + 20;
        if (!(bot.level() instanceof ServerLevel level)) return false;
        BlockPos center = nearHost.blockPosition();
        BlockPos bestHead = null;
        BlockPos bestFoot = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(
                center.offset(-8, -2, -8), center.offset(8, 2, 8))) {
            BlockPos headPos = BedSupport.bedHeadAt(level, pos);
            if (headPos == null) continue;
            var headState = level.getBlockState(headPos);
            if (headState.getValue(net.minecraft.world.level.block.BedBlock.OCCUPIED)) continue;
            BlockPos footPos = BedSupport.bedFootPos(level, headPos);
            if (!BedSupport.bedVisible(bot, headPos, footPos)) continue;
            double dist = Math.min(bot.blockPosition().distSqr(headPos),
                    bot.blockPosition().distSqr(footPos));
            if (dist < bestDist) {
                bestDist = dist;
                bestHead = headPos;
                bestFoot = footPos;
            }
        }
        if (bestHead == null) return false;
        if (BedSupport.bedWithinVanillaRange(bot, bestHead)
                || BedSupport.bedWithinVanillaRange(bot, bestFoot)) {
            if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
            var hit = new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(bestHead),
                    net.minecraft.core.Direction.UP, bestHead, false);
            bot.gameMode.useItemOn(bot, level, net.minecraft.world.item.ItemStack.EMPTY,
                    net.minecraft.world.InteractionHand.MAIN_HAND, hit);
            if (bot.isSleeping()) return true;
        }
        Vec3 standSpot = BedSupport.standableBesideBed(bot, bestHead, bestFoot);
        stepAside.accept(standSpot != null ? standSpot : Vec3.atCenterOf(bestHead));
        return false;
    }

    public static BlockPos bedHeadAt(ServerLevel level, BlockPos pos) {
        return BedSupport.bedHeadAt(level, pos);
    }

    public static BlockPos bedFootPos(ServerLevel level, BlockPos headPos) {
        return BedSupport.bedFootPos(level, headPos);
    }

    public static Vec3 standableBesideBed(ServerPlayer bot, BlockPos headPos, BlockPos footPos) {
        return BedSupport.standableBesideBed(bot, headPos, footPos);
    }

    /** §11.12: place a torch when exploring a dark overhead-covered cave (< 3 brightness) with torches. */
    private void tickDarkTorchHabit(ServerPlayer bot, long now) {
        if (hasActiveBuild.getAsBoolean() || now < nextTorchHabitTick || !bot.onGround()) return;
        BlockPos pos = bot.blockPosition();
        if (bot.level().canSeeSky(pos)) return;
        int rawLight = bot.level().getMaxLocalRawBrightness(pos);
        int blockLight = bot.level().getBrightness(net.minecraft.world.level.LightLayer.BLOCK, pos);
        if (rawLight >= 3 || blockLight >= 3) return;
        if (bot.getInventory().countItem(net.minecraft.world.item.Items.TORCH) <= 0) return;
        var state = bot.level().getBlockState(pos);
        if (!state.canBeReplaced() || !state.getFluidState().isEmpty()) return;
        if (!net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState().canSurvive(bot.level(), pos)) {
            return;
        }
        if (itemPlacer.test(pos, net.minecraft.world.item.Items.TORCH)) {
            nextTorchHabitTick = now + 80;
            AMCP.LOG.info("[AMCP] explore torch placed at {} (light={}, blockLight={})",
                    pos, rawLight, blockLight);
        }
    }

    private static float wrap(float degrees) {
        while (degrees > 180.0f) degrees -= 360.0f;
        while (degrees < -180.0f) degrees += 360.0f;
        return degrees;
    }

    private static float clamp(float value, float limit) {
        return Math.max(-limit, Math.min(limit, value));
    }
}
