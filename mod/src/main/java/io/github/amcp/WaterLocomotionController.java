package io.github.amcp;

import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.pathing.calc.IPath;
import com.player2.playerengine.automaton.api.pathing.movement.IMovement;
import com.player2.playerengine.automaton.api.utils.IInputOverrideHandler;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.behavior.LookBehavior;
import com.player2.playerengine.automaton.pathing.movement.Movement;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementAscend;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementDescend;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementDiagonal;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementDownward;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementPillar;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementTraverse;
import com.player2.playerengine.automaton.pathing.path.PathExecutor;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import dev.anvilcraft.rg.sd.entity.PlayerActionPack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Dedicated pre-tick 3D swimming and diving controller for liquid traversal.
 * Drives genuine Minecraft 1.13+ sprint-swimming (Pose.SWIMMING), vertical
 * diving/surfacing, 1-block underwater tunnel gliding, and clean shore vaulting,
 * yielding automatically when block breaking/placing, combat, or pit escape is needed.
 */
final class WaterLocomotionController {
    private static final float MAX_YAW_STEP_DEG = 55.0f;
    private static final int STALL_YIELD_TICKS = 18;
    private static final int YIELD_COOLDOWN_TICKS = 12;

    private final ServerPlayer player;
    private final CharacterContext owner;
    private final IBaritone baritone;
    private final PlayerActionPack pack;
    private final MovementRecovery movementRecovery;

    private boolean activeThisTick;
    private boolean jumpedLastTick;
    private int stallTicks;
    private int yieldCooldownTicks;
    private float lastYawStep;
    private double lastPosX = Double.NaN;
    private double lastPosY = Double.NaN;
    private double lastPosZ = Double.NaN;
    private PathExecutor lastExecutor;

    WaterLocomotionController(ServerPlayer player,
                              CharacterContext owner,
                              IBaritone baritone,
                              PlayerActionPack pack,
                              MovementRecovery movementRecovery) {
        this.player = player;
        this.owner = owner;
        this.baritone = baritone;
        this.pack = pack;
        this.movementRecovery = movementRecovery;
    }

