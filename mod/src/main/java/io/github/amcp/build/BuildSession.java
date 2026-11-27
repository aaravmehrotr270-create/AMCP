package io.github.amcp.build;

import com.player2.playerengine.automaton.api.process.IBuilderProcess;
import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import io.github.amcp.AMCP;
import io.github.amcp.PuppetDriver;
import io.github.amcp.memory.BuildPlanMemory;
import io.github.amcp.memory.MemoryService;
import io.github.amcp.memory.MemoryStore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One active build execution session driving the stage FSM
 * ({@code PREPARE -> SCAFFOLD -> LAYERS -> LIGHT -> VERIFY -> TEARDOWN})
 * and coordinating specialized controllers in {@code io.github.amcp.build}.
 */
public final class BuildSession {
    private static final int TIMEOUT_TICKS = 20 * 60 * 10;

    private final BuildPlan plan;
    private final IBuilderProcess builder;
    private final ServerLevel level;
    private final ServerPlayer bot;
    private final PuppetDriver driver;
    private final long startedTick;
    private final ScaffoldLedger scaffoldLedger = new ScaffoldLedger();
    private final String planId;
    private final String query;
    private final BuildVerifier verifier;
    private final Map<String, Integer> initialBill;
    private final boolean needsAxe;

    private final BuildUnreachableNavigator unreachableNav = new BuildUnreachableNavigator();
    private final BuildSiteCleaner siteCleaner = new BuildSiteCleaner();
    private final BuildTeardownController teardown;
    private final BuildLightingStage lighting = new BuildLightingStage();

    private Map<String, Integer> activeBill;
    private BuildAnalyzer.LayerBatch activeBatch;
    private BuildPlan.Stage currentStage;
    private ScaffoldPlan scaffoldPlan;
    private int scaffoldIndex;
    private Item scaffoldItem;
    private int scaffoldStallTicks;
    private boolean scaffoldFolded;
    private IStaticSchematic foldedSchematic;
    private boolean layersStarted;
    private int lastMismatched = -1;
    private int stallTicks;
    private int layersForeignCheckCooldown;
    private List<Block> savedBlocksToAvoid;
    private Boolean savedAllowPlace;
    private int verifyLayers;
    private MemoryStore memory;

    public BuildSession(BuildPlan plan, IBuilderProcess builder, ServerLevel level) {
        this(plan, builder, level, null, null, null, null, null, null);
    }

    public BuildSession(BuildPlan plan, IBuilderProcess builder, ServerLevel level,
                        ServerPlayer bot, PuppetDriver driver) {
        this(plan, builder, level, bot, driver, null, null, null, null);
    }

    public BuildSession(BuildPlan plan, IBuilderProcess builder, ServerLevel level,
                        ServerPlayer bot, PuppetDriver driver,
                        BuildPlan.Stage initialStage, List<BlockPos> existingScaffolds,
                        String planId, String query) {
        this.plan = plan;
        this.builder = builder;
        this.level = level;
        this.bot = bot;
        this.driver = driver;
        this.startedTick = level.getGameTime();
        this.planId = planId != null ? planId : (plan != null ? plan.schematicId() : "plan");
        this.query = query != null ? query : (plan != null ? plan.schematicId() : "");
        if (plan != null && plan.schematic() != null && level != null && plan.origin() != null) {
            var vol = BuildAnalyzer.reconcileProjectionVolume(plan.schematic(), level, plan.origin());
            if (vol.unprotectedCount() > 0 || vol.wrongOrInconsistent() > 0) {
                AMCP.LOG.info("[AMCP] session start volume scan: matched={}/{} structuralMissing={} lightMissing={} wrong={} unprotected={}",
                        vol.matched(), vol.totalRequired(), vol.structuralMissing(),
                        vol.lightMissing(), vol.wrongOrInconsistent(), vol.unprotectedCount());
            }
        }
        this.verifier = plan != null && plan.schematic() != null && level != null
                ? new BuildVerifier(plan.schematic(), plan.origin(), level) : null;
        this.initialBill = plan != null && plan.materials() != null
                ? Map.copyOf(plan.materials().required()) : Map.of();
        if (bot != null && driver != null && plan != null && plan.schematic() != null && level != null) {
            MaterialPlan worldMaterials = BuildAnalyzer.analyze(plan.schematic(), level, plan.origin());
            BuildAnalyzer.BatchSelection selection = evaluateRemainingBatch(worldMaterials);
            this.activeBatch = (selection.ready()
                    || BuildAnalyzer.exceedsInventoryCapacity(plan.materials())
                    || BuildAnalyzer.exceedsInventoryCapacity(worldMaterials))
                    ? selection.batch() : null;
        } else {
            this.activeBatch = null;
        }
        this.activeBill = this.activeBatch != null
                ? Map.copyOf(this.activeBatch.materials().required()) : this.initialBill;
        int teardownRetries = Math.max(1, Integer.getInteger("amcp.build.teardownRetries", 3));
        this.teardown = new BuildTeardownController(scaffoldLedger, teardownRetries);
        this.needsAxe = plan != null && BuildAnalyzer.requiresAxeForStripping(plan.schematic());
        if (initialStage != null) {
            this.currentStage = initialStage;
        } else if (plan != null && !plan.stages().isEmpty()) {
            this.currentStage = plan.stages().get(0);
        } else {
            this.currentStage = BuildPlan.Stage.LAYERS;
        }
        if (existingScaffolds != null) {
            this.scaffoldLedger.restorePlaced(existingScaffolds, level.getGameTime());
        }
        if (driver != null && driver.baritone() != null) {
            var settings = driver.baritone().settings();
            settings.placedThrowawayBlockPositions.clear();
            for (BlockPos p : this.scaffoldLedger.remainingPositions()) {
                settings.markPlacedThrowaway(p.getX(), p.getY(), p.getZ());
            }
            if (plan != null && plan.schematic() != null && plan.origin() != null) {
                settings.activeBuildProtectedBlocks = this::isProtectedSchematicBlock;
            }
        }
        persistPlan("IN_PROGRESS");
    }

