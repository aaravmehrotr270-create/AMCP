package io.github.amcp.memory;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;

public record BuildPlanMemory(
        String id,
        String schematicId,
        String query,
        int x,
        int y,
        int z,
        String progressJson,
        String scaffoldJson,
        long updated
) {
    private static final Gson GSON = new Gson();
    private static final Type POS_LIST_TYPE = new TypeToken<List<Pos>>() { }.getType();

    public record Pos(int x, int y, int z) {
    }

    public record Progress(
            String status,
            String stage,
            int placed,
            int total,
            int layer,
            /** The bill this plan was accepted with; a resume checks the same bill (§9.3 stage 2). */
            Map<String, Integer> materials
    ) {
    }

    public BuildPlanMemory {
        if (progressJson == null) progressJson = "{}";
        if (scaffoldJson == null) scaffoldJson = "[]";
    }

    public Progress progress() {
        try {
            Progress p = GSON.fromJson(progressJson, Progress.class);
            return p != null ? p : new Progress("UNKNOWN", "PREPARE", 0, 0, 0, null);
        } catch (Exception e) {
            return new Progress("UNKNOWN", "PREPARE", 0, 0, 0, null);
        }
    }

    public List<Pos> scaffoldPositions() {
        try {
            List<Pos> list = GSON.fromJson(scaffoldJson, POS_LIST_TYPE);
            return list != null ? list : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    public boolean isActive() {
        Progress p = progress();
        return p != null && !"COMPLETED".equalsIgnoreCase(p.status()) && !"CANCELLED".equalsIgnoreCase(p.status());
    }

    public static String serializeProgress(String status, String stage, int placed, int total, int layer) {
        return serializeProgress(status, stage, placed, total, layer, null);
    }

    public static String serializeProgress(String status, String stage, int placed, int total,
                                           int layer, Map<String, Integer> materials) {
        return GSON.toJson(new Progress(status, stage, placed, total, layer,
                materials == null ? null : Map.copyOf(materials)));
    }

    public static String serializeScaffolds(List<Pos> positions) {
        if (positions == null || positions.isEmpty()) return "[]";
        return GSON.toJson(positions);
    }
}
