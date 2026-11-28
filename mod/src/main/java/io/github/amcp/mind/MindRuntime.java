package io.github.amcp.mind;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.service.TokenStream;
import io.github.amcp.AMCP;
import io.github.amcp.AmcpLocale;
import io.github.amcp.CharacterRuntime;
import io.github.amcp.snapshot.EventKind;
import io.github.amcp.snapshot.Snapshot;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Dual-lane Java mind for one character (Chat Lane + Worker Lane):
 * <ul>
 *   <li><b>Chat Lane</b> uses {@link ChatTools} (read-only perception + non-blocking
 *   {@code dispatchAction}) with thinking disabled on fast conversational replies,
 *   never interrupting background body actions on normal chat.</li>
 *   <li><b>Worker Lane</b> owns {@link ActionTools} and physical body intents, executing
 *   player-dispatched goals and autonomous {@code HIDDEN_TODO} work while buffering
 *   intermediate narration through {@link TurnSpeechGate} so only concise milestones/results speak.</li>
 * </ul>
 */
public final class MindRuntime {
    private static final int MAX_PUBLIC_CHAT_LINES = 10;
    private static final int MAX_WORKER_OUTCOMES = 6;
    private static final int MAX_DIALOGUE_NOTES = 6;
    private static final int MAX_PENDING_DIRECTIVES = 8;
    private static final long PREV_TURN_WAIT_MS = 1_500L;

    private record TurnContext(
            MindLane.Kind kind,
            AtomicBoolean canceled,
            String speaker,
            AtomicBoolean dispatchedAction
    ) {
    }

    private record WorkerDirective(String speaker, String goal, boolean replaceCurrent, long createdAtMs) {
    }

    @FunctionalInterface
    private interface LaneAction {
        boolean run(Runnable finishTurn);
    }

    private static final ThreadLocal<TurnContext> CURRENT_TURN = new ThreadLocal<>();

    private final CharacterRuntime owner;
    private final Path configPath;
    private final Path defaultConfigPath;
    private final Path personaPath;
    private final MindExecutor executor = new MindExecutor();
    private final MindLane chatLane;
    private final MindLane workerLane;
    private final CompactingChatMemory chatMemory;
    private final CompactingChatMemory workerMemory;
    private final MindVisionClient visionClient = new MindVisionClient();

    private final Object sharedContextLock = new Object();
    private final Deque<String> recentPublicChat = new ArrayDeque<>();
    private final Deque<String> recentWorkerOutcomes = new ArrayDeque<>();
    private final Deque<String> recentDialogueForWorker = new ArrayDeque<>();
    private final Deque<WorkerDirective> pendingDirectives = new ArrayDeque<>();

    private volatile MindModelFactory.Client workerClient;
    private volatile MindModelFactory.Client chatClient;
    private volatile boolean ready;
    private volatile boolean started;
    private volatile String backend = "none";
    private volatile String failure = "";
    private volatile long lastAttemptMs;

    private volatile long lastReflexMillis;
    private volatile ReflexWords.Action lastReflexAction;
    private volatile boolean lastTurnHadToolCall;
    private volatile boolean pausedByStop;
    private volatile boolean explicitStopRequested;
    private volatile long expectedWorkerMs = 5000;
    private volatile long expectedChatMs = 1500;
    private volatile String lastChatSpeaker = "玩家";

    private final AtomicInteger autoCorrectionTurnsSinceChat = new AtomicInteger(0);
    private volatile long lastAutoCorrectionMillis;
    private final AtomicInteger consecutiveBotReplies = new AtomicInteger(0);
    private volatile long lastBotReplyMillis;

    public MindRuntime(CharacterRuntime owner, Path configPath, Path defaultConfigPath, Path personaPath) {
        this.owner = owner;
        this.configPath = configPath;
        this.defaultConfigPath = defaultConfigPath;
        this.personaPath = personaPath;
        String charName = owner == null ? "unknown" : owner.name();
        Runnable wakeup = () -> {
            if (this.owner != null) {
                this.owner.wakeIntentWaiters();
            }
        };
        this.chatLane = new MindLane(MindLane.Kind.CHAT, charName, wakeup);
        this.workerLane = new MindLane(MindLane.Kind.WORKER, charName, wakeup);
        this.chatMemory = new CompactingChatMemory(
                charName,
                CompactingChatMemory.DEFAULT_MAX_CONTEXT_TOKENS,
                CompactingChatMemory.DEFAULT_COMPRESS_TRIGGER_TOKENS,
                12,
                null);
        this.workerMemory = new CompactingChatMemory(
                charName + ":worker",
                128_000,
                96_000,
                10,
                null);
        if (owner != null) {
            this.chatMemory.bindMemoryStore(owner::memory);
            this.chatMemory.setOnCompactionStart(() -> {
                if (this.owner.hasOnlineHumanPlayer()) {
                    this.owner.queueSpeech(localized(null, "正在发呆中~", "Daydreaming~"));
                }
            });
            this.chatMemory.hydrateIfNeeded();
        }
    }

    public void start() {
        if (started) return;
        started = true;
        attempt();
    }

    private void attempt() {
        lastAttemptMs = System.currentTimeMillis();
        executor.submit(() -> {
            MindSettings settings = MindSettings.load(configPath, defaultConfigPath);
            chatMemory.configureWindow(settings.maxContextTokens(), settings.compressTriggerTokens());
            int workerMax = Math.min(128_000, settings.maxContextTokens());
            int workerCompress = Math.min(96_000, Math.min(settings.compressTriggerTokens(), workerMax));
            workerMemory.configureWindow(workerMax, workerCompress);

            Path source = configSource();
            AMCP.LOG.info("[AMCP] mind config[{}]: file={} present={} default={} primary={} fast={} vision={} missing={}",
                    owner.name(), source == null ? "env-only" : source.toString(),
                    source != null && Files.isRegularFile(source),
                    defaultConfigPath != null && Files.isRegularFile(defaultConfigPath),
                    settings.hasPrimary(),
                    settings.hasFast() ? settings.fastModel() : "primary-chat",
                    settings.hasVision() ? settings.visionModel() : "none",
                    settings.missingFields());
            if (!settings.hasPrimary()) {
                failure = "model-not-configured";
                AMCP.LOG.warn("[AMCP] Java mind disabled[{}]: AMCP_MODEL_* is not configured"
                        + " (env or config/amcp/mind.properties)", owner.name());
                return null;
            }
            String effBaseUrl = settings.baseUrl();
            String effApiKey = settings.apiKey();
            String effModel = settings.model();
            try {
                workerClient = buildWorker(effBaseUrl, effApiKey, effModel);
                failure = "";
            } catch (Exception primaryError) {
                failure = "primary: " + primaryError;
                AMCP.LOG.warn("[AMCP] primary worker mind backend failed[{}]: {}",
                        owner.name(), primaryError.toString());
                if (!settings.hasFallback()) {
                    return null;
                }
                try {
                    effBaseUrl = settings.fallbackBaseUrl();
                    effApiKey = settings.fallbackApiKey();
                    effModel = settings.fallbackModel();
                    workerClient = buildWorker(effBaseUrl, effApiKey, effModel);
                    failure = "";
                    AMCP.LOG.info("[AMCP] Java worker mind ready on fallback[{}]", owner.name());
                } catch (Exception fallbackError) {
                    failure = "fallback: " + fallbackError;
                    AMCP.LOG.error("[AMCP] fallback worker mind backend failed[{}]: {}",
                            owner.name(), fallbackError.toString());
                    return null;
                }
            }
            if (settings.hasFast()) {
                try {
                    chatClient = buildChat(settings.fastBaseUrl(), settings.fastApiKey(), settings.fastModel());
                } catch (Exception fastError) {
                    AMCP.LOG.warn("[AMCP] fast chat backend failed[{}]: {}; chat falls back to primary model",
                            owner.name(), fastError.toString());
                    chatClient = buildChatFallback(effBaseUrl, effApiKey, effModel);
                }
            } else {
                chatClient = buildChatFallback(effBaseUrl, effApiKey, effModel);
            }
            if (settings.hasVision()) {
                try {
                    visionClient.configure(MindModelFactory.buildVisionModel(
                                    settings.effectiveVisionBaseUrl(),
                                    settings.effectiveVisionApiKey(),
                                    settings.visionModel()),
                            settings.visionModel());
                } catch (Exception visionError) {
                    visionClient.clear();
                    AMCP.LOG.warn("[AMCP] vision model init failed[{}]: {}; falling back to Tier-0",
                            owner.name(), visionError.toString());
                }
            } else {
                visionClient.clear();
            }
            backend = workerClient.label();
            chatMemory.hydrateIfNeeded();
            ready = true;
            AMCP.LOG.info("[AMCP] Java mind ready[{}]: worker={} chat={} vision={} streaming={}",
                    owner.name(), workerClient.label(), chatClient.label(),
                    visionClient.modelName(), workerClient.streaming());
            probe(workerClient);
            return null;
        });
    }

