package io.github.amcp.build;

import io.github.amcp.AMCP;
import io.github.amcp.BedSupport;
import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;
import io.github.amcp.PuppetDriver;
import io.github.amcp.ServerQueryBridge;
import io.github.amcp.memory.BuildPlanMemory;
import io.github.amcp.snapshot.EventKind;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Per-character build orchestration facade: schematic listing, material/batch estimation,
 * origin resolution, tool/command build & resume submission via {@link ServerQueryBridge},
 * and projection refresh.
 */
public final class BuildCoordinator {
    private record BuildRequest(String query, int x, int y, int z,
                                String direction, int distance, boolean relative) {
    }

    private final CharacterContext owner;
    private final BuildActuator buildActuator;
    private final ServerQueryBridge queryBridge;
    private final Path schematicLibrary;
    private final BooleanSupplier readyCheck;
    private final Function<Intent, IntentResult> submitter;
    private final Supplier<ServerPlayer> lastChatSpeaker;
    private final Supplier<BuildPlanMemory> resumablePlanGetter;
    private final Consumer<BuildPlanMemory> resumablePlanSetter;
    private final Runnable clearResumableFollow;
    private final Runnable clearResumeNotices;

    private BuildService cachedService;

    public BuildCoordinator(CharacterContext owner,
                            BuildActuator buildActuator,
                            ServerQueryBridge queryBridge,
                            Path schematicLibrary,
                            BooleanSupplier readyCheck,
                            Function<Intent, IntentResult> submitter,
                            Supplier<ServerPlayer> lastChatSpeaker,
                            Supplier<BuildPlanMemory> resumablePlanGetter,
                            Consumer<BuildPlanMemory> resumablePlanSetter,
                            Runnable clearResumableFollow,
                            Runnable clearResumeNotices) {
        this.owner = owner;
        this.buildActuator = buildActuator;
        this.queryBridge = queryBridge;
        this.schematicLibrary = schematicLibrary;
        this.readyCheck = readyCheck;
        this.submitter = submitter;
        this.lastChatSpeaker = lastChatSpeaker;
        this.resumablePlanGetter = resumablePlanGetter;
        this.resumablePlanSetter = resumablePlanSetter;
        this.clearResumableFollow = clearResumableFollow;
        this.clearResumeNotices = clearResumeNotices;
    }

    private BuildService service() {
        if (cachedService == null) {
            cachedService = new BuildService(new SchematicResolver(schematicLibrary));
        }
        return cachedService;
    }

    /** Non-blocking server-queued build request (e.g. `/amcp build start`). */
    public String requestBuild(String query, int x, int y, int z) {
        clearResumableFollow.run();
        if (!readyCheck.getAsBoolean() || owner.driver() == null) return "build rejected: not ready";
        BuildRequest req = new BuildRequest(query == null ? "" : query, x, y, z, "", 0, false);
        queryBridge.enqueue(() -> executeStartBuild(req));
        AMCP.LOG.info("[AMCP] build queued query={} origin={},{},{}", query, x, y, z);
        return "build queued at " + x + "," + y + "," + z;
    }

    /** Tool-thread entry: runs build preparation on server thread and returns synchronous outcome. */
    public String startBuildFromTool(String query, int x, int y, int z) {
        clearResumableFollow.run();
        ServerPlayer body = owner.body();
        if (!readyCheck.getAsBoolean() || owner.driver() == null || body == null) {
            return "build rejected: not ready";
        }
        BuildRequest req = new BuildRequest(query == null ? "" : query, x, y, z, "", 0, false);
        AMCP.LOG.info("[AMCP] build queued (tool) query={} origin={},{},{}", query, x, y, z);
        return queryBridge.await(body.getServer(), "startBuild:" + req.query(),
                () -> executeStartBuild(req), 6_000L, "build queued at " + x + "," + y + "," + z);
    }

    /** Tool-thread entry: picks a ground-snapped build origin in a player-relative direction. */
    public String startBuildNearPlayerFromTool(String query, String direction, int distance) {
        clearResumableFollow.run();
        ServerPlayer body = owner.body();
        if (!readyCheck.getAsBoolean() || owner.driver() == null || body == null) {
            return "build rejected: not ready";
        }
        String dir = direction == null ? "front" : direction;
        BuildRequest req = new BuildRequest(query == null ? "" : query, 0, Integer.MIN_VALUE, 0,
                dir, distance, true);
        AMCP.LOG.info("[AMCP] relative build queued (tool) query={} dir={} dist={}",
                query, direction, distance);
        return queryBridge.await(body.getServer(), "startBuildNear:" + req.query(),
                () -> executeStartBuild(req), 6_000L, "build queued near player (" + dir + ")");
    }

