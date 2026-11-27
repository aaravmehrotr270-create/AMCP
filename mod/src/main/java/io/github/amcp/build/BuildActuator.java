package io.github.amcp.build;

import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;
import io.github.amcp.PuppetDriver;
import io.github.amcp.memory.BuildPlanMemory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.List;

/**
 * Kind.BUILD: resolve -> analyse -> materials -> site -> builder.build ->
 * BuildSession stages (vx1 §6.4). The session is ticked only from here, and the
 * BuildResult is the intent's typed result.
 */
public final class BuildActuator implements io.github.amcp.exec.Actuator {
    private final CharacterContext owner;

    private BuildSession session;
    private BuildResult last;
    private IntentResult failure;
    private String failureDetail = "";
    private String query = "";
    private ProjectionPublisher projectionPublisher;
    private BuildVerifier retainedVerifier;
    private String retainedStage = "LAYERS";
    private java.util.Map<String, Integer> pendingBuildMaterials = java.util.Map.of();
    private boolean storedPlansLoadedForProtection;
    private final List<BuildPlanMemory> pendingProtectionPlans = new ArrayList<>();

    public BuildActuator(CharacterContext owner) {
        this.owner = owner;
    }

    @Override
    public Intent.Kind kind() {
        return Intent.Kind.BUILD;
    }

    @Override
    public void start(Intent intent) {
        session = null;
        last = null;
        failure = null;
        failureDetail = "";
        Object memory = intent.args().get("memory");
        if (memory instanceof BuildPlanMemory resumed) {
            beginResume(intent, resumed);
        } else {
            beginFresh(intent);
        }
    }

    private void beginFresh(Intent intent) {
        query = stringArg(intent, "query", "");
        int x = intArg(intent, "x", Integer.MIN_VALUE);
        int y = intArg(intent, "y", Integer.MIN_VALUE);
        int z = intArg(intent, "z", Integer.MIN_VALUE);
        if (owner.body() == null || owner.driver() == null) {
            failure = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE || z == Integer.MIN_VALUE) {
            failure = IntentResult.failed(intent, "NO_SOURCE");
            return;
        }
        BuildService service = service();
        int batchLimit = BuildAnalyzer.availableBuildStacks(owner.body());
        BuildService.PlanOutcome outcome = service.prepare(query, new Vec3i(x, y, z),
                (ServerLevel) owner.body().level(), owner.driver().inventoryCounts(), true, batchLimit);
        if (!outcome.ok()) {
            String batchHint = outcome.batchLabel() != null && !outcome.batchLabel().isBlank()
                    ? " batch=" + outcome.batchLabel() + "(分批备料或持部分材料即可开工)" : "";
            if ("NO_MATERIALS".equals(outcome.failure().reason())) {
                failWithMissingMaterials(intent, mapFailure(intent, outcome.failure()),
                        outcome.failure().missingMaterials(), batchHint,
                        "rejected: NO_MATERIALS ", "rejected query=" + query);
                return;
            }
            failure = mapFailure(intent, outcome.failure());
            var detailMap = outcome.failure().missingMaterials();
            failureDetail = detailMap.toString() + batchHint;
            journal(io.github.amcp.snapshot.EventKind.BUILD_RESULT,
                    "rejected: " + outcome.failure().reason() + " " + detailMap,
                    java.util.Map.of("status", "rejected",
                            "reason", outcome.failure().reason()));
            io.github.amcp.AMCP.LOG.warn("[AMCP] build rejected query={} reason={} detail={}{}",
                    query, outcome.failure().reason(), detailMap, batchHint);
            return;
        }
        pendingBuildMaterials = java.util.Map.copyOf(
                outcome.plan().materials() != null ? outcome.plan().materials().required() : java.util.Map.of());
        beginSession(intent, outcome.plan(), null, null, outcome.plan().schematicId());
    }

