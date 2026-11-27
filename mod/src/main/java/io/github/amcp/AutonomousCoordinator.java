package io.github.amcp;

import io.github.amcp.build.BuildActuator;
import io.github.amcp.build.BuildCoordinator;
import io.github.amcp.build.BuildResult;
import io.github.amcp.memory.BuildPlanMemory;
import io.github.amcp.memory.TodoBoard;
import io.github.amcp.mind.MindRuntime;
import io.github.amcp.snapshot.EventKind;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Per-character autonomous task continuity, safety-interruption recovery, drop sweep,
 * safe-idle AI autonomy (16s), and hidden-todo ReAct continuation coordinator. Implements
 * {@link IntentArbiter.Listener} for O(1) lifecycle transitions without tick-to-tick polling diffs.
 */
public final class AutonomousCoordinator implements IntentArbiter.Listener {
    public static final long IDLE_AUTONOMY_TICKS = 320L;
    public static final long MAX_IDLE_AUTONOMY_BACKOFF_TICKS = 2400L;
    private static final int MAX_HEADLESS_CONTINUATIONS = 8;

    private record ResumableMine(String source, String item, int target, int radius) {
    }

    private final CharacterContext owner;
    private final BuildActuator buildActuator;
    private final ServerQueryBridge queryBridge;
    private final Supplier<MindRuntime> mindSupplier;
    private final Supplier<String> lastChatSpeaker;
    private final Supplier<String> buildStatusSupplier;
    private final BooleanSupplier hasNonBotPlayerOnline;
    private final Function<Intent, IntentResult> submitter;
    private final Function<String, IntentResult> followStarter;
    private final Function<Integer, IntentResult> pickupStarter;

    private final Set<UUID> activeAwaiters = ConcurrentHashMap.newKeySet();
    private final Set<UUID> unawaitedMindIntents = ConcurrentHashMap.newKeySet();
    private volatile boolean safetyInterruptedMind;

    private BuildPlanMemory resumablePlan;
    private boolean pendingRestartResumeOffer;
    private boolean pendingSafetyBuildNotice;
    private String resumableFollowPlayer;
    private ResumableMine resumableMine;
    private String pendingIdleSelfCorrectionSummary;
    private long pendingIdleSelfCorrectionReadyTick;
    private String lastBuildFailSignature;
    private int consecutiveSameBuildFails;
    private long nextAutoDropCheckTick;
    private UUID lastSweepDropId;
    private long safeIdleStartTick = -1L;
    private long idleAutonomyIntervalTicks = IDLE_AUTONOMY_TICKS;
    private int consecutiveHeadlessContinuations;
    private BiConsumer<Long, Long> idleAutonomyListenerForTest;
    private Boolean forcePlayerOnlineForTest;

    public AutonomousCoordinator(CharacterContext owner,
                                 BuildActuator buildActuator,
                                 ServerQueryBridge queryBridge,
                                 Supplier<MindRuntime> mindSupplier,
                                 Supplier<String> lastChatSpeaker,
                                 Supplier<String> buildStatusSupplier,
                                 BooleanSupplier hasNonBotPlayerOnline,
                                 Function<Intent, IntentResult> submitter,
                                 Function<String, IntentResult> followStarter,
                                 Function<Integer, IntentResult> pickupStarter) {
        this.owner = owner;
        this.buildActuator = buildActuator;
        this.queryBridge = queryBridge;
        this.mindSupplier = mindSupplier;
        this.lastChatSpeaker = lastChatSpeaker;
        this.buildStatusSupplier = buildStatusSupplier;
        this.hasNonBotPlayerOnline = hasNonBotPlayerOnline;
        this.submitter = submitter;
        this.followStarter = followStarter;
        this.pickupStarter = pickupStarter;
    }

    public void checkInterruptedPlan() {
        var store = owner.memory();
        if (store == null) return;
        var active = store.activePlan();
        if (active.isPresent()) {
            resumablePlan = active.get();
            var prog = resumablePlan.progress();
            String stage = prog != null ? prog.stage() : "LAYERS";
            owner.speak(BuildCoordinator.formatResumeOffer(resumablePlan), 0);
            if (!hasNonBotPlayerOnline.getAsBoolean()) {
                pendingRestartResumeOffer = true;
            }
            AMCP.LOG.info("[AMCP] 发现未完成的建造计划: id={} schematic={} stage={}",
                    resumablePlan.id(), resumablePlan.schematicId(), stage);
        }
    }