    private MindModelFactory.Client buildWorker(String baseUrl, String apiKey, String modelName) {
        return MindModelFactory.buildWorkerClient(
                owner, workerMemory, this::loadPersona, baseUrl, apiKey, modelName);
    }

    private MindModelFactory.Client buildChat(String baseUrl, String apiKey, String modelName) {
        return MindModelFactory.buildChatClient(
                owner, chatMemory, this::loadPersona, baseUrl, apiKey, modelName);
    }

    private MindModelFactory.Client buildChatFallback(String baseUrl, String apiKey, String modelName) {
        try {
            return buildChat(baseUrl, apiKey, modelName);
        } catch (Exception chatError) {
            AMCP.LOG.warn("[AMCP] chat lane init failed[{}]: {}; sharing worker client",
                    owner.name(), chatError.toString());
            return workerClient;
        }
    }

    public String describeVisionFrame(byte[] png, String tier0Summary) {
        return visionClient.describeVisionFrame(owner.name(), png, tier0Summary);
    }

    static String describeVisionPng(ChatModel model, byte[] png,
                                    String userQuestion, String tier0Summary) {
        return MindVisionClient.describeVisionPng(model, png, userQuestion, tier0Summary);
    }

    /** Probe in the background: a slow provider must not gate readiness. */
    private void probe(MindModelFactory.Client client) {
        long start = System.nanoTime();
        executor.submit(() -> {
            try {
                // Probe raw model directly so startup "ping" never enters conversation memory.
                client.rawModel().chat("ping");
                AMCP.LOG.info("[AMCP] mind probe[{}] backend={} probe_ms={}",
                        owner.name(), client.label(), (System.nanoTime() - start) / 1_000_000);
            } catch (Exception error) {
                AMCP.LOG.warn("[AMCP] mind probe[{}] failed: {}", owner.name(), error.toString());
            }
            return null;
        });
    }

    /** Re-reads the config at most once a minute while the mind is not ready. */
    private void retryIfDue() {
        if (ready) return;
        if (System.currentTimeMillis() - lastAttemptMs < 60_000L) return;
        AMCP.LOG.info("[AMCP] mind[{}] still not ready; re-reading configuration", owner.name());
        attempt();
    }

    /**
     * Records a public chat line heard by this character without interrupting active work
     * or prompting an unsolicited reply turn (shared chat-box visibility, §11).
     */
    public void observePublicChat(String speaker, String text, boolean fromBot) {
        if (text == null || text.isBlank()) return;
        String cleanSpeaker = (speaker == null || speaker.isBlank()) ? "玩家" : speaker.strip();
        String line = (fromBot ? "[公屏][同伴 " : "[公屏][玩家 ") + cleanSpeaker + "] " + text.strip();
        synchronized (sharedContextLock) {
            recentPublicChat.addLast(line);
            while (recentPublicChat.size() > MAX_PUBLIC_CHAT_LINES) {
                recentPublicChat.removeFirst();
            }
        }
        if (owner != null && owner.perception() != null) {
            owner.perception().event(EventKind.HOST_CHAT,
                    "CHAT|" + line, Map.of("speaker", cleanSpeaker, "text", text.strip()));
        }
    }

    /** Called from the server chat event. Never blocks the server thread. */
    public void onChat(String speaker, String text) {
        onChat(speaker, text, false);
    }

    /**
     * Called when this character is explicitly or conversationally addressed in public chat.
     * Non-reflex chat executes on {@link #chatLane} and never interrupts {@link #workerLane}
     * or running body actuators.
     */
    public void onChat(String speaker, String text, boolean fromBot) {
        if (text == null || text.isBlank()) return;
        if (fromBot) {
            long now = System.currentTimeMillis();
            if (pausedByStop || !ready || chatClient == null || chatLane.isActive() || owner.building()
                    || consecutiveBotReplies.get() >= 1 || now - lastBotReplyMillis < 12_000L) {
                observePublicChat(speaker, text, true);
                return;
            }
            consecutiveBotReplies.incrementAndGet();
            lastBotReplyMillis = now;
        } else {
            consecutiveBotReplies.set(0);
            autoCorrectionTurnsSinceChat.set(0);
            explicitStopRequested = false;
            ReflexWords.Action reflex = ReflexWords.match(text);
            if (reflex != null) {
                owner.interruptSpeechGraceful();
                owner.onHostSpoke(speaker);
                owner.onMindThinking();
                fireReflex(speaker, text, reflex);
                return;
            }
            if (!speakerIsBlank(speaker)) {
                lastChatSpeaker = speaker.strip();
            }
            pausedByStop = false;
            // Normal human chat only trims queued chat speech; Worker Lane & body keep running.
            owner.interruptChatSpeechOnly();
        }
        MindModelFactory.Client activeChat = chatClient;
        if (!ready || activeChat == null) {
            retryIfDue();
            if (!fromBot) {
                owner.onHostSpoke(speaker);
                owner.onMindThinking();
                String notice = (failure != null && !failure.isBlank())
                        ? localized(speaker, "我的脑子丢掉啦~", "My brain went missing~")
                        : localized(speaker, "我还没准备好，等我一下", "I'm not ready yet, give me a second.");
                owner.queueSpeech(notice);
            } else {
                observePublicChat(speaker, text, true);
            }
            return;
        }
        TierRouter.Tier tier = TierRouter.route(text, lastTurnHadToolCall);
        MindLane.TurnSlot slot = chatLane.reserveTurn(true);
        if (!fromBot) owner.onHostSpoke(speaker);
        owner.onMindThinking();
        enqueueLaneTurn(chatLane, slot, speaker, true,
                finishTurn -> runChatTurn(speaker, text, fromBot, tier, activeChat,
                        slot.canceled(), finishTurn));
    }

    /**
     * Non-blocking dispatch invoked by {@link ChatTools#dispatchAction(String, boolean)}.
     * Queues or immediately switches {@link #workerLane} without blocking the chat reply.
     */
    public String dispatchActionFromChat(String goal, boolean replaceCurrent) {
        if (goal == null || goal.isBlank()) {
            return "目标为空，未派发行动。";
        }
        String cleanGoal = goal.strip();
        TurnContext ctx = CURRENT_TURN.get();
        if (ctx != null && ctx.dispatchedAction() != null) {
            ctx.dispatchedAction().set(true);
        }
        String speaker = (ctx != null && !speakerIsBlank(ctx.speaker()))
                ? ctx.speaker()
                : lastChatSpeaker;
        MindModelFactory.Client activeWorker = workerClient;
        if (!ready || activeWorker == null) {
            return "大脑尚未就绪，暂时无法派发后台行动。";
        }
        pausedByStop = false;
        explicitStopRequested = false;
        WorkerDirective directive = new WorkerDirective(speaker, cleanGoal, replaceCurrent, System.currentTimeMillis());
        if (replaceCurrent) {
            synchronized (sharedContextLock) {
                pendingDirectives.clear();
            }
            MindLane.TurnSlot slot = workerLane.reserveTurn(true);
            AMCP.LOG.info("[AMCP] mind action dispatched[{}]: replace=true goal={}", owner.name(), cleanGoal);
            enqueueLaneTurn(workerLane, slot, speaker, true,
                    finishTurn -> runWorkerDispatchTurn(directive, activeWorker, slot.canceled(), finishTurn));
            return "已异步派发替换型后台任务（后台行动车道正在转向执行，无需等待）：" + cleanGoal;
        }
        synchronized (sharedContextLock) {
            while (pendingDirectives.size() >= MAX_PENDING_DIRECTIVES) {
                pendingDirectives.removeFirst();
            }
            pendingDirectives.addLast(directive);
        }
        boolean startedNow = drainNextWorkerDirectiveIfReady();
        AMCP.LOG.info("[AMCP] mind action dispatched[{}]: replace=false startedNow={} goal={}",
                owner.name(), startedNow, cleanGoal);
        return startedNow
                ? "已异步派发到后台行动车道立即执行（无需等待）：" + cleanGoal
                : "已加入后台行动队列，当前步骤收尾后立即执行：" + cleanGoal;
    }