    private void beginResume(Intent intent, BuildPlanMemory memory) {
        query = memory.query() != null && !memory.query().isBlank()
                ? memory.query() : memory.schematicId();
        BuildService service = service();
        var resolved = service.resolve(query);
        if (resolved.isEmpty()) {
            failure = IntentResult.failed(intent, "NO_SOURCE");
            return;
        }
        var schematic = resolved.get().schematic();
        MaterialPlan materials = BuildAnalyzer.analyze(schematic);
        Vec3i origin = new Vec3i(memory.x(), memory.y(), memory.z());
        BuildPlan plan = new BuildPlan(resolved.get().candidate().id(), origin, schematic, materials,
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.SCAFFOLD,
                        BuildPlan.Stage.LAYERS, BuildPlan.Stage.LIGHT, BuildPlan.Stage.VERIFY,
                        BuildPlan.Stage.TEARDOWN));
        ServerLevel worldLevel = owner.body() != null && owner.body().level() instanceof ServerLevel sl ? sl : null;
        BuildAnalyzer.VolumeCheckResult volumeCheck = worldLevel != null
                ? BuildAnalyzer.reconcileProjectionVolume(schematic, worldLevel, origin)
                : null;
        List<BlockPos> scaffolds = ScaffoldLedger.filterLiveScaffolds(
                memory.scaffoldPositions(), worldLevel, origin, schematic);
        boolean foreignInAir = worldLevel != null && volumeCheck != null && volumeCheck.isComplete()
                && scaffolds.isEmpty()
                && !BuildSiteCleaner.findForeignBlocksInBbox(
                        schematic, origin, worldLevel, null, pos -> false).isEmpty();
        BuildPlan.Stage resumeStage = BuildPlan.Stage.PREPARE;
        var progress = memory.progress();
        if (volumeCheck != null && volumeCheck.isComplete()) {
            resumeStage = resolveCompletedVolumeStage(memory, !scaffolds.isEmpty(), foreignInAir);
        } else if (progress != null && progress.stage() != null) {
            try {
                BuildPlan.Stage saved = BuildPlan.Stage.valueOf(progress.stage());
                if (saved == BuildPlan.Stage.LIGHT) {
                    boolean structDone = volumeCheck == null || volumeCheck.structuralMissing() == 0;
                    resumeStage = structDone ? BuildPlan.Stage.LIGHT : BuildPlan.Stage.PREPARE;
                } else if (saved == BuildPlan.Stage.VERIFY || saved == BuildPlan.Stage.TEARDOWN) {
                    if (volumeCheck == null) {
                        resumeStage = saved;
                    } else if (volumeCheck.structuralMissing() == 0 && volumeCheck.wrongOrInconsistent() == 0) {
                        resumeStage = BuildPlan.Stage.LIGHT;
                    } else {
                        resumeStage = BuildPlan.Stage.PREPARE;
                    }
                }
            } catch (IllegalArgumentException ignored) {
                resumeStage = BuildPlan.Stage.PREPARE;
            }
        }
        // §9.3 stage 2 / B6: a resume checks the bill the plan was accepted with.
        java.util.Map<String, Integer> bill = memory.progress() != null
                ? memory.progress().materials() : null;
        if (bill == null || bill.isEmpty()) {
            bill = plan.materials().required();
        }
        java.util.Map<String, Integer> have = owner.driver() == null
                ? java.util.Map.of() : owner.driver().inventoryCounts();
        MaterialPlan billPlan = new MaterialPlan(bill, plan.materials() == null ? 0 : plan.materials().totalBlocks());
        String batchHint = "";
        java.util.Map<String, Integer> rawDeficit;
        if (worldLevel != null && (resumeStage == BuildPlan.Stage.VERIFY || resumeStage == BuildPlan.Stage.TEARDOWN)) {
            rawDeficit = java.util.Map.of();
        } else if (worldLevel != null && resumeStage == BuildPlan.Stage.LIGHT) {
            MaterialPlan lightRemaining = BuildAnalyzer.analyzeLights(schematic, worldLevel, origin);
            rawDeficit = BuildAnalyzer.missing(lightRemaining, have);
        } else if (worldLevel != null) {
            MaterialPlan worldMaterials = BuildAnalyzer.analyze(schematic, worldLevel, origin);
            BuildAnalyzer.BatchSelection selection = BuildAnalyzer.evaluateBuildMaterials(
                    schematic, worldLevel, origin, worldMaterials, billPlan, have,
                    BuildAnalyzer.availableBuildStacks(owner.body()));
            if (selection.batchLabel() != null && !selection.batchLabel().isBlank()) {
                batchHint = " batch=" + selection.batchLabel() + "(分批备料或持部分材料即可继续)";
            }
            rawDeficit = selection.ready() ? java.util.Map.of() : selection.missing();
        } else {
            rawDeficit = BuildAnalyzer.missing(billPlan, have);
        }
        if (!rawDeficit.isEmpty()) {
            String resumeBatchHint = batchHint.replace("即可开工", "即可继续");
            failWithMissingMaterials(intent, IntentResult.failed(intent, "NO_MATERIALS"),
                    rawDeficit, resumeBatchHint,
                    "resume rejected: NO_MATERIALS ", "resume rejected id=" + memory.id());
            return;
        }
        pendingBuildMaterials = java.util.Map.copyOf(
                plan.materials() != null ? plan.materials().required() : billPlan.required());
        beginSession(intent, plan, resumeStage, scaffolds, memory.id());
    }

    private void failWithMissingMaterials(Intent intent, IntentResult mappedFailure,
                                          java.util.Map<String, Integer> rawMissing,
                                          String batchHint, String journalPrefix, String logSubject) {
        failure = mappedFailure;
        var have = owner.driver() == null ? java.util.Map.<String, Integer>of() : owner.driver().inventoryCounts();
        pendingBuildMaterials = java.util.Map.copyOf(rawMissing);
        java.util.Map<String, Integer> deficit = BuildAnalyzer.normalizeForProcurement(rawMissing, have);
        var raw = BuildAnalyzer.estimateRawMaterials(deficit);
        String chestHint = chestHintsFor(deficit);
        failureDetail = deficit.toString() + batchHint + (raw.isEmpty() ? "" : " raw_needed=" + raw) + chestHint;
        journal(io.github.amcp.snapshot.EventKind.BUILD_RESULT,
                journalPrefix + deficit,
                java.util.Map.of("status", "rejected", "reason", "NO_MATERIALS",
                        "missing", deficit.toString()));
        io.github.amcp.AMCP.LOG.warn("[AMCP] build {} NO_MATERIALS {}{}", logSubject, deficit, batchHint);
    }

    private void beginSession(Intent intent, BuildPlan plan, BuildPlan.Stage stage,
                              List<BlockPos> scaffolds, String planId) {
        PuppetDriver driver = owner.driver();
        if (driver == null || owner.body() == null) {
            failure = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        try {
            driver.allowWork(true, true);
            if (stage == BuildPlan.Stage.LAYERS) {
                driver.baritone().getBuilderProcess().build(
                        plan.schematicId(), plan.schematic(), plan.origin());
            }
            session = new BuildSession(plan, driver.baritone().getBuilderProcess(),
                    (ServerLevel) owner.body().level(), owner.body(), driver,
                    stage, scaffolds, planId, query);
            session.bindMemory(owner.memory());
        } catch (RuntimeException error) {
            failure = IntentResult.failed(intent, "ENGINE_ERROR");
            io.github.amcp.AMCP.LOG.warn("[AMCP] build start failed: {}", error.toString());
            return;
        }
        // §11.10: building at night does not start dark.
        BlockPos siteTorch = SiteLighting.ensure(owner.body(), plan);
        if (siteTorch != null) {
            journal(io.github.amcp.snapshot.EventKind.BUILD_STAGE,
                    "site torch placed at " + siteTorch.toShortString()
                            + " before the first block",
                    java.util.Map.of("stage", "LIGHT_SITE", "torch", siteTorch.toShortString(),
                            "schematic", plan.schematicId()));
        }
        journal(io.github.amcp.snapshot.EventKind.BUILD_STAGE, plan.schematicId()
                + " origin=" + plan.origin().getX() + "," + plan.origin().getY()
                + "," + plan.origin().getZ()
                + " total=" + (plan.materials() == null ? 0 : plan.materials().totalBlocks()),
                java.util.Map.of("stage", "STARTED", "schematic", plan.schematicId()));
        // Stage 4 PROJECT (vx1 §9.3/§9.5): publish the blueprint before the first
        // block is placed, derived from the verifier so ghost and truth cannot drift.
        BuildProjection projection = BuildProjection.capture(planId, plan,
                session.verifier(), (ServerLevel) owner.body().level());
        if (projection != null) {
            if (projectionPublisher != null) {
                projectionPublisher.clear((ServerLevel) owner.body().level());
            }
            projectionPublisher = new ProjectionPublisher(projection);
            retainedVerifier = session.verifier();
            retainedStage = session.stage();
            io.github.amcp.AMCP.LOG.info(
                    "[AMCP] projection published plan={} cells={} remaining={}",
                    planId, projection.cellCount(), projection.remainingCount());
        }
        io.github.amcp.AMCP.LOG.info("[AMCP] build started schematic={} total={}",
                plan.schematicId(),
                plan.materials() == null ? 0 : plan.materials().totalBlocks());
    }

    @Override
    public Status tick() {
        if (failure != null) return Status.FINISHED;
        BuildSession current = session;
        if (current == null) return Status.FINISHED;
        BuildResult result = current.tick();
        ProjectionPublisher publisher = projectionPublisher;
        if (publisher != null) {
            ServerLevel level = owner.body() == null ? null : (ServerLevel) owner.body().level();
            if (level != null) {
                publisher.tick(level, current.remainingBits(), current.stage(),
                        level.getGameTime());
            }
        }
        if (result.status() != BuildResult.Status.RUNNING) {
            current.restoreSettings();
            if (publisher != null) {
                ServerLevel level = owner.body() == null ? null
                        : (ServerLevel) owner.body().level();
                if (result.status() == BuildResult.Status.SUCCEEDED) {
                    publisher.clear(level);
                    projectionPublisher = null;
                    retainedVerifier = null;
                    pendingBuildMaterials = java.util.Map.of();
                } else {
                    retainedVerifier = current.verifier();
                    retainedStage = current.stage();
                    if (!result.missingMaterials().isEmpty()) {
                        pendingBuildMaterials = java.util.Map.copyOf(result.missingMaterials());
                    }
                }
            }
            last = result;
            journal(io.github.amcp.snapshot.EventKind.BUILD_RESULT, result.status()
                            + " placed=" + result.placed() + "/" + result.total()
                            + " mismatched=" + result.mismatched()
                            + " scaffoldsRecovered=" + result.scaffoldRecovered()
                            + " scaffoldsLost=" + result.scaffoldLost()
                            + (result.reason().isBlank() ? "" : " reason=" + result.reason()),
                    java.util.Map.of("status", result.status().name(),
                            "placed", result.placed(), "total", result.total(),
                            "mismatched", result.mismatched(),
                            "scaffoldsRecovered", result.scaffoldRecovered(),
                            "scaffoldsLost", result.scaffoldLost(),
                            "reason", result.reason()));
            io.github.amcp.AMCP.LOG.info("[AMCP] build finished status={} placed={}/{}"
                            + " mismatched={} scaffoldsRecovered={} scaffoldsLost={} reason={}",
                    result.status(), result.placed(), result.total(), result.mismatched(),
                    result.scaffoldRecovered(), result.scaffoldLost(), result.reason());
            session = null;
            return Status.FINISHED;
        }
        return Status.RUNNING;
    }

    @Override
    public void stop(String reason) {
        BuildSession current = session;
        if (current != null) {
            current.restoreSettings();
            try {
                current.persistPlan("IN_PROGRESS");
            } catch (Throwable error) {
                io.github.amcp.AMCP.LOG.warn("[AMCP] persist interrupted build failed: {}",
                        error.toString());
            }
            PuppetDriver driver = owner.driver();
            if (driver != null) {
                driver.baritone().getBuilderProcess().onLostControl();
            }
            journal(io.github.amcp.snapshot.EventKind.BUILD_RESULT,
                    "interrupted: " + reason,
                    java.util.Map.of("status", "interrupted", "reason", reason));
            io.github.amcp.AMCP.LOG.info("[AMCP] build interrupted: {}", reason);
            // Keep the projection visible across interruptions so the player & AI still see the site plan.
            retainedVerifier = current.verifier();
            retainedStage = current.stage();
            session = null;
        }
    }

    /** Keeps a paused/interrupted build projection alive and refreshed for online clients. */
    public void tickProjection(ServerLevel level) {
        ensureStructuresProtected(level);
        if (session != null || projectionPublisher == null || retainedVerifier == null || level == null) {
            return;
        }
        retainedVerifier.tick(level.getGameTime(), false);
        projectionPublisher.tick(level, retainedVerifier.copyMismatchBits(), retainedStage, level.getGameTime());
    }

    /** Syncs all non-cancelled building plans into global PlayerPlacedBlockStore once chunks load. */
    public void ensureStructuresProtected(ServerLevel level) {
        if (level == null) return;
        var memStore = owner.memory();
        if (memStore == null) return;
        if (!storedPlansLoadedForProtection) {
            storedPlansLoadedForProtection = true;
            pendingProtectionPlans.clear();
            pendingProtectionPlans.addAll(memStore.nonCancelledPlans());
        } else if (pendingProtectionPlans.isEmpty() || level.getGameTime() % 100 != 0) {
            return;
        }
        var it = pendingProtectionPlans.iterator();
        while (it.hasNext()) {
            BuildPlanMemory mem = it.next();
            BlockPos originPos = new BlockPos(mem.x(), mem.y(), mem.z());
            if (!level.isLoaded(originPos)) continue;
            String q = mem.query() != null && !mem.query().isBlank() ? mem.query() : mem.schematicId();
            var resolved = service().resolve(q);
            if (resolved.isPresent()) {
                BuildAnalyzer.reconcileProjectionVolume(
                        resolved.get().schematic(), level, new Vec3i(mem.x(), mem.y(), mem.z()));
            }
            it.remove();
        }
    }

    /** Explicitly removes any retained projection (runtime disposal or cancelled plan). */
    public void clearProjection(ServerLevel level) {
        if (projectionPublisher != null) {
            projectionPublisher.clear(level);
            projectionPublisher = null;
        }
        retainedVerifier = null;
        pendingBuildMaterials = java.util.Map.of();
    }

    /**
     * Rescans the active or saved projection against the live world: evicts inconsistent
     * cells from block protection, updates projection packets, and reverts stage to PREPARE/LIGHT
     * if rework or damaged blocks are detected.
     */
    public String refreshProjection(ServerLevel level) {
        if (level == null) return "no world level";
        BuildSession active = session;
        if (active != null) {
            String msg = active.refreshProjection();
            if (projectionPublisher != null) {
                projectionPublisher.forceFullResync();
                projectionPublisher.tick(level, active.remainingBits(), active.stage(), level.getGameTime());
            }
            retainedVerifier = active.verifier();
            retainedStage = active.stage();
            journal(io.github.amcp.snapshot.EventKind.BUILD_STAGE, msg,
                    java.util.Map.of("stage", "REFRESH", "schematic", active.plan().schematicId()));
            return msg;
        }
        var store = owner.memory();
        BuildPlanMemory mem = store == null ? null : store.activePlan().orElse(null);
        if (mem == null) return "no active or resumable projection";
        String q = mem.query() != null && !mem.query().isBlank() ? mem.query() : mem.schematicId();
        var resolved = service().resolve(q);
        if (resolved.isEmpty()) return "projection source missing: " + q;
        var schematic = resolved.get().schematic();
        Vec3i origin = new Vec3i(mem.x(), mem.y(), mem.z());
        var vol = BuildAnalyzer.reconcileProjectionVolume(schematic, level, origin);
        if (retainedVerifier == null) {
            retainedVerifier = new BuildVerifier(schematic, origin, level);
        } else {
            retainedVerifier.rescanFull();
        }
        List<BlockPos> liveScaffolds = ScaffoldLedger.filterLiveScaffolds(
                mem.scaffoldPositions(), level, origin, schematic);
        List<BuildPlanMemory.Pos> prunedPos = new ArrayList<>(liveScaffolds.size());
        for (BlockPos p : liveScaffolds) prunedPos.add(new BuildPlanMemory.Pos(p.getX(), p.getY(), p.getZ()));
        String prunedScaffoldJson = BuildPlanMemory.serializeScaffolds(prunedPos);
        boolean foreignInAir = vol.isComplete() && liveScaffolds.isEmpty()
                && !BuildSiteCleaner.findForeignBlocksInBbox(
                        schematic, origin, level, null, pos -> false).isEmpty();
        BuildPlan.Stage nextStage = BuildPlan.Stage.PREPARE;
        var prog = mem.progress();
        if (vol.isComplete()) {
            nextStage = resolveCompletedVolumeStage(mem, !liveScaffolds.isEmpty(), foreignInAir);
        } else if (!vol.needsStructuralRework()) {
            nextStage = BuildPlan.Stage.LIGHT;
        } else if (prog != null && prog.stage() != null) {
            try {
                BuildPlan.Stage saved = BuildPlan.Stage.valueOf(prog.stage());
                if (saved == BuildPlan.Stage.SCAFFOLD || saved == BuildPlan.Stage.LAYERS) {
                    nextStage = saved;
                }
            } catch (IllegalArgumentException ignored) {
                nextStage = BuildPlan.Stage.PREPARE;
            }
        }
        retainedStage = nextStage.name();
        java.util.Map<String, Integer> bill = prog != null && prog.materials() != null
                ? prog.materials() : BuildAnalyzer.analyze(schematic).required();
        boolean reallyDone = vol.isComplete() && liveScaffolds.isEmpty() && !foreignInAir;
        String newProgressJson = BuildPlanMemory.serializeProgress(
                reallyDone ? "COMPLETED" : "IN_PROGRESS",
                retainedStage,
                vol.matched(),
                vol.totalRequired(),
                0,
                bill);
        store.savePlan(new BuildPlanMemory(
                mem.id(), mem.schematicId(), mem.query(),
                mem.x(), mem.y(), mem.z(),
                newProgressJson, prunedScaffoldJson, System.currentTimeMillis()));
        BuildPlan plan = new BuildPlan(resolved.get().candidate().id(), origin, schematic,
                BuildAnalyzer.analyze(schematic),
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.SCAFFOLD,
                        BuildPlan.Stage.LAYERS, BuildPlan.Stage.LIGHT, BuildPlan.Stage.VERIFY,
                        BuildPlan.Stage.TEARDOWN));
        BuildProjection projection = BuildProjection.capture(mem.id(), plan, retainedVerifier, level);
        if (projection != null) {
            if (projectionPublisher != null) {
                projectionPublisher.clear(level);
            }
            projectionPublisher = new ProjectionPublisher(projection);
            projectionPublisher.forceFullResync();
            projectionPublisher.tick(level, retainedVerifier.copyMismatchBits(), retainedStage, level.getGameTime());
        }
        String msg = "refreshed schematic=" + mem.schematicId()
                + " stage=" + retainedStage
                + " matched=" + vol.matched() + "/" + vol.totalRequired()
                + " structuralMissing=" + vol.structuralMissing()
                + " lightMissing=" + vol.lightMissing()
                + " wrongBlocks=" + vol.wrongOrInconsistent()
                + " unprotected=" + vol.unprotectedCount()
                + (!liveScaffolds.isEmpty() ? " scaffolds=" + liveScaffolds.size() : "")
                + (vol.firstWrongPos() != null ? " firstWrong=" + vol.firstWrongPos().toShortString() : "")
                + (vol.firstMissingPos() != null ? " firstMissing=" + vol.firstMissingPos().toShortString() : "");
        journal(io.github.amcp.snapshot.EventKind.BUILD_STAGE, msg,
                java.util.Map.of("stage", "REFRESH", "schematic", mem.schematicId()));
        return msg;
    }

    private static BuildPlan.Stage resolveCompletedVolumeStage(
            BuildPlanMemory mem, boolean hasScaffolds, boolean foreignInAir) {
        if (hasScaffolds) return BuildPlan.Stage.TEARDOWN;
        if (foreignInAir) return BuildPlan.Stage.PREPARE;
        var prog = mem == null ? null : mem.progress();
        if (prog != null && prog.stage() != null) {
            try {
                BuildPlan.Stage saved = BuildPlan.Stage.valueOf(prog.stage());
                if (saved == BuildPlan.Stage.VERIFY || saved == BuildPlan.Stage.TEARDOWN) {
                    return saved;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return BuildPlan.Stage.VERIFY;
    }

    /** Returns item IDs (plus raw ingredients) needed for the active or paused build so bulk store preserves them. */
    public java.util.Set<String> protectedBuildItemIds(BuildPlanMemory memoryPlan, ServerLevel level) {
        java.util.Map<String, Integer> combined = new java.util.LinkedHashMap<>();
        BuildSession active = session;
        if (active != null && active.plan() != null) {
            var plan = active.plan();
            MaterialPlan remaining = plan.schematic() != null && level != null
                    ? BuildAnalyzer.analyze(plan.schematic(), level, plan.origin())
                    : plan.materials();
            if (remaining != null && remaining.required() != null) {
                combined.putAll(remaining.required());
            }
        }
        if (memoryPlan != null) {
            var progress = memoryPlan.progress();
            if (progress != null && progress.materials() != null && !"COMPLETED".equalsIgnoreCase(progress.status())) {
                progress.materials().forEach((k, v) -> {
                    if (v != null && v > 0) combined.merge(k, v, Integer::max);
                });
            }
            if (level != null && (progress == null || !"COMPLETED".equalsIgnoreCase(progress.status()))) {
                String q = memoryPlan.query() != null && !memoryPlan.query().isBlank()
                        ? memoryPlan.query() : memoryPlan.schematicId();
                if (q != null && !q.isBlank()) {
                    var resolved = service().resolve(q);
                    if (resolved.isPresent()) {
                        MaterialPlan remaining = BuildAnalyzer.analyze(
                                resolved.get().schematic(), level,
                                new Vec3i(memoryPlan.x(), memoryPlan.y(), memoryPlan.z()));
                        remaining.required().forEach((k, v) -> {
                            if (v != null && v > 0) combined.merge(k, v, Integer::max);
                        });
                    }
                }
            }
        }
        if (pendingBuildMaterials != null && !pendingBuildMaterials.isEmpty()) {
            pendingBuildMaterials.forEach((k, v) -> {
                if (v != null && v > 0) combined.merge(k, v, Integer::max);
            });
        }
        return BuildAnalyzer.expandProtectedWithRaw(combined);
    }

    @Override
    public IntentResult evaluate(Intent intent) {
        if (failure != null) return failure;
        BuildResult result = last;
        if (result == null) return IntentResult.unknown(intent, "no build result");
        return switch (result.status()) {
            case SUCCEEDED -> IntentResult.succeeded(intent, "placed=" + result.placed()
                    + "/" + result.total() + " mismatched=" + result.mismatched()
                    + " scaffoldsLost=" + result.scaffoldLost());
            case PARTIAL -> IntentResult.partial(intent, result.placed(), result.total(),
                    result.reason().isBlank() ? "INCOMPLETE" : result.reason());
            case FAILED -> IntentResult.failed(intent,
                    result.reason().isBlank() ? "ENGINE_ERROR" : result.reason());
            case PREEMPTED -> IntentResult.failed(intent, "PREEMPTED");
            case RUNNING, UNKNOWN -> IntentResult.unknown(intent, "still running");
        };
    }

    /** Live session, or null when nothing is building. */
    public BuildSession session() {
        return session;
    }

    /** Records a bot-placed block in the active session or paused resumable build plan's scaffold ledger. */
    public void onBlockPlaced(BlockPos pos) {
        if (pos == null) return;
        BuildSession active = session;
        if (active != null) {
            active.onBlockPlaced(pos);
            return;
        }
        var store = owner.memory();
        if (store == null) return;
        var planOpt = store.activePlan();
        if (planOpt.isEmpty()) return;
        BuildPlanMemory mem = planOpt.get();
        String q = mem.query() != null && !mem.query().isBlank() ? mem.query() : mem.schematicId();
        var resolved = service().resolve(q);
        if (resolved.isEmpty()) return;
        var schematic = resolved.get().schematic();
        int rx = pos.getX() - mem.x();
        int ry = pos.getY() - mem.y();
        int rz = pos.getZ() - mem.z();
        boolean trackedThrowaway = owner.driver() != null && owner.driver().baritone() != null
                && owner.driver().baritone().settings().isPlacedThrowaway(pos);
        if (!trackedThrowaway && (rx < -12 || rx >= schematic.widthX() + 12
                || ry < -4 || ry >= schematic.heightY() + 12
                || rz < -12 || rz >= schematic.lengthZ() + 12)) {
            return;
        }
        if (rx >= 0 && rx < schematic.widthX() && ry >= 0 && ry < schematic.heightY() && rz >= 0 && rz < schematic.lengthZ()
                && owner.body() != null && owner.body().level() instanceof ServerLevel sl) {
            var desired = schematic.getDirect(rx, ry, rz);
            if (desired != null && !BuildAnalyzer.isIgnoredSchematicDecoration(desired)
                    && BuildAnalyzer.statesMatch(sl.getBlockState(pos), desired)) {
                var blockStore = com.player2.playerengine.structureprotection.PlayerPlacedBlockStore.get();
                if (blockStore != null && !desired.isAir()) {
                    blockStore.add(sl.dimension().location().toString(), pos);
                }
                return;
            }
        }
        List<BuildPlanMemory.Pos> updated = new ArrayList<>(mem.scaffoldPositions());
        BuildPlanMemory.Pos entry = new BuildPlanMemory.Pos(pos.getX(), pos.getY(), pos.getZ());
        if (!updated.contains(entry)) {
            updated.add(entry);
            store.savePlan(new BuildPlanMemory(mem.id(), mem.schematicId(), mem.query(),
                    mem.x(), mem.y(), mem.z(), mem.progressJson(),
                    BuildPlanMemory.serializeScaffolds(updated), System.currentTimeMillis()));
        }
    }

    /** Projection publisher state for /amcp debug. */
    public String projectionState() {
        ProjectionPublisher publisher = projectionPublisher;
        return publisher == null ? "none" : publisher.debugState();
    }

    /** Last finished build result of this actuator (null before the first). */
    public BuildResult lastResult() {
        return last;
    }

    /** One line for /amcp debug and the mind's build_status tool. */
    public String statusLine() {
        BuildSession active = session;
        if (active != null) {
            BuildPlan plan = active.plan();
            return "active " + active.debugState() + " schematic=" + plan.schematicId()
                    + " origin=" + plan.origin().getX() + "," + plan.origin().getY()
                    + "," + plan.origin().getZ();
        }
        if (failure != null) {
            return failure.summary() + (failureDetail.isBlank() ? "" : " " + failureDetail);
        }
        BuildResult result = last;
        if (result == null) return "none";
        String chestHint = !result.missingMaterials().isEmpty()
                ? chestHintsFor(result.missingMaterials()) : "";
        return result.status() + " schematic=" + result.schematicId()
                + " placed=" + result.placed() + "/" + result.total()
                + " mismatched=" + result.mismatched()
                + (result.reason().isBlank() ? "" : " reason=" + result.reason())
                + (result.missingMaterials().isEmpty() ? "" : " missing=" + result.missingMaterials())
                + chestHint;
    }

    /** Formats remembered chest coordinates that contain any of the needed items. */
    public String chestHintsFor(java.util.Map<String, Integer> neededItems) {
        return formatChestHints(owner.memory(), neededItems);
    }

    public static String formatChestHints(io.github.amcp.memory.MemoryStore store,
                                          java.util.Map<String, Integer> neededItems) {
        if (store == null || neededItems == null || neededItems.isEmpty()) return "";
        var containers = store.containers();
        if (containers == null || containers.isEmpty()) return "";
        java.util.List<String> hits = new java.util.ArrayList<>();
        for (var container : containers) {
            if (container.contents() == null || container.contents().isEmpty()) continue;
            java.util.List<String> matched = new java.util.ArrayList<>();
            for (var e : neededItems.entrySet()) {
                if (e.getValue() == null || e.getValue() <= 0) continue;
                String shortKey = e.getKey().startsWith("minecraft:")
                        ? e.getKey().substring("minecraft:".length()) : e.getKey();
                int count = 0;
                for (var itemEntry : container.contents().entrySet()) {
                    if (itemEntry.getValue() == null || itemEntry.getValue() <= 0) continue;
                    String ck = itemEntry.getKey();
                    String ckShort = ck.startsWith("minecraft:")
                            ? ck.substring("minecraft:".length()) : ck;
                    if (shortKey.equals(ckShort) || shortKey.equals(ck)) {
                        count += itemEntry.getValue();
                    }
                }
                if (count > 0) matched.add(shortKey + "=" + count);
            }
            if (!matched.isEmpty()) {
                hits.add("@(" + container.x() + "," + container.y() + "," + container.z() + "):"
                        + String.join(",", matched));
                if (hits.size() >= 3) break;
            }
        }
        return hits.isEmpty() ? "" : " chests=" + hits;
    }

    private IntentResult mapFailure(Intent intent, BuildResult result) {
        if (result == null) return IntentResult.failed(intent, "ENGINE_ERROR");
        if (result.status() == BuildResult.Status.PARTIAL) {
            return IntentResult.partial(intent, result.placed(), result.total(),
                    result.reason().isBlank() ? "INCOMPLETE" : result.reason());
        }
        return IntentResult.failed(intent,
                result.reason().isBlank() ? "ENGINE_ERROR" : result.reason());
    }

    private BuildService cachedService;

    private BuildService service() {
        if (cachedService == null) {
            var server = owner.body() == null ? null : owner.body().getServer();
            java.nio.file.Path library = server == null ? null
                    : server.getServerDirectory().resolve("amcp").resolve("schematics");
            cachedService = new BuildService(new SchematicResolver(library));
        }
        return cachedService;
    }

    private void journal(io.github.amcp.snapshot.EventKind kind, String detail,
                         java.util.Map<String, Object> data) {
        owner.journal().append(owner.tick(), kind, detail, data);
    }

    private static String stringArg(Intent intent, String key, String fallback) {
        Object value = intent.args().get(key);
        return value == null ? fallback : String.valueOf(value);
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