    @Override
    public void onIntentFinished(Intent old, IntentResult result, Intent preemptedBy) {
        if (old == null) return;
        if (preemptedBy != null) {
            if (preemptedBy.kind() == Intent.Kind.SAFETY) {
                if (old.kind() == Intent.Kind.MOVE && "mind.follow".equals(old.source())) {
                    Object target = old.args().get("player");
                    resumableFollowPlayer = target == null ? "" : String.valueOf(target);
                } else if (old.kind() == Intent.Kind.MINE || old.kind() == Intent.Kind.CRAFT) {
                    noteInterruptedMine(old);
                } else if (old.kind() == Intent.Kind.BUILD) {
                    var store = owner.memory();
                    if (store != null) {
                        store.activePlan().ifPresent(plan -> resumablePlan = plan);
                    }
                    pendingSafetyBuildNotice = true;
                }
            } else if ("java.bind_bed".equals(preemptedBy.source())) {
                if (old.kind() == Intent.Kind.MOVE && "mind.follow".equals(old.source())) {
                    Object target = old.args().get("player");
                    resumableFollowPlayer = target == null ? "" : String.valueOf(target);
                }
            }
            return;
        }
        if (result != null && result.status() == IntentResult.Status.PREEMPTED) {
            return;
        }

        if (old.kind() == Intent.Kind.BUILD) {
            BuildResult last = buildActuator.lastResult();
            if (result != null && result.status() == IntentResult.Status.SUCCEEDED
                    && last != null && last.status() == BuildResult.Status.SUCCEEDED) {
                resumablePlan = null;
                if (hasNonBotPlayerOnline.getAsBoolean()) {
                    owner.speak("盖好了，共 " + last.placed() + " 个方块，没有错位", 0);
                }
            }
        }
        notePossibleIdleTransition(old, result, owner.tick());
    }

    public void tick(long now) {
        tickBuildResumeOffers(now);
        maybeResumeInterruptedWork();
        tickIdleSelfCorrection(now);
        tickSafeIdleAutonomy(now);
        maybeSweepOwnDrops(now);
    }

    private void tickBuildResumeOffers(long now) {
        if (now % 20 != 0) return;
        if (!pendingRestartResumeOffer && !pendingSafetyBuildNotice) return;
        if (owner.arbiter().active() != null || owner.safety().state() != SafetyGovernor.State.NORMAL) return;
        if (!hasNonBotPlayerOnline.getAsBoolean()) return;
        BuildPlanMemory plan = resumablePlan;
        if (plan == null && owner.memory() != null) {
            plan = owner.memory().activePlan().orElse(null);
            if (plan != null) resumablePlan = plan;
        }
        if (plan == null) {
            pendingRestartResumeOffer = false;
            pendingSafetyBuildNotice = false;
            return;
        }
        if (pendingRestartResumeOffer) {
            pendingRestartResumeOffer = false;
            pendingSafetyBuildNotice = false;
            owner.speak(BuildCoordinator.formatResumeOffer(plan), 0);
        } else if (pendingSafetyBuildNotice) {
            pendingSafetyBuildNotice = false;
            requestAutonomousContinuation("interrupted_by_safety");
        }
    }

