package io.github.amcp;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Java-owned reflex and safety state. It runs without a mind or model connection. */
public final class SafetyGovernor {
    public enum State { NORMAL, CAUTION, DANGER, RECOVERING }

    private static final float CAUTION_HP = 12.0f;
    private static final float DANGER_HP = 6.0f;
    /** Fight instead of fleeing while the body is healthy enough and not swarmed. */
    private static final float ENGAGE_HP = 10.0f;
    private static final int ENGAGE_MAX_MOBS = 2;
    private static final double ENGAGE_RADIUS = 12.0;
    private static final double TRAVEL_CLOSE_ENGAGE_RANGE = 7.5;
    private static final double TRAVEL_IGNORE_RANGE = 8.0;
    private static final int RECOVERY_TICKS = 100;
    /** Let the engine's reflex chains act briefly before the retreat planner. */
    private static final int REFLEX_GRACE_TICKS = 10;
    private static final int RETREAT_RETRY_TICKS = 40;
    private static final int HOSTILE_RETREAT_CLEAR_HYSTERESIS_TICKS = 20;
    private static final int CAUTION_CLEAR_HYSTERESIS_TICKS = 40;
    private static final int RETREAT_START_COOLDOWN_TICKS = 40;
    private static final int HOSTILE_DANGER_CONFIRM_TICKS = 6;
    private static final int HOSTILE_REENTRY_COOLDOWN_TICKS = 80;
    private State state = State.NORMAL;
    private int clearTicks;
    private int cautionClearTicks;
    private int dangerTicks;
    private int threatAbsentTicks;
    private int hostileDangerConfirmTicks;
    private long hostileDangerCooldownUntilTick = Long.MIN_VALUE / 2;
    private boolean retreatRequested;
    private long lastRetreatStartTick = Long.MIN_VALUE / 2;
    private boolean hungerAnnounced;
    private long lastHungerAnnounceTick = Long.MIN_VALUE / 2;
    private long lastDamageTick = Long.MIN_VALUE / 2;
    private long lastStatusRemindTick = Long.MIN_VALUE / 2;
    private long nextBagFoodCheckTick;
    private net.minecraft.core.BlockPos burialBreakPos;
    private float burialBreakProgress;
    private int inWallTicks;
    private String reason = "";
    private final FallClutchController fallClutch;
    private int savedFoodHotbarSlot = -1;
    private boolean eatingFromGovernor;
    private boolean combatRunnerActive;
    private int shieldHoldTicks;
    private int counterWindowTicks;
    private UUID counterTargetId;
    private final Map<UUID, IneffectiveMeleeState> ineffectiveMeleeTargets = new HashMap<>();

    private static final class IneffectiveMeleeState {
        float lastHp;
        int noDamageHits;
        long ignoreUntilTick;
    }
    /** Optional per-character event sink (journal + perception). */
    private PerceptionEvents perception;
    /** The runtime this governor belongs to; never another character's. */
    private final CharacterContext owner;

    public SafetyGovernor(CharacterContext owner) {
        this.owner = owner;
        this.fallClutch = new FallClutchController(owner);
    }

    /** Wire this governor to its character's event sink. */
    public void bindPerception(PerceptionEvents perception) {
        this.perception = perception;
    }

    private void emit(String event) {
        emit(io.github.amcp.snapshot.EventKind.SAFETY_STATE_CHANGED, event, Map.of("event", event));
    }

    private void emit(io.github.amcp.snapshot.EventKind kind, String detail, Map<String, Object> data) {
        if (perception != null) perception.event(kind, detail, data);
    }

    public State state() { return state; }
    public String reason() { return reason; }
    public boolean isFallRescueActive() { return fallClutch.isFallRescueActive(); }
    public boolean requiresFallClutchSneak() { return fallClutch.requiresFallClutchSneak(); }
    public boolean isCombatRunnerActive() { return combatRunnerActive; }

