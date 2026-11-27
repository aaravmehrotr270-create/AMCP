package io.github.amcp.build;

import java.util.Map;

public record MaterialPlan(Map<String, Integer> required, int totalBlocks) {
    public MaterialPlan {
        required = required == null ? Map.of() : Map.copyOf(required);
    }

    /** Item:count shortfall of a bill against a real inventory (§9.6). */
    public static Map<String, Integer> deficit(Map<String, Integer> bill,
                                               Map<String, Integer> have) {
        if (bill == null || bill.isEmpty()) return Map.of();
        Map<String, Integer> missing = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : bill.entrySet()) {
            int got = have == null ? 0 : have.getOrDefault(entry.getKey(), 0);
            if (got < entry.getValue()) {
                missing.put(entry.getKey(), entry.getValue() - got);
            }
        }
        return missing;
    }
}
