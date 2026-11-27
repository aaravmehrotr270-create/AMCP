package io.github.amcp;

import dev.anvilcraft.rg.sd.entity.PlayerActionPack;
import com.player2.playerengine.automaton.api.BaritoneAPI;
import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.api.utils.IInputOverrideHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import io.github.amcp.build.ScaffoldPlanner;

/**
 * 把 Baritone 的"意图"翻译成真玩家的"输入"。
 *
 * 为什么需要这一层：ServerPlayer 的 travel() 对服务端实例是被 gate 掉的
 * （isEffectiveAi() 和 isControlledByLocalInstance() 都是 false），它不自己走，
 * 等客户端上报坐标。Baritone 往 zza/xxa 里写值对 Mob 有效，对真玩家无效。
 *
 * 所以：Baritone 算路径、输出输入意图 → 这里翻译成 Carpet 的 ActionPack 调用
 * → ActionPack 扮演客户端 → 玩家走的是真实输入路径。
 *
 * 这样既用了成熟寻路，又没有瞬移，别人看到的动作跟你看到的完全一样。
 */
public final class PuppetDriver {


    private final IBaritone baritone;
    private final PlayerActionPack pack;
    private final ServerPlayer player;
    /** The runtime this driver belongs to; never another character's. */
    private final CharacterContext owner;
    private final RetreatPlanner retreatPlanner;
    private final MovementRecovery movementRecovery;
    private final SmoothLocomotionController smoothLocomotion;
    private final WaterLocomotionController waterLocomotion;
    private double lastSyncX = Double.NaN;
    private double lastSyncY;
    private double lastSyncZ;
    private float lastSyncYaw = Float.NaN;
    private double lastSyncSpeed;
    private boolean lastSyncMoving;
    private boolean lastSyncSprinting;
    private boolean lastSyncSwimming;
    private boolean lastSyncOnGround = true;

    public PuppetDriver(ServerPlayer player, CharacterContext owner) {
        this.player = player;
        this.owner = owner;
        this.baritone = BaritoneAPI.getProvider().getBaritone(player);
        this.pack = BodyAdapter.actionPack(player);
        this.retreatPlanner = new RetreatPlanner(player, owner, this.baritone);
        this.movementRecovery = new MovementRecovery(player, owner, this.baritone, this.pack);
        this.smoothLocomotion = new SmoothLocomotionController(player, owner, this.baritone, this.pack, this.movementRecovery);
        this.waterLocomotion = new WaterLocomotionController(player, owner, this.baritone, this.pack, this.movementRecovery);
        // 必须放在 baritone 赋值之后：它要读 baritone.settings()
        installBuildingBlacklist();
        this.baritone.settings().avoidance.set(true);
        this.baritone.settings().allowInventory.set(true);
        this.baritone.settings().allowSwimming.set(true);
        this.baritone.settings().sprintInWater.set(true);
        this.baritone.settings().randomLooking.set(0.0);
        this.baritone.settings().randomLooking113.set(0.0);
        this.baritone.getEntityContext().setAvoidanceFinder(this::avoidancesFor);
    }

    public IBaritone baritone() {
        return this.baritone;
    }

    /** Pre-tick steering hook running before FakePlayer physics on the same server tick. */
    public void tickLocomotionPre() {
        boolean steered = this.smoothLocomotion.tickPre() || this.waterLocomotion.tickPre();
        if (steered) {
            alignHeadAndBodyYaw();
            boolean jumpPulse = this.smoothLocomotion.isActivelySteering()
                    ? this.smoothLocomotion.jumpedLastTick()
                    : this.waterLocomotion.isActivelySteering();
            markPreTransitionImpulse(this.pack.isSprinting(), jumpPulse);
        }
    }

    private void markPreTransitionImpulse(boolean sprinting, boolean jumping) {
        float yaw = net.minecraft.util.Mth.wrapDegrees(this.player.getYRot());
        boolean yawTurn = Float.isNaN(this.lastSyncYaw)
                || Math.abs(net.minecraft.util.Mth.wrapDegrees(yaw - this.lastSyncYaw)) > 12.0f;
        boolean stateChanged = !this.lastSyncMoving
                || sprinting != this.lastSyncSprinting
                || jumping;
        if (stateChanged || yawTurn) {
            this.player.hasImpulse = true;
            this.lastSyncMoving = true;
            this.lastSyncSprinting = sprinting;
            this.lastSyncYaw = yaw;
        }
    }