    private String executeStartBuild(BuildRequest request) {
        clearResumeNotices.run();
        BlockPos resolvedOrigin = resolveBuildOrigin(request);
        Intent intent = Intent.autonomous(Intent.Kind.BUILD, "mind.build",
                Map.of("query", request.query(),
                        "x", resolvedOrigin.getX(),
                        "y", resolvedOrigin.getY(),
                        "z", resolvedOrigin.getZ()),
                "region matches schematic", Intent.deadlineFor(Intent.Kind.BUILD, owner.tick()));
        IntentResult result = submitter.apply(intent);
        if (!result.isAccepted()) {
            AMCP.LOG.warn("[AMCP] build submit rejected query={} result={}",
                    request.query(), result.summary());
            owner.journal().append(owner.tick(), EventKind.BUILD_RESULT,
                    "refused: " + result.summary(), Map.of("status", "refused"));
            return "build refused: " + result.summary();
        }
        return buildActuator.session() != null
                ? "build started: " + buildActuator.statusLine() + " (projection active)"
                : "build failed: " + buildActuator.statusLine();
    }

    /** Non-blocking resume path (queues onto the next server tick). */
    public String resumeBuild() {
        BuildPlanMemory mem = findResumablePlan();
        if (mem == null) return "no resumable build plan";
        resumablePlanSetter.accept(null);
        clearResumeNotices.run();
        queryBridge.enqueue(() -> executeResumeBuild(mem));
        AMCP.LOG.info("[AMCP] build resume queued schematic={}", mem.schematicId());
        return "build resume queued: " + mem.schematicId();
    }

    /** Tool-thread resume entry: awaits server-thread prepare outcome. */
    public String resumeBuildFromTool() {
        BuildPlanMemory mem = findResumablePlan();
        if (mem == null) return "no resumable build plan";
        ServerPlayer body = owner.body();
        if (!readyCheck.getAsBoolean() || owner.driver() == null || body == null) {
            return "resume rejected: not ready";
        }
        resumablePlanSetter.accept(null);
        clearResumeNotices.run();
        AMCP.LOG.info("[AMCP] build resume queued (tool) schematic={}", mem.schematicId());
        return queryBridge.await(body.getServer(), "resumeBuild:" + mem.schematicId(),
                () -> executeResumeBuild(mem), 5_000L, "build resume queued: " + mem.schematicId());
    }

    private BuildPlanMemory findResumablePlan() {
        BuildPlanMemory mem = resumablePlanGetter.get();
        if (mem == null && owner.memory() != null) {
            mem = owner.memory().activePlan().orElse(null);
        }
        return mem;
    }

    private String executeResumeBuild(BuildPlanMemory resume) {
        Intent intent = Intent.autonomous(Intent.Kind.BUILD, "mind.build.resume",
                Map.of("memory", resume), "region matches schematic",
                Intent.deadlineFor(Intent.Kind.BUILD, owner.tick()));
        IntentResult result = submitter.apply(intent);
        if (!result.isAccepted()) {
            resumablePlanSetter.accept(resume);
            AMCP.LOG.warn("[AMCP] build resume rejected id={} result={}",
                    resume.id(), result.summary());
            return "resume refused: " + result.summary();
        }
        if (buildActuator.session() == null) {
            resumablePlanSetter.accept(resume);
            return "resume failed: " + buildActuator.statusLine();
        }
        owner.speak("继续建造 " + resume.schematicId(), 0);
        owner.journal().append(owner.tick(), EventKind.PLAN_RESUMABLE,
                "resumed plan " + resume.id(),
                Map.of("id", resume.id(), "schematic", resume.schematicId()));
        return "resume started: " + buildActuator.statusLine() + " (projection active)";
    }

    public String refreshBuildProjection() {
        ServerPlayer body = owner.body();
        ServerLevel sl = body != null && body.level() instanceof ServerLevel level ? level : null;
        String result = buildActuator.refreshProjection(sl);
        var store = owner.memory();
        if (store != null && buildActuator.session() == null) {
            store.activePlan().ifPresent(resumablePlanSetter);
        }
        return result;
    }

