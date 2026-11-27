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
import com.player2.playerengine.automaton.pathing.movement.movements.MovementTraverse;
import com.player2.playerengine.automaton.pathing.path.PathExecutor;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import dev.anvilcraft.rg.sd.entity.PlayerActionPack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.MagmaBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SoulSandBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Decoupled pre-tick continuous locomotion controller for clean land traversal.
 * Replaces Baritone's legacy 1-block key-mashing steering (wall-slam jumping,
 * 10-tick noJumpDelay lockouts, and descend sprint drops) with pure-pursuit
 * lookahead, edge-triggered single-tick stair jumping, and continuous sprint,
 * while handing back cleanly to Baritone for mining, placing, liquid, or
 * specialist movements.
 */
final class SmoothLocomotionController {
    private static final double LOOKAHEAD_TARGET_DIST = 2.6;
    private static final double MAX_LATERAL_DEVIATION = 0.85;
    private static final double ARRIVAL_HORIZ_RADIUS = 0.42;
    private static final float MAX_YAW_STEP_DEG = 55.0f;
    private static final int STALL_NUDGE_TICKS = 5;
    private static final int STALL_YIELD_TICKS = 10;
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
    private double lastPosZ = Double.NaN;
    private PathExecutor lastExecutor;

    SmoothLocomotionController(ServerPlayer player,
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

    /** Pre-tick steering entry point: runs before FakePlayer physics on the same server tick. */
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
            this.jumpedLastTick = false;
            this.lastYawStep = 0.0f;
            this.lastPosX = this.player.getX();
            this.lastPosZ = this.player.getZ();
            return false;
        }
        if (!isBodyEligibleForLandSteering(exec)) {
            releaseExternalSteering(exec);
            this.jumpedLastTick = false;
            this.stallTicks = 0;
            this.lastYawStep = 0.0f;
            this.lastPosX = this.player.getX();
            this.lastPosZ = this.player.getZ();
            return false;
        }

        BlockStateInterface bsi = bsiForBaritone();
        IPath path = exec.getPath();
        List<IMovement> movements = path.movements();
        int curPos = exec.getPosition();
        if (curPos < 0 || curPos >= movements.size()) {
            releaseExternalSteering(exec);
            this.jumpedLastTick = false;
            this.lastYawStep = 0.0f;
            return false;
        }

        Movement curMovement = (Movement) movements.get(curPos);
        if (!isCleanLandMovement(curMovement, bsi)) {
            releaseExternalSteering(exec);
            this.jumpedLastTick = false;
            this.stallTicks = 0;
            this.lastYawStep = 0.0f;
            return false;
        }

        // Claim external steering for clean land movements; Baritone PathExecutor skips key mashing.
        exec.setExternalSteeringActive(true);
        if (this.lastExecutor != null && this.lastExecutor != exec) {
            this.lastExecutor.setExternalSteeringActive(false);
        }
        this.lastExecutor = exec;

        // Clear any leftover Baritone key flags except sprint state, which we manage directly.
        this.baritone.getInputOverrideHandler().clearKeysKeepingSprint();

        int advancedPos = advanceProgress(exec, bsi, curPos, movements);
        if (advancedPos != curPos) {
            exec.advancePositionTo(advancedPos);
            curPos = advancedPos;
        }
        if (curPos >= movements.size()) {
            finishCleanAtDestination();
            return true;
        }

        curMovement = (Movement) movements.get(curPos);
        if (!isCleanLandMovement(curMovement, bsi)) {
            releaseExternalSteering(exec);
            this.jumpedLastTick = false;
            this.stallTicks = 0;
            this.lastYawStep = 0.0f;
            return false;
        }

        // Check crisp final-node arrival so the body brakes with zero overshoot before Baritone Post.
        if (curPos == movements.size() - 1 && isAtFinalDestination(curMovement.getDest())) {
            exec.advancePositionTo(path.length() - 1);
            finishCleanAtDestination();
            return true;
        }

