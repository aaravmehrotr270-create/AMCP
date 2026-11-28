package io.github.amcp;

import io.github.amcp.build.BuildActuator;
import io.github.amcp.build.BuildCoordinator;
import io.github.amcp.build.BuildSession;
import io.github.amcp.build.BuildStatusReport;
import io.github.amcp.embodiment.Embodiment;
import io.github.amcp.embodiment.SpeechQueue;
import io.github.amcp.exec.CraftActuator;
import io.github.amcp.exec.IdleActuator;
import io.github.amcp.exec.InteractActuator;
import io.github.amcp.exec.LookActuator;
import io.github.amcp.exec.MineActuator;
import io.github.amcp.exec.MoveActuator;
import io.github.amcp.exec.SafetyActuator;
import io.github.amcp.memory.BuildPlanMemory;
import io.github.amcp.memory.MemoryFacade;
import io.github.amcp.memory.MemoryService;
import io.github.amcp.memory.MemoryStore;
import io.github.amcp.mind.MindRuntime;
import io.github.amcp.snapshot.EventJournal;
import io.github.amcp.snapshot.JournalEvent;
import io.github.amcp.snapshot.Snapshot;
import io.github.amcp.snapshot.SnapshotPublisher;
import io.github.amcp.vision.VisionService;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One AI character's slim runtime coordinator: owns core body actuators, arbiter,
 * perception, speech, embodiment, and wires specialized coordinators/services.
 */
public final class CharacterRuntime implements CharacterContext {

    private static final String DEFAULT_SHORT_NAME = "小鲸";
    private static final boolean DEBUG = Boolean.getBoolean("amcp.debug");

    private final ServerPlayer bot;
    private final PuppetDriver driver;
    private final String characterName;
    private final String shortName;
    private com.player2.playerengine.PlayerEngineController controller;
    private final EventJournal journal = new EventJournal(EventJournal.DEFAULT_CAPACITY);
    private final PerceptionEvents perception = new PerceptionEvents(journal, () -> this.serverTicks);
    private final IntentArbiter arbiter = new IntentArbiter(perception);
    private final BodyResourceLock resourceLock = new BodyResourceLock();
    private final MaterialHighlightEngine highlightEngine = new MaterialHighlightEngine();
    private final SafetyGovernor safety = new SafetyGovernor(this);
    private final Embodiment embodiment = new Embodiment(arbiter, this::driver, this::building, () -> this.serverTicks);
    private final SpeechQueue speech = new SpeechQueue(() -> this.serverTicks);
    private final VisionService vision = new VisionService(this);
    private final BuildActuator buildActuator;
    private final MineActuator mineActuator;
    private final CraftActuator craftActuator;
    private final MoveActuator moveActuator;
    private final InteractActuator interactActuator;
    private final ServerQueryBridge queryBridge = new ServerQueryBridge();
    private final MemoryFacade memoryFacade;
    private final WorldMemoryScanner worldScanner;
    private final ContainerService containers;
    private final WorldQueryService worldQuery;
    private final BuildCoordinator buildCoordinator;
    private final AutonomousCoordinator autonomous;
    private final BodyActionDispatcher dispatcher;

    private SnapshotPublisher publisher;
    private long serverTicks;
    private long nextAutoBackpackStowTick;
    private String hostBlockAction = "";
    private long hostBlockActionTick = Long.MIN_VALUE / 2;
    private String lastChatSpeakerName;
    private MemoryStore memoryStore;
    private volatile long chatJournalCursor;
    private volatile long workerJournalCursor;
    private final Path schematicLibrary;
    private final Path mindConfigPath;
    private final Path defaultMindConfigPath;
    private final Path personaPath;
    private final MindRuntime mind;
    private int tickDebug;

    CharacterRuntime(ServerPlayer fake) {
        this(fake, "XiaoJing", "小鲸", true);
    }

    CharacterRuntime(ServerPlayer fake, String characterName, String shortName) {
        this(fake, characterName, shortName, false);
    }