    public String refreshBuildProjectionFromTool() {
        ServerPlayer body = owner.body();
        if (!readyCheck.getAsBoolean() || owner.driver() == null || body == null) {
            return "refresh failed: not ready";
        }
        return queryBridge.await(body.getServer(), "refreshProjection",
                this::refreshBuildProjection, 5_000L, "projection refresh queued");
    }

    public String listSchematics(String query, int limit) {
        var candidates = service().listCandidatesWithOnline(query, limit);
        if (candidates.isEmpty()) {
            return "no schematic matches \"" + (query == null ? "" : query) + "\"";
        }
        PuppetDriver driver = owner.driver();
        Map<String, Integer> inv = driver == null ? Map.of() : driver.inventoryCounts();
        StringBuilder out = new StringBuilder();
        for (var candidate : candidates) {
            var s = candidate.schematic();
            var bill = BuildAnalyzer.analyze(s);
            var procurementTotal = BuildAnalyzer.normalizeForProcurement(bill.required(), inv);
            var rawMissing = BuildAnalyzer.missing(bill, inv);
            var missing = BuildAnalyzer.normalizeForProcurement(rawMissing, inv);
            var rawHint = BuildAnalyzer.estimateRawMaterials(missing);
            String title = OnlineSchematicSource.readTitle(candidate.candidate().path());
            out.append(candidate.candidate().id());
            if (!title.isBlank()) {
                out.append(" title=\"").append(title).append('"');
            }
            out.append(" source=").append(candidate.candidate().source())
                    .append(" size=").append(s.widthX()).append('x').append(s.heightY()).append('x').append(s.lengthZ())
                    .append(" blocks=").append(bill.totalBlocks())
                    .append(" materials=").append(summarizeMaterialMap(procurementTotal, 12));
            if (BuildAnalyzer.exceedsInventoryCapacity(bill)) {
                var batch1 = BuildAnalyzer.selectNextLayerBatch(
                        s, null, null, BuildAnalyzer.DEFAULT_BATCH_STACK_LIMIT);
                if (batch1 != null) {
                    var b1RawMissing = BuildAnalyzer.missing(batch1.materials(), inv);
                    var b1Missing = BuildAnalyzer.normalizeForProcurement(b1RawMissing, inv);
                    out.append(" batched=true(").append(batch1.label()).append(')');
                    if (b1Missing.isEmpty()) {
                        out.append(" first_batch_ready=true");
                    } else {
                        out.append(" first_batch_missing=").append(summarizeMaterialMap(b1Missing, 10));
                        String chests = buildActuator.chestHintsFor(b1Missing);
                        if (!chests.isBlank()) out.append(chests);
                    }
                }
            }
            if (missing.isEmpty()) {
                out.append(" ready=true");
            } else {
                out.append(" missing=").append(summarizeMaterialMap(missing, 12));
                if (!rawHint.isEmpty()) out.append(" raw_needed=").append(summarizeMaterialMap(rawHint, 12));
            }
            out.append('\n');
        }
        return out.toString();
    }

    public String buildStatus() {
        BuildSession active = buildActuator.session();
        if (active != null) return active.statusReport().toText();
        String actuatorLine = buildActuator.statusLine();
        BuildPlanMemory resumable = findResumablePlan();
        if (resumable != null) {
            resumablePlanSetter.accept(resumable);
        }
        String resumableLine = null;
        if (resumable != null) {
            var prog = resumable.progress();
            String stage = prog != null ? prog.stage() : "UNKNOWN";
            String counts = prog != null && prog.total() > 0
                    ? " placed=" + prog.placed() + "/" + prog.total() : "";
            resumableLine = "resumable schematic=" + resumable.schematicId()
                    + " stage=" + stage + counts;
        }
        if (actuatorLine.startsWith("FAILED") || actuatorLine.startsWith("PARTIAL")) {
            return resumableLine == null ? actuatorLine : actuatorLine + " | " + resumableLine;
        }
        return resumableLine != null ? resumableLine : actuatorLine;
    }

    public BuildStatusReport buildStatusReport() {
        BuildSession active = buildActuator.session();
        return active == null ? null : active.statusReport();
    }