        // Watchdog for unexpected physical blockages (entities, hitbox snags, unforeseen obstacles).
        double movedHoriz = computeHorizontalMoveSinceLastTick();
        this.lastPosX = this.player.getX();
        this.lastPosZ = this.player.getZ();
        boolean forceCenterAlign = false;
        if (movedHoriz < 0.05 && this.player.onGround()) {
            this.stallTicks++;
            if (this.stallTicks >= STALL_YIELD_TICKS) {
                releaseExternalSteering(exec);
                this.yieldCooldownTicks = YIELD_COOLDOWN_TICKS;
                this.stallTicks = 0;
                this.jumpedLastTick = false;
                this.lastYawStep = 0.0f;
                return false;
            }
            if (this.stallTicks >= STALL_NUDGE_TICKS) {
                forceCenterAlign = true;
            }
        } else {
            this.stallTicks = 0;
        }

        LookaheadResult lookahead = forceCenterAlign
                ? new LookaheadResult(Vec3.atBottomCenterOf(curMovement.getDest()), false, 0.0)
                : computeLookahead(curPos, movements, bsi);

        double dx = lookahead.target.x - this.player.getX();
        double dz = lookahead.target.z - this.player.getZ();
        float curYaw = this.player.getYRot();
        float nextYaw = LocomotionMath.computeSteeringYaw(
                curYaw, dx, dz, this.lastYawStep, MAX_YAW_STEP_DEG, LocomotionMath.DEFAULT_REVERSAL_CAP_DEG);
        float yawDiff = (dx * dx + dz * dz < LocomotionMath.MIN_YAW_UPDATE_DIST_SQ)
                ? 0.0f
                : Math.abs(LocomotionMath.wrapDegrees(LocomotionMath.computeTargetYaw(dx, dz) - curYaw));
        this.lastYawStep = LocomotionMath.wrapDegrees(nextYaw - curYaw);
        float targetPitch = curMovement.getDest().getY() > curMovement.getSrc().getY() ? -6.0f
                : (curMovement.getDest().getY() < curMovement.getSrc().getY() ? 6.0f : 0.0f);
        LookBehavior.applyEntityRotation(this.player, nextYaw, targetPitch, 0.0f, 15.0f);

        BlockPos finalDest = path.getDest();
        double distToFinal = Math.hypot(finalDest.getX() + 0.5 - this.player.getX(),
                finalDest.getZ() + 0.5 - this.player.getZ());
        boolean allowSprint = Boolean.TRUE.equals(this.baritone.settings().allowSprint.get());
        boolean wantSprint = LocomotionMath.shouldMaintainSprint(
                allowSprint,
                this.player.getFoodData().getFoodLevel(),
                this.player.isShiftKeyDown(),
                this.player.isUsingItem(),
                this.player.hasEffect(MobEffects.BLINDNESS),
                yawDiff,
                distToFinal,
                lookahead.specialistWithinStoppingRange);

        if (this.pack.isSneaking() || this.player.isShiftKeyDown()) {
            this.pack.setSneaking(false);
        }
        this.pack.setForward(1.0f);
        this.pack.setStrafing(0.0f);
        if (this.pack.isSprinting() != wantSprint || this.player.isSprinting() != wantSprint) {
            this.pack.setSprinting(wantSprint);
        }