    public boolean isSmoothLocomotionActive() {
        return this.smoothLocomotion.isActivelySteering() || this.waterLocomotion.isActivelySteering();
    }

    /** Standalone driver: run pre-tick steering, advance Baritone, then reconcile inputs. */
    public void tick() {
        if (!this.smoothLocomotion.tickPre()) {
            this.waterLocomotion.tickPre();
        }
        this.baritone.serverTick();
        applyInputs();
    }

    /** Production controller already advanced Baritone; only map inputs here. */
    void applyInputs() {
        ServerPlayerInventory.of(this.player).syncSelection();
        boolean fallSneak = owner != null && owner.safety() != null && owner.safety().requiresFallClutchSneak();
        boolean inWater = this.player.isInWater()
                || this.player.isEyeInFluid(net.minecraft.tags.FluidTags.WATER);
        boolean smoothOwns = this.smoothLocomotion.isActivelySteering()
                && !movementRecovery.isPitEscapeActive()
                && !fallSneak
                && !inWater
                && !this.player.isInLava()
                && !isMining();
        boolean waterOwns = this.waterLocomotion.isActivelySteering()
                && !movementRecovery.isPitEscapeActive()
                && !fallSneak
                && !this.player.isInLava()
                && !isMining();

        boolean moving;
        boolean sprinting;
        boolean wantJump;

        if (smoothOwns || waterOwns) {
            moving = this.pack.getForward() != 0.0f || this.pack.getStrafing() != 0.0f;
            sprinting = this.pack.isSprinting() || this.player.isSprinting();
            wantJump = smoothOwns ? this.smoothLocomotion.jumpedLastTick() : this.waterLocomotion.jumpedLastTick();
        } else {
            IInputOverrideHandler inp = this.baritone.getInputOverrideHandler();
            float forward = 0.0f;
            float strafe = 0.0f;

            if (inp.isInputForcedDown(Input.MOVE_FORWARD)) forward += 1.0f;
            if (inp.isInputForcedDown(Input.MOVE_BACK)) forward -= 1.0f;
            if (inp.isInputForcedDown(Input.MOVE_LEFT)) strafe += 1.0f;
            if (inp.isInputForcedDown(Input.MOVE_RIGHT)) strafe -= 1.0f;

            this.pack.setForward(forward);
            this.pack.setStrafing(strafe);
            boolean sneak = fallSneak || inp.isInputForcedDown(Input.SNEAK);
            boolean pathingSprint = this.baritone.getPathingBehavior().isPathing() && this.player.isSprinting();
            boolean sprint = !sneak && forward > 0.0f && (inp.isInputForcedDown(Input.SPRINT) || pathingSprint);
            if (this.pack.isSprinting() != sprint || this.player.isSprinting() != sprint) {
                this.pack.setSprinting(sprint);
            }
            if (this.pack.isSneaking() != sneak || this.player.isShiftKeyDown() != sneak) {
                this.pack.setSneaking(sneak);
            }
            wantJump = inp.isInputForcedDown(Input.JUMP);
            if (inWater && !sneak) {
                boolean drowningDanger = owner != null && owner.safety() != null
                        && owner.safety().state() == SafetyGovernor.State.DANGER
                        && "DROWNING".equals(owner.safety().reason());
                boolean mineActuatorMining = owner != null && owner.isActivelyMiningBlock();
                boolean baritoneMining = ServerPlayerInteractionManager.of(this.player).isMining();
                boolean activeMining = mineActuatorMining || baritoneMining;
                boolean lowAir = drowningDanger || this.player.getAirSupply() <= 100;
                double movementMinY = currentMovementMinY();
                boolean aboveMinY = this.player.getY() >= movementMinY + 0.05;
                boolean eyeSubmerged = this.player.isEyeInFluid(net.minecraft.tags.FluidTags.WATER);
                boolean pathing = this.baritone.getPathingBehavior().isPathing();
                boolean descendingInWater = isActiveMovementDescending();
                BlockPos feetPos = this.player.blockPosition();
                boolean underLowCeiling = this.player.level().getBlockState(feetPos.above()).blocksMotion()
                        || this.player.level().getBlockState(feetPos.above(2)).blocksMotion();
                if (lowAir
                        || (!pathing && !activeMining)
                        || (eyeSubmerged && !descendingInWater && !underLowCeiling && !activeMining && !this.player.isSwimming())) {
                    wantJump = true;
                } else if (mineActuatorMining && !lowAir) {
                    // Suppress bobbing jump pulses while MineActuator is actively breaking blocks in water.
                    wantJump = false;
                } else if (baritoneMining && !lowAir && aboveMinY) {
                    // Suppress redundant bobbing only when safely above the current Baritone movement's src.y floor.
                    wantJump = false;
                }
                BlockPos retreatTarget = retreatPlanner.activeTarget();
                if (retreatTarget != null && forward == 0.0f && strafe == 0.0f) {
                    Vec3 targetCenter = Vec3.atCenterOf(retreatTarget);
                    double dx = targetCenter.x - this.player.getX();
                    double dz = targetCenter.z - this.player.getZ();
                    if (dx * dx + dz * dz > 0.25) {
                        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
                        com.player2.playerengine.automaton.behavior.LookBehavior.applyEntityRotation(
                                this.player, yaw, -10.0f, 0.0F, 0.0F);
                        this.pack.setForward(1.0f);
                        wantJump = true;
                    }
                }
                if (!wantJump && !lowAir && mineActuatorMining && !this.player.onGround()) {
                    Vec3 dm = this.player.getDeltaMovement();
                    if (hasShallowSafeWaterFloor(feetPos)) {
                        // Shallow water: settle gently onto solid floor so onGround() clears bobbing and the 5x airborne penalty.
                        if (dm.y > -0.16) {
                            this.player.setDeltaMovement(dm.x, Math.max(-0.16, dm.y - 0.04), dm.z);
                            this.player.hasImpulse = true;
                        }
                    } else {
                        // Deep water: damp vertical bobbing while floating so eye height stays steady on the target block.
                        double dampedY = dm.y * 0.40;
                        if (Math.abs(dampedY) < 0.015) {
                            dampedY = 0.0;
                        }
                        this.player.setDeltaMovement(dm.x * 0.75, dampedY, dm.z * 0.75);
                        this.player.hasImpulse = true;
                    }
                } else if (!wantJump && !lowAir && baritoneMining && !descendingInWater && aboveMinY && !this.player.onGround()) {
                    // Baritone path-clearing in water: damp vertical bobbing without pushing below src.y.
                    Vec3 dm = this.player.getDeltaMovement();
                    double dampedY = dm.y * 0.50;
                    if (Math.abs(dampedY) < 0.015) {
                        dampedY = 0.0;
                    }
                    this.player.setDeltaMovement(dm.x, dampedY, dm.z);
                    this.player.hasImpulse = true;
                } else if (!wantJump && !drowningDanger && descendingInWater) {
                    Vec3 dm = this.player.getDeltaMovement();
                    if (dm.y > -0.20) {
                        this.player.setDeltaMovement(dm.x, Math.max(-0.20, dm.y - 0.04), dm.z);
                        this.player.hasImpulse = true;
                    }
                }
            } else if (inWater && sneak) {
                boolean drowningDanger = owner != null && owner.safety() != null
                        && owner.safety().state() == SafetyGovernor.State.DANGER
                        && "DROWNING".equals(owner.safety().reason());
                if (!wantJump && !drowningDanger) {
                    Vec3 dm = this.player.getDeltaMovement();
                    if (dm.y > -0.20) {
                        this.player.setDeltaMovement(dm.x, Math.max(-0.20, dm.y - 0.04), dm.z);
                        this.player.hasImpulse = true;
                    }
                }
            }
            this.player.setJumping(wantJump);
            moving = forward != 0.0f || strafe != 0.0f;
            sprinting = sprint;
        }

        movementRecovery.applyPitEscapeOverride();
        movementRecovery.updateBuildFallGuard();
        retreatPlanner.recordSafePointIfStanding();
        alignHeadAndBodyYaw();
        updateSyncImpulse(moving, sprinting, wantJump);
    }

