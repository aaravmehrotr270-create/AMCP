package io.github.amcp.build;

import net.minecraft.core.BlockPos;

import java.util.List;

/**
 * Viewer 2 of the projection (vx1 §9.5c): the mind reasons in counts and
 * positions, so it gets this instead of a per-block list.
 */
public record BuildStatusReport(
        String stage,
        int placed,
        int total,
        int[] remainingByLayer,
        int nextX, int nextY, int nextZ,
        List<BlockPos> blocked,
        int lightMismatched,
        int[] remainingXYZ
) {
    public BuildStatusReport {
        remainingByLayer = remainingByLayer.clone();
        blocked = List.copyOf(blocked);
        remainingXYZ = remainingXYZ.clone();
    }

    public String toText() {
        StringBuilder out = new StringBuilder("stage=").append(stage)
                .append(" placed=").append(placed).append('/').append(total)
                .append(" remainingByLayer=").append(java.util.Arrays.toString(remainingByLayer));
        if (nextY >= 0) {
            out.append(" next=").append(nextX).append(',').append(nextY).append(',').append(nextZ);
        } else {
            out.append(" next=none");
        }
        if (lightMismatched > 0) out.append(" lightMissing=").append(lightMismatched);
        if (!blocked.isEmpty()) {
            out.append(" blocked=").append(blocked.size()).append(selfName(blocked.get(0)));
        }
        return out.toString();
    }

    private static String selfName(BlockPos pos) {
        return "(" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")";
    }

    /** Dump for tools/schematic_preview.py --status (§9.5d). */
    public String toJson(String planId, String schematicId,
                         int originX, int originY, int originZ, int height) {
        StringBuilder out = new StringBuilder("{\n");
        out.append("  \"planId\": ").append(quote(planId)).append(",\n");
        out.append("  \"schematicId\": ").append(quote(schematicId)).append(",\n");
        out.append("  \"origin\": [").append(originX).append(", ")
                .append(originY).append(", ").append(originZ).append("],\n");
        out.append("  \"height\": ").append(height).append(",\n");
        out.append("  \"stage\": ").append(quote(stage)).append(",\n");
        out.append("  \"placed\": ").append(placed).append(",\n");
        out.append("  \"total\": ").append(total).append(",\n");
        out.append("  \"remainingByLayer\": [");
        for (int i = 0; i < remainingByLayer.length; i++) {
            if (i > 0) out.append(", ");
            out.append(remainingByLayer[i]);
        }
        out.append("],\n");
        out.append("  \"next\": ");
        if (nextY >= 0) {
            out.append('[').append(nextX).append(", ").append(nextY)
                    .append(", ").append(nextZ).append(']');
        } else {
            out.append("null");
        }
        out.append(",\n  \"blocked\": [");
        for (int i = 0; i < blocked.size(); i++) {
            BlockPos pos = blocked.get(i);
            if (i > 0) out.append(", ");
            out.append('[').append(pos.getX()).append(", ").append(pos.getY())
                    .append(", ").append(pos.getZ()).append(']');
        }
        out.append("],\n  \"remaining\": [");
        for (int i = 0; i + 2 < remainingXYZ.length; i += 3) {
            if (i > 0) out.append(", ");
            out.append('[').append(remainingXYZ[i]).append(", ")
                    .append(remainingXYZ[i + 1]).append(", ")
                    .append(remainingXYZ[i + 2]).append(']');
        }
        out.append("]\n}\n");
        return out.toString();
    }

    private static String quote(String value) {
        if (value == null) return "null";
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