        boolean wantJump = computeJumpDecision(curPos, movements, bsi, forceCenterAlign);
        this.player.setJumping(wantJump);
        this.jumpedLastTick = wantJump;
        this.activeThisTick = true;
        return true;
    }

    /** True if tickPre() steered this tick AND the underlying PathExecutor is still externally steered. */
    boolean isActivelySteering() {
        if (!this.activeThisTick) {
            return false;
        }
        PathExecutor exec = currentExecutor();
        return exec != null && !exec.finished() && !exec.failed() && exec.isExternalSteeringActive();
    }

    boolean wasActiveThisTick() {
        return this.activeThisTick;
    }

    boolean jumpedLastTick() {
        return this.jumpedLastTick;
    }

    void reset() {
        releaseExternalSteering(currentExecutor());
        this.activeThisTick = false;
        this.jumpedLastTick = false;
        this.stallTicks = 0;
        this.yieldCooldownTicks = 0;
        this.lastYawStep = 0.0f;
        this.lastPosX = Double.NaN;
        this.lastPosZ = Double.NaN;
    }

    private void finishCleanAtDestination() {
        this.pack.setForward(0.0f);
        this.pack.setStrafing(0.0f);
        if (this.pack.isSprinting() || this.player.isSprinting()) {
            this.pack.setSprinting(false);
        }
        if (this.pack.isSneaking() || this.player.isShiftKeyDown()) {
            this.pack.setSneaking(false);
        }
        this.player.setJumping(false);
        this.jumpedLastTick = false;
        this.stallTicks = 0;
        this.lastYawStep = 0.0f;
        this.lastPosX = this.player.getX();
        this.lastPosZ = this.player.getZ();
        this.activeThisTick = true;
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

    private boolean isBodyEligibleForLandSteering(PathExecutor exec) {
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
        if (this.player.isInWater() || this.player.isInLava() || this.player.onClimbable()
                || this.player.isInPowderSnow
                || this.player.level().getBlockState(this.player.blockPosition()).is(Blocks.POWDER_SNOW)
                || this.player.level().getBlockState(this.player.blockPosition().above()).is(Blocks.POWDER_SNOW)) {
            return false;
        }
        if (this.movementRecovery != null && this.movementRecovery.isPitEscapeActive()) {
            return false;
        }
        if (this.owner != null && this.owner.safety() != null
                && (this.owner.safety().requiresFallClutchSneak() || this.owner.safety().isCombatRunnerActive())) {
            return false;
        }
        if (this.owner != null && this.owner.driver() != null
                && this.owner.driver().isControllerCombatActive()) {
            return false;
        }
        if (ServerPlayerInteractionManager.of(this.player).isMining()) {
            return false;
        }
        if (this.owner != null && this.owner.building()) {
            // Do not fight BuilderProcess scaffold/placement precision while actively building.
            return false;
        }
        IInputOverrideHandler io = this.baritone.getInputOverrideHandler();
        if (io.isInputForcedDown(Input.CLICK_LEFT)
                || io.isInputForcedDown(Input.CLICK_RIGHT)
                || io.isInputForcedDown(Input.SNEAK)) {
            return false;
        }
        return true;
    }

    private BlockStateInterface bsiForBaritone() {
        if (this.baritone instanceof Baritone impl && impl.bsi != null) {
            return impl.bsi;
        }
        return new BlockStateInterface(this.baritone.getEntityContext());
    }

    private boolean isCleanLandMovement(Movement m, BlockStateInterface bsi) {
        if (m == null) {
            return false;
        }
        if (!(m instanceof MovementTraverse
                || m instanceof MovementDiagonal
                || m instanceof MovementAscend
                || m instanceof MovementDescend)) {
            return false;
        }
        List<BlockPos> breaks = m.toBreakCached != null ? m.toBreakCached : m.toBreak(bsi);
        if (breaks != null && !breaks.isEmpty()) {
            return false;
        }
        List<BlockPos> places = m.toPlaceCached != null ? m.toPlaceCached : m.toPlace(bsi);
        if (places != null && !places.isEmpty()) {
            return false;
        }

        BlockPos src = m.getSrc();
        BlockPos dest = m.getDest();
        if (bsi.get0(src.getX(), src.getY(), src.getZ()).is(Blocks.POWDER_SNOW)
                || bsi.get0(src.getX(), src.getY() - 1, src.getZ()).is(Blocks.POWDER_SNOW)
                || bsi.get0(dest.getX(), dest.getY(), dest.getZ()).is(Blocks.POWDER_SNOW)
                || bsi.get0(dest.getX(), dest.getY() - 1, dest.getZ()).is(Blocks.POWDER_SNOW)) {
            return false;
        }
        if (!isClearWalkCell(bsi, src) || !isClearWalkCell(bsi, dest)) {
            return false;
        }
        if (!isWalkableSupport(bsi, dest.below())) {
            return false;
        }

        if (dest.getY() > src.getY()) {
            // Stepping up requires extra headroom at src.above(2).
            if (!isHeadroomPassable(bsi, src.above(2))) {
                return false;
            }
        }
        if (m instanceof MovementDescend) {
            // Descending 1 block requires headroom at dest.above(2).
            if (!isHeadroomPassable(bsi, dest.above(2))) {
                return false;
            }
        }
        if (m instanceof MovementDiagonal) {
            int checkY = Math.max(src.getY(), dest.getY());
            BlockPos cornerA = new BlockPos(src.getX(), checkY, dest.getZ());
            BlockPos cornerB = new BlockPos(dest.getX(), checkY, src.getZ());
            boolean aClear = isClearWalkCell(bsi, cornerA);
            boolean bClear = isClearWalkCell(bsi, cornerB);
            if (!aClear && !bClear) {
                return false;
            }
            if (isCellHazard(bsi, cornerA) || isCellHazard(bsi, cornerB)) {
                return false;
            }
        }
        return true;
    }

    private boolean isClearWalkCell(BlockStateInterface bsi, BlockPos feetPos) {
        return isPassableSafe(bsi, feetPos) && isPassableSafe(bsi, feetPos.above());
    }

    private boolean isPassableSafe(BlockStateInterface bsi, BlockPos pos) {
        BlockState state = bsi.get0(pos.getX(), pos.getY(), pos.getZ());
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        Block block = state.getBlock();
        if (block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR) {
            return true;
        }
        if (block instanceof DoorBlock
                || block instanceof FenceGateBlock
                || block instanceof TrapDoorBlock
                || state.is(BlockTags.CLIMBABLE)
                || block == Blocks.LADDER
                || block == Blocks.VINE
                || block == Blocks.SCAFFOLDING
                || block == Blocks.COBWEB
                || block == Blocks.POWDER_SNOW
                || block == Blocks.SWEET_BERRY_BUSH
                || block == Blocks.CACTUS
                || block == Blocks.WITHER_ROSE
                || block == Blocks.BUBBLE_COLUMN
                || MovementHelper.isHazardousPlantOrSpike(block)) {
            return false;
        }
        return MovementHelper.fullyPassable(bsi.access, pos, state) && !state.blocksMotion();
    }

    private boolean isHeadroomPassable(BlockStateInterface bsi, BlockPos pos) {
        BlockState state = bsi.get0(pos.getX(), pos.getY(), pos.getZ());
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        Block block = state.getBlock();
        if (block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR) {
            return true;
        }
        return !state.blocksMotion() && !MovementHelper.avoidWalkingInto(state);
    }

    private boolean isWalkableSupport(BlockStateInterface bsi, BlockPos groundPos) {
        BlockState state = bsi.get0(groundPos.getX(), groundPos.getY(), groundPos.getZ());
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        Block block = state.getBlock();
        if (block instanceof SoulSandBlock
                || block instanceof HoneyBlock
                || block instanceof MagmaBlock
                || block == Blocks.SLIME_BLOCK
                || block == Blocks.CACTUS
                || block == Blocks.SWEET_BERRY_BUSH
                || block == Blocks.POWDER_SNOW
                || MovementHelper.isHazardousPlantOrSpike(block)) {
            return false;
        }
        return MovementHelper.canWalkOn(bsi, groundPos.getX(), groundPos.getY(), groundPos.getZ(),
                state, this.baritone.settings());
    }

    private boolean isCellHazard(BlockStateInterface bsi, BlockPos feetPos) {
        return isStateHazard(bsi.get0(feetPos.getX(), feetPos.getY(), feetPos.getZ()))
                || isStateHazard(bsi.get0(feetPos.getX(), feetPos.getY() + 1, feetPos.getZ()))
                || isStateHazard(bsi.get0(feetPos.getX(), feetPos.getY() - 1, feetPos.getZ()));
    }

    private static boolean isStateHazard(BlockState state) {
        if (!state.getFluidState().isEmpty()) {
            return true;
        }
        Block block = state.getBlock();
        if (block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR) {
            return false;
        }
        return block instanceof MagmaBlock
                || block == Blocks.CACTUS
                || block == Blocks.SWEET_BERRY_BUSH
                || block == Blocks.WITHER_ROSE
                || block == Blocks.POWDER_SNOW
                || MovementHelper.isHazardousPlantOrSpike(block)
                || BuiltInRegistries.BLOCK.getKey(block).getPath().toLowerCase(Locale.ROOT).contains("fire");
    }

    private int advanceProgress(PathExecutor exec, BlockStateInterface bsi, int startPos, List<IMovement> movements) {
        int curPos = startPos;
        double px = this.player.getX();
        double py = this.player.getY();
        double pz = this.player.getZ();

        for (int step = 0; step < 4 && curPos < movements.size() - 1; step++) {
            Movement m = (Movement) movements.get(curPos);
            if (!isCleanLandMovement(m, bsi)) {
                break;
            }
            BlockPos src = m.getSrc();
            BlockPos dest = m.getDest();
            Movement nextM = (curPos + 1 < movements.size()) ? (Movement) movements.get(curPos + 1) : null;
            boolean bridgingDip = isValleyDip(m, nextM, bsi) && py >= src.getY() - 0.35;
            if (!bridgingDip && Math.abs(py - dest.getY()) > 0.95) {
                break;
            }
            if (dest.getY() > src.getY() && py < dest.getY() - 0.18) {
                break;
            }
            if (dest.getY() < src.getY() && !bridgingDip) {
                boolean insideDestXZ = MthFloor(px) == dest.getX() && MthFloor(pz) == dest.getZ();
                if (!insideDestXZ && py > dest.getY() + 0.45) {
                    break;
                }
                if (py > dest.getY() + 0.95) {
                    break;
                }
            }
            if (hasPassedWaypoint(px, pz, src, dest)) {
                curPos++;
            } else {
                break;
            }
        }
        return curPos;
    }

    private static int MthFloor(double value) {
        return (int) Math.floor(value);
    }

    private boolean isValleyDip(Movement cur, Movement next, BlockStateInterface bsi) {
        if (!(cur instanceof MovementDescend) || next == null) {
            return false;
        }
        if (next.getDest().getY() != cur.getSrc().getY()) {
            return false;
        }
        return isCleanLandMovement(next, bsi);
    }

    private boolean isAtFinalDestination(BlockPos finalDest) {
        if (finalDest == null) {
            return false;
        }
        if (Math.abs(this.player.getY() - finalDest.getY()) > 0.60) {
            return false;
        }
        if (!this.player.onGround() && Math.abs(this.player.getY() - finalDest.getY()) > 0.25) {
            return false;
        }
        if (this.player.blockPosition().equals(finalDest)) {
            return true;
        }
        double dx = (finalDest.getX() + 0.5) - this.player.getX();
        double dz = (finalDest.getZ() + 0.5) - this.player.getZ();
        return dx * dx + dz * dz <= ARRIVAL_HORIZ_RADIUS * ARRIVAL_HORIZ_RADIUS;
    }

    private static boolean hasPassedWaypoint(double px, double pz, BlockPos src, BlockPos dest) {
        return LocomotionMath.hasPassedWaypoint(px, pz, src.getX(), src.getZ(), dest.getX(), dest.getZ());
    }

    private record LookaheadResult(Vec3 target, boolean specialistWithinStoppingRange, double pathSpan) {
    }

    private LookaheadResult computeLookahead(int curPos, List<IMovement> movements, BlockStateInterface bsi) {
        Movement cur = (Movement) movements.get(curPos);
        List<BlockPos> chain = new ArrayList<>(5);
        chain.add(cur.getDest());

        boolean specialistClose = false;
        double accumDist = Math.hypot(cur.getDest().getX() + 0.5 - this.player.getX(),
                cur.getDest().getZ() + 0.5 - this.player.getZ());

        BlockPos prevVec = cur.getDest().subtract(cur.getSrc());
        Movement prevMovement = cur;
        for (int idx = curPos + 1; idx < movements.size() && chain.size() < 5; idx++) {
            Movement next = (Movement) movements.get(idx);
            if (!isCleanLandMovement(next, bsi)) {
                if (accumDist <= 1.2) {
                    specialistClose = true;
                }
                break;
            }
            BlockPos nextVec = next.getDest().subtract(next.getSrc());
            double turnDeg = turnAngleDegrees(prevVec.getX(), prevVec.getZ(), nextVec.getX(), nextVec.getZ());
            if (turnDeg > 55.0) {
                break;
            }
            if (turnDeg > 15.0 && (hasStairOrSlabStep(prevMovement, bsi) || hasStairOrSlabStep(next, bsi))) {
                break;
            }
            double stepDist = Math.hypot(nextVec.getX(), nextVec.getZ());
            accumDist += stepDist;
            chain.add(next.getDest());
            prevVec = nextVec;
            prevMovement = next;
            if (accumDist >= LOOKAHEAD_TARGET_DIST) {
                break;
            }
        }

        // Try the farthest safe point along the chain first, falling back toward cur.getDest().
        for (int i = chain.size() - 1; i >= 1; i--) {
            BlockPos candPos = chain.get(i);
            Vec3 candVec = Vec3.atBottomCenterOf(candPos);
            if (isChordSafe(candVec, chain, i, bsi)) {
                return new LookaheadResult(candVec, specialistClose, accumDist);
            }
        }
        return new LookaheadResult(Vec3.atBottomCenterOf(cur.getDest()), specialistClose, accumDist);
    }

    private boolean isChordSafe(Vec3 cand, List<BlockPos> chain, int upToIdx, BlockStateInterface bsi) {
        double startX = this.player.getX();
        double startY = this.player.getY();
        double startZ = this.player.getZ();

        // Enforce corridor deviation bound against segment from start -> chain[0..upToIdx].
        for (int i = 0; i <= upToIdx; i++) {
            BlockPos wp = chain.get(i);
            double maxLat = pointToSegmentDistance2D(wp.getX() + 0.5, wp.getZ() + 0.5,
                    startX, startZ, cand.x, cand.z);
            if (maxLat > MAX_LATERAL_DEVIATION) {
                return false;
            }
        }

        int steps = 6;
        for (int s = 1; s <= steps; s++) {
            double f = (double) s / (double) steps;
            double sx = startX + f * (cand.x - startX);
            double sy = startY + f * (cand.y - startY);
            double sz = startZ + f * (cand.z - startZ);
            int bx = (int) Math.floor(sx);
            int bz = (int) Math.floor(sz);
            int baseY = (int) Math.floor(sy + 0.25);
            if (!hasSafeStepColumn(bsi, bx, baseY, bz)) {
                return false;
            }
            // Also check hitbox half-width margins at middle samples to prevent corner clipping.
            if (s >= 2 && s <= steps - 1) {
                int[] ox = {-1, 1};
                for (int signX : ox) {
                    int sideBx = (int) Math.floor(sx + signX * 0.26);
                    int sideBz = (int) Math.floor(sz - signX * 0.26);
                    if (sideBx != bx && !isClearOrLowStep(bsi, sideBx, baseY, bz)) {
                        return false;
                    }
                    if (sideBz != bz && !isClearOrLowStep(bsi, bx, baseY, sideBz)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean hasSafeStepColumn(BlockStateInterface bsi, int bx, int baseY, int bz) {
        for (int dy = 1; dy >= -1; dy--) {
            int feetY = baseY + dy;
            BlockPos feet = new BlockPos(bx, feetY, bz);
            if (isWalkableSupport(bsi, feet.below()) && isClearWalkCell(bsi, feet)) {
                return true;
            }
        }
        return false;
    }

    private boolean isClearOrLowStep(BlockStateInterface bsi, int bx, int baseY, int bz) {
        BlockPos feet = new BlockPos(bx, baseY, bz);
        if (isClearWalkCell(bsi, feet)) {
            return true;
        }
        // If stepping up onto baseY + 1 cleanly, baseY+1..+2 should both be passable.
        return isClearWalkCell(bsi, feet.above());
    }

    private static double pointToSegmentDistance2D(double px, double pz,
                                                   double ax, double az,
                                                   double bx, double bz) {
        double abx = bx - ax;
        double abz = bz - az;
        double lenSq = abx * abx + abz * abz;
        if (lenSq < 1.0e-6) {
            return Math.hypot(px - ax, pz - az);
        }
        double t = Math.max(0.0, Math.min(1.0, ((px - ax) * abx + (pz - az) * abz) / lenSq));
        double projX = ax + t * abx;
        double projZ = az + t * abz;
        return Math.hypot(px - projX, pz - projZ);
    }

    private static double turnAngleDegrees(int ax, int az, int bx, int bz) {
        double lenA = Math.hypot(ax, az);
        double lenB = Math.hypot(bx, bz);
        if (lenA < 1.0e-6 || lenB < 1.0e-6) {
            return 0.0;
        }
        double cos = Math.max(-1.0, Math.min(1.0, (ax * bx + az * bz) / (lenA * lenB)));
        return Math.toDegrees(Math.acos(cos));
    }

    private static boolean isStairOrSlab(BlockState state) {
        return state != null && (state.getBlock() instanceof StairBlock || state.getBlock() instanceof SlabBlock);
    }

    private static boolean hasStairOrSlabStep(Movement m, BlockStateInterface bsi) {
        if (m == null) return false;
        BlockPos s = m.getSrc();
        BlockPos d = m.getDest();
        return isStairOrSlab(bsi.get0(s.getX(), s.getY() - 1, s.getZ()))
                || isStairOrSlab(bsi.get0(d.getX(), d.getY() - 1, d.getZ()));
    }

    private boolean computeJumpDecision(int curPos,
                                        List<IMovement> movements,
                                        BlockStateInterface bsi,
                                        boolean stalledNudge) {
        Movement cur = (Movement) movements.get(curPos);
        Movement next = (curPos + 1 < movements.size()) ? (Movement) movements.get(curPos + 1) : null;

        // 1-block valley dip (descend -> ascend): hop straight over from the near lip while sprinting
        // instead of dropping half a block into the dip and slamming into the far wall.
        if (isValleyDip(cur, next, bsi) && (this.pack.isSprinting() || this.player.isSprinting())) {
            double distLip = LocomotionMath.distanceToStepEdge(this.player.getX(), this.player.getZ(),
                    cur.getSrc().getX(), cur.getSrc().getZ(),
                    cur.getDest().getX(), cur.getDest().getZ());
            boolean atTakeoff = distLip <= 0.85 && distLip >= -0.25 && this.player.getY() >= cur.getSrc().getY() - 0.15;
            boolean dipHeadroomClear = isHeadroomPassable(bsi, this.player.blockPosition().above(2))
                    && isHeadroomPassable(bsi, cur.getDest().above(2))
                    && isHeadroomPassable(bsi, next.getDest().above());
            if (LocomotionMath.shouldEmitJumpPulse(this.player.onGround(), this.jumpedLastTick,
                    atTakeoff, dipHeadroomClear)) {
                return true;
            }
        }

        Movement stepUp = null;
        if (cur.getDest().getY() > cur.getSrc().getY()) {
            stepUp = cur;
        } else if (next != null && next.getDest().getY() > next.getSrc().getY() && isCleanLandMovement(next, bsi)) {
            stepUp = next;
        }

        if (stepUp != null) {
            if (this.player.getY() >= stepUp.getDest().getY() - 0.05) {
                return false;
            }
            BlockState ontoBlock = bsi.get0(stepUp.getDest().getX(), stepUp.getDest().getY() - 1, stepUp.getDest().getZ());
            BlockState fromBlock = bsi.get0(stepUp.getSrc().getX(), stepUp.getSrc().getY() - 1, stepUp.getSrc().getZ());
            if (MovementHelper.isBottomSlab(ontoBlock) && !MovementHelper.isBottomSlab(fromBlock)
                    && !this.player.horizontalCollision && this.stallTicks < 3
                    && this.player.getY() >= stepUp.getSrc().getY() - 0.05) {
                return false;
            }
            if (isStairOrSlab(ontoBlock) && (this.player.horizontalCollision || this.stallTicks >= 3)) {
                boolean headroomClear = isHeadroomPassable(bsi, this.player.blockPosition().above(2))
                        && isHeadroomPassable(bsi, stepUp.getSrc().above(2))
                        && isHeadroomPassable(bsi, stepUp.getDest().above());
                if (LocomotionMath.shouldEmitJumpPulse(this.player.onGround(), this.jumpedLastTick, true, headroomClear)) {
                    return true;
                }
            }

            double len = Math.max(1.0, Math.hypot(
                    stepUp.getDest().getX() - stepUp.getSrc().getX(),
                    stepUp.getDest().getZ() - stepUp.getSrc().getZ()));
            double distEdge = LocomotionMath.distanceToStepEdge(this.player.getX(), this.player.getZ(),
                    stepUp.getSrc().getX(), stepUp.getSrc().getZ(),
                    stepUp.getDest().getX(), stepUp.getDest().getZ());
            boolean sprintingNow = this.pack.isSprinting() || this.player.isSprinting();
            boolean alignedWithStep = stepUp == cur
                    || turnAngleDegrees(
                            cur.getDest().getX() - cur.getSrc().getX(),
                            cur.getDest().getZ() - cur.getSrc().getZ(),
                            stepUp.getDest().getX() - stepUp.getSrc().getX(),
                            stepUp.getDest().getZ() - stepUp.getSrc().getZ()) < 50.0;
            double leadFactor = (sprintingNow && alignedWithStep) ? 1.15 : 0.72;
            boolean atEdge = distEdge <= leadFactor * len && distEdge >= -0.35 * len;
            boolean hitStep = this.player.horizontalCollision && distEdge <= 1.20 * len;
            boolean headroomClear = isHeadroomPassable(bsi, this.player.blockPosition().above(2))
                    && isHeadroomPassable(bsi, stepUp.getSrc().above(2))
                    && isHeadroomPassable(bsi, stepUp.getDest().above());
            return LocomotionMath.shouldEmitJumpPulse(this.player.onGround(), this.jumpedLastTick,
                    atEdge || hitStep, headroomClear);
        }

        if (stalledNudge && this.player.horizontalCollision) {
            boolean headroomClear = isHeadroomPassable(bsi, this.player.blockPosition().above(2));
            return LocomotionMath.shouldEmitJumpPulse(this.player.onGround(), this.jumpedLastTick, true, headroomClear);
        }
        return false;
    }

    private double computeHorizontalMoveSinceLastTick() {
        if (Double.isNaN(this.lastPosX) || Double.isNaN(this.lastPosZ)) {
            return 1.0;
        }
        return Math.hypot(this.player.getX() - this.lastPosX, this.player.getZ() - this.lastPosZ);
    }
}