    /** A fresh body must not inherit the previous body's danger state. */
    public void reset() {
        state = State.NORMAL;
        clearTicks = 0;
        cautionClearTicks = 0;
        dangerTicks = 0;
        threatAbsentTicks = 0;
        hostileDangerConfirmTicks = 0;
        hostileDangerCooldownUntilTick = Long.MIN_VALUE / 2;
        retreatRequested = false;
        lastRetreatStartTick = Long.MIN_VALUE / 2;
        hungerAnnounced = false;
        lastHungerAnnounceTick = Long.MIN_VALUE / 2;
        lastDamageTick = Long.MIN_VALUE / 2;
        lastStatusRemindTick = Long.MIN_VALUE / 2;
        nextBagFoodCheckTick = 0L;
        burialBreakPos = null;
        burialBreakProgress = 0.0f;
        inWallTicks = 0;
        fallClutch.reset();
        savedFoodHotbarSlot = -1;
        eatingFromGovernor = false;
        combatRunnerActive = false;
        shieldHoldTicks = 0;
        counterWindowTicks = 0;
        counterTargetId = null;
        ineffectiveMeleeTargets.clear();
        reason = "";
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null) {
            lock.release(BodyResourceLock.Slot.MAINHAND, "safety.food");
            lock.release(BodyResourceLock.Slot.MAINHAND, "safety.combat");
        }
    }

    /** Called by ServerHooks when a melee attacker's blow is parried by this body's shield. */
    public void onShieldBlocked(ServerPlayer bot, net.minecraft.world.entity.LivingEntity attacker) {
        if (bot == null || attacker == null || !attacker.isAlive()) return;
        counterWindowTicks = 14;
        shieldHoldTicks = 0;
        counterTargetId = attacker.getUUID();
    }

    public boolean accepts(Intent intent) {
        if (intent == null) return false;
        if (state == State.DANGER) {
            String src = intent.source();
            boolean urgentSurvivalCommand = "mind.attack".equals(src)
                    || "mind.eat".equals(src)
                    || "mind.sleep".equals(src);
            return intent.kind() == Intent.Kind.SAFETY
                    || intent.kind() == Intent.Kind.TALK
                    || urgentSurvivalCommand;
        }
        return true;
    }

    public void tick(ServerPlayer bot, IntentArbiter arbiter, PuppetDriver driver) {
        if (bot == null || !bot.isAlive()) return;
        long currentTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
        if (bot.hurtTime > 0) {
            lastDamageTick = currentTick;
        }
        if (bot.isInWall()) {
            inWallTicks++;
        } else {
            inWallTicks = 0;
        }
        // Strict priority order:
        // P1: Burial/suffocation (2nd/head block in powder snow/sand/gravel/wall) & lava/fire/void
        // P2: Low oxygen (< 4 bubbles / < 40% air supply) underwater
        // P3: Hostile mobs (combat & flee)
        // P4: Low health or low hunger (eat from inventory first; otherwise remind AI without blocking movement)
        // P5: Normal work & movement
        String envHazard = environmentalDangerReason(bot);
        if (fallClutch.dangerousFall(bot) && envHazard == null && (driver == null || !driver.isPlannedClutchFall())) {
            fallClutch.beginFallRescue(bot, arbiter, driver);
            return;
        }
        fallClutch.endFallRescueIfNeeded(bot, () -> disableTaskRunnerIfIdle(owner.controller()));

        Threat threat = scanThreats(bot);
        if ("DROWNING".equals(envHazard)
                || (state == State.DANGER && "DROWNING".equals(reason) && bot.isInWater())) {
            if ("DROWNING".equals(envHazard) && bot.isUsingItem()) bot.stopUsingItem();
            bot.setJumping(true);
        } else if ("FREEZING".equals(envHazard) || "SUFFOCATING".equals(envHazard)) {
            if (bot.isUsingItem()) bot.stopUsingItem();
            clearBurialAtHead(bot);
        } else {
            burialBreakPos = null;
            burialBreakProgress = 0.0f;
        }

        Intent activeIntent = arbiter.active();
        boolean traveling = activeIntent != null && activeIntent.kind() == Intent.Kind.MOVE;
        boolean explicitAttack = activeIntent != null && "mind.attack".equals(activeIntent.source());
        Threat effectiveThreat = (traveling && threat != null && !threat.overpowered() && threat.distance() > TRAVEL_IGNORE_RANGE)
                ? null : threat;

        String nextReason;
        if (envHazard != null) {
            // P1/P2 preempt P3 hostile engagement and P4 eating.
            nextReason = envHazard;
            if (isFood(bot.getUseItem())) bot.stopUsingItem();
        } else {
            // P3: Hostile mobs (strictly above eating & normal tasks).
            manageShieldAndCounter(bot, effectiveThreat, explicitAttack);
            if (threat != null && threat.mob().getTarget() == bot && threat.distance() <= 8.0) {
                cancelMiningBecauseThreatened(bot, arbiter, driver, threat);
            }
            nextReason = hostileDangerReason(bot, threat, traveling, explicitAttack, currentTick);
            if ("HOSTILE_NEARBY".equals(nextReason) && state != State.DANGER) {
                long nowTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
                boolean urgent = (threat != null && (threat.overpowered()
                        || threat.distance() <= 5.0
                        || isUnengageableCloseThreat(threat.mob())))
                        || bot.hurtTime > 0
                        || bot.getHealth() <= DANGER_HP;
                if (!urgent) {
                    if (nowTick < hostileDangerCooldownUntilTick) {
                        nextReason = null;
                        hostileDangerConfirmTicks = 0;
                    } else if (++hostileDangerConfirmTicks < HOSTILE_DANGER_CONFIRM_TICKS) {
                        nextReason = null;
                    }
                }
            } else if (!"HOSTILE_NEARBY".equals(nextReason)) {
                hostileDangerConfirmTicks = 0;
            }
            if (nextReason == null && effectiveThreat == null) {
                // P4: Eat from inventory if low HP or low hunger; remind AI if no food.
                handleFoodOrRemind(bot, driver);
            } else if (nextReason == null && !effectiveThreat.within8()) {
                handleFoodOrRemind(bot, driver);
            } else {
                releaseFoodLease(bot);
            }
        }
        State next = nextReason == null ? cautionState(bot, effectiveThreat) : State.DANGER;
        boolean engageCombat = envHazard == null && next == State.CAUTION
                && effectiveThreat != null && !explicitAttack
                && engageAllowed(bot, effectiveThreat, traveling);
        boolean allowHostileCombat = envHazard == null && engageCombat;
        var ownedController = owner.controller();
        if (ownedController != null) {
            // PlayerEngine treats shouldDefendFromHostiles=true as COWARD (suppressing
            // MobDefenseChain); false allows hostile defense only when P1/P2 hazards are clear.
            ownedController.setShouldDefendFromHostiles(!allowHostileCombat);
        }
        if (engageCombat && ownedController != null) {
            ownedController.getTaskRunner().enable();
            combatRunnerActive = true;
        }
        if (threat == null && next != State.DANGER) {
            counterWindowTicks = 0;
            counterTargetId = null;
        }

        if (next == State.DANGER) {
            clearTicks = 0;
            combatRunnerActive = false;
            boolean enteringDanger = state != State.DANGER;
            transition(State.DANGER, nextReason);
            if (enteringDanger) {
                owner.closeOpenMenus();
            }
            if ("LOW_HP".equals(reason) && !hasFood(bot)) {
                if (!ModpackPlayerBridge.tryWithdrawFoodFromPortableBags(bot) && !hungerAnnounced) {
                    long nowTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
                    if (nowTick - lastHungerAnnounceTick >= 3600L) {
                        hungerAnnounced = true;
                        lastHungerAnnounceTick = nowTick;
                        owner.speak("我饿了，身上没吃的", 0);
                        remindLowStatus(bot, false);
                    }
                }
            }
            if (!isEnvironmentalReason(reason) && (effectiveThreat == null || !effectiveThreat.within8())) {
                handleFoodOrRemind(bot, driver);
            }
            var controller = owner.controller();
            if (enteringDanger || arbiter.active() == null
                    || arbiter.active().kind() != Intent.Kind.SAFETY) {
                dangerTicks = 0;
                threatAbsentTicks = 0;
                retreatRequested = false;
                if (controller != null) {
                    try {
                        controller.getUserTaskChain().cancel(controller);
                    } catch (Throwable t) {
                        AMCP.LOG.warn("[AMCP] cancel user task during danger failed", t);
                    }
                    controller.setShouldDefendFromHostiles(true);
                    controller.getTaskRunner().enable();
                }
                arbiter.submit(Intent.safety(reason), driver);
            } else {
                dangerTicks++;
                if (controller != null) controller.getTaskRunner().enable();
                boolean environmental = isEnvironmentalReason(reason);
                boolean overpoweredRetreat = threat != null && threat.overpowered();
                int graceThreshold = (environmental || overpoweredRetreat) ? 2 : REFLEX_GRACE_TICKS;
                boolean graceExpired = dangerTicks >= graceThreshold;
                boolean shouldRetry = retreatRequested
                        && dangerTicks % RETREAT_RETRY_TICKS == 0
                        && !driver.baritone().getPathingBehavior().isPathing()
                        && driver.baritone().getPathingBehavior().getInProgress().isEmpty();
                if (threat != null) {
                    threatAbsentTicks = 0;
                } else if (!environmental && retreatRequested && ++threatAbsentTicks >= 15) {
                    driver.hardStop();
                    retreatRequested = false;
                    threatAbsentTicks = 0;
                }
                if (retreatRequested) {
                    RetreatResult status = driver.retreatStatus();
                    if (status != null && status.terminal()) {
                        emit("RETREAT_RESULT " + status.status()
                                + " target=" + status.target() + " reason=" + status.reason());
                        AMCP.LOG.info("[AMCP] retreat result {} target={} reason={}",
                                status.status(), status.target(), status.reason());
                        if (!environmental && (status.status() == RetreatResult.Status.PATH_FAILED
                                || status.status() == RetreatResult.Status.STUCK)) {
                            retreatRequested = false;
                            long retryAtTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
                            lastRetreatStartTick = retryAtTick - RETREAT_START_COOLDOWN_TICKS + 10L;
                        }
                    }
                }
                long nowTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
                boolean cooldownReady = nowTick - lastRetreatStartTick >= RETREAT_START_COOLDOWN_TICKS;
                boolean canStartRetreat = cooldownReady && (!retreatRequested || shouldRetry);
                if (graceExpired && canStartRetreat
                        && (threat != null || environmental)) {
                    retreatRequested = true;
                    lastRetreatStartTick = nowTick;
                    AMCP.LOG.info("[AMCP] reflex grace expired ({} ticks); retreating from {}",
                            dangerTicks, threat == null ? reason : threat.mob().getName().getString());
                    RetreatResult started = driver.retreatFrom(environmental ? null : threat.mob());
                    AMCP.LOG.info("[AMCP] retreat start {} target={} reason={}",
                            started.status(), started.target(), started.reason());
                }
            }
            return;
        }

        if (state == State.DANGER) {
            boolean environmental = isEnvironmentalReason(reason);
            boolean drowning = "DROWNING".equals(reason);
            RetreatResult retreatSt = retreatRequested ? driver.retreatStatus() : null;
            boolean swimmingToShore = drowning && bot.isInWater()
                    && retreatSt != null && !retreatSt.terminal() && clearTicks < 80;
            boolean hostileRetreating = !environmental && retreatSt != null && !retreatSt.terminal()
                    && clearTicks < HOSTILE_RETREAT_CLEAR_HYSTERESIS_TICKS;
            if (retreatRequested && !swimmingToShore && !hostileRetreating) {
                driver.hardStop();
                retreatRequested = false;
                threatAbsentTicks = 0;
            }
            if (bot.hurtTime > 0) {
                clearTicks = 0;
            } else {
                clearTicks++;
            }
            int neededClearTicks = (drowning && !bot.isInWater()) ? 10 : RECOVERY_TICKS;
            if (clearTicks >= neededClearTicks) {
                if ("HOSTILE_NEARBY".equals(reason)) {
                    long nowTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
                    hostileDangerCooldownUntilTick = nowTick + HOSTILE_REENTRY_COOLDOWN_TICKS;
                }
                hostileDangerConfirmTicks = 0;
                transition(bot.getHealth() <= CAUTION_HP ? State.RECOVERING : State.NORMAL,
                        "danger cleared");
                dangerTicks = 0;
                retreatRequested = false;
                if (hasFood(bot) || bot.getFoodData().getFoodLevel() >= 14) {
                    hungerAnnounced = false;
                }
                combatRunnerActive = false;
                disableTaskRunnerIfIdle(owner.controller());
            }
            return;
        }

        if (next != state) {
            if (state == State.CAUTION && next == State.NORMAL) {
                if (++cautionClearTicks >= CAUTION_CLEAR_HYSTERESIS_TICKS) {
                    cautionClearTicks = 0;
                    transition(next, "recovered");
                }
            } else {
                cautionClearTicks = 0;
                transition(next, next == State.CAUTION ? "low health/threat" : "recovered");
            }
        } else {
            cautionClearTicks = 0;
        }
        if (!engageCombat && combatRunnerActive) {
            combatRunnerActive = false;
            disableTaskRunnerIfIdle(owner.controller());
        }
    }

    private void disableTaskRunnerIfIdle(com.player2.playerengine.PlayerEngineController controller) {
        if (controller != null && !fallClutch.isFallRescueActive()
                && !combatRunnerActive && state != State.DANGER
                && !controller.getUserTaskChain().hasActiveNonIdleUserTask()) {
            controller.getTaskRunner().disable();
        }
    }

    /**
     * P4: Eat food from backpack first when low HP or low hunger; if no food is
     * carried, remind the AI with current health & food without blocking work.
     */
    private void handleFoodOrRemind(ServerPlayer bot, PuppetDriver driver) {
        if (eatingFromGovernor && (!bot.isUsingItem() || !isFood(bot.getUseItem()))) {
            releaseFoodLease(bot);
        }
        boolean lowHp = bot.getHealth() <= CAUTION_HP;
        boolean lowFood = bot.getFoodData().getFoodLevel() <= 16;
        if (!lowHp && !lowFood) {
            hungerAnnounced = false;
            nextBagFoodCheckTick = 0L;
            return;
        }
        long nowTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
        if (!hasFood(bot)) {
            boolean withdrew = nowTick >= nextBagFoodCheckTick
                    && ModpackPlayerBridge.tryWithdrawFoodFromPortableBags(bot);
            if (!withdrew) {
                if (nowTick >= nextBagFoodCheckTick) {
                    nextBagFoodCheckTick = nowTick + 40L;
                }
                if (lowHp || bot.getFoodData().getFoodLevel() <= 8) {
                    remindLowStatus(bot, true);
                }
                return;
            }
        }
        hungerAnnounced = false;
        if (bot.isUsingItem() || !bot.canEat(false)) return;
        boolean criticalHp = bot.getHealth() <= DANGER_HP;
        if (!criticalHp && ((driver != null && driver.isMining()) || owner.building())) {
            return;
        }
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null && lock.isHeldByOther(BodyResourceLock.Slot.MAINHAND, "safety.food", BodyResourceLock.PRIORITY_FOOD)) {
            return;
        }
        int originalSelected = bot.getInventory().selected;
        int slot = findFoodSlot(bot);
        if (slot < 0) return;
        if (lock != null && !lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "safety.food", BodyResourceLock.PRIORITY_FOOD)) {
            return;
        }
        if (savedFoodHotbarSlot < 0) {
            savedFoodHotbarSlot = originalSelected;
        }
        bot.getInventory().selected = slot;
        ServerPlayerInventory.of(bot);
        ItemStack held = bot.getMainHandItem();
        if (held.isEmpty()) {
            releaseFoodLease(bot);
            return;
        }
        bot.gameMode.useItem(bot, (ServerLevel) bot.level(), held, InteractionHand.MAIN_HAND);
        eatingFromGovernor = bot.isUsingItem();
        if (!eatingFromGovernor) {
            releaseFoodLease(bot);
        }
    }

    private void releaseFoodLease(ServerPlayer bot) {
        if (eatingFromGovernor && bot != null && savedFoodHotbarSlot >= 0 && savedFoodHotbarSlot < 9) {
            bot.getInventory().selected = savedFoodHotbarSlot;
            ServerPlayerInventory.of(bot);
        }
        eatingFromGovernor = false;
        savedFoodHotbarSlot = -1;
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null) {
            lock.release(BodyResourceLock.Slot.MAINHAND, "safety.food");
        }
    }

    private void remindLowStatus(ServerPlayer bot, boolean throttled) {
        long nowTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
        if (throttled && nowTick - lastStatusRemindTick < 1200L) return;
        lastStatusRemindTick = nowTick;
        int food = bot.getFoodData().getFoodLevel();
        float hp = bot.getHealth();
        emit(io.github.amcp.snapshot.EventKind.SAFETY_STATE_CHANGED,
                String.format(java.util.Locale.ROOT,
                        "LOW_STATUS hp=%.1f/20 food=%d/20 (背包无食物，不中断移动/任务；空闲时请主动检查随身背囊/附近箱子取食物、采集附近果蔬庄稼或狩猎动物，若附近无食物来源再向玩家索要一次，禁止重复念叨饿了)", hp, food),
                Map.of("hp", hp, "food", food, "hasFood", false));
    }

    /** Releases safety.combat's mainhand/shield lease so explicit mind actions never stall. */
    public void yieldMainhandForIntent(ServerPlayer bot) {
        shieldHoldTicks = 0;
        counterWindowTicks = 0;
        counterTargetId = null;
        if (bot != null) {
            lowerShield(bot);
        }
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null) {
            lock.release(BodyResourceLock.Slot.MAINHAND, "safety.combat");
        }
    }

    private void manageShieldAndCounter(ServerPlayer bot, Threat threat, boolean explicitAttack) {
        if (bot.isUsingItem() && isFood(bot.getUseItem())) {
            yieldMainhandForIntent(bot);
            return;
        }
        BodyResourceLock mainhandCheck = owner.resourceLock();
        String activeOwner = mainhandCheck != null ? mainhandCheck.ownerOf(BodyResourceLock.Slot.MAINHAND) : null;
        if ("interact.attack".equals(activeOwner)
                || "interact.eat".equals(activeOwner)
                || "interact.use_item".equals(activeOwner)
                || "interact.entity".equals(activeOwner)) {
            shieldHoldTicks = 0;
            counterWindowTicks = 0;
            counterTargetId = null;
            lowerShield(bot);
            return;
        }
        boolean avoidOverpoweredCounter = !explicitAttack && threat != null && threat.overpowered();
        long nowTick = bot.level() != null ? bot.level().getGameTime() : owner.tick();
        if (counterWindowTicks > 0 && !avoidOverpoweredCounter) {
            counterWindowTicks--;
            lowerShield(bot);
            net.minecraft.world.entity.LivingEntity target = resolveCounterTarget(bot, threat);
            if (target != null && target.isAlive() && !target.isRemoved()
                    && target.deathTime == 0 && target.getHealth() > 0.0F
                    && !isUntargetableSpiritOrGhost(target, bot)
                    && !isMeleeImmuneIgnored(target.getUUID(), nowTick)
                    && withinMeleeCounterReach(bot, target)
                    && bot.hasLineOfSight(target)) {
                faceEntity(bot, target);
                selectBestWeapon(bot);
                if (bot.getAttackStrengthScale(0.0F) >= 0.85F && target.invulnerableTime <= 10) {
                    BodyResourceLock lock = owner.resourceLock();
                    if (lock == null || lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "safety.combat", BodyResourceLock.PRIORITY_REFLEX)) {
                        float hpBefore = target.getHealth();
                        bot.attack(target);
                        bot.swing(InteractionHand.MAIN_HAND, true);
                        recordReflexMeleeAttempt(target, hpBefore, nowTick);
                        counterWindowTicks = 0;
                        counterTargetId = null;
                        if (lock != null) lock.release(BodyResourceLock.Slot.MAINHAND, "safety.combat");
                    }
                }
            } else if (threat == null || threat.distance() > 4.5 || target == null || !target.isAlive()
                    || target.isRemoved() || target.deathTime > 0 || isUntargetableSpiritOrGhost(target, bot)) {
                counterWindowTicks = 0;
                counterTargetId = null;
            }
            if (counterWindowTicks <= 0 && mainhandCheck != null) {
                mainhandCheck.release(BodyResourceLock.Slot.MAINHAND, "safety.combat");
            }
            return;
        }
        // Pre-select weapon as a hostile mob approaches (<= 7.5 blocks) so weapon attributes
        // and attack cooldown are already 100% charged the instant it enters melee reach.
        if (threat != null && !avoidOverpoweredCounter
                && threat.mob().isAlive() && !threat.mob().isRemoved()
                && threat.mob().deathTime == 0 && threat.mob().getHealth() > 0.0F
                && !isUntargetableSpiritOrGhost(threat.mob(), bot)
                && threat.distance() <= 7.5 && bot.getHealth() > DANGER_HP
                && (hasWeapon(bot) || isAerialSwooper(threat.mob()))
                && (threat.mob().getTarget() == bot || isAerialSwooper(threat.mob()) || threat.distance() <= 4.8)) {
            if (!bot.getMainHandItem().is(net.minecraft.world.item.Items.SHIELD)) {
                selectBestWeapon(bot);
            }
        }
        // Direct proximity auto-counter: when a swooping aerial mob (e.g. Phantom) or any non-creeper
        // hostile enters melee reach while we lack a shield (or weapon is ready), strike immediately!
        if (threat != null && !avoidOverpoweredCounter
                && threat.mob().isAlive() && !threat.mob().isRemoved()
                && threat.mob().deathTime == 0 && threat.mob().getHealth() > 0.0F
                && !isUntargetableSpiritOrGhost(threat.mob(), bot)
                && !isMeleeImmuneIgnored(threat.mob().getUUID(), nowTick)
                && withinMeleeCounterReach(bot, threat.mob())
                && bot.hasLineOfSight(threat.mob())
                && bot.getHealth() > DANGER_HP
                && (hasWeapon(bot) || isAerialSwooper(threat.mob()))
                && !(threat.mob() instanceof net.minecraft.world.entity.monster.Creeper)) {
            boolean shouldStrikeNow = isAerialSwooper(threat.mob())
                    || !hasShield(bot)
                    || bot.getCooldowns().isOnCooldown(net.minecraft.world.item.Items.SHIELD);
            if (shouldStrikeNow) {
                lowerShield(bot);
                selectBestWeapon(bot);
                faceEntity(bot, threat.mob());
                if (bot.getAttackStrengthScale(0.0F) >= 0.85F && threat.mob().invulnerableTime <= 10) {
                    BodyResourceLock lock = owner.resourceLock();
                    if (lock == null || lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "safety.combat", BodyResourceLock.PRIORITY_REFLEX)) {
                        float hpBefore = threat.mob().getHealth();
                        bot.attack(threat.mob());
                        bot.swing(InteractionHand.MAIN_HAND, true);
                        recordReflexMeleeAttempt(threat.mob(), hpBefore, nowTick);
                        shieldHoldTicks = 0;
                        counterWindowTicks = 0;
                        if (lock != null) lock.release(BodyResourceLock.Slot.MAINHAND, "safety.combat");
                    }
                }
                return;
            }
        }
        if (threat != null && threat.mob().isAlive() && !threat.mob().isRemoved()
                && threat.mob().deathTime == 0 && threat.mob().getHealth() > 0.0F
                && !isUntargetableSpiritOrGhost(threat.mob(), bot)
                && threat.distance() <= 4.0 && hasShield(bot)
                && !bot.getCooldowns().isOnCooldown(net.minecraft.world.item.Items.SHIELD)) {
            BodyResourceLock lock = owner.resourceLock();
            if (lock != null) lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, "safety.combat", BodyResourceLock.PRIORITY_REFLEX);
            if (!bot.getMainHandItem().is(net.minecraft.world.item.Items.SHIELD)) {
                selectBestWeapon(bot);
            }
            faceEntity(bot, threat.mob());
            raiseShield(bot);
            shieldHoldTicks++;
            // If stuck in a stalemate (e.g. mob blocked in a corner without swinging),
            // drop the shield briefly once weapon cooldown is full and strike.
            if (shieldHoldTicks >= 14 && threat.distance() <= 3.8 && engageAllowed(bot, threat)
                    && bot.getAttackStrengthScale(0.0F) >= 1.0F) {
                shieldHoldTicks = 0;
                counterWindowTicks = 12;
                counterTargetId = threat.mob().getUUID();
                lowerShield(bot);
                if (lock != null) lock.release(BodyResourceLock.Slot.MAINHAND, "safety.combat");
            }
            return;
        }
        shieldHoldTicks = 0;
        counterTargetId = null;
        lowerShield(bot);
        BodyResourceLock lock = owner.resourceLock();
        if (lock != null) lock.release(BodyResourceLock.Slot.MAINHAND, "safety.combat");
    }

    private void recordReflexMeleeAttempt(net.minecraft.world.entity.LivingEntity target, float hpBefore, long nowTick) {
        if (target == null) return;
        UUID id = target.getUUID();
        if (!target.isAlive() || target.isRemoved() || target.deathTime > 0 || target.getHealth() < hpBefore - 0.01f) {
            ineffectiveMeleeTargets.remove(id);
            return;
        }
        IneffectiveMeleeState st = ineffectiveMeleeTargets.computeIfAbsent(id, k -> new IneffectiveMeleeState());
        st.lastHp = target.getHealth();
        st.noDamageHits++;
        if (st.noDamageHits >= 3) {
            st.ignoreUntilTick = nowTick + 200L;
            st.noDamageHits = 0;
        }
        if (ineffectiveMeleeTargets.size() > 32) {
            ineffectiveMeleeTargets.entrySet().removeIf(e -> nowTick >= e.getValue().ignoreUntilTick && e.getValue().noDamageHits == 0);
        }
    }

    /** Marks a target temporarily combat-immune (e.g. invulnerable boss/challenge NPC) to prevent empty attacks (BUG-15). */
    public void markCombatImmune(UUID id, long nowTick) {
        if (id == null) return;
        IneffectiveMeleeState st = ineffectiveMeleeTargets.computeIfAbsent(id, k -> new IneffectiveMeleeState());
        st.ignoreUntilTick = nowTick + 400L;
        st.noDamageHits = 0;
    }

    public boolean isCombatImmuneIgnored(UUID id, long nowTick) {
        return isMeleeImmuneIgnored(id, nowTick);
    }

    private boolean isMeleeImmuneIgnored(UUID id, long nowTick) {
        if (id == null) return false;
        IneffectiveMeleeState st = ineffectiveMeleeTargets.get(id);
        if (st == null) return false;
        if (st.ignoreUntilTick > 0L) {
            if (nowTick < st.ignoreUntilTick) {
                return true;
            }
            ineffectiveMeleeTargets.remove(id);
        }
        return false;
    }

    private static boolean isAerialSwooper(net.minecraft.world.entity.LivingEntity entity) {
        return entity instanceof net.minecraft.world.entity.FlyingMob;
    }

    private static boolean withinMeleeCounterReach(ServerPlayer bot, net.minecraft.world.entity.LivingEntity target) {
        if (bot == null || target == null) return false;
        double maxReach = isAerialSwooper(target) ? 4.35 : 3.8;
        if (bot.distanceTo(target) <= maxReach) return true;
        return bot.getEyePosition().distanceTo(target.getBoundingBox().getCenter()) <= maxReach;
    }

    private net.minecraft.world.entity.LivingEntity resolveCounterTarget(ServerPlayer bot, Threat threat) {
        if (counterTargetId != null && bot.level() instanceof ServerLevel level) {
            var entity = level.getEntity(counterTargetId);
            if (entity instanceof net.minecraft.world.entity.LivingEntity living && living.isAlive()) {
                return living;
            }
        }
        return threat == null ? null : threat.mob();
    }

    private static boolean hasShield(ServerPlayer bot) {
        return bot.getOffhandItem().is(net.minecraft.world.item.Items.SHIELD)
                || bot.getMainHandItem().is(net.minecraft.world.item.Items.SHIELD);
    }

    /** §11.10: raise a carried shield before the hit lands. */
    private static void raiseShield(ServerPlayer bot) {
        if (bot.isUsingItem()) return;
        if (bot.getOffhandItem().is(net.minecraft.world.item.Items.SHIELD)) {
            bot.startUsingItem(InteractionHand.OFF_HAND);
        } else if (bot.getMainHandItem().is(net.minecraft.world.item.Items.SHIELD)) {
            bot.startUsingItem(InteractionHand.MAIN_HAND);
        }
    }

    private static void lowerShield(ServerPlayer bot) {
        if (bot.isUsingItem() && bot.getUseItem().is(net.minecraft.world.item.Items.SHIELD)) {
            bot.stopUsingItem();
        }
    }

    private static void faceEntity(ServerPlayer bot, net.minecraft.world.entity.LivingEntity target) {
        BodyLook.faceEntity(bot, target);
    }

    /** A mob on us means stop mining; the work can resume when it is gone. */
    private void cancelMiningBecauseThreatened(ServerPlayer bot, IntentArbiter arbiter,
                                               PuppetDriver driver, Threat threat) {
        Intent active = arbiter.active();
        if (active == null || active.kind() != Intent.Kind.MINE) return;
        owner.noteInterruptedMine(active);
        arbiter.cancel(active.id(), driver, "hostile_targeting");
        var controller = owner.controller();
        if (controller != null && engageAllowed(bot, threat)) {
            controller.setShouldDefendFromHostiles(false);
            controller.getTaskRunner().enable();
            combatRunnerActive = true;
        }
        owner.journal().append(owner.tick(), io.github.amcp.snapshot.EventKind.INTENT_FINISHED,
                "MINE canceled: a mob is targeting us within 8 blocks",
                java.util.Map.of("reason", "hostile_targeting"));
    }

    /** True while an active hostile threat is targeting or close to us. */
    public boolean hasActiveThreat() {
        ServerPlayer bot = owner.body();
        if (bot == null || !bot.isAlive()) return false;
        Threat threat = scanThreats(bot);
        boolean traveling = isTravelingIntent();
        if (traveling && threat != null && threat.distance() > TRAVEL_IGNORE_RANGE) {
            return false;
        }
        return isRealThreat(bot, threat, traveling) || (threat != null && threat.within8());
    }

    private boolean isTravelingIntent() {
        Intent active = owner.arbiter() == null ? null : owner.arbiter().active();
        return active != null && active.kind() == Intent.Kind.MOVE;
    }

    private static int findFoodSlot(ServerPlayer bot) {
        var inventory = bot.getInventory();
        for (int i = 0; i < 9; i++) {
            if (isFood(inventory.getItem(i))) return i;
        }
        for (int i = 9; i < 36; i++) {
            ItemStack stack = inventory.getItem(i);
            if (isFood(stack)) {
                int target = -1;
                for (int h = 0; h < 9; h++) {
                    if (inventory.getItem(h).isEmpty()) {
                        target = h;
                        break;
                    }
                }
                if (target < 0) {
                    for (int h = 0; h < 9; h++) {
                        if (!InventoryPolicy.isEssentialToolOrArmor(inventory.getItem(h))) {
                            target = h;
                            break;
                        }
                    }
                }
                if (target < 0) target = inventory.selected;
                ItemStack existing = inventory.getItem(target);
                inventory.setItem(i, existing);
                inventory.setItem(target, stack);
                return target;
            }
        }
        return -1;
    }

    private static boolean isFood(ItemStack stack) {
        return !stack.isEmpty() && stack.has(net.minecraft.core.component.DataComponents.FOOD);
    }

    private static boolean hasFood(ServerPlayer bot) {
        for (var stack : bot.getInventory().items) {
            if (!stack.isEmpty() && stack.has(net.minecraft.core.component.DataComponents.FOOD)) return true;
        }
        return false;
    }

    private State cautionState(ServerPlayer bot, Threat threat) {
        if (bot.getHealth() <= CAUTION_HP || threat != null
                || bot.getFoodData().getFoodLevel() <= 6) return State.CAUTION;
        return State.NORMAL;
    }

    /**
     * P1 (burial / lethal hazards) strictly outranks P2 (low oxygen < 4 bubbles).
     */
    private String environmentalDangerReason(ServerPlayer bot) {
        if (bot.isInLava()) return "LAVA";
        if (bot.isOnFire()) return "FIRE";
        if (bot.getY() < bot.level().getMinBuildHeight() + 2) return "VOID";
        if (isHeadInPowderSnow(bot) || (bot.isInPowderSnow && bot.getTicksFrozen() >= 60)) return "FREEZING";
        if (isHeadBuried(bot)) return "SUFFOCATING";
        if (isLowOxygen(bot)) return "DROWNING";
        return null;
    }

    private String hostileDangerReason(ServerPlayer bot, Threat threat, boolean traveling,
                                       boolean explicitAttack, long currentTick) {
        boolean recentDamage = bot.hurtTime > 0 || (currentTick - lastDamageTick <= 40L);
        if (bot.getHealth() <= DANGER_HP && (isRealThreat(bot, threat, traveling) || recentDamage)) {
            return "LOW_HP";
        }
        if (explicitAttack) return null;
        if (isRealThreat(bot, threat, traveling)) {
            if (threat != null && threat.overpowered()) return "HOSTILE_NEARBY";
            if (engageAllowed(bot, threat, traveling)) return null;
            return "HOSTILE_NEARBY";
        }
        return null;
    }

    private static boolean isEnvironmentalReason(String why) {
        return "FIRE".equals(why) || "LAVA".equals(why)
                || "VOID".equals(why) || "DROWNING".equals(why)
                || "FREEZING".equals(why) || "SUFFOCATING".equals(why);
    }

    private static boolean isHeadInPowderSnow(ServerPlayer bot) {
        var level = bot.level();
        var headPos = bot.blockPosition().above();
        var eyePos = net.minecraft.core.BlockPos.containing(bot.getEyePosition());
        return level.getBlockState(headPos).is(net.minecraft.world.level.block.Blocks.POWDER_SNOW)
                || level.getBlockState(eyePos).is(net.minecraft.world.level.block.Blocks.POWDER_SNOW);
    }

    private boolean isHeadBuried(ServerPlayer bot) {
        if (!(bot.level() instanceof ServerLevel level)) return false;
        var eyePos = net.minecraft.core.BlockPos.containing(bot.getEyePosition());
        var state = level.getBlockState(eyePos);
        if (isBurialHazardBlock(level, eyePos, state)) return true;
        if (!bot.isInWall()) return false;
        boolean recentWallDamage = bot.hurtTime > 0
                && bot.getLastDamageSource() != null
                && bot.getLastDamageSource().is(net.minecraft.world.damagesource.DamageTypes.IN_WALL);
        boolean alreadySuffocating = this.state == State.DANGER && "SUFFOCATING".equals(this.reason);
        return recentWallDamage || alreadySuffocating || inWallTicks >= 12;
    }

    private static boolean isBurialHazardBlock(ServerLevel level, net.minecraft.core.BlockPos pos,
                                               net.minecraft.world.level.block.state.BlockState state) {
        if (state.isAir() || state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock) {
            return false;
        }
        return state.is(net.minecraft.tags.BlockTags.SAND)
                || state.is(net.minecraft.world.level.block.Blocks.GRAVEL)
                || state.is(net.minecraft.world.level.block.Blocks.SUSPICIOUS_GRAVEL)
                || state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock;
    }

    private static boolean isLowOxygen(ServerPlayer bot) {
        boolean eyeInWater = bot.isEyeInFluid(net.minecraft.tags.FluidTags.WATER)
                || (bot.level() != null && bot.level().getFluidState(
                        net.minecraft.core.BlockPos.containing(bot.getEyePosition()))
                        .is(net.minecraft.tags.FluidTags.WATER));
        if (!eyeInWater) return false;
        // 1 bubble = 30 ticks out of vanilla 300; "< 4" covers both <4 bubbles (120 ticks) and raw <4.
        int threshold = Math.max(4, (bot.getMaxAirSupply() * 4) / 10);
        return bot.getAirSupply() < threshold;
    }

    private void clearBurialAtHead(ServerPlayer bot) {
        if (!(bot.level() instanceof ServerLevel level)) return;
        boolean allowSolid = bot.isInWall();
        net.minecraft.core.BlockPos eyePos = net.minecraft.core.BlockPos.containing(bot.getEyePosition());
        net.minecraft.core.BlockPos headPos = bot.blockPosition().above();
        net.minecraft.core.BlockPos target = isBreakableBurial(level, eyePos, allowSolid) ? eyePos
                : isBreakableBurial(level, headPos, allowSolid) ? headPos
                : isBreakableBurial(level, bot.blockPosition(), allowSolid) ? bot.blockPosition() : null;
        if (target == null) {
            burialBreakPos = null;
            burialBreakProgress = 0.0f;
            return;
        }
        if (!target.equals(burialBreakPos)) {
            burialBreakPos = target.immutable();
            burialBreakProgress = 0.0f;
        }
        var state = level.getBlockState(target);
        BodyLook.smoothLookAngles(bot, bot.getYRot(), target.getY() >= bot.getBlockY() + 1 ? -45.0f : 0.0f);
        bot.swing(InteractionHand.MAIN_HAND, true);
        float delta = Math.max(0.05f, state.getDestroyProgress(bot, level, target));
        burialBreakProgress += delta;
        if (burialBreakProgress >= 1.0f) {
            level.destroyBlockProgress(bot.getId(), target, -1);
            bot.gameMode.destroyBlock(target);
            burialBreakPos = null;
            burialBreakProgress = 0.0f;
        } else {
            level.destroyBlockProgress(bot.getId(), target, Math.min(9, (int) (burialBreakProgress * 10f)));
        }
    }

    static boolean isBreakableBurial(ServerLevel level, net.minecraft.core.BlockPos pos) {
        return isBreakableBurial(level, pos, false);
    }

    static boolean isBreakableBurial(ServerLevel level, net.minecraft.core.BlockPos pos,
                                     boolean allowSolidSuffocation) {
        var state = level.getBlockState(pos);
        if (state.isAir() || state.getDestroySpeed(level, pos) < 0.0f) return false;
        if (state.is(net.minecraft.world.level.block.Blocks.POWDER_SNOW)
                || isBurialHazardBlock(level, pos, state)) {
            return true;
        }
        return allowSolidSuffocation
                && state.isSuffocating(level, pos)
                && !AmcpContainer.isAnyContainer(level, pos);
    }

    private static boolean isRealThreat(ServerPlayer bot, Threat threat, boolean traveling) {
        if (threat == null) return false;
        if (threat.overpowered()) return true;
        if (traveling) {
            return threat.distance() <= TRAVEL_IGNORE_RANGE;
        }
        if (threat.distance() <= 6.0) return true;
        return threat.mob().getTarget() == bot
                && (threat.distance() <= ENGAGE_RADIUS || bot.getHealth() <= DANGER_HP || bot.hurtTime > 0);
    }

    /** Conservative stat-based overmatch check for any hostile mob (vanilla or modded). */
    public static io.github.amcp.exec.CombatMath.ThreatAssessment assessMobThreat(
            ServerPlayer bot, Mob mob, int nearbyHostiles) {
        double botHp = bot == null ? 20.0 : bot.getHealth();
        double botArmor = bot == null ? 0.0 : bot.getArmorValue();
        double botToughness = (bot != null && bot.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS) != null)
                ? bot.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS) : 0.0;
        double botDamage = InventoryPolicy.bestCarriedWeaponDamage(bot);

        double mobHp = mob == null ? 20.0 : mob.getHealth();
        double mobMaxHp = mob == null ? 20.0 : mob.getMaxHealth();
        double mobArmor = mob == null ? 0.0 : mob.getArmorValue();
        double mobToughness = (mob != null && mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS) != null)
                ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS) : 0.0;
        double mobDamage = (mob != null && mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE) != null)
                ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)
                : Math.max(4.0, mobMaxHp / 15.0);

        return io.github.amcp.exec.CombatMath.assessThreatOvermatch(
                botHp, botArmor, botToughness, botDamage,
                mobHp, mobMaxHp, mobArmor, mobToughness,
                mobDamage, nearbyHostiles);
    }

    /** True when {@code mob} is inherently boss-tier or clearly outstats the bot defensively/offensively. */
    public static boolean isOverpoweredThreat(ServerPlayer bot, Mob mob, int nearbyHostiles) {
        if (mob == null) return false;
        if (mob instanceof net.minecraft.world.entity.monster.warden.Warden
                || mob instanceof net.minecraft.world.entity.boss.wither.WitherBoss
                || mob instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon) {
            return true;
        }
        return assessMobThreat(bot, mob, nearbyHostiles).overpowered();
    }

    private static boolean isUnengageableCloseThreat(Mob mob) {
        return (mob instanceof net.minecraft.world.entity.monster.Creeper c && c.getSwellDir() > 0)
                || mob instanceof net.minecraft.world.entity.monster.warden.Warden
                || mob instanceof net.minecraft.world.entity.boss.wither.WitherBoss;
    }

    private boolean engageAllowed(ServerPlayer bot, Threat threat) {
        return engageAllowed(bot, threat, isTravelingIntent());
    }

    /** v14/v15 reflex chains do the fighting; this only decides fight vs flee. */
    private boolean engageAllowed(ServerPlayer bot, Threat threat, boolean traveling) {
        if (threat == null || threat.overpowered() || isUnengageableCloseThreat(threat.mob())) return false;
        if (isAerialSwooper(threat.mob())) {
            // Fleeing on foot from an aerial swooper (Phantom) only exposes the back;
            // fight back via proximity counter unless at critical danger HP.
            return bot.getHealth() > DANGER_HP;
        }
        if (bot.getHealth() <= ENGAGE_HP) return false;
        if (!hasWeapon(bot)) return false;
        if (traveling) {
            return threat.distance() <= TRAVEL_CLOSE_ENGAGE_RANGE
                    && threat.closeCount() > 0 && threat.closeCount() <= ENGAGE_MAX_MOBS;
        }
        return threat.engageCount() > 0 && threat.engageCount() <= ENGAGE_MAX_MOBS;
    }

    private static boolean hasWeapon(ServerPlayer bot) {
        return InventoryPolicy.hasCombatWeapon(bot)
                || InventoryPolicy.findBestRangedWeaponSlot(bot) >= 0;
    }

    private static void selectBestWeapon(ServerPlayer bot) {
        var inv = bot.getInventory();
        int bestSlot = InventoryPolicy.findBestWeaponSlot(inv);
        if (bestSlot < 0) return;
        if (bestSlot < 9) {
            inv.selected = bestSlot;
        } else {
            int target = inv.selected;
            ItemStack current = inv.getItem(target);
            inv.setItem(target, inv.getItem(bestSlot));
            inv.setItem(bestSlot, current);
        }
        ServerPlayerInventory.of(bot);
    }

    private Threat scanThreats(ServerPlayer bot) {
        if (!(bot.level() instanceof ServerLevel level)) return null;
        long nowTick = level.getGameTime();
        var box16 = bot.getBoundingBox().inflate(16.0);
        var box12 = bot.getBoundingBox().inflate(ENGAGE_RADIUS);
        var box8 = bot.getBoundingBox().inflate(8.0);
        var box6 = bot.getBoundingBox().inflate(6.0);
        Mob nearest = null;
        double best = Double.MAX_VALUE;
        Mob nearestOverpowered = null;
        double bestOverpowered = Double.MAX_VALUE;
        boolean within6 = false;
        boolean within8 = false;
        int engageCount = 0;
        int closeCount = 0;
        java.util.List<Mob> visibleHostiles = new java.util.ArrayList<>();
        for (Mob mob : level.getEntitiesOfClass(Mob.class, box16,
                e -> isActivelyHostileMonster(bot, e))) {
            if ((mob.isInvulnerable() || isMeleeImmuneIgnored(mob.getUUID(), nowTick))
                    && !(mob.getTarget() == bot && bot.hurtTime > 0)) {
                continue;
            }
            boolean occluded = !bot.hasLineOfSight(mob) && bot.hurtTime == 0
                    && (mob.distanceToSqr(bot) > 36.0 || Math.abs(mob.getY() - bot.getY()) > 4.0);
            if (occluded) {
                continue;
            }
            if (mob.getTarget() != bot && !bot.hasLineOfSight(mob)
                    && (Math.abs(mob.getY() - bot.getY()) > 3.5 || mob.distanceToSqr(bot) > 36.0)) {
                continue;
            }
            visibleHostiles.add(mob);
            var mobBox = mob.getBoundingBox();
            if (mobBox.intersects(box6)) within6 = true;
            if (mobBox.intersects(box8)) {
                within8 = true;
                closeCount++;
            }
            if (mobBox.intersects(box12)) engageCount++;
            double distance = Math.sqrt(mob.distanceToSqr(bot));
            if (distance < best) {
                best = distance;
                nearest = mob;
            }
        }
        if (visibleHostiles.isEmpty() || nearest == null) return null;
        int groupSize = Math.max(1, engageCount);
        for (Mob mob : visibleHostiles) {
            if (isOverpoweredThreat(bot, mob, groupSize)) {
                double d = Math.sqrt(mob.distanceToSqr(bot));
                if (d < bestOverpowered) {
                    bestOverpowered = d;
                    nearestOverpowered = mob;
                }
            }
        }
        if (nearestOverpowered != null) {
            return new Threat(nearestOverpowered, bestOverpowered, within6, within8, engageCount, closeCount, true);
        }
        return new Threat(nearest, best, within6, within8, engageCount, closeCount, false);
    }

    /** True for mod-pack spectral/invulnerable mob types like EvilCraft Vengeance Spirits. */
    public static boolean isUntargetableSpiritId(String registryId) {
        if (registryId == null || registryId.isBlank()) return false;
        String lower = registryId.toLowerCase(Locale.ROOT);
        return "evilcraft:vengeance_spirit".equals(lower) || lower.contains("vengeance_spirit");
    }

    /** True when {@code entity} cannot be legitimately fought via standard melee reflexes. */
    public static boolean isUntargetableSpiritOrGhost(Entity entity, ServerPlayer bot) {
        if (entity == null || !entity.isAlive() || entity.isRemoved() || entity.isInvulnerable()) {
            return true;
        }
        ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        if (key != null && isUntargetableSpiritId(key.toString())) {
            return true;
        }
        if (entity.isInvisible()) {
            if (bot == null || !(entity instanceof Mob mob)) {
                return true;
            }
            if (mob.getTarget() != bot && mob.getLastHurtByMob() != bot) {
                return true;
            }
        }
        return false;
    }

    private static boolean isActivelyHostileMonster(ServerPlayer bot, Mob mob) {
        if (mob == null || !mob.isAlive() || mob.isRemoved() || mob.deathTime > 0
                || mob.getHealth() <= 0.0F
                || mob.getType().getCategory() != MobCategory.MONSTER
                || isUntargetableSpiritOrGhost(mob, bot)) {
            return false;
        }
        if (mob instanceof net.minecraft.world.entity.monster.EnderMan em) {
            return em.isCreepy() || em.getTarget() == bot || em.getLastHurtByMob() == bot;
        }
        if (mob instanceof net.minecraft.world.entity.monster.ZombifiedPiglin
                || mob instanceof net.minecraft.world.entity.monster.piglin.AbstractPiglin) {
            return mob.isAggressive() || mob.getTarget() == bot || mob.getLastHurtByMob() == bot;
        }
        if (mob instanceof net.minecraft.world.entity.monster.Spider) {
            if (mob.getTarget() != bot && mob.getLastHurtByMob() != bot
                    && !mob.isAggressive() && mob.getLightLevelDependentMagicValue() >= 0.5F) {
                return false;
            }
        }
        return true;
    }

    private void transition(State next, String why) {
        if (next == state && why.equals(reason)) return;
        State old = state;
        state = next;
        reason = why;
        if (next == State.DANGER) {
            // DANGER also silences an in-flight model stream (vx1 §10.1).
            owner.interruptSpeech();
        }
        emit("SAFETY_STATE_CHANGED " + old + "->" + next + " (" + why + ")");
        AMCP.LOG.info("[AMCP] SafetyGovernor {} -> {} ({})", old, next, why);
    }

    private record Threat(Mob mob, double distance, boolean within6, boolean within8,
                          int engageCount, int closeCount, boolean overpowered) {}
}