    CharacterRuntime(ServerPlayer fake, String characterName, String shortName, boolean primary) {
        this.bot = fake;
        this.serverTicks = AMCP.REGISTRY.tick();
        this.characterName = characterName == null || characterName.isBlank()
                ? fake.getName().getString() : characterName;
        this.shortName = shortName != null && !shortName.isBlank()
                ? shortName : primary ? DEFAULT_SHORT_NAME : this.characterName;
        this.driver = new PuppetDriver(fake, this);
        if (fake.getServer() != null && !(fake.getServer() instanceof GameTestServer)) {
            Path memoryRoot = fake.getServer().getWorldPath(LevelResource.ROOT).resolve("amcp").resolve("memory");
            MemoryService.openFor(this.characterName, memoryRoot, safeStorageKey(this.characterName));
            this.memoryStore = MemoryService.storeFor(this.characterName);
        }
        this.schematicLibrary = fake.getServer() == null ? null
                : fake.getServer().getServerDirectory().resolve("amcp").resolve("schematics");
        arbiter.reset();
        journal.clear();
        publisher = new SnapshotPublisher(this);
        publisher.bindPerception(perception);
        perception.reset(fake.getHealth(), fake.position());
        safety.bindPerception(perception);
        this.buildActuator = new BuildActuator(this);
        this.mineActuator = new MineActuator(this);
        this.craftActuator = new CraftActuator(this);
        this.moveActuator = new MoveActuator(this);
        this.interactActuator = new InteractActuator(this);
        arbiter.register(new SafetyActuator(this));
        arbiter.register(buildActuator);
        arbiter.register(craftActuator);
        arbiter.register(moveActuator);
        arbiter.register(mineActuator);
        arbiter.register(interactActuator);
        arbiter.register(new LookActuator(this));
        arbiter.register(new IdleActuator(this));

        this.memoryFacade = new MemoryFacade(this, this::resumablePlan);
        this.worldScanner = new WorldMemoryScanner(this);
        this.containers = new ContainerService(this, queryBridge, this::snapshot,
                () -> buildCoordinator().protectedBuildItemIds(), this::submit, this::awaitIntent,
                this::cancelIntentIfActive, () -> autonomous().clearResumable());
        this.worldQuery = new WorldQueryService(this, queryBridge,
                this::currentTaskSummary, this::goTo, this::awaitIntent, this::cancelIntentIfActive);
        this.buildCoordinator = new BuildCoordinator(this, buildActuator, queryBridge,
                this.schematicLibrary, this::ready, this::submit, this::resolveLastChatSpeaker,
                this::resumablePlan, plan -> autonomous().setResumablePlan(plan),
                () -> autonomous().clearResumable(), () -> autonomous().clearResumeNotices());
        this.autonomous = new AutonomousCoordinator(this, buildActuator, queryBridge,
                this::mind, () -> this.lastChatSpeakerName, this::buildStatus,
                this::hasNonBotPlayerOnline,
                this::submit, this::followPlayer, this::pickup);
        this.dispatcher = new BodyActionDispatcher(this, queryBridge, autonomous, this::mind, this::submit);
        arbiter.setListener(autonomous);

        embodiment.setStepAside(this::stepAside);
        embodiment.setHostActionSupplier(this::hostBlockAction);
        embodiment.setItemPlacer((pos, item) -> io.github.amcp.build.ScaffoldPlanner.placeBlockReal(bot, pos, item));
        embodiment.setBusySupplier(autonomous::isBodyOrMindBusy);
        AMCP.LOG.info("[AMCP] bot 已绑定: {} ({})", this.shortName, fake.getName().getString());
        attachController(fake);
        autonomous.checkInterruptedPlan();

        Path mindRoot = fake.getServer() == null ? null
                : fake.getServer().getServerDirectory().resolve("config").resolve("amcp");
        Path defaultMind = mindRoot == null ? null : mindRoot.resolve("mind.properties");
        String dirKey = safeStorageKey(this.characterName);
        this.defaultMindConfigPath = defaultMind;
        this.mindConfigPath = mindRoot == null ? null : primary ? defaultMind
                : mindRoot.resolve("characters").resolve(dirKey).resolve("mind.properties");
        this.personaPath = mindRoot == null ? null : primary ? mindRoot.resolve("persona.md")
                : mindRoot.resolve("characters").resolve(dirKey).resolve("persona.md");
        this.mind = new MindRuntime(this, this.mindConfigPath, defaultMind, this.personaPath);
        this.mind.start();
    }

    private BuildCoordinator buildCoordinator() { return buildCoordinator; }
    AutonomousCoordinator autonomous() { return autonomous; }