    /** Pre-tick 3D water steering entry point running before FakePlayer physics on the same tick. */
    boolean tickPre() {
        this.activeThisTick = false;
        if (this.player == null || this.baritone == null || this.pack == null) {
            releaseExternalSteering(null);
            return false;
        }
        PathExecutor exec = currentExecutor();
        if (this.yieldCooldownTicks > 0) {
            this.yieldCooldownTicks--;
            releaseExternalSteering(exec);
            recordPosition();
            this.lastYawStep = 0.0f;
            return false;
        }
        if (!isBodyEligibleForWaterSteering(exec)) {
            releaseExternalSteering(exec);
            this.stallTicks = 0;
            this.lastYawStep = 0.0f;
            recordPosition();
            return false;
        }

        BlockStateInterface bsi = bsiForBaritone();
        IPath path = exec.getPath();
        List<IMovement> movements = path.movements();
        int curPos = exec.getPosition();
        if (curPos < 0 || curPos >= movements.size()) {
            releaseExternalSteering(exec);
            this.lastYawStep = 0.0f;
            recordPosition();
            return false;
        }

        Movement curMovement = (Movement) movements.get(curPos);
        if (!isCleanWaterMovement(curMovement, bsi)) {
            releaseExternalSteering(exec);
            this.lastYawStep = 0.0f;
            recordPosition();
            return false;
        }

        int advancedPos = advanceProgress(exec, bsi, curPos, movements);
        if (advancedPos != curPos) {
            exec.advancePositionTo(advancedPos);
            curPos = advancedPos;
            if (curPos >= movements.size()) {
                releaseExternalSteering(exec);
                recordPosition();
                return false;
            }
            curMovement = (Movement) movements.get(curPos);
            if (!isCleanWaterMovement(curMovement, bsi)) {
                releaseExternalSteering(exec);
                recordPosition();
                return false;
            }
        }

        exec.setExternalSteeringActive(true);
        this.lastExecutor = exec;

        double moved3d = compute3dMoveSinceLastTick();
        recordPosition();
        if (moved3d < 0.025) {
            if (++this.stallTicks >= STALL_YIELD_TICKS) {
                releaseExternalSteering(exec);
                this.yieldCooldownTicks = YIELD_COOLDOWN_TICKS;
                this.stallTicks = 0;
                this.lastYawStep = 0.0f;
                return false;
            }
        } else {
            this.stallTicks = 0;
        }

        boolean drowningDanger = this.owner != null && this.owner.safety() != null
                && this.owner.safety().state() == SafetyGovernor.State.DANGER
                && "DROWNING".equals(this.owner.safety().reason());

        Lookahead3D target = computeLookahead3D(curPos, movements, bsi);
        BlockPos curDest = curMovement.getDest();
        Movement nextMovement = (curPos + 1 < movements.size()) ? (Movement) movements.get(curPos + 1) : null;

        boolean curShoreExit = isShoreAscendMovement(curMovement, bsi);
        boolean nextShoreExit = !curShoreExit && nextMovement != null
                && isCleanWaterMovement(nextMovement, bsi)
                && isShoreAscendMovement(nextMovement, bsi)
                && horizontalDistSq(nextMovement.getDest()) <= 2.4 * 2.4
                && !this.player.isEyeInFluid(FluidTags.WATER);
        boolean exitingToShore = curShoreExit || nextShoreExit;

        boolean enteringLowTunnel = isEnteringOrInLowTunnel(curMovement, nextMovement, bsi);
        boolean straightVertical = (curMovement instanceof MovementPillar || curMovement instanceof MovementDownward)
                && horizontalDistSq(curDest) <= 0.35 * 0.35;

        double dx = target.pos.x - this.player.getX();
        double dz = target.pos.z - this.player.getZ();
        double dy = target.pos.y - this.player.getY();
        double horizDist = Math.hypot(dx, dz);

        float curYaw = this.player.getYRot();
        float nextYaw = LocomotionMath.computeSteeringYaw(
                curYaw, dx, dz, this.lastYawStep, MAX_YAW_STEP_DEG, LocomotionMath.DEFAULT_REVERSAL_CAP_DEG);
        float yawDiff = (dx * dx + dz * dz < LocomotionMath.MIN_YAW_UPDATE_DIST_SQ)
                ? 0.0f
                : Math.abs(LocomotionMath.wrapDegrees(LocomotionMath.computeTargetYaw(dx, dz) - curYaw));
        this.lastYawStep = LocomotionMath.wrapDegrees(nextYaw - curYaw);

        boolean eyeSubmerged = this.player.isUnderWater() || this.player.isEyeInFluid(FluidTags.WATER);
        boolean allowSprint = Boolean.TRUE.equals(this.baritone.settings().sprintInWater.get())
                && Boolean.TRUE.equals(this.baritone.settings().allowSprint.get());
        boolean usingItem = this.player.isUsingItem();
        boolean blind = this.player.hasEffect(MobEffects.BLINDNESS);
        int food = this.player.getFoodData().getFoodLevel();

        float targetPitch;
        float forward;
        boolean wantJump;
        boolean wantSprint;
        boolean wantSinkDown = false;

        if (exitingToShore && !enteringLowTunnel) {
            targetPitch = -12.0f;
            forward = 1.0f;
            wantJump = true;
            wantSprint = false;
        } else if (drowningDanger && eyeSubmerged && !enteringLowTunnel) {
            targetPitch = -45.0f;
            forward = horizDist > 0.3 ? 1.0f : 0.0f;
            wantJump = true;
            wantSprint = LocomotionMath.shouldSprintSwim(
                    allowSprint, food, usingItem, blind, true, false, horizDist <= 0.35, yawDiff);
        } else if (dy < -0.30
                || (enteringLowTunnel && !eyeSubmerged && !this.player.isSwimming())
                || (curMovement instanceof MovementDownward && this.player.getY() > curDest.getY() + 0.15)) {
            // DIVE_DOWN (or dip under surface to engage Pose.SWIMMING before entering a 1-block overhang)
            targetPitch = LocomotionMath.computeSwimPitch(dx, dy, dz, enteringLowTunnel ? 8.0f : 15.0f, 78.0f);
            wantJump = false;
            if ((eyeSubmerged || this.player.isSwimming()) && !straightVertical) {
                forward = 1.0f;
                wantSprint = LocomotionMath.shouldSprintSwim(
                        allowSprint, food, usingItem, blind, true, false, false, yawDiff);
                if (!this.player.isSwimming()) {
                    wantSinkDown = true;
                }
            } else {
                // ServerPlayer/FakePlayer never runs LocalPlayer.goDownInWater(); do not set sneak (cancels sprint).
                wantSprint = false;
                wantSinkDown = true;
                forward = (enteringLowTunnel && this.player.horizontalCollision)
                        ? 0.0f
                        : (horizDist > 0.20 ? 0.85f : 0.0f);
            }
        } else if (dy > 0.35 || (curMovement instanceof MovementPillar && MovementHelper.isWater(bsi.get0(curDest)))) {
            // SURFACE_UP / ascend through water column
            targetPitch = LocomotionMath.computeSwimPitch(dx, dy, dz, -65.0f, -15.0f);
            wantJump = true;
            forward = horizDist > 0.25 ? 1.0f : 0.0f;
            wantSprint = LocomotionMath.shouldSprintSwim(
                    allowSprint, food, usingItem, blind, eyeSubmerged, false, straightVertical, yawDiff);
        } else {
            // SWIM_CRUISE
            if (enteringLowTunnel && (eyeSubmerged || this.player.isSwimming())) {
                targetPitch = LocomotionMath.computeSwimPitch(dx, dy, dz, -10.0f, 25.0f);
                forward = 1.0f;
                wantJump = false;
                wantSprint = allowSprint && food > 6 && !usingItem && !blind;
            } else if (eyeSubmerged || this.player.isSwimming() || enteringLowTunnel) {
                targetPitch = LocomotionMath.computeSwimPitch(dx, dy, dz, -30.0f, 30.0f);
                forward = 1.0f;
                wantJump = !enteringLowTunnel && dy > 0.45;
                wantSprint = LocomotionMath.shouldSprintSwim(
                        allowSprint, food, usingItem, blind, eyeSubmerged || this.player.isSwimming(),
                        false, false, yawDiff);
            } else {
                // Open water surface cruise: tread smoothly at surface while advancing
                targetPitch = -5.0f;
                forward = 1.0f;
                wantJump = this.player.getY() < curDest.getY() + 0.15;
                wantSprint = false;
            }
        }

        LookBehavior.applyEntityRotation(this.player, nextYaw, targetPitch, 0.0f, 15.0f);
        if (this.pack.isSneaking() || this.player.isShiftKeyDown()) {
            this.pack.setSneaking(false);
        }
        this.pack.setForward(forward);
        this.pack.setStrafing(0.0f);
        if (this.pack.isSprinting() != wantSprint || this.player.isSprinting() != wantSprint) {
            this.pack.setSprinting(wantSprint);
        }
        this.player.setJumping(wantJump);
        if (wantSinkDown && this.player.isInWater()) {
            Vec3 dm = this.player.getDeltaMovement();
            if (dm.y > -0.20) {
                this.player.setDeltaMovement(dm.x, Math.max(-0.20, dm.y - 0.04), dm.z);
                this.player.hasImpulse = true;
            }
        }
        this.jumpedLastTick = wantJump;
        this.activeThisTick = true;
        return true;
    }