    public void persistPlan(String status) {
        var store = memory != null ? memory : MemoryService.store();
        if (store == null || plan == null) return;
        int total = plan.materials() != null ? plan.materials().totalBlocks() : 0;
        int mismatched = mismatched();
        int placed = Math.max(0, total - mismatched);
        String stageName = currentStage != null ? currentStage.name() : "PREPARE";
        Map<String, Integer> billToPersist = activeBill != null ? activeBill : initialBill;
        String progressJson = BuildPlanMemory.serializeProgress(
                status, stageName, placed, total, 0, billToPersist);
        List<BlockPos> rem = scaffoldLedger.remainingPositions();
        List<BuildPlanMemory.Pos> posList = new ArrayList<>(rem.size());
        for (BlockPos p : rem) posList.add(new BuildPlanMemory.Pos(p.getX(), p.getY(), p.getZ()));
        String scaffoldJson = BuildPlanMemory.serializeScaffolds(posList);
        store.savePlan(new BuildPlanMemory(planId, plan.schematicId(), query,
                plan.origin().getX(), plan.origin().getY(), plan.origin().getZ(),
                progressJson, scaffoldJson, System.currentTimeMillis()));
    }

    public BuildResult tick() {
        if (verifier != null) verifier.tick(level.getGameTime(), builder != null && builder.isActive());
        int total = verifier != null ? verifier.total()
                : (plan.materials() != null ? plan.materials().totalBlocks() : 0);
        int mismatched = mismatched();
        int placed = Math.max(0, total - mismatched);
        long elapsed = level.getGameTime() - startedTick;
        if (elapsed > TIMEOUT_TICKS) {
            persistPlan("FAILED");
            return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(),
                    placed, total, mismatched, Map.of(), "TIMEOUT");
        }
        return switch (currentStage) {
            case PREPARE -> siteCleaner.tickPrepare(plan, builder, level, bot, driver, verifier, activeBatch,
                    this::isPlannedOrPlacedScaffold, unreachableNav,
                    this::unlockBuildVolumeBreaking,
                    () -> {
                        lastMismatched = -1;
                        stallTicks = 0;
                        BuildPlan.Stage nextStage = (siteCleaner.foreignClearCycles() == 0
                                && plan.stages().contains(BuildPlan.Stage.SCAFFOLD))
                                ? BuildPlan.Stage.SCAFFOLD : BuildPlan.Stage.LAYERS;
                        if (driver != null && startMidSessionTeardownIfNeeded(nextStage)) {
                            persistPlan("IN_PROGRESS");
                            return;
                        }
                        currentStage = nextStage;
                        persistPlan("IN_PROGRESS");
                    },
                    () -> {
                        restoreSettings();
                        persistPlan("FAILED");
                    }, placed, total, mismatched);
            case SCAFFOLD -> tickScaffold(placed, total, mismatched);
            case LAYERS -> tickLayers(placed, total, mismatched);
            case LIGHT -> lighting.tickLight(plan, level, bot, driver, builder, verifier, unreachableNav,
                    missingLights -> handleNeedLightMaterials(missingLights, placed, total, mismatched),
                    this::lightMismatched, () -> lastMismatched, v -> lastMismatched = v,
                    this::unlockBuildVolumeBreaking, this::persistPlan,
                    () -> clearForeignIfPresent(placed, total, mismatched, "LIGHT"),
                    () -> {
                        verifyLayers = 0;
                        currentStage = BuildPlan.Stage.VERIFY;
                        persistPlan("IN_PROGRESS");
                    }, placed, total, mismatched);
            case VERIFY -> tickVerify(placed, total, mismatched, elapsed);
            case TEARDOWN -> teardown.tickTeardown(plan, level, bot, driver, builder, verifier,
                    this::persistPlan,
                    () -> {
                        if (driver != null && driver.baritone() != null) {
                            if (builder != null && builder.isActive()) builder.onLostControl();
                            if (savedAllowPlace == null) {
                                savedAllowPlace = driver.baritone().settings().allowPlace.get();
                                driver.baritone().settings().allowPlace.set(false);
                            }
                        }
                    },
                    this::finishMidSessionTeardown, placed, total, mismatched);
            default -> BuildResult.running(plan.schematicId(), placed, total, mismatched);
        };
    }

    private BuildResult tickScaffold(int placed, int total, int mismatched) {
        if (activeBatch != null && plan.scaffoldPlan() == null && scaffoldLedger.remainingCount() == 0) {
            currentStage = BuildPlan.Stage.LAYERS;
            persistPlan("IN_PROGRESS");
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        if (scaffoldPlan == null) {
            scaffoldPlan = plan.scaffoldPlan() != null ? plan.scaffoldPlan()
                    : ScaffoldPlanner.plan(bot, activeExecutionSchematic(),
                            new BlockPos(plan.origin().getX(), plan.origin().getY(), plan.origin().getZ()), level);
        }
        if (scaffoldPlan.count() > 0) {
            if (scaffoldItem == null) scaffoldItem = ScaffoldPlanner.findDisposableBlock(bot);
            if (scaffoldItem == null || (bot != null && bot.getInventory().countItem(scaffoldItem) < scaffoldPlan.count())) {
                if (plan.scaffoldPlan() == null) {
                    scaffoldPlan = new ScaffoldPlan(List.of());
                    currentStage = BuildPlan.Stage.LAYERS;
                    persistPlan("IN_PROGRESS");
                    return BuildResult.running(plan.schematicId(), placed, total, mismatched);
                }
                persistPlan("FAILED");
                return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(), placed, total, mismatched,
                        Map.of("scaffold_block", scaffoldPlan.count() - scaffoldIndex), "NO_SCAFFOLD_MATERIALS");
            }
            if (bot != null && canFoldScaffolds()) {
                scaffoldFolded = true;
                AMCP.LOG.info("[AMCP] scaffold folded into builder schematic: cells={} material={}",
                        scaffoldPlan.count(), scaffoldItem);
                currentStage = BuildPlan.Stage.LAYERS;
                persistPlan("IN_PROGRESS");
                return BuildResult.running(plan.schematicId(), placed, total, mismatched);
            }
        }
        if (scaffoldIndex < scaffoldPlan.count()) {
            var cell = scaffoldPlan.cells().get(scaffoldIndex);
            boolean ok = ScaffoldPlanner.placeBlockReal(bot, cell.pos(), scaffoldItem);
            if (ok || !level.getBlockState(cell.pos()).isAir()) {
                scaffoldLedger.record(cell.pos(), level.getGameTime());
                if (verifier != null) verifier.markDirty(cell.pos());
                scaffoldIndex++;
                scaffoldStallTicks = 0;
            } else if (++scaffoldStallTicks > 40) {
                persistPlan("FAILED");
                return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(), placed, total, mismatched,
                        Map.of("scaffold_block", scaffoldPlan.count() - scaffoldIndex), "SCAFFOLD_STUCK");
            }
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        currentStage = BuildPlan.Stage.LAYERS;
        persistPlan("IN_PROGRESS");
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    private BuildResult tickLayers(int placed, int total, int mismatched) {
        if (unreachableNav.isActive()) {
            BuildResult retryRes = unreachableNav.tick(BuildPlan.Stage.LAYERS, plan, level, bot, driver,
                    placed, total, mismatched, 0, siteCleaner.cachedPrepareRemaining(),
                    "BUILDER_UNREACHABLE", () -> {
                        layersStarted = false;
                        stallTicks = 0;
                    }, () -> {
                        restoreSettings();
                        persistPlan("FAILED");
                    });
            if (retryRes != null) return retryRes;
        }
        if (needsAxe && !ToolReplenisher.hasTool(bot, ToolReplenisher.ToolFamily.AXE)
                && hasRemainingStrippableTargets()) {
            persistPlan("FAILED");
            return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(), placed, total, mismatched,
                    Map.of("wooden_axe", 1), "MISSING_AXE");
        }
        if (activeStructuralMismatched() == 0 && (builder == null || !builder.isActive())) {
            return completeActiveLayerBatch(placed, total, mismatched);
        }
        if (!layersStarted) {
            unlockBuildVolumeBreaking();
            var execSchematic = activeExecutionSchematic();
            if (driver != null) {
                var settings = driver.baritone().settings();
                boolean layered = execSchematic.heightY() > 3
                        || (activeBatch != null && activeBatch.startLayerY() > 0);
                settings.buildInLayers.set(layered);
                settings.skipFailedLayers.set(layered);
                settings.layerOrder.set(false);
                settings.startAtLayer.set(activeBatch != null ? activeBatch.startLayerY() : 0);
                driver.allowWork(true, true);
                AMCP.LOG.info("[AMCP] builder settings: buildInLayers={} skipFailedLayers={} height={} startLayer={} folded={} batch={}",
                        settings.buildInLayers.get(), settings.skipFailedLayers.get(),
                        execSchematic.heightY(), settings.startAtLayer.get(), scaffoldFolded,
                        activeBatch == null ? "full" : activeBatch.label());
            }
            if (builder != null) {
                if (scaffoldFolded) {
                    var folded = foldedSchematic();
                    builder.build(plan.schematicId(), folded,
                            new Vec3i(plan.origin().getX() - 1, plan.origin().getY(), plan.origin().getZ() - 1));
                    builder.setAuthoritativeSchematic(folded);
                } else {
                    builder.build(plan.schematicId(), execSchematic, plan.origin());
                    builder.setAuthoritativeSchematic(plan.schematic());
                }
            }
            layersStarted = true;
            layersForeignCheckCooldown = 0;
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        trackProgress(mismatched);
        if (builder != null && builder.isActive()) {
            if (builder.isPaused()) {
                if (verifier != null && activeBatch != null) {
                    verifier.sweepLayerRange(activeBatch.startLayerY(), activeBatch.endLayerY());
                }
                if (activeStructuralMismatched() == 0) {
                    builder.onLostControl();
                    return completeActiveLayerBatch(placed, total, mismatched);
                }
            }
            if (layersForeignCheckCooldown > 0) {
                layersForeignCheckCooldown--;
            } else if (builder.isPaused() || stallTicks > 80) {
                layersForeignCheckCooldown = 30;
                BuildResult reroute = clearForeignIfPresent(placed, total, mismatched,
                        builder.isPaused() ? "LAYERS_PAUSED" : "LAYERS_STALL");
                if (reroute != null) return reroute;
            }
            if (builder.isPaused() && builder.isPausedForMissingMaterials() && bot != null && driver != null) {
                if (activeBatch != null) {
                    builder.onLostControl();
                    return completeActiveLayerBatch(placed, total, mismatched);
                }
                if (startMidSessionTeardownIfNeeded(BuildPlan.Stage.LAYERS)) {
                    return BuildResult.running(plan.schematicId(), placed, total, mismatched);
                }
                Map<String, Integer> missingRaw = !builder.missingMaterials().isEmpty()
                        ? builder.missingMaterials()
                        : BuildAnalyzer.missing(BuildAnalyzer.analyzeStructural(plan.schematic(), level, plan.origin()),
                                driver.inventoryCounts());
                Map<String, Integer> procurementMissing = BuildAnalyzer.normalizeForProcurement(
                        missingRaw, driver.inventoryCounts());
                builder.onLostControl();
                persistPlan("IN_PROGRESS");
                return new BuildResult(BuildResult.Status.PARTIAL, plan.schematicId(),
                        placed, total, mismatched, procurementMissing,
                        scaffoldLedger.recoveredCount(), scaffoldLedger.lostCount(),
                        "NEED_NEXT_BATCH_MATERIALS:剩余方块");
            }
            boolean unreachExhausted = false;
            if (builder.isPaused() && bot != null && driver != null && builder.unreachableTargetPos() != null) {
                BlockPos unreach = builder.unreachableTargetPos();
                if (unreachableNav.canRetry(unreach)) {
                    AMCP.LOG.info("[AMCP] LAYERS retrying unreachable coordinate ({},{},{}) via goTo+bridging",
                            unreach.getX(), unreach.getY(), unreach.getZ());
                    layersStarted = false;
                    unreachableNav.beginRetry(unreach, level, bot, driver, builder);
                    return BuildResult.running(plan.schematicId(), placed, total, mismatched);
                }
                unreachExhausted = true;
            }
            boolean stalled = stallTicks > 600;
            boolean paused = builder.isPaused() && (stallTicks > 100 || unreachExhausted);
            if (stalled || paused) {
                if (activeBatch != null && driver != null && plan.schematic() != null) {
                    var nextSel = evaluateRemainingBatch(null);
                    if (!nextSel.ready() && !nextSel.missing().isEmpty()) {
                        builder.onLostControl();
                        return completeActiveLayerBatch(placed, total, mismatched);
                    }
                }
                String detail = builder.lastPauseDetail();
                BlockPos unreach = unreachableNav.failedTarget() != null
                        ? unreachableNav.failedTarget() : builder.unreachableTargetPos();
                builder.onLostControl();
                persistPlan("FAILED");
                String prefix = paused ? "BUILDER_PAUSED" : "BUILD_STALLED";
                String unreachTag = unreach == null ? ""
                        : " unreachable=" + unreach.getX() + "," + unreach.getY() + "," + unreach.getZ();
                String reason = (detail == null || detail.isBlank() ? prefix : prefix + "(" + detail + ")") + unreachTag;
                Map<String, Integer> detailMap = unreach == null ? Map.of()
                        : Map.of("pos:" + unreach.getX() + "," + unreach.getY() + "," + unreach.getZ(), 1);
                return new BuildResult(BuildResult.Status.FAILED, plan.schematicId(), placed, total, mismatched, detailMap, reason);
            }
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        return completeActiveLayerBatch(placed, total, mismatched);
    }

    private BuildResult tickVerify(int placed, int total, int mismatched, long elapsed) {
        if (builder != null && builder.isActive()) {
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        int layers = verifier == null ? 1 : verifier.height();
        if (verifyLayers < layers) {
            if (verifier != null) verifier.sweepOneLayerNow();
            verifyLayers++;
            mismatched = mismatched();
            placed = Math.max(0, total - mismatched);
        }
        if (verifyLayers >= layers) {
            BuildResult reroute = clearForeignIfPresent(placed, total, mismatched, "VERIFY");
            if (reroute != null) return reroute;
        }
        if (mismatched > 0) {
            if (verifyLayers >= layers && elapsed > 40) {
                persistPlan("FAILED");
                return BuildResult.partial(plan.schematicId(), placed, total, mismatched, "MISMATCH");
            }
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        if (plan.stages().contains(BuildPlan.Stage.TEARDOWN)) {
            recordPlacedScaffolds();
            teardown.syncBaritoneThrowawaysToLedger(level, driver);
            scaffoldLedger.pruneReplacedBySchematic(level, plan.origin(), plan.schematic());
            if (scaffoldLedger.remainingCount() > 0) {
                teardown.prepareDirectEntry();
                currentStage = BuildPlan.Stage.TEARDOWN;
                persistPlan("IN_PROGRESS");
                return BuildResult.running(plan.schematicId(), placed, total, mismatched);
            }
        }
        persistPlan("COMPLETED");
        return BuildResult.succeeded(plan.schematicId(), placed, total,
                scaffoldLedger.recoveredCount(), scaffoldLedger.lostCount(),
                "origin=" + plan.origin().getX() + "," + plan.origin().getY() + "," + plan.origin().getZ());
    }

    private void trackProgress(int mismatched) {
        boolean progressed = lastMismatched >= 0 && mismatched < lastMismatched;
        if (lastMismatched < 0 || progressed || (driver != null && driver.isMining())) {
            lastMismatched = mismatched;
            stallTicks = 0;
            if (progressed) unreachableNav.onProgressMade();
        } else {
            stallTicks++;
        }
    }

    private boolean isProtectedSchematicBlock(int x, int y, int z, BlockState current) {
        if (current == null || current.isAir() || plan == null || plan.schematic() == null || plan.origin() == null) {
            return false;
        }
        var sch = plan.schematic();
        int rx = x - plan.origin().getX();
        int ry = y - plan.origin().getY();
        int rz = z - plan.origin().getZ();
        if (rx < 0 || ry < 0 || rz < 0 || rx >= sch.widthX() || ry >= sch.heightY() || rz >= sch.lengthZ()) {
            return false;
        }
        BlockState desired = sch.getDirect(rx, ry, rz);
        return desired != null
                && !desired.isAir()
                && !BuildAnalyzer.isIgnoredSchematicDecoration(desired)
                && BuildAnalyzer.statesMatch(current, desired);
    }

    public void restoreSettings() {
        if (driver != null) {
            if (savedBlocksToAvoid != null) {
                driver.baritone().settings().blocksToAvoidBreaking.set(savedBlocksToAvoid);
                savedBlocksToAvoid = null;
            }
            if (savedAllowPlace != null) {
                driver.baritone().settings().allowPlace.set(savedAllowPlace);
                savedAllowPlace = null;
            }
            driver.baritone().settings().buildInLayers.set(false);
            driver.baritone().settings().skipFailedLayers.set(false);
            driver.baritone().settings().startAtLayer.set(0);
            if (level != null && teardown != null) {
                teardown.syncBaritoneThrowawaysToLedger(level, driver);
            }
            driver.baritone().settings().placedThrowawayBlockPositions.clear();
            driver.baritone().settings().activeBuildProtectedBlocks = null;
        }
        if (builder != null) builder.setAuthoritativeSchematic(null);
    }

    private boolean startMidSessionTeardownIfNeeded(BuildPlan.Stage returnStage) {
        if (returnStage == BuildPlan.Stage.TEARDOWN) return false;
        if (!teardown.startMidSessionIfNeeded(plan, level, driver, builder, returnStage)) return false;
        currentStage = BuildPlan.Stage.TEARDOWN;
        return true;
    }

    private void finishMidSessionTeardown() {
        BuildPlan.Stage nextStage = teardown.consumeReturnStage();
        if (driver != null && driver.baritone() != null) {
            driver.baritone().settings().placedThrowawayBlockPositions.clear();
            if (savedAllowPlace != null) {
                driver.baritone().settings().allowPlace.set(savedAllowPlace);
                savedAllowPlace = null;
            }
        }
        currentStage = nextStage;
        layersStarted = false;
        lighting.resetStarted();
    }

    private void unlockBuildVolumeBreaking() {
        if (driver != null && savedBlocksToAvoid == null) {
            savedBlocksToAvoid = new ArrayList<>(driver.baritone().settings().blocksToAvoidBreaking.get());
            driver.baritone().settings().blocksToAvoidBreaking.set(List.of());
        }
    }

    private boolean isPlannedOrPlacedScaffold(BlockPos pos) {
        if (pos == null) return false;
        if (scaffoldLedger.remainingPositions().contains(pos)) return true;
        if (driver != null && driver.baritone() != null
                && driver.baritone().settings().isPlacedThrowaway(pos)) {
            return true;
        }
        if (scaffoldPlan != null) {
            for (ScaffoldCell cell : scaffoldPlan.cells()) {
                if (pos.equals(cell.pos())) return true;
            }
        }
        return false;
    }

    private BuildResult clearForeignIfPresent(int placed, int total, int mismatched, String fromStage) {
        if (bot == null || builder == null || !plan.stages().contains(BuildPlan.Stage.PREPARE)
                || siteCleaner.foreignClearCycles() >= 5) {
            return null;
        }
        List<BlockPos> foreign = siteCleaner.findBlocksToClearInBbox(
                plan, level, activeBatch, this::isPlannedOrPlacedScaffold);
        if (foreign.isEmpty()) return null;
        AMCP.LOG.info("[AMCP] {} detected {} foreign/obstructing block(s) in build region; switching to PREPARE to clear",
                fromStage, foreign.size());
        if (builder.isActive()) builder.onLostControl();
        layersStarted = false;
        lighting.resetStarted();
        siteCleaner.beginForeignClearCycle();
        unreachableNav.reset();
        stallTicks = 0;
        currentStage = BuildPlan.Stage.PREPARE;
        persistPlan("IN_PROGRESS");
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    private BuildAnalyzer.BatchSelection evaluateRemainingBatch(MaterialPlan precomputed) {
        MaterialPlan worldMaterials = precomputed != null
                ? precomputed : BuildAnalyzer.analyze(plan.schematic(), level, plan.origin());
        return BuildAnalyzer.evaluateBuildMaterials(plan.schematic(), level, plan.origin(), worldMaterials,
                driver.inventoryCounts(), BuildAnalyzer.availableBuildStacks(bot));
    }

    public String refreshProjection() {
        if (plan == null || plan.schematic() == null || level == null || plan.origin() == null) {
            return "no active schematic";
        }
        var vol = BuildAnalyzer.reconcileProjectionVolume(plan.schematic(), level, plan.origin());
        if (verifier != null) verifier.rescanFull();
        if (builder != null && builder.isActive()) builder.onLostControl();
        layersStarted = false;
        lighting.resetForRefresh();
        siteCleaner.onProjectionRefreshed();
        recordPlacedScaffolds();
        if (driver != null && teardown != null) {
            teardown.syncBaritoneThrowawaysToLedger(level, driver);
        }
        scaffoldLedger.pruneReplacedBySchematic(level, plan.origin(), plan.schematic());
        int liveScaffolds = scaffoldLedger.leftInWorld(level).size();
        stallTicks = 0;
        lastMismatched = -1;
        unreachableNav.reset();
        boolean foreignInAir = false;
        if (vol.needsStructuralRework()) {
            if (currentStage == BuildPlan.Stage.LIGHT
                    || currentStage == BuildPlan.Stage.VERIFY
                    || currentStage == BuildPlan.Stage.TEARDOWN) {
                currentStage = BuildPlan.Stage.PREPARE;
            }
            if (bot != null && driver != null) {
                MaterialPlan worldMaterials = BuildAnalyzer.analyze(plan.schematic(), level, plan.origin());
                BuildAnalyzer.BatchSelection selection = evaluateRemainingBatch(worldMaterials);
                activeBatch = (selection.ready()
                        || BuildAnalyzer.exceedsInventoryCapacity(plan.materials())
                        || BuildAnalyzer.exceedsInventoryCapacity(worldMaterials))
                        ? selection.batch() : null;
                activeBill = activeBatch != null
                        ? Map.copyOf(activeBatch.materials().required()) : initialBill;
            }
        } else if (vol.lightMissing() > 0 && currentStage != BuildPlan.Stage.LIGHT) {
            currentStage = plan.stages().contains(BuildPlan.Stage.LIGHT)
                    ? BuildPlan.Stage.LIGHT : BuildPlan.Stage.VERIFY;
        } else if (vol.isComplete()) {
            if (liveScaffolds > 0) {
                currentStage = BuildPlan.Stage.TEARDOWN;
            } else if (!siteCleaner.findBlocksToClearInBbox(plan, level, null, this::isPlannedOrPlacedScaffold).isEmpty()) {
                foreignInAir = true;
                currentStage = BuildPlan.Stage.PREPARE;
            }
        }
        boolean reallyDone = vol.isComplete() && liveScaffolds == 0 && !foreignInAir;
        persistPlan(reallyDone ? "COMPLETED" : "IN_PROGRESS");
        return "refreshed stage=" + currentStage
                + " matched=" + vol.matched() + "/" + vol.totalRequired()
                + " structuralMissing=" + vol.structuralMissing()
                + " lightMissing=" + vol.lightMissing()
                + " wrongBlocks=" + vol.wrongOrInconsistent()
                + " unprotected=" + vol.unprotectedCount()
                + (liveScaffolds > 0 ? " scaffolds=" + liveScaffolds : "")
                + (vol.firstWrongPos() != null ? " firstWrong=" + vol.firstWrongPos().toShortString() : "")
                + (vol.firstMissingPos() != null ? " firstMissing=" + vol.firstMissingPos().toShortString() : "");
    }

    private boolean canFoldScaffolds() {
        if (scaffoldPlan == null || scaffoldPlan.count() == 0) return false;
        var schematic = activeExecutionSchematic();
        if (schematic == null || plan.origin() == null) return false;
        int ox = plan.origin().getX(), oy = plan.origin().getY(), oz = plan.origin().getZ();
        for (ScaffoldCell cell : scaffoldPlan.cells()) {
            BlockPos p = cell.pos();
            if (p.getX() < ox - 1 || p.getX() > ox + schematic.widthX()
                    || p.getZ() < oz - 1 || p.getZ() > oz + schematic.lengthZ()
                    || p.getY() < oy || p.getY() > oy + schematic.heightY() - 1) {
                return false;
            }
        }
        return true;
    }

    private IStaticSchematic foldedSchematic() {
        if (foldedSchematic == null) {
            var fill = Block.byItem(scaffoldItem).defaultBlockState();
            foldedSchematic = ScaffoldPlanner.fold(activeExecutionSchematic(), scaffoldPlan.cells(), plan.origin(), fill);
        }
        return foldedSchematic;
    }

    private void recordPlacedScaffolds() {
        if (scaffoldPlan == null || scaffoldItem == null || bot == null) return;
        var block = Block.byItem(scaffoldItem);
        for (ScaffoldCell cell : scaffoldPlan.cells()) {
            if (level.getBlockState(cell.pos()).is(block)) {
                scaffoldLedger.record(cell.pos(), level.getGameTime());
            }
        }
    }

    public void markDirty(BlockPos pos) { if (verifier != null) verifier.markDirty(pos); }

    public void onBlockPlaced(BlockPos pos) {
        if (pos == null || plan == null || plan.schematic() == null || plan.origin() == null) return;
        if (verifier != null) verifier.markDirty(pos);
        Vec3i origin = plan.origin();
        int w = plan.schematic().widthX(), h = plan.schematic().heightY(), l = plan.schematic().lengthZ();
        int rx = pos.getX() - origin.getX(), ry = pos.getY() - origin.getY(), rz = pos.getZ() - origin.getZ();
        boolean trackedThrowaway = driver != null && driver.baritone() != null
                && driver.baritone().settings().isPlacedThrowaway(pos);
        if (!trackedThrowaway && (rx < -12 || rx >= w + 12 || ry < -4 || ry >= h + 12 || rz < -12 || rz >= l + 12)) {
            return;
        }
        boolean outside = rx < 0 || rx >= w || ry < 0 || ry >= h || rz < 0 || rz >= l;
        boolean auxiliaryInside = false;
        if (!outside) {
            var desired = plan.schematic().getDirect(rx, ry, rz);
            var current = level.getBlockState(pos);
            auxiliaryInside = desired == null || BuildAnalyzer.isIgnoredSchematicDecoration(desired)
                    || !BuildAnalyzer.statesMatch(current, desired);
        }
        if (outside || auxiliaryInside) {
            BlockPos imm = pos.immutable();
            boolean already = scaffoldLedger.remainingPositions().contains(imm);
            scaffoldLedger.record(imm, level.getGameTime());
            if (!already) persistPlan("IN_PROGRESS");
        } else {
            var store = com.player2.playerengine.structureprotection.PlayerPlacedBlockStore.get();
            if (store != null && level != null) {
                store.add(level.dimension().location().toString(), pos);
            }
        }
    }

    public String stage() {
        return currentStage != null ? currentStage.name() : (builder != null && builder.isActive() ? "LAYERS" : "VERIFY");
    }

    public String debugState() {
        String b = builder == null ? "none"
                : (builder.isActive() ? "active" : "inactive") + (builder.isPaused() ? "/paused" : "");
        return "stage=" + stage() + " builder=" + b + " mismatched=" + mismatched()
                + " scaffolds=" + scaffoldLedger.remainingCount()
                + (driver == null ? "" : " " + driver.pathingDebug());
    }

    public BuildPlan plan() { return plan; }
    public ScaffoldLedger scaffoldLedger() { return scaffoldLedger; }
    public int mismatched() { return verifier == null ? 0 : verifier.mismatched(); }
    public BuildVerifier verifier() { return verifier; }
    public void bindMemory(MemoryStore store) { this.memory = store; }
    public long[] remainingBits() { return verifier == null ? new long[0] : verifier.copyMismatchBits(); }
    public int lightMismatched() { return verifier == null ? 0 : verifier.lightMismatched(); }
    private int structuralMismatched() { return Math.max(0, mismatched() - lightMismatched()); }

    public BuildStatusReport statusReport() {
        int width = plan.schematic() == null ? 0 : plan.schematic().widthX();
        int height = plan.schematic() == null ? 0 : plan.schematic().heightY();
        int length = plan.schematic() == null ? 0 : plan.schematic().lengthZ();
        int total = verifier == null ? 0 : verifier.total();
        int mismatched = mismatched();
        int placed = Math.max(0, total - mismatched);
        int[] remainingByLayer = new int[height];
        int nextX = -1, nextY = -1, nextZ = -1;
        int[] remainingXYZ = new int[48];
        int remainingCount = 0;
        List<BlockPos> blocked = new ArrayList<>();
        if (verifier != null && width > 0) {
            long[] bits = verifier.copyMismatchBits();
            Vec3i origin = plan.origin();
            for (int y = 0; y < height; y++) {
                for (int z = 0; z < length; z++) {
                    for (int x = 0; x < width; x++) {
                        int i = x + width * (z + length * y);
                        if ((bits[i >>> 6] & (1L << (i & 63))) == 0) continue;
                        remainingByLayer[y]++;
                        if (remainingCount * 3 + 3 > remainingXYZ.length) {
                            remainingXYZ = Arrays.copyOf(remainingXYZ, remainingXYZ.length * 2);
                        }
                        remainingXYZ[remainingCount * 3] = x;
                        remainingXYZ[remainingCount * 3 + 1] = y;
                        remainingXYZ[remainingCount * 3 + 2] = z;
                        remainingCount++;
                        if (nextY < 0) {
                            nextX = origin.getX() + x;
                            nextY = origin.getY() + y;
                            nextZ = origin.getZ() + z;
                        }
                        if (blocked.size() < 16) {
                            BlockPos pos = new BlockPos(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                            if (!level.getBlockState(pos).isAir()) blocked.add(pos);
                        }
                    }
                }
            }
        }
        return new BuildStatusReport(stage(), placed, total, remainingByLayer,
                nextX, nextY, nextZ, blocked, lightMismatched(), Arrays.copyOf(remainingXYZ, remainingCount * 3));
    }

    private IStaticSchematic activeExecutionSchematic() {
        return activeBatch == null ? plan.schematic() : BuildAnalyzer.windowSchematic(plan.schematic(), activeBatch);
    }

    private int activeStructuralMismatched() {
        return activeBatch == null ? structuralMismatched()
                : (verifier == null ? 0 : verifier.batchStructuralMismatched(activeBatch));
    }

    private BuildResult completeActiveLayerBatch(int placed, int total, int mismatched) {
        if (verifier != null) {
            verifier.sweepLayerRange(0, verifier.height() - 1);
            mismatched = mismatched();
            placed = Math.max(0, total - mismatched);
        }
        if (activeStructuralMismatched() > 0) {
            BuildResult reroute = clearForeignIfPresent(placed, total, mismatched, "LAYERS");
            if (reroute != null) return reroute;
        }
        if (activeBatch != null && driver != null && plan.schematic() != null && level != null) {
            Map<String, Integer> have = driver.inventoryCounts();
            BuildAnalyzer.BatchSelection nextSelection = evaluateRemainingBatch(null);
            if (nextSelection.ready() && nextSelection.batch() != null
                    && (verifier == null || verifier.batchStructuralMismatched(nextSelection.batch()) > 0)) {
                return advanceToLayerBatch(nextSelection.batch(), placed, total, mismatched);
            }
            if (nextSelection.ready() && (nextSelection.batch() == null || structuralMismatched() > 0)
                    && structuralMismatched() > 0) {
                return advanceToLayerBatch(null, placed, total, mismatched);
            }
            if (!nextSelection.ready()) {
                BuildAnalyzer.LayerBatch nextBatch = nextSelection.batch() != null ? nextSelection.batch()
                        : BuildAnalyzer.selectNextLayerBatch(
                                plan.schematic(), level, plan.origin(), BuildAnalyzer.availableBuildStacks(bot));
                if (nextBatch != null) {
                    if (startMidSessionTeardownIfNeeded(BuildPlan.Stage.LAYERS)) {
                        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
                    }
                    Map<String, Integer> missingNext = !nextSelection.missing().isEmpty()
                            ? nextSelection.missing() : BuildAnalyzer.missing(nextBatch.materials(), have);
                    activeBill = Map.copyOf(nextBatch.materials().required());
                    if (builder != null && builder.isActive()) builder.onLostControl();
                    persistPlan("IN_PROGRESS");
                    Map<String, Integer> procurementMissing = BuildAnalyzer.normalizeForProcurement(missingNext, have);
                    AMCP.LOG.info("[AMCP] build batch complete; pausing for next={} missing={}",
                            nextBatch.label(), procurementMissing);
                    return new BuildResult(BuildResult.Status.PARTIAL, plan.schematicId(),
                            placed, total, mismatched, procurementMissing,
                            scaffoldLedger.recoveredCount(), scaffoldLedger.lostCount(),
                            "NEED_NEXT_BATCH_MATERIALS:" + nextBatch.label());
                }
            }
            activeBatch = null;
        }
        if (structuralMismatched() > 0 && driver != null && plan.schematic() != null && level != null) {
            return advanceToLayerBatch(null, placed, total, mismatched);
        }
        verifyLayers = 0;
        boolean hasLightStage = plan.stages().contains(BuildPlan.Stage.LIGHT);
        if (hasLightStage && plan.schematic() != null && level != null && plan.origin() != null) {
            activeBill = Map.copyOf(BuildAnalyzer.analyzeLights(plan.schematic(), level, plan.origin()).required());
        } else {
            activeBill = Map.of();
        }
        currentStage = hasLightStage ? BuildPlan.Stage.LIGHT : BuildPlan.Stage.VERIFY;
        persistPlan("IN_PROGRESS");
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    private BuildResult handleNeedLightMaterials(Map<String, Integer> missingLights,
                                               int placed, int total, int mismatched) {
        if (startMidSessionTeardownIfNeeded(BuildPlan.Stage.LIGHT)) {
            return BuildResult.running(plan.schematicId(), placed, total, mismatched);
        }
        Map<String, Integer> have = driver != null ? driver.inventoryCounts() : Map.of();
        Map<String, Integer> procurementMissing = BuildAnalyzer.normalizeForProcurement(missingLights, have);
        if (builder != null && builder.isActive()) builder.onLostControl();
        activeBill = Map.copyOf(missingLights);
        persistPlan("IN_PROGRESS");
        AMCP.LOG.info("[AMCP] LIGHT paused for missing light materials={}", procurementMissing);
        return new BuildResult(BuildResult.Status.PARTIAL, plan.schematicId(),
                placed, total, mismatched, procurementMissing,
                scaffoldLedger.recoveredCount(), scaffoldLedger.lostCount(),
                "NEED_LIGHT_MATERIALS");
    }

    private BuildResult advanceToLayerBatch(BuildAnalyzer.LayerBatch nextBatch, int placed, int total, int mismatched) {
        activeBatch = nextBatch;
        activeBill = nextBatch != null ? Map.copyOf(nextBatch.materials().required()) : initialBill;
        layersStarted = false;
        layersForeignCheckCooldown = 0;
        scaffoldPlan = null;
        scaffoldFolded = false;
        foldedSchematic = null;
        scaffoldIndex = 0;
        lastMismatched = -1;
        stallTicks = 0;
        currentStage = plan.stages().contains(BuildPlan.Stage.PREPARE)
                ? BuildPlan.Stage.PREPARE : BuildPlan.Stage.LAYERS;
        persistPlan("IN_PROGRESS");
        AMCP.LOG.info(nextBatch != null ? "[AMCP] advancing build batch schematic={} next={}"
                        : "[AMCP] advancing build to remaining full schematic={}",
                plan.schematicId(), nextBatch != null ? nextBatch.label() : null);
        return BuildResult.running(plan.schematicId(), placed, total, mismatched);
    }

    private boolean hasRemainingStrippableTargets() {
        if (plan == null || plan.schematic() == null || plan.origin() == null || level == null) return false;
        var schematic = plan.schematic();
        var origin = plan.origin();
        int minY = activeBatch != null ? Math.max(0, activeBatch.startLayerY()) : 0;
        int maxY = activeBatch != null ? Math.min(schematic.heightY() - 1, activeBatch.endLayerY())
                : schematic.heightY() - 1;
        for (int y = minY; y <= maxY; y++) {
            for (int z = 0; z < schematic.lengthZ(); z++) {
                for (int x = 0; x < schematic.widthX(); x++) {
                    if (activeBatch != null && !activeBatch.containsCell(x, y, z)) continue;
                    var desired = schematic.getDirect(x, y, z);
                    if (BuildAnalyzer.isIgnoredSchematicDecoration(desired)) continue;
                    if (BuildAnalyzer.unstrippedBlockCounterpart(desired.getBlock()) == null) continue;
                    BlockPos pos = new BlockPos(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    if (!BuildAnalyzer.statesMatch(level.getBlockState(pos), desired)) return true;
                }
            }
        }
        return false;
    }
}