    private boolean drainNextWorkerDirectiveIfReady() {
        MindModelFactory.Client activeWorker = workerClient;
        if (!ready || activeWorker == null || pausedByStop) {
            return false;
        }
        WorkerDirective next;
        synchronized (sharedContextLock) {
            next = pendingDirectives.peekFirst();
        }
        if (next == null) {
            return false;
        }
        MindLane.TurnSlot slot = workerLane.reserveTurnIfIdle();
        if (slot == null) {
            return false;
        }
        synchronized (sharedContextLock) {
            next = pendingDirectives.pollFirst();
        }
        if (next == null) {
            workerLane.onTurnFinished(slot.turnFuture());
            return false;
        }
        final WorkerDirective directive = next;
        enqueueLaneTurn(workerLane, slot, directive.speaker(), false,
                finishTurn -> runWorkerDispatchTurn(directive, activeWorker, slot.canceled(), finishTurn));
        return true;
    }

    private void enqueueLaneTurn(MindLane lane,
                                 MindLane.TurnSlot slot,
                                 String speaker,
                                 boolean enforceLatestMatch,
                                 LaneAction action) {
        AtomicBoolean turnCompleted = new AtomicBoolean(false);
        Runnable finishTurn = () -> {
            if (turnCompleted.compareAndSet(false, true)) {
                lane.onTurnFinished(slot.turnFuture());
            }
        };
        try {
            executor.submit(() -> {
                if (slot.prevFuture() != null && !slot.prevFuture().isDone()) {
                    try {
                        slot.prevFuture().get(PREV_TURN_WAIT_MS, TimeUnit.MILLISECONDS);
                    } catch (Exception waitError) {
                        AMCP.LOG.warn("[AMCP] {} lane prev-turn wait interrupted[{}]: {}",
                                lane.kind(), owner.name(), waitError.toString());
                    }
                }
                if (enforceLatestMatch && !lane.activateReservedTurn(
                        slot.seq(), slot.canceled(), () -> !pausedByStop)) {
                    finishTurn.run();
                    return null;
                }
                if (!enforceLatestMatch && (slot.canceled().get() || pausedByStop)) {
                    finishTurn.run();
                    return null;
                }
                AtomicBoolean dispatchedAction = new AtomicBoolean(false);
                CURRENT_TURN.set(new TurnContext(lane.kind(), slot.canceled(), speaker, dispatchedAction));
                boolean delegated = false;
                try {
                    delegated = action.run(finishTurn);
                } finally {
                    CURRENT_TURN.remove();
                    if (!delegated) {
                        finishTurn.run();
                        if (lane.kind() == MindLane.Kind.WORKER && !pausedByStop && ready) {
                            drainNextWorkerDirectiveIfReady();
                        }
                    }
                }
                return null;
            });
        } catch (RuntimeException error) {
            finishTurn.run();
            throw error;
        }
    }

    private void fireReflex(String speaker, String text, ReflexWords.Action action) {
        long now = System.currentTimeMillis();
        boolean repeated = now - lastReflexMillis < 2000 && action == lastReflexAction;
        lastReflexMillis = now;
        lastReflexAction = action;
        if (action == ReflexWords.Action.STOP || action == ReflexWords.Action.WAIT) {
            explicitStopRequested = true;
            pausedByStop = true;
            clearPendingDirectives();
            cancelStream();
        } else {
            explicitStopRequested = false;
            pausedByStop = false;
            chatLane.cancelActive();
        }
        if (action == ReflexWords.Action.STOP) {
            owner.stopAll();
            owner.interruptSpeech();
            if (!repeated) owner.queueSpeech(localized(speaker, "好，停下了", "Okay, stopped."), 3);
        } else if (action == ReflexWords.Action.FOLLOW) {
            owner.followPlayer(speaker);
            if (!repeated) owner.queueSpeech(localized(speaker, "来了", "On my way!"), 3);
        } else if (action == ReflexWords.Action.WAIT) {
            owner.stopAll();
            if (!repeated) owner.queueSpeech(localized(speaker, "好，我等着", "Okay, I'll wait."), 3);
        }
        if (!repeated) owner.nodAgreement();
        AMCP.LOG.info("[AMCP] reflex[{}] action={} repeated={} text={}",
                owner.name(), action, repeated, text);
    }

    /** Pause autonomous todo continuation when user issues an explicit stop. */
    public void pauseAutonomousByStop() {
        pausedByStop = true;
        explicitStopRequested = true;
        clearPendingDirectives();
    }

    public boolean isPausedByStop() {
        return pausedByStop;
    }

    public boolean isExplicitStopRequested() {
        return explicitStopRequested || pausedByStop;
    }

    /** True if the calling/active mind turn on its own lane was canceled or stopped. */
    public boolean isTurnCanceledOrStopped() {
        TurnContext ctx = CURRENT_TURN.get();
        if (ctx != null) {
            MindLane lane = ctx.kind() == MindLane.Kind.CHAT ? chatLane : workerLane;
            return ctx.canceled().get() || !lane.isCurrentToken(ctx.canceled());
        }
        return workerLane.isCurrentCanceled();
    }

    /** True if the Chat Lane turn itself was canceled or superseded. */
    public boolean isChatTurnCanceled() {
        TurnContext ctx = CURRENT_TURN.get();
        if (ctx != null && ctx.kind() == MindLane.Kind.CHAT) {
            return ctx.canceled().get() || !chatLane.isCurrentToken(ctx.canceled());
        }
        return chatLane.isCurrentCanceled();
    }