    boolean jumpedLastTick() {
        return this.jumpedLastTick;
    }

    boolean isActivelySteering() {
        if (!this.activeThisTick) {
            return false;
        }
        PathExecutor exec = currentExecutor();
        return exec != null && !exec.finished() && !exec.failed() && exec.isExternalSteeringActive();
    }

    void reset() {
        releaseExternalSteering(currentExecutor());
        this.activeThisTick = false;
        this.jumpedLastTick = false;
        this.stallTicks = 0;
        this.yieldCooldownTicks = 0;
        this.lastYawStep = 0.0f;
        this.lastPosX = Double.NaN;
        this.lastPosY = Double.NaN;
        this.lastPosZ = Double.NaN;
    }

    private PathExecutor currentExecutor() {
        if (this.baritone == null || this.baritone.getPathingBehavior() == null) {
            return null;
        }
        if (this.baritone.getPathingBehavior().getCurrent() instanceof PathExecutor exec) {
            return exec;
        }
        return null;
    }

    private void releaseExternalSteering(PathExecutor exec) {
        if (exec != null) {
            exec.setExternalSteeringActive(false);
        }
        if (this.lastExecutor != null && this.lastExecutor != exec) {
            this.lastExecutor.setExternalSteeringActive(false);
        }
        this.lastExecutor = null;
    }