    private void alignHeadAndBodyYaw() {
        // Sync head/torso yaw only when misaligned so FakePlayer never renders a 180-degree neck twist
        // or emits redundant rotation packets every idle tick.
        float yRot = player.getYRot();
        if (Math.abs(net.minecraft.util.Mth.wrapDegrees(yRot - player.yHeadRot)) > 0.5F
                || Math.abs(net.minecraft.util.Mth.wrapDegrees(yRot - player.yBodyRot)) > 1.0F) {
            player.setYHeadRot(yRot);
            com.player2.playerengine.automaton.behavior.LookBehavior.alignBodyRot(player, yRot);
        }
    }

    /**
     * Mark hasImpulse only on real motion transitions (start/stop/jump/landing/sprint toggle/
     * sharp turn/velocity shift) so steady sprint relies cleanly on vanilla Player 10Hz tracking
     * without spamming 20Hz ClientboundSetEntityMotionPacket.
     */
    private void updateSyncImpulse(boolean moving, boolean sprinting, boolean jumping) {
        double px = this.player.getX();
        double py = this.player.getY();
        double pz = this.player.getZ();
        double horizSpeed = 0.0;
        if (!Double.isNaN(this.lastSyncX)) {
            horizSpeed = Math.hypot(px - this.lastSyncX, pz - this.lastSyncZ);
        }
        this.lastSyncX = px;
        this.lastSyncY = py;
        this.lastSyncZ = pz;

        float yaw = net.minecraft.util.Mth.wrapDegrees(this.player.getYRot());
        boolean onGround = this.player.onGround();
        boolean swimming = this.player.isSwimming();
        boolean yawTurn = Float.isNaN(this.lastSyncYaw)
                ? moving
                : Math.abs(net.minecraft.util.Mth.wrapDegrees(yaw - this.lastSyncYaw)) > 12.0f;
        boolean stateChanged = moving != this.lastSyncMoving
                || sprinting != this.lastSyncSprinting
                || swimming != this.lastSyncSwimming
                || onGround != this.lastSyncOnGround
                || jumping;
        boolean speedDelta = Math.abs(horizSpeed - this.lastSyncSpeed) > 0.04
                || Math.abs(this.player.getDeltaMovement().y) > 0.12;

        if (stateChanged || (moving && (yawTurn || speedDelta))) {
            this.player.hasImpulse = true;
        }
        this.lastSyncYaw = yaw;
        this.lastSyncSpeed = horizSpeed;
        this.lastSyncMoving = moving;
        this.lastSyncSprinting = sprinting;
        this.lastSyncSwimming = swimming;
        this.lastSyncOnGround = onGround;
    }

