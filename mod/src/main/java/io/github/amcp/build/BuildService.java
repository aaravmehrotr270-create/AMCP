package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;

/** Phase 7b: resolve/analyse/materials; 7c executes LAYERS; 7d adds scaffolds. */
public final class BuildService {
    private final SchematicResolver resolver;

    public BuildService(SchematicResolver resolver) {
        this.resolver = resolver;
    }

    /**
     * Typed planning outcome: either a plan or the FAILED result that explains
     * why no plan exists (NO_SOURCE / NO_MATERIALS / SITE_OBSTRUCTED).
     */
    public record PlanOutcome(BuildPlan plan, BuildResult failure, String batchLabel) {
        public PlanOutcome {
            if (plan == null && failure == null) {
                throw new IllegalArgumentException("plan outcome needs a plan or a failure");
            }
            if (batchLabel == null) batchLabel = "";
        }

        public PlanOutcome(BuildPlan plan, BuildResult failure) {
            this(plan, failure, "");
        }

        public boolean ok() {
            return plan != null;
        }

        static PlanOutcome success(BuildPlan plan) {
            return new PlanOutcome(plan, null, "");
        }

        static PlanOutcome success(BuildPlan plan, String batchLabel) {
            return new PlanOutcome(plan, null, batchLabel);
        }

        static PlanOutcome failed(String schematicId, String reason, Map<String, Integer> detail) {
            return failed(schematicId, reason, detail, "");
        }

        static PlanOutcome failed(String schematicId, String reason, Map<String, Integer> detail,
                                  String batchLabel) {
            return new PlanOutcome(null,
                    BuildResult.failed(schematicId, reason,
                            detail == null ? Map.<String, Integer>of() : detail),
                    batchLabel);
        }

        /** v15 §12.4 Stage 1: several matches -> let the mind pick, never auto-pick. */
        static PlanOutcome ambiguous(Map<String, Integer> candidates) {
            return new PlanOutcome(null, new BuildResult(BuildResult.Status.PARTIAL,
                    "ambiguous", 0, 0, 0, candidates, "AMBIGUOUS"), "");
        }
    }

    public BuildResult checkMaterials(IStaticSchematic schematic, Map<String, Integer> inventory) {
        if (schematic == null) {
            return BuildResult.failed("unknown", "NO_SOURCE", Map.of());
        }
        MaterialPlan plan = BuildAnalyzer.analyze(schematic);
        Map<String, Integer> missing = BuildAnalyzer.missing(plan, inventory == null ? Map.of() : inventory);
        if (!missing.isEmpty()) {
            return BuildResult.failed("schematic", "NO_MATERIALS", missing);
        }
        return BuildResult.partial("schematic", 0, plan.totalBlocks(),
                "BUILD_EXECUTION_NOT_IMPLEMENTED");
    }

    public BuildResult checkMaterials(String query, Map<String, Integer> inventory) {
        var resolved = resolver.resolve(query);
        if (resolved.isEmpty()) {
            return BuildResult.failed("unknown", "NO_SOURCE", Map.of());
        }
        BuildResult result = checkMaterials(resolved.get().schematic(), inventory);
        return new BuildResult(result.status(), resolved.get().candidate().id(),
                result.placed(), result.total(), result.mismatched(),
                result.missingMaterials(), result.reason());
    }

    /** Resolve + material gate + plan stages; no placement yet. */
    public BuildPlan plan(String query, Vec3i origin, Map<String, Integer> inventory) {
        return prepare(query, origin, null, inventory).plan();
    }

    /**
     * Full v15 §12.4 planning: RESOLVE -> ANALYSE (minus already-correct
     * blocks) -> MATERIALS -> SITE -> PLAN. A non-null level enables the site
     * scan and the existing-region subtraction.
     */
    public PlanOutcome prepare(String query, Vec3i origin, ServerLevel level,
                               Map<String, Integer> inventory) {
        return prepare(query, origin, level, inventory, false);
    }

    /**
     * Full v15 §12.4 planning: RESOLVE -> ANALYSE (minus already-correct
     * blocks) -> MATERIALS -> SITE -> PLAN. When {@code clearSite} is true,
     * breakable non-matching blocks inside the projection bbox are allowed and
     * will be cleared in Stage.PREPARE; only unbreakable conflicts fail SITE.
     */
    public PlanOutcome prepare(String query, Vec3i origin, ServerLevel level,
                               Map<String, Integer> inventory, boolean clearSite) {
        return prepare(query, origin, level, inventory, clearSite, BuildAnalyzer.DEFAULT_BATCH_STACK_LIMIT);
    }

