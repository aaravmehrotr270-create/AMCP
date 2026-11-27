package io.github.amcp.build;

import java.util.Map;

/** Typed build outcome. Phase 7b can fail NO_MATERIALS before any placement. Phase 7d tracks scaffold recovery. */
public record BuildResult(
        Status status,
        String schematicId,
        int placed,
        int total,
        int mismatched,
        Map<String, Integer> missingMaterials,
        int scaffoldRecovered,
        int scaffoldLost,
        String reason
) {
    public enum Status { RUNNING, SUCCEEDED, PARTIAL, FAILED, PREEMPTED, UNKNOWN }

    public BuildResult {
        missingMaterials = missingMaterials == null ? Map.of() : Map.copyOf(missingMaterials);
        if (reason == null) reason = "";
    }

    public BuildResult(Status status, String schematicId, int placed, int total, int mismatched,
                       Map<String, Integer> missingMaterials, String reason) {
        this(status, schematicId, placed, total, mismatched, missingMaterials, 0, 0, reason);
    }

    public static BuildResult failed(String schematicId, String reason,
                                     Map<String, Integer> missing) {
        return new BuildResult(Status.FAILED, schematicId, 0, 0, 0, missing, 0, 0, reason);
    }

    public static BuildResult partial(String schematicId, int placed, int total, int mismatched,
                                      String reason) {
        return new BuildResult(Status.PARTIAL, schematicId, placed, total, mismatched, Map.of(), 0, 0, reason);
    }

    public static BuildResult partial(String schematicId, int placed, int total, String reason) {
        return partial(schematicId, placed, total, 0, reason);
    }

    public static BuildResult succeeded(String schematicId, int placed, int total, String evidence) {
        return new BuildResult(Status.SUCCEEDED, schematicId, placed, total, 0, Map.of(), 0, 0, evidence);
    }

    public static BuildResult succeeded(String schematicId, int placed, int total,
                                        int recovered, int lost, String evidence) {
        return new BuildResult(Status.SUCCEEDED, schematicId, placed, total, 0, Map.of(), recovered, lost, evidence);
    }

    public static BuildResult running(String schematicId, int placed, int total, int mismatched) {
        return new BuildResult(Status.RUNNING, schematicId, placed, total, mismatched, Map.of(), 0, 0, "");
    }
}