    public Path mindConfigPath() { return mindConfigPath; }
    public Path defaultMindConfigPath() { return defaultMindConfigPath; }
    public Path personaPath() { return personaPath; }
    public MindRuntime mind() { return mind; }
    @Override public String name() { return characterName; }
    public ServerPlayer bot() { return bot; }
    @Override public ServerPlayer body() { return bot; }
    @Override public long tick() { return serverTicks; }
    public long journalCursor() { return workerJournalCursor; }
    public long chatJournalCursor() { return chatJournalCursor; }
    @Override public PuppetDriver driver() { return driver; }
    @Override public com.player2.playerengine.PlayerEngineController controller() { return controller; }
    @Override public IntentArbiter arbiter() { return arbiter; }
    @Override public BodyResourceLock resourceLock() { return resourceLock; }
    @Override public MaterialHighlightEngine highlightEngine() { return highlightEngine; }
    @Override public SafetyGovernor safety() { return safety; }
    @Override public EventJournal journal() { return journal; }
    public PerceptionEvents perception() { return perception; }
    public Embodiment embodiment() { return embodiment; }
    public MineActuator mineActuator() { return mineActuator; }
    public BuildActuator buildActuator() { return buildActuator; }
    @Override public VisionService vision() { return vision; }
    public String sceneText() { return vision.text(); }
    public Snapshot snapshot() { SnapshotPublisher p = publisher; return p == null ? null : p.latest(); }
    public String status() { return arbiter == null ? "intent=uninitialized" : arbiter.status(); }
    @Override public boolean building() { return buildActuator.session() != null; }
    @Override public boolean isActivelyMiningBlock() { return mineActuator != null && mineActuator.isActivelyBreakingBlock(); }
    @Override public java.util.Set<String> protectedBuildItemIds() { return buildCoordinator.protectedBuildItemIds(); }
    public boolean hasActiveBodyWork() { return arbiter != null && arbiter.hasActiveWork(); }
    public BuildSession activeBuild() { return buildActuator.session(); }
    public BuildPlanMemory resumablePlan() { return autonomous.resumablePlan(); }
    public int pendingSpeechCount() { return speech.pendingCount(); }

    public void onHostSpoke(String speaker) { embodiment.onHostSpoke(speaker); }
    public void onMindThinking() { embodiment.onThinking(bot); }
    public void nodAgreement() { embodiment.nod(bot); }

    public List<JournalEvent> takeJournalTurn() {
        return takeJournalTurn(false);
    }

    public List<JournalEvent> takeJournalTurn(boolean chatLane) {
        long upto = journal.lastSeq();
        long cursor = chatLane ? chatJournalCursor : workerJournalCursor;
        List<JournalEvent> fresh = journal.since(cursor);
        if (chatLane) {
            chatJournalCursor = upto;
        } else {
            workerJournalCursor = upto;
        }
        return fresh;
    }

    @Override public void speak(String line, int delayTicks) { queueSpeech(line, delayTicks); }
    public void queueSpeech(String text) { queueSpeech(text, 0); }
    public void queueSpeech(String text, int delayTicks) {
        speech.enqueue(text, delayTicks);
        embodiment.onSpeechQueued();
    }

    @Override public void interruptSpeech() {
        speech.clear();
        SpeechQueue.notifyInterrupt(bot);
        MindRuntime m = mind;
        if (m != null) {
            if (safety.state() == SafetyGovernor.State.DANGER && m.isTurnActive()) {
                autonomous.noteSafetyInterruptedMind();
            }
            m.cancelStreamHard();
        }
    }

    @Override public void interruptSpeechGraceful() {
        MindRuntime m = mind;
        speech.interrupt(speech.hasPending());
        SpeechQueue.notifyInterrupt(bot);
        if (m != null) m.cancelStream();
    }

    /** Clears/trims pending chat speech when a new human chat line arrives without canceling Worker Lane. */
    public void interruptChatSpeechOnly() {
        speech.interrupt(speech.hasPending());
        SpeechQueue.notifyInterrupt(bot);
    }

    public void noteHostBlockAction(String action) {
        hostBlockAction = action == null ? "" : action;
        hostBlockActionTick = serverTicks;
    }

    @Override public String hostBlockAction() { return serverTicks - hostBlockActionTick <= 40 ? hostBlockAction : ""; }
    @Override public MemoryStore memory() {
        return memoryStore != null ? memoryStore : MemoryService.storeFor(this.characterName);
    }

    public boolean ready() {
        return bot != null && bot.isAlive() && !bot.isRemoved() && bot.getServer() != null
                && bot.getServer().getPlayerList().getPlayer(bot.getUUID()) == bot;
    }

    private void attachController(ServerPlayer fake) {
        try {
            var character = new com.player2.playerengine.player2api.Character(
                    "amcp", characterName, shortName, "", "", "", new String[0]);
            controller = new com.player2.playerengine.PlayerEngineController(
                    driver.baritone(), character, "amcp", fake);
            AMCP.LOG.info("[AMCP] PlayerEngineController 已就绪，TaskRunner 可用");
        } catch (Throwable t) {
            controller = null;
            AMCP.LOG.error("[AMCP] PlayerEngineController 创建失败（任务系统不可用）", t);
        }
    }