    private boolean isActiveMovementDescending() {
        if (this.baritone == null || this.baritone.getPathingBehavior() == null) return false;
        var exec = this.baritone.getPathingBehavior().getCurrent();
        if (exec == null) return false;
        var path = exec.getPath();
        int idx = exec.getPosition();
        if (path == null || idx < 0 || idx >= path.movements().size()) return false;
        var cur = path.movements().get(idx);
        return cur instanceof com.player2.playerengine.automaton.pathing.movement.movements.MovementDownward
                || cur instanceof com.player2.playerengine.automaton.pathing.movement.movements.MovementDescend
                || cur.getDest().getY() < cur.getSrc().getY();
    }

    private double currentMovementMinY() {
        if (this.baritone == null || this.baritone.getPathingBehavior() == null) {
            return Double.NEGATIVE_INFINITY;
        }
        var exec = this.baritone.getPathingBehavior().getCurrent();
        if (exec == null) {
            return Double.NEGATIVE_INFINITY;
        }
        var path = exec.getPath();
        int idx = exec.getPosition();
        if (path == null || idx < 0 || idx >= path.movements().size()) {
            return Double.NEGATIVE_INFINITY;
        }
        return path.movements().get(idx).getSrc().getY();
    }

    public String pathingDebug() {
        var behavior = this.baritone.getPathingBehavior();
        String process = this.baritone.getPathingControlManager()
                .mostRecentInControl()
                .map(p -> p.getClass().getSimpleName() + ":" + p.priority() + ":" + p.isActive())
                .orElse("none");
        String builder = this.baritone.getBuilderProcess()
                instanceof com.player2.playerengine.automaton.process.BuilderProcess bp
                ? " " + bp.debugState() : "";
        return "pathing=" + behavior.isPathing()
                + " hasPath=" + behavior.hasPath()
                + " goal=" + behavior.getGoal()
                + " process=" + process + builder;
    }


    public void goTo(int x, int y, int z) {
        goTo(x, y, z, 2);
    }

    /** radius 0 walks onto the exact block (pickup); goto keeps the default 2. */
    public void goTo(int x, int y, int z, int radius) {
        var targetPos = new net.minecraft.core.BlockPos(x, y, z);
        var nextGoal = com.player2.playerengine.automaton.api.pathing.goals.GoalNearUnoccluded.forTarget(
                targetPos, Math.max(0, radius), this.player.level());
        applyCustomGoal(nextGoal, "goto");
    }