    private void maybeResumeInterruptedWork() {
        if (owner.arbiter().active() != null) return;
        if (owner.safety().state() == SafetyGovernor.State.DANGER) return;
        String followTarget = resumableFollowPlayer;
        if (followTarget != null) {
            resumableFollowPlayer = null;
            IntentResult resumed = followStarter.apply(followTarget);
            if (resumed.isAccepted()) {
                AMCP.LOG.info("[AMCP] resumed follow after interruption target={}", followTarget);
            }
            return;
        }
        ResumableMine mine = resumableMine;
        PuppetDriver driver = owner.driver();
        if (mine == null || driver == null || owner.controller() == null) return;
        if (owner.safety().hasActiveThreat() || driver.isControllerCombatActive()) return;
        resumableMine = null;
        MindRuntime liveMind = mindSupplier.get();
        if (liveMind != null && liveMind.isReady()) {
            pendingIdleSelfCorrectionSummary = "interrupted_work source=" + mine.source()
                    + " item=" + (mine.item() == null ? "pickup" : mine.item())
                    + " target=" + mine.target();
            pendingIdleSelfCorrectionReadyTick = owner.tick() + 10L;
            return;
        }
        if ("mind.collect".equals(mine.source())) {
            int have = driver.countItem(mine.item());
            int remaining = mine.target() - have;
            if (remaining <= 0) return;
            Intent intent = Intent.autonomous(Intent.Kind.MINE, mine.source(),
                    Map.of("item", mine.item(), "count", remaining, "target", mine.target()),
                    "inventory " + mine.item() + " >= " + mine.target(),
                    Intent.deadlineFor(Intent.Kind.MINE, owner.tick()));
            IntentResult resumed = submitter.apply(intent);
            if (resumed.isAccepted()) {
                AMCP.LOG.info("[AMCP] resumed {} after safety/combat item={} have={} target={}",
                        mine.source(), mine.item(), have, mine.target());
            }
        } else if ("mind.craft".equals(mine.source()) || "mind.smelt".equals(mine.source())
                || "mind.stonecut".equals(mine.source()) || "mind.smith".equals(mine.source())) {
            int have = driver.countItem(mine.item());
            int remaining = mine.target() - have;
            if (remaining <= 0) return;
            Intent intent = Intent.autonomous(Intent.Kind.CRAFT, mine.source(),
                    Map.of("item", mine.item(), "count", remaining, "target", mine.target()),
                    "inventory " + mine.item() + " >= " + mine.target(),
                    Intent.deadlineFor(Intent.Kind.CRAFT, owner.tick()));
            IntentResult resumed = submitter.apply(intent);
            if (resumed.isAccepted()) {
                AMCP.LOG.info("[AMCP] resumed {} after safety/combat item={} have={} target={}",
                        mine.source(), mine.item(), have, mine.target());
            }
        } else if ("mind.pickup".equals(mine.source())) {
            IntentResult resumed = pickupStarter.apply(mine.radius());
            if (resumed.isAccepted()) {
                AMCP.LOG.info("[AMCP] resumed pickup after safety/combat radius={}", mine.radius());
            }
        }
    }

    public void maybeSweepOwnDrops(long now) {
        ServerPlayer bot = owner.body();
        if (bot == null || owner.driver() == null || owner.arbiter().active() != null) return;
        if (owner.safety().state() != SafetyGovernor.State.NORMAL || owner.building()) return;
        if (now < nextAutoDropCheckTick) return;
        if (!(bot.level() instanceof ServerLevel level)) return;
        nextAutoDropCheckTick = now + 20;
        for (ItemEntity item : level.getEntitiesOfClass(
                ItemEntity.class,
                bot.getBoundingBox().inflate(8.0),
                ItemEntity::isAlive)) {
            if (!InventoryPolicy.shouldCollectDrop(bot, item)) continue;
            double distSq = item.distanceToSqr(bot);
            if (distSq <= 2.25 || distSq > 64.0) continue;
            if (!Visibility.entityVisible(bot, item)) continue;
            nextAutoDropCheckTick = now + 80;
            lastSweepDropId = item.getUUID();
            submitter.apply(Intent.command(Intent.Kind.MINE, "java.drops", 15,
                    Map.of("radius", 8), "drops within 8 blocks collected", now + 100));
            return;
        }
    }

    public void noteInterruptedMine(Intent intent) {
        if (intent == null || (intent.kind() != Intent.Kind.MINE && intent.kind() != Intent.Kind.CRAFT)) return;
        String src = intent.source();
        if ("mind.collect".equals(src) || "mind.craft".equals(src) || "mind.smelt".equals(src)
                || "mind.stonecut".equals(src) || "mind.smith".equals(src)) {
            Object rawItem = intent.args().get("item");
            String item = rawItem == null ? null : String.valueOf(rawItem);
            if (item == null || item.isBlank()) return;
            int target = intValue(intent.args().get("target"), intValue(intent.args().get("count"), 1));
            resumableMine = new ResumableMine(src, item, target, 0);
        } else if ("mind.pickup".equals(src)) {
            int radius = intValue(intent.args().get("radius"), 16);
            resumableMine = new ResumableMine(src, null, 0, radius);
        }
    }