    public Set<String> protectedBuildItemIds() {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return Set.of();
        if (body.getServer().isSameThread()) {
            return computeActiveBuildProtectedItemIds();
        }
        Set<String> ids = queryBridge.await(body.getServer(), "buildProtectedItems",
                this::computeActiveBuildProtectedItemIds, 2_000L, Set.of());
        return ids == null ? Set.of() : ids;
    }

    private Set<String> computeActiveBuildProtectedItemIds() {
        ServerPlayer body = owner.body();
        ServerLevel level = body != null && body.level() instanceof ServerLevel sl ? sl : null;
        BuildPlanMemory mem = findResumablePlan();
        return buildActuator.protectedBuildItemIds(mem, level);
    }

    private BlockPos resolveBuildOrigin(BuildRequest request) {
        if (!request.relative() && !(request.x() == 0 && request.y() == 0 && request.z() == 0)) {
            return new BlockPos(request.x(), request.y(), request.z());
        }
        ServerPlayer bot = owner.body();
        ServerPlayer anchor = lastChatSpeaker.get();
        if (anchor == null && bot != null) {
            anchor = BedSupport.nearestHost(bot, Double.MAX_VALUE);
        }
        if (anchor == null) anchor = bot;
        if (anchor == null) {
            return new BlockPos(request.x(), request.y() == Integer.MIN_VALUE ? 64 : request.y(), request.z());
        }
        int dist = Math.max(3, Math.min(request.distance() <= 0 ? 4 : request.distance(), 24));
        String dir = request.direction() == null ? "front" : request.direction().toLowerCase(Locale.ROOT);
        double dx = 0.0;
        double dz = 0.0;
        Vec3 fwd = anchor.getLookAngle();
        double fh = Math.hypot(fwd.x, fwd.z);
        double fx = fh > 1.0e-4 ? fwd.x / fh : 1.0;
        double fz = fh > 1.0e-4 ? fwd.z / fh : 0.0;
        if (dir.contains("东") || dir.contains("east")) {
            dx = 1.0;
        } else if (dir.contains("西") || dir.contains("west")) {
            dx = -1.0;
        } else if (dir.contains("南") || dir.contains("south")) {
            dz = 1.0;
        } else if (dir.contains("北") || dir.contains("north")) {
            dz = -1.0;
        } else if (dir.contains("后") || dir.contains("back") || dir.contains("behind")) {
            dx = -fx;
            dz = -fz;
        } else if (dir.contains("左") || dir.contains("left")) {
            dx = fz;
            dz = -fx;
        } else if (dir.contains("右") || dir.contains("right")) {
            dx = -fz;
            dz = fx;
        } else {
            dx = fx;
            dz = fz;
        }
        int wx = (int) Math.round(anchor.getX() + dx * dist);
        int wz = (int) Math.round(anchor.getZ() + dz * dist);
        int wy = BedSupport.snapGroundY(anchor.level(), wx, anchor.blockPosition().getY(), wz);
        return new BlockPos(wx, wy, wz);
    }

    public static String formatResumeOffer(BuildPlanMemory plan) {
        var prog = plan.progress();
        String stage = prog != null && prog.stage() != null ? prog.stage() : "LAYERS";
        String stageLabel = switch (stage.toUpperCase(Locale.ROOT)) {
            case "PREPARE" -> "准备清理";
            case "SCAFFOLD" -> "搭脚手架";
            case "LAYERS" -> "第二层";
            case "LIGHT" -> "布置照明";
            case "VERIFY" -> "复核阶段";
            case "TEARDOWN" -> "拆脚手架";
            default -> stage;
        };
        if (prog != null && prog.total() > 0) {
            return "上次的建造计划还停在" + stageLabel + "（" + prog.placed() + "/" + prog.total() + "），要接着盖吗？";
        }
        return "我盖到" + stageLabel + "了，接着盖?";
    }

    private static String summarizeMaterialMap(Map<String, Integer> map, int maxEntries) {
        if (map == null || map.isEmpty()) return "{}";
        if (map.size() <= maxEntries) return map.toString();
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(map.entrySet());
        sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        StringBuilder sb = new StringBuilder("{");
        int shown = Math.min(maxEntries, sorted.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) sb.append(", ");
            var entry = sorted.get(i);
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        sb.append(", ...(+").append(sorted.size() - shown).append("_more)}");
        return sb.toString();
    }
}