    /** Controlled reach-through GoalNear for digging safely to buried ores/targets. */
    public void goToNear(int x, int y, int z, int radius) {
        var targetPos = new net.minecraft.core.BlockPos(x, y, z);
        var nextGoal = new com.player2.playerengine.automaton.api.pathing.goals.GoalNear(
                targetPos, Math.max(0, radius));
        applyCustomGoal(nextGoal, "gotoNear");
    }

    private void applyCustomGoal(com.player2.playerengine.automaton.api.pathing.goals.Goal nextGoal, String label) {
        var cgp = this.baritone.getCustomGoalProcess();
        var behavior = this.baritone.getPathingBehavior();
        if (cgp.isActive()
                && java.util.Objects.equals(cgp.getGoal(), nextGoal)
                && (behavior.isPathing() || behavior.hasPath() || behavior.getInProgress().isPresent())) {
            return;
        }
        cgp.setGoalAndPath(nextGoal);
        AMCP.LOG.info("[AMCP] {} goal set: baritone={} customActive={} customGoal={}",
                label,
                System.identityHashCode(this.baritone),
                cgp.isActive(),
                cgp.getGoal());
    }

    /**
     * Start a reachable retreat. Candidates are the host, the last known safe
     * point, nearby lit/open standing cells, and an upward sky exit. The result
     * is typed and is polled by SafetyGovernor.
     */
    public RetreatResult retreatFrom(net.minecraft.world.entity.Entity threat) {
        hardStop();
        allowWork(true);
        return retreatPlanner.startRetreat(threat, target ->
                this.baritone.getCustomGoalProcess().setGoalAndPath(
                        new com.player2.playerengine.automaton.api.pathing.goals.GoalNear(target, 1)));
    }

    /** Poll the active retreat; returns null when no retreat is active. */
    public RetreatResult retreatStatus() {
        return retreatPlanner.status();
    }

    public void stop() {
        hardStop();
    }

    /**
     * 跟着玩家走。
     *
     * 之前"过来"是让 brain 查 amcp_status 再 goto —— 但 status 里的坐标是 bot
     * 自己的，于是 bot 走到自己站的地方，一动不动。跟随要用玩家实体做目标，
     * 让 Baritone 自己追，玩家动了它也跟着动。
     */
    public void follow(net.minecraft.world.entity.player.Player target) {
        if (this.baritone.getCustomGoalProcess().isActive()) {
            clearCustomGoal();
        }
        this.baritone.getFollowProcess().follow(e -> e == target);
    }

    /**
     * Real-time dynamic pursuit of any moving entity (e.g. cow, sheep, hostile mob) via
     * Baritone's FollowProcess (PathingCommandType.REVALIDATE_GOAL_AND_PATH), so pathing
     * tracks the entity's live position smoothly without pausing to reset CustomGoalProcess.
     */
    public void followEntity(Entity target, int radius) {
        if (target == null) return;
        if (this.baritone.getCustomGoalProcess().isActive()) {
            clearCustomGoal();
        }
        setFollowRadius(Math.max(0, radius));
        int targetId = target.getId();
        this.baritone.getFollowProcess().follow(e -> e != null && e.getId() == targetId && e.isAlive());
    }

    /** Release any active goTo/backup custom goal so follow or other processes regain control. */
    public void clearCustomGoal() {
        safe("clearCustomGoal", () -> this.baritone.getCustomGoalProcess().onLostControl());
    }