    public void requestAutonomousContinuation(String reason) {
        MindRuntime mind = mindSupplier.get();
        if (mind != null && mind.isPausedByStop()) return;
        String base = (reason == null || reason.isBlank()) ? "autonomous_continue" : reason;
        String task = currentTaskSummary();
        pendingIdleSelfCorrectionSummary = task.isBlank() ? base : base + " | " + task;
        pendingIdleSelfCorrectionReadyTick = owner.tick() + 20;
        AMCP.LOG.info("[AMCP] queued autonomous continuation[{}]: {}",
                owner.name(), pendingIdleSelfCorrectionSummary);
    }

    public void notePossibleIdleTransition(Intent before, long now) {
        notePossibleIdleTransition(before, owner.arbiter().resultOf(before == null ? null : before.id()), now);
    }

    private void notePossibleIdleTransition(Intent before, IntentResult finished, long now) {
        if (before == null || owner.arbiter().active() != null) return;
        if (before.isAmbient() || before.kind() == Intent.Kind.IDLE || before.kind() == Intent.Kind.LOOK) return;
        MindRuntime mind = mindSupplier.get();
        if (mind != null && mind.isPausedByStop()) return;
        boolean wasSafetyMind = before.kind() == Intent.Kind.SAFETY && safetyInterruptedMind;
        if (wasSafetyMind) safetyInterruptedMind = false;
        boolean wasUnawaited = unawaitedMindIntents.remove(before.id());
        if (activeAwaiters.contains(before.id()) && !wasSafetyMind) {
            return;
        }
        if (finished != null && finished.reason() != null
                && (finished.reason().contains("mind.stop")
                    || finished.reason().contains("mind.tool_stop")
                    || finished.reason().contains("dispose"))) {
            return;
        }
        if (mind != null && mind.isTurnActive() && !wasSafetyMind) {
            return;
        }
        boolean buildFailed = before.kind() == Intent.Kind.BUILD
                && (buildActuator.lastResult() == null
                    || buildActuator.lastResult().status() != BuildResult.Status.SUCCEEDED);
        if (before.kind() == Intent.Kind.BUILD && !buildFailed) {
            lastBuildFailSignature = null;
            consecutiveSameBuildFails = 0;
            return;
        }
        if (buildFailed) {
            BuildResult br = buildActuator.lastResult();
            String sig = br == null ? "null" : br.reason() + "@" + br.placed();
            if (Objects.equals(sig, lastBuildFailSignature)) {
                consecutiveSameBuildFails++;
            } else {
                lastBuildFailSignature = sig;
                consecutiveSameBuildFails = 1;
            }
            if (consecutiveSameBuildFails >= 3) {
                AMCP.LOG.warn("[AMCP] idle self-correction circuit breaker tripped[{}]: count={} sig={}",
                        owner.name(), consecutiveSameBuildFails, sig);
                return;
            }
        }
        var store = owner.memory();
        boolean hasTodos = store != null && TodoBoard.hasRunnable(store.todos());
        boolean hasUnfinishedBuild = resumablePlan != null
                || (store != null && store.activePlan().isPresent());
        boolean interruptedOrFailed = finished != null && finished.status() != IntentResult.Status.SUCCEEDED;
        if ("java.drops".equals(before.source())) {
            if (interruptedOrFailed) {
                ServerPlayer bot = owner.body();
                InventoryPolicy.markIgnoredDrop(bot, lastSweepDropId, now + 600L);
                boolean fullInv = finished != null && finished.reason() != null
                        && finished.reason().contains("INVENTORY_FULL");
                if (fullInv && bot != null && bot.level() instanceof ServerLevel sl) {
                    for (ItemEntity nearby : sl.getEntitiesOfClass(
                            ItemEntity.class, bot.getBoundingBox().inflate(8.0), ItemEntity::isAlive)) {
                        InventoryPolicy.markIgnoredDrop(bot, nearby.getUUID(), now + 600L);
                    }
                }
                nextAutoDropCheckTick = Math.max(nextAutoDropCheckTick, now + (fullInv ? 600L : 200L));
            }
            lastSweepDropId = null;
            return;
        }
        boolean mindTaskEnded = before.source() != null
                && before.source().startsWith("mind.")
                && (wasUnawaited
                    || hasTodos
                    || hasUnfinishedBuild
                    || before.kind() == Intent.Kind.MINE
                    || before.kind() == Intent.Kind.CRAFT
                    || interruptedOrFailed);
        boolean safetyEndedWithWork = before.kind() == Intent.Kind.SAFETY
                && (wasSafetyMind || hasTodos || hasUnfinishedBuild || resumableMine != null
                    || interruptedOrFailed);
        if (!wasUnawaited && !buildFailed && !mindTaskEnded && !safetyEndedWithWork && !hasTodos) {
            return;
        }
        String detail = "prev_intent=" + before.kind()
                + " source=" + before.source()
                + " result=" + (finished == null ? "none" : finished.summary())
                + " build=" + buildStatusSupplier.get();
        pendingIdleSelfCorrectionSummary = detail;
        pendingIdleSelfCorrectionReadyTick = now + 20;
        AMCP.LOG.info("[AMCP] queued idle self-correction[{}]: {}", owner.name(), detail);
    }