    public IntentResult submit(Intent intent) {
        if (!ready() || driver == null) return IntentResult.failed(intent, "NOT_READY");
        var server = bot == null ? null : bot.getServer();
        if (server != null && Thread.currentThread() != server.getRunningThread()) {
            return queryBridge.await(server, "submit:" + intent.kind(),
                    () -> submit(intent), 3_000L, IntentResult.failed(intent, "TIMEOUT"));
        }
        if (intent != null && intent.kind() != Intent.Kind.INTERACT && intent.kind() != Intent.Kind.LOOK) {
            closeOpenMenus();
        }
        return safety.accepts(intent) ? arbiter.submit(intent, driver)
                : IntentResult.failed(intent, safety.state().name());
    }

    public void cancelIntent(String reason) {
        autonomous.clearResumable();
        if (driver == null) return;
        var server = bot == null ? null : bot.getServer();
        if (server != null && Thread.currentThread() != server.getRunningThread()) {
            queryBridge.await(server, "cancel:" + reason, () -> {
                arbiter.cancel(UUID.randomUUID(), driver, reason);
                return Boolean.TRUE;
            }, 3_000L, Boolean.FALSE);
            return;
        }
        arbiter.cancel(UUID.randomUUID(), driver, reason);
    }

    public void cancelIntentIfSource(String source) {
        Intent cur = arbiter.active();
        if (cur != null && source.equals(cur.source()) && driver != null) {
            arbiter.cancel(cur.id(), driver, source + " done");
        }
    }

    public IntentResult lastIntentResult() { return arbiter == null ? null : arbiter.lastResult(); }
    public void wakeIntentWaiters() { synchronized (arbiter) { arbiter.notifyAll(); } }

    void tickPre() {
        PuppetDriver d = driver;
        if (d == null || !ready()) return;
        try {
            d.tickLocomotionPre();
        } catch (Throwable error) {
            warnTickStep("locomotionPre", error);
        }
    }

    void tick(long serverTicks) {
        this.serverTicks = serverTicks;
        PuppetDriver d = driver;
        if (d == null) {
            if (DEBUG) AMCP.LOG.info("[AMCP] runtime tick 但没有 driver（bind 没生效？）");
            return;
        }
        if (!ready()) { AMCP.LOG.warn("[AMCP] bot 已经没了，自动解绑"); return; }
        safety.tick(bot, arbiter, d);
        if (controller != null) {
            try { controller.serverTick(); } catch (Throwable error) { warnTickStep("controller", error); }
        } else {
            try { d.baritone().serverTick(); } catch (Throwable error) { warnTickStep("baritone", error); }
        }
        try { d.tickMining(); } catch (Throwable error) { warnTickStep("tickMining", error); }
        queryBridge.drainAll();
        arbiter.tick(serverTicks, d);
        if (bot.getServer() != null
                && serverTicks >= nextAutoBackpackStowTick
                && serverTicks % 20L == 0L
                && safety.state() != SafetyGovernor.State.DANGER
                && bot.containerMenu == bot.inventoryMenu) {
            Intent activeIntent = arbiter.active();
            boolean busyWithCraftOrContainer = activeIntent != null
                    && (activeIntent.kind() == Intent.Kind.CRAFT
                    || (activeIntent.kind() == Intent.Kind.INTERACT
                    && !"attack_entity".equals(activeIntent.args().get("op"))));
            if (!busyWithCraftOrContainer && InventoryPolicy.freeMainSlots(bot) <= InventoryPolicy.PROACTIVE_STOW_FREE_SLOTS) {
                String stowed = ModpackPlayerBridge.autoStowSurplusToBackpack(bot, buildCoordinator.protectedBuildItemIds());
                nextAutoBackpackStowTick = serverTicks + (stowed.isEmpty() ? 100L : 20L);
            }
        }
        if (buildActuator.session() == null && bot.level() instanceof ServerLevel lvl) buildActuator.tickProjection(lvl);
        autonomous.tick(serverTicks);
        vision.tick(serverTicks);
        worldScanner.tick(serverTicks);
        if (bot.getServer() != null && !(bot.getServer() instanceof GameTestServer)) {
            highlightEngine.ensureDefaultWatchlist(bot);
            if (serverTicks % 40L == 0L) {
                ModpackQuestBridge.tickPassiveSync(bot, this.lastChatSpeakerName);
            }
        }
        highlightEngine.tick(bot, serverTicks, d.isPathing() || safety.state() == SafetyGovernor.State.DANGER);
        int n = ++tickDebug;
        if (DEBUG && n % 40 == 0) {
            AMCP.LOG.info("[AMCP] runtime tick #{} bot={} pathing={}", n, bot.blockPosition(),
                    d.baritone().getPathingBehavior().isPathing());
        }
        d.applyInputs();
        BuildSession activeBuild = buildActuator.session();
        if (activeBuild != null && serverTicks % 20 == 0) {
            AMCP.LOG.info("[AMCP] build tick={} {} pos={} hp={} food={} fall={} onGround={}",
                    serverTicks, activeBuild.debugState(), bot.blockPosition(),
                    bot.getHealth(), bot.getFoodData().getFoodLevel(), bot.fallDistance, bot.onGround());
        }
        try { perception.tick(bot.getHealth(), d.baritone().getPathingBehavior().isPathing(), bot.position()); }
        catch (Throwable error) { warnTickStep("perception", error); }
        SnapshotPublisher p = publisher;
        if (p != null) p.tick(bot, d, controller);
        boolean hadSpeech = speech.hasPending();
        speech.tick(bot);
        queryBridge.drainAll();
        if (hadSpeech && !speech.hasPending()) embodiment.onReplyFinished();
        if (autonomous.isBodyOrMindBusy() || building()) arbiter.cancelAmbient(d, "busy");
        embodiment.tick(bot, d);
    }