    public PlanOutcome prepare(String query, Vec3i origin, ServerLevel level,
                               Map<String, Integer> inventory, boolean clearSite, int batchStackLimit) {
        List<SchematicResolver.Resolved> candidates = resolver.candidates(query, 3);
        if (candidates.isEmpty()) {
            return PlanOutcome.failed("unknown", "NO_SOURCE", Map.of());
        }
        List<SchematicResolver.Resolved> matches = candidates;
        if (matches.size() > 1) {
            // An exact id or file name is not a fuzzy match: use it directly
            // instead of forcing the mind to disambiguate its own exact request.
            List<SchematicResolver.Resolved> exact = new java.util.ArrayList<>();
            for (SchematicResolver.Resolved candidate : matches) {
                if (matchesExactly(candidate.candidate(), query)) exact.add(candidate);
            }
            if (exact.size() == 1) matches = exact;
        }
        if (matches.size() > 1) {
            Map<String, Integer> options = new java.util.TreeMap<>();
            for (SchematicResolver.Resolved candidate : matches) {
                options.put(candidate.candidate().id(),
                        BuildAnalyzer.analyze(candidate.schematic()).totalBlocks());
            }
            return PlanOutcome.ambiguous(options);
        }
        var resolved = matches.get(0);
        var schematic = resolved.schematic();
        String id = resolved.candidate().id();
        MaterialPlan materials = BuildAnalyzer.analyze(schematic, level, origin);
        Map<String, Integer> inv = inventory == null ? Map.of() : inventory;
        BuildAnalyzer.BatchSelection selection = BuildAnalyzer.evaluateBuildMaterials(
                schematic, level, origin, materials, inv,
                Math.max(1, batchStackLimit));
        if (!selection.ready()) {
            return PlanOutcome.failed(id, "NO_MATERIALS", selection.missing(), selection.batchLabel());
        }
        int obstructing = clearSite
                ? BuildAnalyzer.countUnbreakableObstructingBlocks(level, schematic, origin)
                : BuildAnalyzer.countObstructingBlocks(level, schematic, origin);
        if (obstructing > 0) {
            // v15 §12.4 Stage 4: never bulldoze unbreakable blocks or (when !clearSite) player builds.
            return PlanOutcome.failed(id, "SITE_OBSTRUCTED",
                    Map.of("obstructing_blocks", obstructing));
        }
        return PlanOutcome.success(new BuildPlan(id, origin, schematic, materials,
                List.of(BuildPlan.Stage.PREPARE, BuildPlan.Stage.SCAFFOLD,
                        BuildPlan.Stage.LAYERS, BuildPlan.Stage.LIGHT, BuildPlan.Stage.VERIFY,
                        BuildPlan.Stage.TEARDOWN)), selection.batchLabel());
    }

    /** Exact candidate id or file name, not a fuzzy keyword hit. */
    private static boolean matchesExactly(SchematicCandidate candidate, String query) {
        if (candidate == null || query == null || query.isBlank()) return false;
        if (query.equalsIgnoreCase(candidate.id())
                || ("online:" + query).equalsIgnoreCase(candidate.id())) {
            return true;
        }
        java.nio.file.Path path = candidate.path();
        return path != null && path.getFileName() != null
                && query.equalsIgnoreCase(path.getFileName().toString());
    }

    /** Mind-facing candidate list (v15 §12.6 list_schematics). Includes live online search when enabled. */
    public List<SchematicResolver.Resolved> listCandidatesWithOnline(String query, int limit) {
        return resolver.candidatesIncludingOnline(query, Math.max(1, Math.min(limit, 8)));
    }

    /** Mind-facing candidate list (v15 §12.6 list_schematics). No network access. */
    public List<SchematicResolver.Resolved> listCandidates(String query, int limit) {
        return resolver.candidates(query, Math.max(1, Math.min(limit, 8)));
    }

    /** Resolve one name for a resumed plan, without touching the body. */
    public java.util.Optional<SchematicResolver.Resolved> resolve(String query) {
        return resolver.resolve(query);
    }

}