    private void tickIdleSelfCorrection(long now) {
        if (owner.arbiter().hasActiveWork()) {
            pendingIdleSelfCorrectionSummary = null;
            return;
        }
        String summary = pendingIdleSelfCorrectionSummary;
        if (now < pendingIdleSelfCorrectionReadyTick) return;
        if (summary == null && now % 20 != 0) return;
        MindRuntime mind = mindSupplier.get();
        boolean playerOnline = forcePlayerOnlineForTest != null
                ? forcePlayerOnlineForTest
                : hasNonBotPlayerOnline.getAsBoolean();
        if (playerOnline) {
            consecutiveHeadlessContinuations = 0;
        }
        boolean isSafetyRecovery = summary != null && summary.startsWith("prev_intent=SAFETY");
        boolean allowHeadlessContinuation = !playerOnline
                && summary != null
                && (isSafetyRecovery || consecutiveHeadlessContinuations < MAX_HEADLESS_CONTINUATIONS);
        if (!playerOnline && !allowHeadlessContinuation) {
            if (summary != null) {
                // Release pending summary once the headless cap is reached so subordinate/busy never deadlocks (BUG-13).
                pendingIdleSelfCorrectionSummary = null;
                AMCP.LOG.warn("[AMCP] headless continuation cap reached[{}] ({}/{}); pausing until next chat or player join",
                        owner.name(), consecutiveHeadlessContinuations, MAX_HEADLESS_CONTINUATIONS);
            }
            return;
        }
        boolean cautionGraceExpired = summary != null
                && now >= pendingIdleSelfCorrectionReadyTick + 100L
                && owner.safety().state() != SafetyGovernor.State.DANGER;
        if (mind == null || mind.isPausedByStop()
                || isBodyBusyForSelfCorrection(cautionGraceExpired) || owner.building()) {
            return;
        }
        var store = owner.memory();
        boolean hasTodos = store != null && TodoBoard.hasRunnable(store.todos());
        if (summary == null && !hasTodos) return;
        owner.arbiter().cancelAmbient(owner.driver(), "autonomous_mind");
        if (owner.arbiter().active() != null) {
            return;
        }
        String speakerRaw = lastChatSpeaker.get();
        String speaker = speakerRaw != null && !speakerRaw.isBlank() ? speakerRaw : "玩家";
        String triggerSummary = summary != null ? summary : "hidden_todos_pending";
        if (mind.onStateTransitionToIdle(speaker, triggerSummary)) {
            pendingIdleSelfCorrectionSummary = null;
            pendingSafetyBuildNotice = false;
            pendingIdleSelfCorrectionReadyTick = now + 40;
            if (!playerOnline) {
                if (!isSafetyRecovery) {
                    consecutiveHeadlessContinuations++;
                }
            } else {
                consecutiveHeadlessContinuations = 0;
            }
        } else {
            pendingIdleSelfCorrectionReadyTick = now + 20;
        }
    }

