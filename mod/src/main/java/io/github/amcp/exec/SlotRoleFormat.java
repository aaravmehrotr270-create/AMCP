package io.github.amcp.exec;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-JVM container GUI slot role range formatter (kept separate from Minecraft UI classes
 * so unit tests can verify slot compression without bootstrapping registries).
 */
public final class SlotRoleFormat {

    private SlotRoleFormat() {
    }

    /** Compresses indexed role names ({@code null} = player slot) into compact ranges (e.g. {@code 0:OUTPUT, 1-9:CRAFT}). */
    public static String compressSlotRoles(List<String> indexedRoles) {
        if (indexedRoles == null || indexedRoles.isEmpty()) return "";
        List<String> ranges = new ArrayList<>();
        int runStart = -1;
        int runEnd = -1;
        String runRole = null;
        for (int i = 0; i < indexedRoles.size(); i++) {
            String role = indexedRoles.get(i);
            if (role == null) {
                if (runRole != null) {
                    ranges.add(formatRoleRange(runStart, runEnd, runRole));
                    runRole = null;
                }
                continue;
            }
            if (runRole == null) {
                runStart = i;
                runEnd = i;
                runRole = role;
            } else if (role.equals(runRole) && i == runEnd + 1) {
                runEnd = i;
            } else {
                ranges.add(formatRoleRange(runStart, runEnd, runRole));
                runStart = i;
                runEnd = i;
                runRole = role;
            }
        }
        if (runRole != null) {
            ranges.add(formatRoleRange(runStart, runEnd, runRole));
        }
        return String.join(", ", ranges);
    }

    private static String formatRoleRange(int start, int end, String role) {
        return start == end ? start + ":" + role : start + "-" + end + ":" + role;
    }
}