    private boolean isBodyEligibleForWaterSteering(PathExecutor exec) {
        if (exec == null || exec.finished() || exec.failed()) {
            return false;
        }
        if (!this.baritone.getPathingBehavior().isPathing()) {
            return false;
        }
        if (!this.player.isAlive() || this.player.isRemoved() || this.player.isPassenger()
                || this.player.isSleeping() || this.player.getAbilities().flying) {
            return false;
        }
        if (!(this.player.isInWater() || this.player.isEyeInFluid(FluidTags.WATER))) {
            return false;
        }
        if (this.player.isInLava() || this.player.onClimbable()) {
            return false;
        }
        if (this.movementRecovery != null && this.movementRecovery.isPitEscapeActive()) {
            return false;
        }
        if (this.owner != null && this.owner.safety() != null) {
            var safety = this.owner.safety();
            if (safety.requiresFallClutchSneak() || safety.isCombatRunnerActive()) {
                return false;
            }
        }
        if (this.owner != null && this.owner.driver() != null
                && this.owner.driver().isControllerCombatActive()) {
            return false;
        }
        if (ServerPlayerInteractionManager.of(this.player).isMining()
                || (this.owner != null && this.owner.isActivelyMiningBlock())) {
            return false;
        }
        if (this.owner != null && this.owner.building()) {
            return false;
        }
        IInputOverrideHandler io = this.baritone.getInputOverrideHandler();
        return !io.isInputForcedDown(Input.CLICK_LEFT)
                && !io.isInputForcedDown(Input.CLICK_RIGHT)
                && !io.isInputForcedDown(Input.SNEAK);
    }

    private BlockStateInterface bsiForBaritone() {
        if (this.baritone instanceof Baritone impl && impl.bsi != null) {
            return impl.bsi;
        }
        return new BlockStateInterface(this.baritone.getEntityContext());
    }

    private boolean isCleanWaterMovement(Movement m, BlockStateInterface bsi) {
        if (m == null) {
            return false;
        }
        boolean supportedType = m instanceof MovementTraverse
                || m instanceof MovementDiagonal
                || m instanceof MovementAscend
                || m instanceof MovementDescend
                || m instanceof MovementPillar
                || m instanceof MovementDownward;
        if (!supportedType) {
            return false;
        }
        if (!m.toBreak(bsi).isEmpty() || !m.toPlace(bsi).isEmpty()) {
            return false;
        }
        BlockPos src = m.getSrc();
        BlockPos dest = m.getDest();
        boolean touchesWater = MovementHelper.isWater(bsi.get0(src.getX(), src.getY(), src.getZ()))
                || MovementHelper.isWater(bsi.get0(src.getX(), src.getY() - 1, src.getZ()))
                || MovementHelper.isWater(bsi.get0(dest.getX(), dest.getY(), dest.getZ()))
                || MovementHelper.isWater(bsi.get0(dest.getX(), dest.getY() - 1, dest.getZ()));
        return touchesWater;
    }

    private boolean isShoreAscendMovement(Movement m, BlockStateInterface bsi) {
        if (!(m instanceof MovementAscend)) {
            return false;
        }
        BlockPos dest = m.getDest();
        return !MovementHelper.isWater(bsi.get0(dest.getX(), dest.getY(), dest.getZ()))
                && MovementHelper.canWalkOn(bsi, dest.getX(), dest.getY() - 1, dest.getZ(), this.baritone.settings());
    }

    private boolean isEnteringOrInLowTunnel(Movement cur, Movement next, BlockStateInterface bsi) {
        if (isTunnelMovement(cur, bsi) || (next != null && isTunnelMovement(next, bsi))) {
            return true;
        }
        BlockPos feet = this.player.blockPosition();
        return MovementHelper.isWater(bsi.get0(feet.getX(), feet.getY(), feet.getZ()))
                && bsi.get0(feet.getX(), feet.getY() + 1, feet.getZ()).blocksMotion();
    }