    /**
     * 挖某种方块。走 Baritone 的 MineProcess —— 它会自己找目标、绕路、选工具。
     *
     * 前提是物品栏接上了（见 PlayerEngine 的 ServerPlayerInventory 补丁）：
     * 挖之前它要读背包判断有没有镐、什么等级，读不到就直接不干活。
     */
    /**
     * 彻底停掉手上的活：跟随、寻路、挖矿全清。
     *
     * 只调 cancelEverything 不够 —— FollowProcess 的目标（follow(predicate)）是常驻的，
     * cancel 之后它下一 tick 会自己重新跟上来，表现就是"让它去干活，它还在跟着你"。
     * 所以必须额外 cancel 掉 follow 目标本身。
     */
    /** 常见建筑方块：即使开了挖掘权限，寻路也不许凿穿（玩家房子基本都是这些）。 */
    private void installBuildingBlacklist() {
        var avoid = new java.util.ArrayList<>(this.baritone.settings().blocksToAvoidBreaking.get());
        for (var b : new net.minecraft.world.level.block.Block[]{
                net.minecraft.world.level.block.Blocks.OAK_PLANKS,
                net.minecraft.world.level.block.Blocks.SPRUCE_PLANKS,
                net.minecraft.world.level.block.Blocks.BIRCH_PLANKS,
                net.minecraft.world.level.block.Blocks.GLASS,
                net.minecraft.world.level.block.Blocks.GLASS_PANE,
                net.minecraft.world.level.block.Blocks.OAK_DOOR,
                net.minecraft.world.level.block.Blocks.OAK_FENCE,
                net.minecraft.world.level.block.Blocks.OAK_STAIRS,
                net.minecraft.world.level.block.Blocks.OAK_SLAB,
                net.minecraft.world.level.block.Blocks.CHERRY_PLANKS,
                net.minecraft.world.level.block.Blocks.CHERRY_DOOR,
                net.minecraft.world.level.block.Blocks.CHERRY_FENCE,
                net.minecraft.world.level.block.Blocks.CHERRY_STAIRS,
                net.minecraft.world.level.block.Blocks.CHERRY_SLAB,
                net.minecraft.world.level.block.Blocks.STONE_BRICKS,
                net.minecraft.world.level.block.Blocks.BRICKS,
                net.minecraft.world.level.block.Blocks.TORCH,
                net.minecraft.world.level.block.Blocks.BARREL,
                net.minecraft.world.level.block.Blocks.LANTERN,
        }) {
            if (!avoid.contains(b)) {
                avoid.add(b);
            }
        }
        this.baritone.settings().blocksToAvoidBreaking.set(avoid);
    }