    @Override public Map<String, Integer> readContainer(BlockPos pos) { return containers.readContainer(pos); }
    public String readContainerAt(int x, int y, int z) { return containers.readContainerAt(x, y, z); }
    public String takeFromContainerAt(int x, int y, int z, String item, int count) { return containers.takeFromContainerAt(x, y, z, item, count); }
    public String storeInContainerAt(int x, int y, int z, String item, int count) { return containers.storeInContainerAt(x, y, z, item, count); }
    public String ensureInventorySpaceForCollection(String q) { return containers.ensureInventorySpaceForCollection(q); }
    public String ensureInventorySpaceForWork(String q) { return containers.ensureInventorySpaceForWork(q); }
    public String nearbyContainers() { return containers.nearbyContainers(); }
    public String locateBiome(String query) { return worldQuery.locateBiome(query); }
    public String locateResource(String query) { return worldQuery.locateResource(query); }
    public String goToBiome(String query) { return worldQuery.goToBiome(query, ready()); }
    public String inventoryCount(String query) { return worldQuery.inventoryCount(query); }
    public boolean isCookingItem(String query) { return worldQuery.isCookingItem(query); }
    public String lookupRecipe(String query) { return worldQuery.lookupRecipe(query); }
    public String selfStatusReport() { return worldQuery.selfStatusReport(); }
    public String inspectBlock(int x, int y, int z) { return worldQuery.inspectBlock(x, y, z); }
    public String inspectItem(String query) { return worldQuery.inspectItem(query); }
    public String scanArea(int radius) { return worldQuery.scanArea(radius); }
    public String surveyArea(int radius) { return worldQuery.surveyArea(radius); }
    public String searchRegistry(String query, String kind, int limit) { return worldQuery.searchRegistry(query, kind, limit); }
    public String questOverview(String query) { return worldQuery.questOverview(this.lastChatSpeakerName, query); }
    public String questInspect(String query) { return worldQuery.questInspect(this.lastChatSpeakerName, query); }
    public String questAct(String query) { return worldQuery.questAct(this.lastChatSpeakerName, query); }
    public String questBriefing() { return worldQuery.questBriefing(this.lastChatSpeakerName); }
    public String modpackOverview(String query) { return worldQuery.modpackOverview(query); }
    public String readHandbook(String topic) { return worldQuery.readHandbook(topic); }
    public String experienceHint(String questBriefing) { return worldQuery.experienceHint(questBriefing); }
    public String useBackpack(String action, String item, int count) {
        return worldQuery.useBackpack(action, item, count, buildCoordinator.protectedBuildItemIds());
    }
    public String waypoints(String action, String name, int x, int y, int z) {
        return worldQuery.manageWaypoints(this.lastChatSpeakerName, action, name, x, y, z);
    }
    public java.util.Optional<ModpackWaypointBridge.WaypointEntry> resolveWaypoint(String query) {
        return worldQuery.resolveWaypoint(this.lastChatSpeakerName, query);
    }
    public String claimGraveNear(int x, int y, int z) {
        return worldQuery.claimGraveNear(x, y, z);
    }
    public String currentDimensionId() {
        ServerPlayer current = bot;
        return current != null && current.level() != null
                ? current.level().dimension().location().toString()
                : "minecraft:overworld";
    }
    public double distanceTo(double x, double y, double z) {
        ServerPlayer current = bot;
        return current == null ? Double.MAX_VALUE : Math.sqrt(current.distanceToSqr(x, y, z));
    }
    public String highlightRadarSummary() { return highlightEngine.radarSummary(); }
    public String highlightWatch(String targets, int radius) {
        ServerPlayer current = bot;
        var list = MaterialHighlightEngine.parseTargetList(targets);
        if (current != null && current.getServer() != null && !current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "highlightWatch",
                    () -> ownerSafeHighlightWatch(list, radius), 3_000L, "高亮挂载超时");
        }
        return highlightEngine.watch(current, list, radius);
    }
    private String ownerSafeHighlightWatch(java.util.List<String> list, int radius) {
        return highlightEngine.watch(bot, list, radius);
    }
    public String highlightUnwatch(String targets) {
        ServerPlayer current = bot;
        var list = MaterialHighlightEngine.parseTargetList(targets);
        if (current != null && current.getServer() != null && !current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "highlightUnwatch",
                    () -> highlightEngine.unwatch(bot, list), 2_000L, "取消高亮超时");
        }
        return highlightEngine.unwatch(current, list);
    }
    public String highlightQuery(String target, int limit) {
        ServerPlayer current = bot;
        if (current != null && current.getServer() != null && !current.getServer().isSameThread()) {
            return queryBridge.await(current.getServer(), "highlightQuery",
                    () -> highlightEngine.query(bot, target, limit), 3_000L, "查询高亮雷达超时");
        }
        return highlightEngine.query(current, target, limit);
    }
    public void rememberHostFact(String who, String fact) { memoryFacade.rememberHostFact(who, fact); }
    public String recallMemory(String query) { return memoryFacade.recallMemory(query); }
    public String memoryBriefing() { return memoryFacade.memoryBriefing(); }
    public String todoWrite(String items) { return memoryFacade.todoWrite(items); }
    public String todoUpdate(String id, String status, String detail) { return memoryFacade.todoUpdate(id, status, detail); }
    public String todoList() { return memoryFacade.todoList(); }
    public String todoClear(boolean onlyCompleted) { return memoryFacade.todoClear(onlyCompleted); }
    public String savePlaybookNote(String key, String detail) { return memoryFacade.savePlaybookNote(key, detail); }
    public String listPlaybookNotes(String filter) { return memoryFacade.listPlaybookNotes(filter); }
    public String aiNotesBriefing() { return memoryFacade.aiNotesBriefing(6); }
    public String hiddenTodoBriefing() { return memoryFacade.hiddenTodoBriefing(); }
    public static String formatMemoryBriefing(MemoryStore store, BuildPlanMemory activeBuild, BlockPos respawnPos) {
        return MemoryFacade.formatMemoryBriefing(store, activeBuild, respawnPos);
    }
    public static String formatMemoryBriefing(MemoryStore store, BuildPlanMemory activeBuild,
                                              int respawnX, int respawnY, int respawnZ, boolean hasRespawn) {
        return MemoryFacade.formatMemoryBriefing(store, activeBuild, respawnX, respawnY, respawnZ, hasRespawn);
    }
    public String requestBuild(String query, int x, int y, int z) { return buildCoordinator.requestBuild(query, x, y, z); }
    public String startBuildFromTool(String query, int x, int y, int z) { return buildCoordinator.startBuildFromTool(query, x, y, z); }
    public String startBuildNearPlayerFromTool(String query, String direction, int distance) {
        return buildCoordinator.startBuildNearPlayerFromTool(query, direction, distance);
    }
    public String resumeBuild() { return buildCoordinator.resumeBuild(); }
    public String resumeBuildFromTool() { return buildCoordinator.resumeBuildFromTool(); }
    public String refreshBuildProjection() { return buildCoordinator.refreshBuildProjection(); }
    public String refreshBuildProjectionFromTool() { return buildCoordinator.refreshBuildProjectionFromTool(); }
    public String listSchematics(String query, int limit) { return buildCoordinator.listSchematics(query, limit); }
    public String buildStatus() { return buildCoordinator.buildStatus(); }
    public BuildStatusReport buildStatusReport() { return buildCoordinator.buildStatusReport(); }
    @Override public void onBotPlacedBlock(BlockPos pos) { buildActuator.onBlockPlaced(pos); }
    @Override public boolean isIdleForSocial() { return !autonomous.isBodyOrMindBusy() && !building(); }
    @Override public void noteInterruptedMine(Intent intent) { autonomous.noteInterruptedMine(intent); }
    public void requestAutonomousContinuation(String reason) { autonomous.requestAutonomousContinuation(reason); }
    public String currentTaskSummary() { return autonomous.currentTaskSummary(); }
    void maybeSweepOwnDrops(long now) { autonomous.maybeSweepOwnDrops(now); }
    boolean isBodyBusyForAutonomousMind() { return autonomous.isBodyBusyForAutonomousMind(); }
    void notePossibleIdleTransition(Intent before, long now) { autonomous.notePossibleIdleTransition(before, now); }
    String pendingIdleSelfCorrectionSummaryForTest() { return autonomous.pendingIdleSelfCorrectionSummaryForTest(); }
    void markIntentUnawaitedForTest(UUID id) { autonomous.markIntentUnawaitedForTest(id); }
    public String describeLookOutcome(long afterTick, IntentResult done) { return dispatcher.describeLookOutcome(afterTick, done); }
    public void cancelIntentIfActive(UUID intentId, String reason) { dispatcher.cancelIntentIfActive(intentId, reason); }
    public IntentResult awaitIntent(UUID id, long timeoutMs) { return dispatcher.awaitIntent(id, timeoutMs); }
    public IntentResult followPlayer(String name) { return dispatcher.followPlayer(name); }
    public IntentResult goTo(int x, int y, int z) { return dispatcher.goTo(x, y, z); }
    public IntentResult pickup(int radius) { return dispatcher.pickup(radius); }
    public IntentResult collect(String item, int count) { return dispatcher.collect(item, count); }
    public IntentResult craft(String item, int count) { return dispatcher.craft(item, count); }
    public IntentResult smelt(String item, int count, String material) { return dispatcher.smelt(item, count, material); }
    public IntentResult stonecut(String item, int count, String inputItem) { return dispatcher.stonecut(item, count, inputItem); }
    public IntentResult smith(String outputItem, String baseItem, String material, String template) {
        return dispatcher.smith(outputItem, baseItem, material, template);
    }
    public IntentResult equipItem(String item, String slot) { return dispatcher.equipItem(item, slot); }
    public IntentResult dropItems(String item, int count) { return dispatcher.dropItems(item, count); }
    public IntentResult placeBlockAt(String item, int x, int y, int z) { return dispatcher.placeBlockAt(item, x, y, z); }
    public IntentResult useBlockAt(int x, int y, int z) { return dispatcher.useBlockAt(x, y, z); }
    public IntentResult mineBlock(int x, int y, int z) { return dispatcher.mineBlock(x, y, z); }
    public IntentResult mineVein(int x, int y, int z, int maxBlocks) { return dispatcher.mineVein(x, y, z, maxBlocks); }
    public IntentResult digArea(int x1, int y1, int z1, int x2, int y2, int z2) { return dispatcher.digArea(x1, y1, z1, x2, y2, z2); }
    public IntentResult eat(String item) { return dispatcher.eat(item); }
    public IntentResult sleepInBed(int x, int y, int z, boolean hasCoords) { return dispatcher.sleepInBed(x, y, z, hasCoords); }
    public IntentResult attackEntity(String target, String weapon) { return dispatcher.attackEntity(target, weapon); }
    public IntentResult interactEntity(String target, String item) { return dispatcher.interactEntity(target, item); }
    public IntentResult openMenu(int x, int y, int z) { return dispatcher.openMenu(x, y, z); }
    public IntentResult clickMenuSlot(int slot, int button, String clickType) { return dispatcher.clickMenuSlot(slot, button, clickType); }
    public IntentResult clickMenuButton(int buttonId) { return dispatcher.clickMenuButton(buttonId); }
    public IntentResult useItem(String item, String hand, String target, boolean sneak) { return dispatcher.useItem(item, hand, target, sneak); }
    public IntentResult closeMenu() { return dispatcher.closeMenu(); }
    public boolean isMoveMakingProgress() { return moveActuator != null && moveActuator.isMakingProgress(); }
    public double moveDistanceToGoal() { return moveActuator == null ? -1.0 : moveActuator.distanceToGoal(); }
    @Override public void closeOpenMenus() { if (interactActuator != null) interactActuator.closePersistentMenu(bot); }
    public static boolean shouldCollectDrop(ServerPlayer bot, ItemEntity item) { return InventoryPolicy.shouldCollectDrop(bot, item); }
    public static String safeStorageKey(String characterName) { return CharacterRegistry.safeStorageKey(characterName); }
    public void noteChatSpeaker(String speakerName) {
        if (speakerName != null && !speakerName.isBlank()) this.lastChatSpeakerName = speakerName.strip();
        autonomous.resetIdleAutonomyBackoff();
    }
    private ServerPlayer resolveLastChatSpeaker() {
        if (bot == null || bot.getServer() == null || lastChatSpeakerName == null) return null;
        ServerPlayer player = bot.getServer().getPlayerList().getPlayerByName(lastChatSpeakerName);
        return (player != null && player.level() == bot.level() && player.isAlive()) ? player : null;
    }
    public void requestBindBedAndHome(ServerPlayer speaker) {
        BedSupport.requestBindBedAndHome(this, queryBridge, speaker, this::noteChatSpeaker, this::submit);
    }
    public String bindBedAndHomeFromTool() {
        return BedSupport.bindBedAndHomeFromTool(this, queryBridge, this::resolveLastChatSpeaker, this::submit, this::awaitIntent);
    }

    public boolean hasOnlineHumanPlayer() {
        return hasNonBotPlayerOnline();
    }

    /**
     * Resolves whether user-facing messages/speech should use Chinese based on the
     * speaking player's Minecraft language setting (any non-Chinese locale uses English).
     */
    public boolean prefersChineseFor(String speakerName) {
        ServerPlayer current = bot;
        if (current != null && current.getServer() != null) {
            var playerList = current.getServer().getPlayerList();
            String lookup = (speakerName != null && !speakerName.isBlank())
                    ? speakerName.strip()
                    : lastChatSpeakerName;
            if (lookup != null && !lookup.isBlank()) {
                ServerPlayer speaker = playerList.getPlayerByName(lookup);
                if (speaker != null && !BodyAdapter.isAmcpBody(speaker)) {
                    return AmcpLocale.isChinese(speaker.getLanguage());
                }
            }
            for (ServerPlayer player : playerList.getPlayers()) {
                if (player != current && !BodyAdapter.isAmcpBody(player)) {
                    return AmcpLocale.isChinese(player.getLanguage());
                }
            }
        }
        return AmcpLocale.isChinese(java.util.Locale.getDefault().getLanguage());
    }

    private boolean hasNonBotPlayerOnline() {
        ServerPlayer current = bot;
        if (current == null || current.getServer() == null) return false;
        for (ServerPlayer player : current.getServer().getPlayerList().getPlayers()) {
            if (player != current && !BodyAdapter.isAmcpBody(player)) return true;
        }
        return false;
    }

    private void stepAside(Vec3 target) { stepAside(target, 0); }
    private void stepAside(Vec3 target, int radius) {
        if (target == null || driver == null || bot == null || !isIdleForSocial()) return;
        Map<String, Object> args = new HashMap<>(Map.of(
                "x", Mth.floor(target.x), "y", Mth.floor(target.y), "z", Mth.floor(target.z), "radius", radius));
        arbiter.submit(Intent.command(Intent.Kind.MOVE, "java.embodiment", 5, args,
                "at the step target", Intent.deadlineFor(Intent.Kind.MOVE, serverTicks)), driver);
    }

    public void stopAll() { autonomous.clearResumable(); if (mind != null) mind.pauseAutonomousByStop(); stopBodyNow("mind.stop"); }
    public void stopFromTool() { autonomous.clearResumable(); stopBodyNow("mind.tool_stop"); }

    private void stopBodyNow(String reason) {
        PuppetDriver d = driver;
        if (d == null) return;
        var server = bot == null ? null : bot.getServer();
        if (server != null && Thread.currentThread() != server.getRunningThread()) {
            queryBridge.await(server, reason, () -> {
                closeOpenMenus();
                arbiter.cancel(UUID.randomUUID(), d, reason); d.hardStop(); return Boolean.TRUE;
            }, 3_000L, Boolean.FALSE);
            return;
        }
        closeOpenMenus();
        arbiter.cancel(UUID.randomUUID(), d, reason); d.hardStop();
    }

    public String botBlockPosString() {
        ServerPlayer current = bot;
        if (current == null) return "unknown";
        BlockPos pos = current.blockPosition();
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    void dispose() {
        closeOpenMenus();
        if (driver != null) { try { driver.stop(); } catch (Throwable e) { AMCP.LOG.warn("[AMCP] unbind stop failed: {}", e.toString()); } }
        if (controller != null) { try { controller.unregisterFromGlobalRegistry(); } catch (Throwable e) { AMCP.LOG.warn("[AMCP] unregister failed: {}", e.toString()); } }
        controller = null; queryBridge.clear();
        if (driver != null) arbiter.cancel(UUID.randomUUID(), driver, "dispose");
        if (bot != null) {
            ShieldParryHooks.clear(bot.getUUID());
            if (bot.level() instanceof ServerLevel sl) buildActuator.clearProjection(sl);
        }
        arbiter.reset(); safety.reset(); resourceLock.reset(); autonomous.clearOnDispose(); speech.clear(); embodiment.reset();
        containers.reset(); worldScanner.reset(); highlightEngine.reset();
        publisher = null;
        if (mind != null) mind.close();
        MemoryService.closeFor(this.characterName);
    }

    private void warnTickStep(String step, Throwable error) {
        String at = (error != null && error.getStackTrace().length > 0) ? " at " + error.getStackTrace()[0] : "";
        AMCP.LOG.warn("[AMCP] tick step failed[{}]: {} {}{}", name(), step, error == null ? "unknown" : error.toString(), at);
    }
}