    public boolean isBodyBusyForAutonomousMind() {
        return isBodyBusyForSelfCorrection(false);
    }

    private boolean isBodyBusyForSelfCorrection(boolean allowCautionThreat) {
        Intent active = owner.arbiter().active();
        MindRuntime mind = mindSupplier.get();
        return owner.safety().state() == SafetyGovernor.State.DANGER
                || (!allowCautionThreat && owner.safety().hasActiveThreat())
                || owner.safety().isFallRescueActive()
                || queryBridge.hasPending()
                || (active != null && "java.bind_bed".equals(active.source()))
                || resumableMine != null
                || resumableFollowPlayer != null
                || (mind != null && mind.isTurnActive());
    }

    public boolean isBodyOrMindBusy() {
        return owner.safety().state() != SafetyGovernor.State.NORMAL
                || pendingIdleSelfCorrectionSummary != null
                || isBodyBusyForAutonomousMind();
    }

    public String currentTaskSummary() {
        List<String> parts = new ArrayList<>();
        String build = buildStatusSupplier.get();
        if (build != null && !build.isBlank() && !"none".equals(build)) {
            parts.add("build=" + build);
        }
        Intent active = owner.arbiter().active();
        if (active != null && !active.isAmbient() && active.kind() != Intent.Kind.LOOK) {
            String post = active.postcondition() == null || active.postcondition().isBlank()
                    ? "" : ": " + active.postcondition();
            parts.add("active_intent=" + active.kind() + "(" + active.source() + post + ")");
        }
        var store = owner.memory();
        if (resumablePlan != null) {
            parts.add("resumable_plan=" + resumablePlan.schematicId()
                    + "@(" + resumablePlan.x() + "," + resumablePlan.y() + "," + resumablePlan.z() + ")");
        } else if (store != null) {
            var storedPlan = store.activePlan();
            if (storedPlan.isPresent()) {
                var p = storedPlan.get();
                parts.add("resumable_plan=" + p.schematicId()
                        + "@(" + p.x() + "," + p.y() + "," + p.z() + ")");
            }
        }
        if (resumableMine != null) {
            parts.add("resumable_mine=" + resumableMine.source()
                    + (resumableMine.item() == null ? "" : ":" + resumableMine.item()));
        }
        ServerPlayer bot = owner.body();
        if (bot != null) {
            boolean hasActiveBuild = buildActuator.session() != null
                    || resumablePlan != null
                    || (store != null && store.activePlan().isPresent());
            parts.add("inv_free_slots=" + InventoryPolicy.freeMainSlots(bot)
                    + (hasActiveBuild ? "(building:no_spare_slots_needed)" : ""));
        }
        if (owner.safety().state() != SafetyGovernor.State.NORMAL) {
            String safetyPart = "safety=" + owner.safety().state();
            if (bot != null) {
                safetyPart += "(hp=" + Math.round(bot.getHealth() * 10.0f) / 10.0f
                        + "/" + Math.round(bot.getMaxHealth() * 10.0f) / 10.0f
                        + ",food=" + bot.getFoodData().getFoodLevel() + ")";
            }
            parts.add(safetyPart);
        }
        return String.join("; ", parts);
    }

    public void clearResumable() {
        resumableFollowPlayer = null;
        resumableMine = null;
        pendingIdleSelfCorrectionSummary = null;
        pendingIdleSelfCorrectionReadyTick = 0L;
        lastBuildFailSignature = null;
        consecutiveSameBuildFails = 0;
    }

    public void clearResumeNotices() {
        pendingRestartResumeOffer = false;
        pendingSafetyBuildNotice = false;
    }

    public void noteSafetyInterruptedMind() {
        safetyInterruptedMind = true;
    }

    public void onAwaitStart(UUID id) {
        if (id != null) activeAwaiters.add(id);
    }

    public void onAwaitTimeout(UUID id) {
        if (id != null) unawaitedMindIntents.add(id);
    }