    /**
     * Soft path-cost avoidance (§11.6): avoid walking straight through real
     * players when a detour exists, while preserving Baritone's mob avoidance.
     */
    private java.util.List<com.player2.playerengine.automaton.api.pathing.calc.Avoidance> avoidancesFor() {
        java.util.List<com.player2.playerengine.automaton.api.pathing.calc.Avoidance> out =
                new java.util.ArrayList<>();
        if (player != null && player.level() instanceof ServerLevel level) {
            boolean idleForPlayerAvoid = owner != null && owner.isIdleForSocial();
            if (idleForPlayerAvoid && player.getServer() != null) {
                for (ServerPlayer other : player.getServer().getPlayerList().getPlayers()) {
                    if (other != player && other.isAlive() && other.level() == level
                            && other.distanceToSqr(player) <= 24.0 * 24.0) {
                        out.add(new com.player2.playerengine.automaton.api.pathing.calc.Avoidance(
                                other.blockPosition(), 16.0, 1));
                    }
                }
            }
            double mobCoeff = this.baritone.settings().mobAvoidanceCoefficient.get();
            if (mobCoeff != 1.0) {
                int mobRadius = this.baritone.settings().mobAvoidanceRadius.get();
                for (var mob : level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                        player.getBoundingBox().inflate(24.0),
                        e -> e.getType().getCategory() == net.minecraft.world.entity.MobCategory.MONSTER
                                && e.isAlive())) {
                    out.add(new com.player2.playerengine.automaton.api.pathing.calc.Avoidance(
                            mob.blockPosition(), mobCoeff, mobRadius));
                }
            }
        }
        return out;
    }

    private static void safe(String what, Runnable action) {
        try {
            action.run();
        } catch (Throwable error) {
            AMCP.LOG.warn("[AMCP] {} failed: {}", what, error.toString());
        }
    }

    /** 放开/收回挖掘权限（默认保持寻路不乱垫脚；需要垫脚时显式传 allowPlace=true）。 */
    public void allowWork(boolean on) {
        allowWork(on, false);
    }

    /** 独立控制挖掘与寻路放置权限，确保正常有路可走时不乱垫脚方块。 */
    public void allowWork(boolean allowBreak, boolean allowPlace) {
        safe("allowWork", () -> {
            this.baritone.settings().allowBreak.set(allowBreak);
            this.baritone.settings().allowPlace.set(allowPlace);
        });
    }

    /** §11.6: end a follow without touching goals the build or mine process owns. */
    public void stopFollow() {
        safe("stopFollow", () -> this.baritone.getFollowProcess().follow(entity -> false));
    }

    /**
     * While following, a four-block drop is what a player takes off a roof,
     * and with an owned water bucket the body can descend high cliffs (§11.6).
     */
    public void allowFollowFall(int height) { movementRecovery.allowFollowFall(height); }
    public void setFollowRadius(int radius) { movementRecovery.setFollowRadius(radius); }
    /** If the body owns a water bucket in main inventory, put it on the hotbar for safe descent (§11.6). */
    public boolean prepareWaterBucketForFollow() { return movementRecovery.prepareWaterBucketForFollow(); }
    public void restoreFollowFall() { movementRecovery.restoreFollowFall(); }
    /** If the bot is truly boxed into a 1x1 pit (feet + chest enclosed) with an open rim above, return that rim. */
    public BlockPos findOneBlockPitRim() { return movementRecovery.findOneBlockPitRim(); }
    /** True when the body is standing in or overlapping powder snow. */
    public boolean isInPowderSnow() { return movementRecovery.isInPowderSnow(); }
    /** True when trying to climb >=2 blocks upward from an enclosed vertical pit/shaft. */
    public boolean isTrappedInVerticalPit(int goalY) { return movementRecovery.isTrappedInVerticalPit(goalY); }
    /** §11.6: when stuck, step toward an actually standable nearby position across all directions. */
    public boolean backUp() { return movementRecovery.backUp(this::goTo); }
    /** Jump out onto a standable 1-block pit rim when entity pushing blocks normal ascend. */
    public boolean startPitEscape() { return movementRecovery.startPitEscape(this::goTo); }

    public void hardStop() {
        smoothLocomotion.reset();
        waterLocomotion.reset();
        retreatPlanner.clearPlan();
        movementRecovery.clearPitEscape();
        safe("hardStop follow", () -> this.baritone.getFollowProcess().cancel());
        safe("hardStop pathing", () -> this.baritone.getPathingBehavior().cancelEverything());
        safe("hardStop pack", () -> this.pack.stopAll());
        safe("hardStop input", () -> {
            var io = this.baritone.getInputOverrideHandler();
            io.clearAllKeys();
            if (io instanceof com.player2.playerengine.automaton.utils.InputOverrideHandler impl) {
                impl.getBlockBreakHelper().stopBreakingBlock();
            }
        });
        var controller = owner.controller();
        if (controller != null) {
            safe("hardStop task chain", () -> controller.getUserTaskChain().cancel(controller));
            var safety = owner.safety();
            boolean safetyOwnsRunner = safety != null && (safety.state() == SafetyGovernor.State.DANGER
                    || safety.isFallRescueActive() || safety.isCombatRunnerActive());
            boolean allowCombatChain = safety != null && safety.isCombatRunnerActive();
            safe("hardStop defense", () -> controller.setShouldDefendFromHostiles(!allowCombatChain));
            if (!safetyOwnsRunner) {
                safe("hardStop task runner", () -> controller.getTaskRunner().disable());
            }
        }
        // 注意：这里不锁 allowBreak/allowPlace。
        // 之前锁过一版，结果跟随玩家时连土坡都翻不过去、玩家跳下去它也下不来 ——
        // 假玩家跟随必须能挖能垫，否则直接掉队。
        // 防拆家靠另外两层：blocksToAvoidBreaking（14 种建材）+ 玩家方块登记表（respectStructures）。
    }

    /** 推一次挖掘进度（每服务端 tick）。 */
    public void tickMining() {
        var im = ServerPlayerInteractionManager.of(this.player);
        boolean wasMining = im.isMining();
        im.tickMining();
        if (wasMining && !im.isMining()) {
            // 挖掘刚结束/被打断（方块中途没了、走远了、或者挖完了）。
            // 必须告诉 Baritone 一声，否则它的 BlockBreakHelper 会一直等着那个方块，
            // 实测要 10 秒超时才自己反应过来 —— 这一句把它变成 1 tick。
            safe("tickMining input", () -> {
                var io = this.baritone.getInputOverrideHandler();
                if (io instanceof com.player2.playerengine.automaton.utils.InputOverrideHandler impl) {
                    impl.getBlockBreakHelper().stopBreakingBlock();
                }
            });
        }
    }

    public String miningState() {
        return ServerPlayerInteractionManager.of(this.player).miningState();
    }

    public boolean isMining() {
        return ServerPlayerInteractionManager.of(this.player).isMining()
                || (owner != null && owner.isActivelyMiningBlock());
    }

    private boolean hasShallowSafeWaterFloor(BlockPos feetPos) {
        if (this.player == null || feetPos == null) return false;
        var level = this.player.level();
        for (int dy = 1; dy <= 2; dy++) {
            BlockPos below = feetPos.below(dy);
            var state = level.getBlockState(below);
            if (state.is(net.minecraft.world.level.block.Blocks.LAVA)
                    || state.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)
                    || state.is(net.minecraft.world.level.block.Blocks.FIRE)
                    || state.is(net.minecraft.world.level.block.Blocks.SOUL_FIRE)) {
                return false;
            }
            if (state.blocksMotion()) {
                return true;
            }
        }
        return false;
    }

    /** Exposes the underlying PlayerEngine controller for build-time tool crafting. */
    public com.player2.playerengine.PlayerEngineController controller() {
        return owner == null ? null : owner.controller();
    }

    /** True while PlayerEngine's defensive combat chain owns the body. */
    public boolean isControllerCombatActive() {
        var c = owner == null ? null : owner.controller();
        return c != null && c.getMobDefenseChain() != null && c.getMobDefenseChain().isInDangerNow();
    }

    /** True while Baritone processes or TaskRunner chains are executing non-idle work. */
    public boolean isControllerBusy() {
        var c = owner == null ? null : owner.controller();
        if (c != null) {
            if (c.getMobDefenseChain() != null && c.getMobDefenseChain().isInDangerNow()) return true;
            if (c.getUserTaskChain() != null && c.getUserTaskChain().hasActiveNonIdleUserTask()) return true;
        }
        if (this.baritone != null) {
            if (this.baritone.getBuilderProcess().isActive()) return true;
            if (this.baritone.getMineProcess().isActive()) return true;
            if (this.baritone.getFollowProcess().isActive()) return true;
            if (this.baritone.getCustomGoalProcess().isActive()) return true;
        }
        return isMining() || isPillaring();
    }

    /** True while Baritone is actively executing a planned MLG clutch fall movement. */
    public boolean isPlannedClutchFall() {
        if (this.baritone == null) return false;
        var exec = this.baritone.getPathingBehavior().getCurrent();
        if (exec == null) return false;
        var path = exec.getPath();
        int idx = exec.getPosition();
        if (path == null || idx < 0 || idx >= path.movements().size()) return false;
        return path.movements().get(idx) instanceof com.player2.playerengine.automaton.pathing.movement.movements.MovementFall mf
                && mf.isPlannedClutchFall();
    }

    /** True while Baritone is actively executing a 1x1 pillar-up movement. */
    public boolean isPillaring() {
        if (this.baritone == null) return false;
        var exec = this.baritone.getPathingBehavior().getCurrent();
        if (exec == null) return false;
        var path = exec.getPath();
        int idx = exec.getPosition();
        if (path == null || idx < 0 || idx >= path.movements().size()) return false;
        return path.movements().get(idx) instanceof com.player2.playerengine.automaton.pathing.movement.movements.MovementPillar;
    }

    public boolean isPathing() {
        return this.baritone != null
                && this.baritone.getPathingBehavior() != null
                && this.baritone.getPathingBehavior().isPathing();
    }

    public BlockPos currentMiningPos() {
        return ServerPlayerInteractionManager.of(this.player).currentMiningPos();
    }

    public boolean isLookingAt(BlockPos pos) {
        return pos != null && this.baritone != null
                && this.baritone.getEntityContext().isLookingAt(pos);
    }

    /** Real inventory snapshot for material checks; server-thread only. */
    public java.util.Map<String, Integer> inventoryCounts() {
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (int slot = 0; slot < this.player.getInventory().getContainerSize(); slot++) {
            var stack = this.player.getInventory().getItem(slot);
            if (stack.isEmpty()) continue;
            String id = net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .getKey(stack.getItem()).toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        return counts;
    }

    /** 数背包里某种物品有多少（按物品 id，忽略 namespace 简写）。 */
    public int countItem(String itemId) {
        String id = itemId.contains(":") ? itemId : "minecraft:" + itemId;
        int n = 0;
        var inv = this.player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var st = inv.getItem(i);
            if (st.isEmpty()) continue;
            String key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
            if (key.equals(id)) {
                n += st.getCount();
            }
        }
        return n;
    }


    /**
     * v14 strict_survival: a block is known only if it is exposed to air within
     * six blocks or a ray from the bot's eye reaches it first. Fully enclosed
     * blocks are never visible, so wall-hidden ore cannot leak to the brain.
     */
    public boolean visibleBlock(BlockPos pos) {
        return Visibility.blockVisible(this.player, pos);
    }

    /**
     * v14 strict_survival: entities are known within 32 blocks only with line of
     * sight, or if that entity actually hit the bot.
     */
    public boolean visibleEntity(Entity entity) {
        return Visibility.entityVisible(this.player, entity);
    }


    public ServerPlayer player() {
        return this.player;
    }
}