    private boolean isTunnelMovement(Movement m, BlockStateInterface bsi) {
        if (m == null) return false;
        BlockPos d = m.getDest();
        return MovementHelper.isWater(bsi.get0(d.getX(), d.getY(), d.getZ()))
                && !MovementHelper.canWalkThrough(bsi, d.getX(), d.getY() + 1, d.getZ(), this.baritone.settings());
    }

    private int advanceProgress(PathExecutor exec, BlockStateInterface bsi, int startPos, List<IMovement> movements) {
        int curPos = startPos;
        double px = this.player.getX();
        double py = this.player.getY();
        double pz = this.player.getZ();

        for (int step = 0; step < 3 && curPos < movements.size() - 1; step++) {
            Movement m = (Movement) movements.get(curPos);
            if (!isCleanWaterMovement(m, bsi)) {
                break;
            }
            BlockPos dest = m.getDest();
            if (!LocomotionMath.hasPassedWaypoint3D(px, py, pz, dest.getX(), dest.getY(), dest.getZ())) {
                break;
            }
            curPos++;
        }
        return curPos;
    }

    private record Lookahead3D(Vec3 pos) {
    }

    private Lookahead3D computeLookahead3D(int curPos, List<IMovement> movements, BlockStateInterface bsi) {
        Movement cur = (Movement) movements.get(curPos);
        BlockPos dest0 = cur.getDest();
        Vec3 chosen = waypointTargetCenter(dest0, bsi);

        int maxLook = Math.min(movements.size() - 1, curPos + 3);
        for (int i = curPos + 1; i <= maxLook; i++) {
            Movement next = (Movement) movements.get(i);
            if (!isCleanWaterMovement(next, bsi) || isShoreAscendMovement(next, bsi)) {
                break;
            }
            BlockPos cand = next.getDest();
            if (!isLineClearInWater(this.player.getX(), this.player.getY() + 0.35, this.player.getZ(), cand, bsi)) {
                break;
            }
            chosen = waypointTargetCenter(cand, bsi);
        }
        return new Lookahead3D(chosen);
    }

    private static Vec3 waypointTargetCenter(BlockPos dest, BlockStateInterface bsi) {
        boolean submergedTarget = MovementHelper.isWater(bsi.get0(dest.getX(), dest.getY(), dest.getZ()));
        double yOffset = submergedTarget ? 0.35 : 0.10;
        return new Vec3(dest.getX() + 0.5, dest.getY() + yOffset, dest.getZ() + 0.5);
    }

    private static boolean isLineClearInWater(double startX, double startY, double startZ,
                                              BlockPos target, BlockStateInterface bsi) {
        double endX = target.getX() + 0.5;
        double endY = target.getY() + 0.35;
        double endZ = target.getZ() + 0.5;
        int steps = Math.max(2, (int) Math.ceil(Math.sqrt(
                (endX - startX) * (endX - startX)
                        + (endY - startY) * (endY - startY)
                        + (endZ - startZ) * (endZ - startZ)) * 2.0));
        for (int s = 1; s <= steps; s++) {
            double t = (double) s / steps;
            int bx = (int) Math.floor(startX + (endX - startX) * t);
            int by = (int) Math.floor(startY + (endY - startY) * t);
            int bz = (int) Math.floor(startZ + (endZ - startZ) * t);
            BlockState st = bsi.get0(bx, by, bz);
            if (st.blocksMotion() || st.is(Blocks.LAVA) || st.is(Blocks.MAGMA_BLOCK)) {
                return false;
            }
        }
        return true;
    }

    private double horizontalDistSq(BlockPos pos) {
        double dx = (pos.getX() + 0.5) - this.player.getX();
        double dz = (pos.getZ() + 0.5) - this.player.getZ();
        return dx * dx + dz * dz;
    }

    private void recordPosition() {
        this.lastPosX = this.player.getX();
        this.lastPosY = this.player.getY();
        this.lastPosZ = this.player.getZ();
    }

    private double compute3dMoveSinceLastTick() {
        if (Double.isNaN(this.lastPosX)) {
            return 1.0;
        }
        double dx = this.player.getX() - this.lastPosX;
        double dy = this.player.getY() - this.lastPosY;
        double dz = this.player.getZ() - this.lastPosZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