    static boolean isStoppedByUserError(Throwable error) {
        Throwable cur = error;
        for (int depth = 0; cur != null && depth < 8; depth++, cur = cur.getCause()) {
            String msg = cur.getMessage();
            if (msg != null && msg.contains("STOPPED_BY_USER")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Autonomous ReAct / Hidden-Todo continuation wake-up when the character is IDLE
     * with active todos or unfinished work.
     */
    public boolean onStateTransitionToIdle(String speakerFallback, String stateChangeSummary) {
        String summary = stateChangeSummary == null ? "IDLE" : stateChangeSummary;
        String taskState = owner.currentTaskSummary();
        String instruction = MindPromptBuilder.buildIdleRecoveryInstruction(summary, taskState);
        return queueAutonomousDeepTurn("todo_auto", summary, instruction, 2_000L);
    }

    /** Safe-idle autonomy wake-up after staying safe and idle >= 16s with a real player online. */
    public boolean onSafeIdleAutonomy(String speakerFallback, long idleTicks) {
        String taskState = owner.currentTaskSummary();
        String instruction = MindPromptBuilder.buildSafeIdleAutonomyInstruction(idleTicks, taskState);
        return queueAutonomousDeepTurn("idle_autonomy", "safe_idle:" + idleTicks, instruction, 5_000L);
    }

    private boolean queueAutonomousDeepTurn(String triggerTag, String reasonLabel,
                                            String instruction, long minIntervalMs) {
        if (hasPendingDirectives() && drainNextWorkerDirectiveIfReady()) {
            return true;
        }
        MindModelFactory.Client activeWorker = workerClient;
        if (!ready || activeWorker == null || pausedByStop || isTurnActive()) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastAutoCorrectionMillis < minIntervalMs) {
            return false;
        }
        if (autoCorrectionTurnsSinceChat.get() >= 48) {
            if (autoCorrectionTurnsSinceChat.compareAndSet(48, 49)) {
                AMCP.LOG.warn("[AMCP] mind[{}] paused autonomous turns after 48 turns since last player chat",
                        owner.name());
            }
            return false;
        }
        MindLane.TurnSlot slot = workerLane.reserveTurnIfIdle();
        if (slot == null) {
            return false;
        }
        autoCorrectionTurnsSinceChat.incrementAndGet();
        lastAutoCorrectionMillis = now;
        try {
            enqueueLaneTurn(workerLane, slot, lastChatSpeaker, false,
                    finishTurn -> dispatchTurn(
                            workerLane, workerMemory, TurnSpeechGate.Mode.WORKER,
                            TierRouter.Tier.DEEP, activeWorker, triggerTag,
                            lastChatSpeaker, reasonLabel, instruction, null,
                            slot.canceled(), finishTurn));
            AMCP.LOG.info("[AMCP] mind {} queued[{}]: {}", triggerTag, owner.name(), reasonLabel);
            return true;
        } catch (RuntimeException error) {
            AMCP.LOG.warn("[AMCP] mind {} queue failed[{}]: {}", triggerTag, owner.name(), error.toString());
            return false;
        }
    }

    private boolean runChatTurn(String speaker, String text, boolean fromBot, TierRouter.Tier tier,
                                MindModelFactory.Client client, AtomicBoolean turnCanceled,
                                Runnable finishTurn) {
        if (chatLane.isCanceledOrSuperseded(turnCanceled)) {
            return false;
        }
        if (text != null && text.strip().length() >= 4) {
            var store = owner.memory();
            if (store != null) {
                String tag = (fromBot ? "bot:" : "chat:") + speaker;
                String prefix = fromBot ? "同伴 " + speaker + " 说：" : "玩家 " + speaker + " 说：";
                store.rememberEpisode(prefix + text.strip(), 3, tag);
            }
        }
        String instruction = fromBot
                ? "[同伴 " + speaker + " 在公屏提到你]：" + text
                        + "\n（注意：对方也是 AI 角色，如非必需简短配合不要接话，禁止来回刷屏）"
                : "[玩家 " + speaker + "]：" + text;
        return dispatchTurn(
                chatLane, chatMemory, TurnSpeechGate.Mode.CHAT,
                tier, client, fromBot ? "bot_chat" : "chat",
                speaker, text, instruction, text,
                turnCanceled, finishTurn);
    }

    private boolean runWorkerDispatchTurn(WorkerDirective directive,
                                          MindModelFactory.Client client,
                                          AtomicBoolean turnCanceled,
                                          Runnable finishTurn) {
        if (workerLane.isCanceledOrSuperseded(turnCanceled) || pausedByStop) {
            return false;
        }
        String dialogueSummary = snapshotDialogueForWorker();
        String instruction = MindPromptBuilder.buildWorkerDispatchInstruction(
                directive.speaker(), directive.goal(), directive.replaceCurrent(), dialogueSummary);
        return dispatchTurn(
                workerLane, workerMemory, TurnSpeechGate.Mode.WORKER,
                TierRouter.Tier.DEEP, client, "dispatch",
                directive.speaker(), directive.goal(), instruction, null,
                turnCanceled, finishTurn);
    }

    private boolean dispatchTurn(MindLane lane,
                                 CompactingChatMemory memory,
                                 TurnSpeechGate.Mode speechMode,
                                 TierRouter.Tier tier,
                                 MindModelFactory.Client client,
                                 String trigger,
                                 String speaker,
                                 String visionQuestion,
                                 String turnInstruction,
                                 String rawUserTextForDialogueLog,
                                 AtomicBoolean turnCanceled,
                                 Runnable finishTurn) {
        AtomicBoolean canceled = turnCanceled != null ? turnCanceled : new AtomicBoolean();
        if (lane.isCanceledOrSuperseded(canceled)
                || (("todo_auto".equals(trigger) || "idle_autonomy".equals(trigger)) && pausedByStop)) {
            return false;
        }
        memory.hydrateIfNeeded();
        memory.sanitizeBeforeNewTurn();
        long start = System.nanoTime();
        visionClient.beginTurn(visionQuestion);
        Snapshot snapshot = owner.snapshot();
        String events = SnapshotRenderer.renderEvents(owner.takeJournalTurn(lane.kind() == MindLane.Kind.CHAT));
        String publicChat = drainPublicChatContext();
        String scene = owner.sceneText();
        String dossier = owner.memoryBriefing();
        String radar = owner.highlightRadarSummary();
        String taskState = owner.currentTaskSummary();
        String prompt;
        if (speechMode == TurnSpeechGate.Mode.CHAT) {
            String workerOutcomes = snapshotWorkerOutcomes();
            String hiddenTodos = owner.hiddenTodoBriefing();
            String questBriefing = tier == TierRouter.Tier.DEEP ? owner.questBriefing() : "";
            prompt = MindPromptBuilder.buildChatTurnPrompt(
                    turnInstruction, publicChat, taskState, workerOutcomes,
                    hiddenTodos, questBriefing, radar, dossier, snapshot, events, scene);
        } else {
            String hiddenTodos = owner.hiddenTodoBriefing();
            String questBriefing = owner.questBriefing();
            String experienceHint = owner.experienceHint(questBriefing);
            String aiNotes = owner.aiNotesBriefing();
            prompt = MindPromptBuilder.buildTurnPrompt(
                    turnInstruction, publicChat, taskState, hiddenTodos, questBriefing,
                    experienceHint, aiNotes, radar, dossier, snapshot, events, scene);
        }
        int requestChars = prompt.length();
        AtomicBoolean overflowRetried = new AtomicBoolean(false);
        TurnSpeechGate speechGate = new TurnSpeechGate(speechMode);
        if (client.streaming()) {
            streamTurn(lane, memory, speechGate, tier, client, trigger, speaker,
                    rawUserTextForDialogueLog, prompt, requestChars, start,
                    canceled, overflowRetried, finishTurn);
            return true;
        }
        blockingTurn(lane, memory, speechGate, tier, client, trigger, speaker,
                rawUserTextForDialogueLog, prompt, requestChars, start, canceled, overflowRetried);
        return false;
    }

    private void streamTurn(MindLane lane,
                            CompactingChatMemory memory,
                            TurnSpeechGate speechGate,
                            TierRouter.Tier tier,
                            MindModelFactory.Client client,
                            String trigger,
                            String speaker,
                            String rawUserTextForDialogueLog,
                            String prompt,
                            int requestChars,
                            long start,
                            AtomicBoolean canceled,
                            AtomicBoolean overflowRetried,
                            Runnable finishTurn) {
        AtomicLong firstToken = new AtomicLong(-1);
        AtomicBoolean cancelLogged = new AtomicBoolean();
        AtomicBoolean toolCalled = new AtomicBoolean();
        AtomicReference<String> toolName = new AtomicReference<>("none");
        AtomicReference<String> lastToolFailure = new AtomicReference<>("");
        TurnContext activeTurnCtx = CURRENT_TURN.get();
        AtomicBoolean dispatchedAction = activeTurnCtx != null
                ? activeTurnCtx.dispatchedAction()
                : new AtomicBoolean(false);
        lane.bindStreamHandleIfActive(canceled, null, finishTurn, speechGate);
        if (lane.isCanceledOrSuperseded(canceled)) {
            lane.clearActiveStreamIfOwned(canceled);
            finishTurn.run();
            return;
        }
        try {
            TokenStream stream = client.companion().reactStream(prompt);
            stream.onPartialResponseWithContext((partial, ctx) -> {
                StreamingHandle handle = ctx == null ? null : ctx.streamingHandle();
                lane.bindStreamHandleIfActive(canceled, handle, finishTurn, speechGate);
                if (lane.isCanceledOrSuperseded(canceled)) {
                    if (cancelLogged.compareAndSet(false, true)) {
                        long reqMs = lane.cancelRequestedMillis();
                        AMCP.LOG.info("[AMCP] mind {} stream suppressed token[{}] after_stop_ms={}",
                                lane.kind(), owner.name(),
                                reqMs <= 0 ? -1 : System.currentTimeMillis() - reqMs);
                    }
                    return;
                }
                String token = partial == null ? "" : partial.text();
                if (token == null || token.isEmpty()) return;
                if (firstToken.get() < 0) firstToken.set(msSince(start));
                speechGate.acceptPartialToken(token);
            })
            .onPartialThinkingWithContext((thinking, ctx) -> {
                StreamingHandle handle = ctx == null ? null : ctx.streamingHandle();
                lane.bindStreamHandleIfActive(canceled, handle, finishTurn, speechGate);
            })
            .onPartialToolCallWithContext((partialTool, ctx) -> {
                StreamingHandle handle = ctx == null ? null : ctx.streamingHandle();
                lane.bindStreamHandleIfActive(canceled, handle, finishTurn, speechGate);
                speechGate.onRoundHasToolCalls();
            })
            .onIntermediateResponse(intermediate -> {
                speechGate.onRoundHasToolCalls();
                lane.clearActiveStreamHandleOnRoundBoundary(canceled);
            })
            .beforeToolExecution(before -> {
                if (lane.isCanceledOrSuperseded(canceled)) {
                    CURRENT_TURN.remove();
                    throw new RuntimeException("STOPPED_BY_USER");
                }
                speechGate.onRoundHasToolCalls();
                lane.clearActiveStreamHandleOnRoundBoundary(canceled);
                CURRENT_TURN.set(new TurnContext(lane.kind(), canceled, speaker, dispatchedAction));
            })
            .onToolExecuted(execution -> {
                try {
                    toolCalled.set(true);
                    lastTurnHadToolCall = true;
                    String executed = execution.request().name();
                    toolName.set(executed);
                    String toolRes = execution.result();
                    if (toolRes != null && (toolRes.startsWith("FAILED")
                            || toolRes.startsWith("PARTIAL")
                            || toolRes.startsWith("UNKNOWN"))) {
                        lastToolFailure.set(executed + " -> " + trimCompact(toolRes, 110));
                    }
                    AMCP.LOG.info("[AMCP] mind {} tool[{}] {}({})",
                            lane.kind(), owner.name(), executed, compactArgs(execution.request().arguments()));
                } finally {
                    CURRENT_TURN.remove();
                }
            })
            .onCompleteResponse(response -> {
                try {
                    CURRENT_TURN.remove();
                    lane.clearActiveStreamIfOwned(canceled);
                    if (lane.isCanceledOrSuperseded(canceled)) {
                        long reqMs = lane.cancelRequestedMillis();
                        AMCP.LOG.info("[AMCP] mind {} stream canceled[{}] completion_after_stop_ms={}",
                                lane.kind(), owner.name(),
                                reqMs <= 0 ? -1 : System.currentTimeMillis() - reqMs);
                        long completion = msSince(start);
                        logTurn(lane.kind(), tier, client, trigger, requestChars, firstToken.get(), completion,
                                response.finishReason() == null ? "?" : response.finishReason().name(),
                                toolName.get(), speechGate.fullSpokenText().length(), "canceled");
                        updateExpectation(speechGate.mode(), completion);
                        return;
                    }
                    if (response.tokenUsage() != null && response.tokenUsage().inputTokenCount() != null) {
                        memory.recordProviderInputTokens(response.tokenUsage().inputTokenCount());
                    }
                    long completion = msSince(start);
                    String visible = response.aiMessage() == null ? "" : response.aiMessage().text();
                    List<String> finalChunks = speechGate.commitFinal(visible);
                    for (String chunk : finalChunks) {
                        owner.queueSpeech(chunk);
                    }
                    if (!speechGate.hasSpoken()) {
                        if (speechGate.mode() == TurnSpeechGate.Mode.CHAT) {
                            boolean hitLength = response.finishReason() == dev.langchain4j.model.output.FinishReason.LENGTH;
                            if (hitLength) {
                                AMCP.LOG.warn("[AMCP] mind CHAT hit finish=LENGTH without spoken text[{}] tool={} dispatched={}",
                                        owner.name(), toolName.get(), dispatchedAction.get());
                            }
                            if (dispatchedAction.get()) {
                                queueChunks(speechGate.commitFallback(localized(speaker,
                                        "好，我这就安排去办，弄好了跟你说。",
                                        "Got it, I'm on it—I'll let you know once it's done.")));
                            } else if (!toolCalled.get()) {
                                fallbackBlocking(lane, memory, speechGate, tier, client, trigger, speaker,
                                        rawUserTextForDialogueLog, prompt, requestChars, start,
                                        "empty-stream", canceled, overflowRetried);
                            } else if ("chat".equals(trigger)) {
                                String fallback = !speechGate.lastIntermediateText().isBlank()
                                        ? speechGate.lastIntermediateText()
                                        : (hitLength
                                            ? localized(speaker,
                                                "刚才查配方占用篇幅太长被截断了，请直接叫我后台派单去办，或一次问一两个配方。",
                                                "That recipe lookup was too long and got truncated—please ask for one or two recipes at a time.")
                                            : localized(speaker,
                                                "我刚查完当前状态，你想让我怎么做？",
                                                "I just checked the current status—what would you like me to do next?"));
                                queueChunks(speechGate.commitFallback(fallback));
                            }
                        }
                    }
                    recordCrossLaneOutcome(speechGate, trigger, speaker,
                            rawUserTextForDialogueLog, toolName.get(), lastToolFailure.get());
                    String modeLabel = toolCalled.get() && speechGate.fullSpokenText().isEmpty()
                            ? "tool-only" : "stream";
                    logTurn(lane.kind(), tier, client, trigger, requestChars, firstToken.get(), completion,
                            response.finishReason() == null ? "?" : response.finishReason().name(),
                            toolName.get(), speechGate.fullSpokenText().length(), modeLabel);
                    updateExpectation(speechGate.mode(), completion);
                } finally {
                    finishTurn.run();
                    if (lane.kind() == MindLane.Kind.WORKER && !pausedByStop && ready) {
                        drainNextWorkerDirectiveIfReady();
                    }
                }
            })
            .onError(error -> {
                try {
                    CURRENT_TURN.remove();
                    lane.clearActiveStreamIfOwned(canceled);
                    if (lane.isCanceledOrSuperseded(canceled) || isStoppedByUserError(error)) {
                        if (lane.isCurrentToken(canceled)) {
                            memory.sanitizeBeforeNewTurn();
                        }
                        long reqMs = lane.cancelRequestedMillis();
                        AMCP.LOG.info("[AMCP] mind {} stream canceled[{}] with error after_ms={}: {}",
                                lane.kind(), owner.name(),
                                reqMs <= 0 ? -1 : System.currentTimeMillis() - reqMs,
                                error.toString());
                        return;
                    }
                    if (isToolRoundLimitError(error)) {
                        handleToolRoundLimit(speechGate, trigger, toolName.get(), dispatchedAction.get(), error);
                        return;
                    }
                    if (!toolCalled.get() && overflowRetried.compareAndSet(false, true)
                            && isContextLengthOverflowError(error)) {
                        recoverFromContextOverflow(lane, memory, speechGate, tier, client, trigger, speaker,
                                rawUserTextForDialogueLog, prompt, requestChars, start, canceled, overflowRetried);
                        return;
                    }
                    handleStreamFailure(lane, memory, speechGate, tier, client, trigger, speaker,
                            rawUserTextForDialogueLog, prompt, requestChars, start, canceled,
                            overflowRetried, firstToken.get(), toolCalled.get(), toolName.get(),
                            dispatchedAction.get(), error);
                } finally {
                    finishTurn.run();
                    if (lane.kind() == MindLane.Kind.WORKER && !pausedByStop && ready) {
                        drainNextWorkerDirectiveIfReady();
                    }
                }
            })
            .start();
        } catch (RuntimeException error) {
            try {
                CURRENT_TURN.remove();
                lane.clearActiveStreamIfOwned(canceled);
                if (lane.isCanceledOrSuperseded(canceled) || isStoppedByUserError(error)) {
                    if (lane.isCurrentToken(canceled)) {
                        memory.sanitizeBeforeNewTurn();
                    }
                    AMCP.LOG.info("[AMCP] mind {} stream aborted[{}]: {}",
                            lane.kind(), owner.name(), error.toString());
                } else if (overflowRetried.compareAndSet(false, true) && isContextLengthOverflowError(error)) {
                    recoverFromContextOverflow(lane, memory, speechGate, tier, client, trigger, speaker,
                            rawUserTextForDialogueLog, prompt, requestChars, start, canceled, overflowRetried);
                } else if (isModelUnavailableError(error)) {
                    memory.sanitizeBeforeNewTurn();
                    AMCP.LOG.warn("[AMCP] mind {} stream start unavailable[{}]: {}",
                            lane.kind(), owner.name(), error.toString());
                    if (speechGate.mode() == TurnSpeechGate.Mode.CHAT && "chat".equals(trigger)) {
                        queueChunks(speechGate.commitFallback(
                                localized(speaker, "我的脑子丢掉啦~", "My brain went missing~")));
                    }
                } else {
                    fallbackBlocking(lane, memory, speechGate, tier, client, trigger, speaker,
                            rawUserTextForDialogueLog, prompt, requestChars, start,
                            "stream-start:" + error.getClass().getSimpleName(), canceled, overflowRetried);
                }
            } finally {
                finishTurn.run();
                if (lane.kind() == MindLane.Kind.WORKER && !pausedByStop && ready) {
                    drainNextWorkerDirectiveIfReady();
                }
            }
        }
    }

    private void handleToolRoundLimit(TurnSpeechGate speechGate, String trigger, String lastTool,
                                      boolean dispatchedAction, Throwable error) {
        if (speechGate.mode() == TurnSpeechGate.Mode.CHAT) {
            if ("chat".equals(trigger) && !speechGate.hasSpoken()) {
                String fallback = !speechGate.lastIntermediateText().isBlank()
                        ? speechGate.lastIntermediateText()
                        : (dispatchedAction
                            ? localized(null, "收到，我这就去处理，好了跟你说。", "Got it, I'll handle that and let you know.")
                            : localized(null, "我先查到这些信息，需要我现在直接去处理吗？", "Here's what I found so far—want me to go ahead and handle it?"));
                queueChunks(speechGate.commitFallback(fallback));
            }
            return;
        }
        lastTurnHadToolCall = true;
        AMCP.LOG.warn("[AMCP] mind WORKER stream reached tool round limit[{}] after tool {}; scheduling continuation",
                owner.name(), lastTool);
        owner.journal().append(owner.tick(),
                EventKind.MIND_ERROR,
                "tool round limit after tool: " + lastTool,
                Map.of("error", error.toString(), "tool", lastTool));
        owner.requestAutonomousContinuation("tool_round_limit:last_tool=" + lastTool);
    }

    private void handleStreamFailure(MindLane lane,
                                     CompactingChatMemory memory,
                                     TurnSpeechGate speechGate,
                                     TierRouter.Tier tier,
                                     MindModelFactory.Client client,
                                     String trigger,
                                     String speaker,
                                     String rawUserTextForDialogueLog,
                                     String prompt,
                                     int requestChars,
                                     long start,
                                     AtomicBoolean canceled,
                                     AtomicBoolean overflowRetried,
                                     long firstTokenMs,
                                     boolean toolCalled,
                                     String lastTool,
                                     boolean dispatchedAction,
                                     Throwable error) {
        if (shouldSkipBlockingFallback(toolCalled)) {
            lastTurnHadToolCall = true;
            AMCP.LOG.warn("[AMCP] mind {} stream failed[{}] after tool {}: {}",
                    lane.kind(), owner.name(), lastTool, error.toString());
            owner.journal().append(owner.tick(),
                    EventKind.MIND_ERROR,
                    "stream failed after tool: " + error,
                    Map.of("error", error.toString(), "tool", lastTool));
            if (speechGate.mode() == TurnSpeechGate.Mode.CHAT) {
                if ("chat".equals(trigger) && !speechGate.hasSpoken()) {
                    if (isModelUnavailableError(error)) {
                        queueChunks(speechGate.commitFallback(
                                localized(speaker, "我的脑子丢掉啦~", "My brain went missing~")));
                    } else if (dispatchedAction) {
                        queueChunks(speechGate.commitFallback(localized(speaker,
                                "好，我已经派去后台处理了，弄好跟你说。",
                                "Okay, I've queued that in the background—I'll update you when it's done.")));
                    } else {
                        queueChunks(speechGate.commitFallback(localized(speaker,
                                "我刚才查到一半超时或出错了，你再问我一次？",
                                "That timed out halfway through—could you ask me again?")));
                    }
                }
            } else if (!isModelUnavailableError(error)) {
                owner.requestAutonomousContinuation("stream_error_after_tool:" + lastTool);
            }
            return;
        }
        if (isModelUnavailableError(error)) {
            memory.sanitizeBeforeNewTurn();
            AMCP.LOG.warn("[AMCP] mind {} unavailable[{}]: {}", lane.kind(), owner.name(), error.toString());
            owner.journal().append(owner.tick(),
                    EventKind.MIND_ERROR,
                    "model unavailable: " + error, Map.of("error", error.toString()));
            if (speechGate.mode() == TurnSpeechGate.Mode.CHAT && "chat".equals(trigger) && !speechGate.hasSpoken()) {
                queueChunks(speechGate.commitFallback(
                        localized(speaker, "我的脑子丢掉啦~", "My brain went missing~")));
            }
            return;
        }
        if (firstTokenMs < 0) {
            fallbackBlocking(lane, memory, speechGate, tier, client, trigger, speaker,
                    rawUserTextForDialogueLog, prompt, requestChars, start,
                    "stream-error:" + error.getClass().getSimpleName(), canceled, overflowRetried);
            return;
        }
        memory.sanitizeBeforeNewTurn();
        AMCP.LOG.warn("[AMCP] mind {} stream failed[{}] after first token: {}",
                lane.kind(), owner.name(), error.toString());
        owner.journal().append(owner.tick(),
                EventKind.MIND_ERROR,
                "stream failed: " + error, Map.of("error", error.toString()));
        if (speechGate.mode() == TurnSpeechGate.Mode.CHAT && "chat".equals(trigger) && !speechGate.hasSpoken()) {
            queueChunks(speechGate.commitFallback(localized(speaker,
                    "我刚才没想清楚，你再说一遍？",
                    "I didn't quite catch that—could you say it again?")));
        }
    }

    private void recoverFromContextOverflow(MindLane lane,
                                            CompactingChatMemory memory,
                                            TurnSpeechGate speechGate,
                                            TierRouter.Tier tier,
                                            MindModelFactory.Client client,
                                            String trigger,
                                            String speaker,
                                            String rawUserTextForDialogueLog,
                                            String prompt,
                                            int requestChars,
                                            long start,
                                            AtomicBoolean canceled,
                                            AtomicBoolean overflowRetried) {
        AMCP.LOG.warn("[AMCP] upstream {} context overflow detected[{}]; forcing emergency compaction and retry",
                lane.kind(), owner.name());
        memory.forceCompactForOverflow();
        memory.dropTrailingUserMessageIfUnanswered();
        memory.sanitizeBeforeNewTurn();
        blockingTurn(lane, memory, speechGate, tier, client, trigger, speaker,
                rawUserTextForDialogueLog, prompt, requestChars, start, canceled, overflowRetried);
    }

    private void fallbackBlocking(MindLane lane,
                                  CompactingChatMemory memory,
                                  TurnSpeechGate speechGate,
                                  TierRouter.Tier tier,
                                  MindModelFactory.Client client,
                                  String trigger,
                                  String speaker,
                                  String rawUserTextForDialogueLog,
                                  String prompt,
                                  int requestChars,
                                  long start,
                                  String why,
                                  AtomicBoolean canceled,
                                  AtomicBoolean overflowRetried) {
        if (lane.isCanceledOrSuperseded(canceled)) {
            if (lane.isCurrentToken(canceled)) {
                memory.sanitizeBeforeNewTurn();
            }
            return;
        }
        if (why != null && why.contains("Timeout")) {
            memory.sanitizeBeforeNewTurn();
            AMCP.LOG.warn("[AMCP] mind {} stream timed out[{}] ({}); skipping duplicate blocking retry",
                    lane.kind(), owner.name(), why);
            owner.journal().append(owner.tick(),
                    EventKind.MIND_ERROR,
                    "turn timed out: " + why, Map.of("error", why));
            if (speechGate.mode() == TurnSpeechGate.Mode.CHAT && "chat".equals(trigger)) {
                queueChunks(speechGate.commitFallback(
                        localized(speaker, "我的脑子丢掉啦~", "My brain went missing~")));
            }
            return;
        }
        AMCP.LOG.warn("[AMCP] mind {} stream fallback[{}]: {}", lane.kind(), owner.name(), why);
        memory.dropTrailingUserMessageIfUnanswered();
        memory.sanitizeBeforeNewTurn();
        blockingTurn(lane, memory, speechGate, tier, client, trigger, speaker,
                rawUserTextForDialogueLog, prompt, requestChars, start, canceled, overflowRetried);
    }

    private void blockingTurn(MindLane lane,
                              CompactingChatMemory memory,
                              TurnSpeechGate speechGate,
                              TierRouter.Tier tier,
                              MindModelFactory.Client client,
                              String trigger,
                              String speaker,
                              String rawUserTextForDialogueLog,
                              String prompt,
                              int requestChars,
                              long start,
                              AtomicBoolean canceled,
                              AtomicBoolean overflowRetried) {
        try {
            String reply = client.companion().react(prompt);
            long completion = msSince(start);
            if (!lane.isCanceledOrSuperseded(canceled) && reply != null && !reply.isBlank()) {
                queueChunks(speechGate.commitFinal(reply));
                recordCrossLaneOutcome(speechGate, trigger, speaker, rawUserTextForDialogueLog, "none", "");
            } else if (reply == null || reply.isBlank()) {
                AMCP.LOG.warn("[AMCP] mind {} turn[{}] returned an empty reply", lane.kind(), owner.name());
            }
            logTurn(lane.kind(), tier, client, trigger, requestChars, completion, completion, "?", "none",
                    reply == null ? 0 : reply.length(), "block");
            updateExpectation(speechGate.mode(), completion);
        } catch (Exception error) {
            if (lane.isCurrentToken(canceled)) {
                memory.sanitizeBeforeNewTurn();
            }
            if (lane.isCanceledOrSuperseded(canceled) || isStoppedByUserError(error)) {
                AMCP.LOG.info("[AMCP] mind {} blocking turn canceled[{}]: {}",
                        lane.kind(), owner.name(), error.toString());
                return;
            }
            if (overflowRetried != null && overflowRetried.compareAndSet(false, true)
                    && isContextLengthOverflowError(error)) {
                recoverFromContextOverflow(lane, memory, speechGate, tier, client, trigger, speaker,
                        rawUserTextForDialogueLog, prompt, requestChars, start, canceled, overflowRetried);
                return;
            }
            AMCP.LOG.error("[AMCP] mind {} turn failed[{}]: {}", lane.kind(), owner.name(), error.toString());
            owner.journal().append(owner.tick(),
                    EventKind.MIND_ERROR,
                    "turn failed: " + error, Map.of("error", error.toString()));
            if (speechGate.mode() == TurnSpeechGate.Mode.CHAT && "chat".equals(trigger)) {
                queueChunks(speechGate.commitFallback(isModelUnavailableError(error)
                        ? localized(speaker, "我的脑子丢掉啦~", "My brain went missing~")
                        : localized(speaker, "我刚才没想清楚，你再说一遍？", "I didn't quite catch that—could you say it again?")));
            }
        }
    }

    private boolean prefersChinese(String speaker) {
        return owner == null || owner.prefersChineseFor(speaker);
    }

    private String localized(String speaker, String zh, String en) {
        return AmcpLocale.text(prefersChinese(speaker), zh, en);
    }

    private void queueChunks(List<String> chunks) {
        if (chunks == null || chunks.isEmpty()) return;
        for (String chunk : chunks) {
            owner.queueSpeech(chunk);
        }
    }

    private void recordCrossLaneOutcome(TurnSpeechGate speechGate,
                                        String trigger,
                                        String speaker,
                                        String rawUserTextForDialogueLog,
                                        String lastTool,
                                        String lastFailure) {
        String spoken = speechGate.fullSpokenText().replace('\n', ' ').strip();
        if (speechGate.mode() == TurnSpeechGate.Mode.CHAT) {
            if ("chat".equals(trigger) && rawUserTextForDialogueLog != null && !rawUserTextForDialogueLog.isBlank()) {
                String cleanUser = trimCompact(rawUserTextForDialogueLog, 120);
                String cleanBot = spoken.isBlank() ? "（无正文）" : trimCompact(spoken, 160);
                String who = speakerIsBlank(speaker) ? "玩家" : speaker.strip();
                String entry = "玩家 " + who + "：" + cleanUser + " | 我回：" + cleanBot;
                synchronized (sharedContextLock) {
                    recentDialogueForWorker.addLast(entry);
                    while (recentDialogueForWorker.size() > MAX_DIALOGUE_NOTES) {
                        recentDialogueForWorker.removeFirst();
                    }
                }
            }
            return;
        }
        String failSuffix = (lastFailure == null || lastFailure.isBlank()) ? "" : " | 最近异常=" + lastFailure;
        String summary = "[" + trigger + "] last_tool=" + lastTool
                + (spoken.isBlank() ? " (completed quietly)" : " | 汇报=" + trimCompact(spoken, 160))
                + failSuffix;
        synchronized (sharedContextLock) {
            recentWorkerOutcomes.addLast(summary);
            while (recentWorkerOutcomes.size() > MAX_WORKER_OUTCOMES) {
                recentWorkerOutcomes.removeFirst();
            }
        }
    }

    private String drainPublicChatContext() {
        synchronized (sharedContextLock) {
            if (recentPublicChat.isEmpty()) return "";
            String out = String.join("\n", recentPublicChat);
            recentPublicChat.clear();
            return out;
        }
    }

    private String snapshotWorkerOutcomes() {
        synchronized (sharedContextLock) {
            if (recentWorkerOutcomes.isEmpty()) return "";
            return String.join("\n", recentWorkerOutcomes);
        }
    }

    private String snapshotDialogueForWorker() {
        synchronized (sharedContextLock) {
            if (recentDialogueForWorker.isEmpty()) return "";
            return String.join("\n", recentDialogueForWorker);
        }
    }

    private boolean hasPendingDirectives() {
        synchronized (sharedContextLock) {
            return !pendingDirectives.isEmpty();
        }
    }

    private void clearPendingDirectives() {
        synchronized (sharedContextLock) {
            pendingDirectives.clear();
        }
    }

    private void logTurn(MindLane.Kind laneKind, TierRouter.Tier tier, MindModelFactory.Client client,
                         String trigger, int requestChars, long firstTokenMs, long completionMs,
                         String finish, String tool, int replyChars, String mode) {
        boolean usedImage = visionClient.usedImageInTurn();
        AMCP.LOG.info("[AMCP] mind turn[{}] lane={} tier={} backend={} trigger={} request_chars={}"
                        + " first_token_ms={} completion_ms={} latency_ms={} finish={}"
                        + " tool={} image={} reply_chars={} mode={}",
                owner.name(), laneKind, tier, client.label(), trigger, requestChars,
                firstTokenMs, completionMs, completionMs, finish, tool, usedImage, replyChars, mode);
    }

    private void updateExpectation(TurnSpeechGate.Mode mode, long completionMs) {
        if (mode == TurnSpeechGate.Mode.CHAT) {
            expectedChatMs = Math.max(200, (expectedChatMs * 7 + completionMs * 3) / 10);
        } else {
            expectedWorkerMs = Math.max(500, (expectedWorkerMs * 7 + completionMs * 3) / 10);
        }
    }

    private static long msSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static String trimCompact(String text, int maxChars) {
        if (text == null) return "";
        String oneLine = text.replace('\n', ' ').replace('\r', ' ').strip();
        return oneLine.length() <= maxChars ? oneLine : oneLine.substring(0, maxChars) + "...";
    }

    private static boolean speakerIsBlank(String speaker) {
        return speaker == null || speaker.isBlank();
    }

    /**
     * Never replay the whole prompt through the blocking client once tools already ran:
     * re-invoking {@code react(prompt)} from scratch repeats mutating tool loops silently.
     */
    static boolean shouldSkipBlockingFallback(boolean toolCalled) {
        return toolCalled;
    }

    /** True when LangChain4j stopped a stream because it hit maxSequentialToolsInvocations. */
    static boolean isToolRoundLimitError(Throwable error) {
        Throwable cur = error;
        for (int depth = 0; cur != null && depth < 8; depth++, cur = cur.getCause()) {
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("tool calling round trips")
                        || lower.contains("maxtoolcallingroundtrips")
                        || lower.contains("sequential tools")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String compactArgs(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String oneLine = raw.replace('\n', ' ').replace('\r', ' ').strip();
        return oneLine.length() <= 120 ? oneLine : oneLine.substring(0, 120) + "...";
    }

    /** True while either lane is actively streaming tokens. */
    public boolean isStreaming() {
        return chatLane.isStreaming() || workerLane.isStreaming();
    }

    /** True while any chat or worker turn is running or executing tools. */
    public boolean isTurnActive() {
        return chatLane.isActive() || workerLane.isActive();
    }

    public boolean isChatTurnActive() {
        return chatLane.isActive();
    }

    public boolean isWorkerTurnActive() {
        return workerLane.isActive();
    }

    /** Queue milestone speech from {@code say} tool via active TurnSpeechGate while avoiding duplicates. */
    public boolean trySpeakFromTool(String text) {
        if (isTurnCanceledOrStopped()) {
            throw new RuntimeException("STOPPED_BY_USER");
        }
        if (text == null || text.isBlank()) return false;
        TurnSpeechGate gate = workerLane.activeSpeechGate();
        if (gate != null) {
            boolean emitted = gate.tryEmitToolSay(text, owner::queueSpeech);
            if (!emitted) {
                AMCP.LOG.info("[AMCP] mind suppressed duplicate/capped say[{}]: {}",
                        owner.name(), text.strip());
            }
            return emitted;
        }
        owner.queueSpeech(text);
        return true;
    }

    static boolean isNearDuplicateSpeech(String candidate, List<String> previousInTurn) {
        if (candidate == null || previousInTurn == null || previousInTurn.isEmpty()) return false;
        String normCand = normalizeSpeechForDedup(candidate);
        if (normCand.isEmpty()) return true;
        for (String prev : previousInTurn) {
            String normPrev = normalizeSpeechForDedup(prev);
            if (normPrev.isEmpty()) continue;
            if (normCand.equals(normPrev)) return true;
            int minLen = Math.min(normCand.length(), normPrev.length());
            if (minLen >= 8 && (normPrev.contains(normCand) || normCand.contains(normPrev))) {
                return true;
            }
            if (minLen >= 6 && bigramOverlap(normCand, normPrev) >= 0.35) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeSpeechForDedup(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    private static double bigramOverlap(String a, String b) {
        if (a.length() < 2 || b.length() < 2) return 0.0;
        Set<Integer> bigramsA = new HashSet<>(a.length());
        for (int i = 0; i < a.length() - 1; i++) {
            bigramsA.add((a.charAt(i) << 16) | a.charAt(i + 1));
        }
        Set<Integer> bigramsB = new HashSet<>(b.length());
        for (int i = 0; i < b.length() - 1; i++) {
            bigramsB.add((b.charAt(i) << 16) | b.charAt(i + 1));
        }
        int minSize = Math.min(bigramsA.size(), bigramsB.size());
        if (minSize == 0) return 0.0;
        int shared = 0;
        for (Integer gram : bigramsA) {
            if (bigramsB.contains(gram)) shared++;
        }
        return (double) shared / minSize;
    }

    static boolean isContextLengthOverflowError(Throwable error) {
        Throwable cur = error;
        for (int depth = 0; cur != null && depth < 8; depth++, cur = cur.getCause()) {
            String msg = cur.getMessage();
            if (msg == null) continue;
            String lower = msg.toLowerCase(Locale.ROOT);
            if (lower.contains("context_length_exceeded")
                    || lower.contains("maximum context length")
                    || lower.contains("too many tokens")
                    || lower.contains("prompt is too long")
                    || lower.contains("exceeds the limit")
                    || lower.contains("context window")
                    || lower.contains("input length")) {
                return true;
            }
        }
        return false;
    }

    static boolean isModelUnavailableError(Throwable error) {
        Throwable cur = error;
        for (int depth = 0; cur != null && depth < 8; depth++, cur = cur.getCause()) {
            if (cur instanceof ConnectException
                    || cur instanceof UnknownHostException
                    || cur instanceof NoRouteToHostException
                    || cur instanceof SocketTimeoutException
                    || cur instanceof SocketException
                    || cur instanceof HttpTimeoutException
                    || cur instanceof TimeoutException
                    || cur instanceof IOException) {
                return true;
            }
            if (cur.getClass().getName().endsWith("InternalServerException")) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("no choices returned")
                        || lower.contains("connection refused")
                        || lower.contains("connection reset")
                        || lower.contains("failed to connect")
                        || lower.contains("timed out")
                        || lower.contains("timeout")
                        || lower.contains("unreachable")
                        || lower.contains("502")
                        || lower.contains("503")
                        || lower.contains("504")
                        || lower.contains("500")
                        || lower.contains("520")
                        || lower.contains("521")
                        || lower.contains("522")
                        || lower.contains("523")
                        || lower.contains("524")
                        || lower.contains("401")
                        || lower.contains("403")
                        || lower.contains("429")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Soft preemption: cancels active chat and worker streams without setting explicitStopRequested. */
    public void cancelStream() {
        boolean chatCanceled = chatLane.cancelActive();
        boolean workerCanceled = workerLane.cancelActive();
        if (chatCanceled || workerCanceled) {
            AMCP.LOG.info("[AMCP] mind stream cancel requested[{}] (chat={}, worker={})",
                    owner.name(), chatCanceled, workerCanceled);
        }
    }

    /** Hard stop (STOP/WAIT/DANGER): sets explicitStopRequested and cancels both lanes + queued directives. */
    public void cancelStreamHard() {
        explicitStopRequested = true;
        clearPendingDirectives();
        cancelStream();
    }

    /** Test hook replacing active worker cancellation token cleanly. */
    public void bindActiveCancellationToken(AtomicBoolean token) {
        workerLane.bindTestToken(token);
    }

    public void stop() {
        ready = false;
        started = false;
        workerClient = null;
        chatClient = null;
        visionClient.clear();
        clearPendingDirectives();
        synchronized (sharedContextLock) {
            recentPublicChat.clear();
            recentWorkerOutcomes.clear();
            recentDialogueForWorker.clear();
        }
        chatLane.stopAll();
        workerLane.stopAll();
    }

    /** Stop the mind for good and shut down its executor lane (runtime disposal). */
    public void close() {
        stop();
        chatMemory.clear();
        workerMemory.clear();
        executor.close();
    }

    /** Re-read config and persona and rebuild both lane models (used by the config UI). */
    public void reload() {
        ready = false;
        workerClient = null;
        chatClient = null;
        visionClient.clear();
        started = false;
        attempt();
    }

    /** The file the live config came from (per-character if present, else shared). */
    public Path configSource() {
        return configPath != null && Files.isRegularFile(configPath) ? configPath : defaultConfigPath;
    }

    /** Persona text shown in the config UI: the per-character file, else empty. */
    public String personaText() {
        try {
            if (personaPath != null && Files.isRegularFile(personaPath)) {
                return Files.readString(personaPath, java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] could not read persona {}: {}", personaPath, error.toString());
        }
        return "";
    }

    /** Per-character persona.md if present, else the bundled resource, always prefixed with exact character identity. */
    private String loadPersona() {
        return MindPromptBuilder.loadPersona(owner == null ? "" : owner.name(), personaPath);
    }

    public boolean isReady() {
        return ready;
    }

    /** One line for /amcp debug: distinguishes "disabled" from "ready". */
    public String status() {
        String base = (ready ? "ready" : "not-ready") + " backend=" + backend;
        if (ready) {
            base += " chat=" + (chatClient == null ? "none" : chatClient.label())
                    + " vision=" + visionClient.modelName()
                    + " stream=" + (workerClient != null && workerClient.streaming())
                    + " lanes=dual"
                    + " expected_ms=" + expectedWorkerMs + "/" + expectedChatMs
                    + " ctx_tokens=" + chatMemory.estimatedTokens()
                    + "/" + chatMemory.maxContextTokens()
                    + "(compactions=" + chatMemory.compactionCount() + ")";
            return base;
        }
        String why = failure.isBlank() ? "unknown" : failure;
        if (why.length() > 120) why = why.substring(0, 120) + "...";
        return base + " failure=" + why;
    }
}