    /** Detach an in-flight intent when normal chat preempts the mind without stopping the body. */
    public void markIntentDetachedByChat(UUID id) {
        if (id != null) unawaitedMindIntents.add(id);
    }

    public void onAwaitCompleted(UUID id) {
        if (id != null) unawaitedMindIntents.remove(id);
    }

    public void onAwaitEnd(UUID id) {
        if (id != null) activeAwaiters.remove(id);
    }

    public BuildPlanMemory resumablePlan() {
        return resumablePlan;
    }

    public void setResumablePlan(BuildPlanMemory plan) {
        this.resumablePlan = plan;
    }

    public String pendingIdleSelfCorrectionSummaryForTest() {
        return pendingIdleSelfCorrectionSummary;
    }

    public void markIntentUnawaitedForTest(UUID id) {
        if (id != null) unawaitedMindIntents.add(id);
    }

    public void resetIdleAutonomyBackoff() {
        idleAutonomyIntervalTicks = IDLE_AUTONOMY_TICKS;
        safeIdleStartTick = -1L;
        consecutiveHeadlessContinuations = 0;
    }

    private void tickSafeIdleAutonomy(long now) {
        boolean playerOnline = forcePlayerOnlineForTest != null
                ? forcePlayerOnlineForTest
                : hasNonBotPlayerOnline.getAsBoolean();
        MindRuntime mind = mindSupplier.get();
        boolean blocked = !playerOnline
                || owner.body() == null
                || owner.driver() == null
                || owner.safety().state() == SafetyGovernor.State.DANGER
                || owner.safety().hasActiveThreat()
                || owner.safety().isFallRescueActive()
                || owner.arbiter().active() != null
                || owner.building()
                || isBodyBusyForAutonomousMind()
                || pendingIdleSelfCorrectionSummary != null
                || (mind != null && mind.isPausedByStop());
        if (blocked) {
            safeIdleStartTick = -1L;
            return;
        }
        if (safeIdleStartTick < 0L) {
            safeIdleStartTick = now;
            return;
        }
        long elapsed = now - safeIdleStartTick;
        if (elapsed < idleAutonomyIntervalTicks) {
            return;
        }
        if (idleAutonomyListenerForTest != null) {
            long interval = idleAutonomyIntervalTicks;
            idleAutonomyIntervalTicks = Math.min(MAX_IDLE_AUTONOMY_BACKOFF_TICKS,
                    idleAutonomyIntervalTicks * 2L);
            safeIdleStartTick = now;
            idleAutonomyListenerForTest.accept(now, interval);
            return;
        }
        if (mind == null || !mind.isReady()) {
            return;
        }
        String speakerRaw = lastChatSpeaker.get();
        String speaker = speakerRaw != null && !speakerRaw.isBlank() ? speakerRaw : "玩家";
        if (mind.onSafeIdleAutonomy(speaker, elapsed)) {
            idleAutonomyIntervalTicks = Math.min(MAX_IDLE_AUTONOMY_BACKOFF_TICKS,
                    idleAutonomyIntervalTicks * 2L);
            safeIdleStartTick = now;
        }
    }

    void setIdleAutonomyListenerForTest(BiConsumer<Long, Long> listener) {
        this.idleAutonomyListenerForTest = listener;
    }

    void setForcePlayerOnlineForTest(Boolean online) {
        this.forcePlayerOnlineForTest = online;
    }

    long idleAutonomyIntervalTicksForTest() {
        return idleAutonomyIntervalTicks;
    }

    public void clearOnDispose() {
        clearResumable();
        clearResumeNotices();
        activeAwaiters.clear();
        unawaitedMindIntents.clear();
        resumablePlan = null;
        safetyInterruptedMind = false;
        safeIdleStartTick = -1L;
        idleAutonomyIntervalTicks = IDLE_AUTONOMY_TICKS;
        consecutiveHeadlessContinuations = 0;
        idleAutonomyListenerForTest = null;
        forcePlayerOnlineForTest = null;
    }

    private static int intValue(Object v, int fallback) {
        if (v instanceof Number n) return n.intValue();
        if (v != null) {
            try {
                return Integer.parseInt(String.valueOf(v));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
