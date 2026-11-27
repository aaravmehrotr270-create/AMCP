package io.github.amcp;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM map backend priority resolution and raw coordinate parsing helpers.
 * Kept free of Minecraft imports so unit tests can verify priority ordering and
 * coordinate queries directly under {@code :test}.
 */
public final class WaypointPrioritySupport {

    public enum MapBackend {
        JOURNEYMAP("journeymap", "JourneyMap"),
        FTBCHUNKS("ftbchunks", "FTB Chunks");

        private final String key;
        private final String displayName;

        MapBackend(String key, String displayName) {
            this.key = key;
            this.displayName = displayName;
        }

        public String key() {
            return key;
        }

        public String displayName() {
            return displayName;
        }
    }

    private static final Pattern RAW_COORDS_PATTERN = Pattern.compile(
            "^\\(?\\s*(-?\\d{1,8})\\s*(?:[,，]|\\s)\\s*(-?\\d{1,4})\\s*(?:[,，]|\\s)\\s*(-?\\d{1,8})\\s*\\)?$");

    private WaypointPrioritySupport() {
    }

    /** Parses a comma/space-separated map priority list, defaulting to {@code journeymap,ftbchunks}. */
    public static List<String> parsePriorityList(String raw) {
        Set<String> ordered = new LinkedHashSet<>();
        if (raw != null && !raw.isBlank()) {
            for (String token : raw.split("[,，\\s>+]+")) {
                String clean = normalizeKey(token);
                if (!clean.isEmpty()) {
                    ordered.add(clean);
                }
            }
        }
        ordered.add("journeymap");
        ordered.add("ftbchunks");
        return List.copyOf(ordered);
    }

    /** Resolves installed map backends in strict priority order. */
    public static List<MapBackend> resolveOrder(List<String> configuredPriority,
                                                boolean jmAvailable,
                                                boolean ftbcAvailable) {
        List<String> keys = (configuredPriority == null || configuredPriority.isEmpty())
                ? List.of("journeymap", "ftbchunks")
                : configuredPriority;
        List<MapBackend> out = new ArrayList<>(2);
        for (String key : keys) {
            String clean = normalizeKey(key);
            if ("journeymap".equals(clean) && jmAvailable && !out.contains(MapBackend.JOURNEYMAP)) {
                out.add(MapBackend.JOURNEYMAP);
            } else if ("ftbchunks".equals(clean) && ftbcAvailable && !out.contains(MapBackend.FTBCHUNKS)) {
                out.add(MapBackend.FTBCHUNKS);
            }
        }
        if (jmAvailable && !out.contains(MapBackend.JOURNEYMAP)) {
            out.add(MapBackend.JOURNEYMAP);
        }
        if (ftbcAvailable && !out.contains(MapBackend.FTBCHUNKS)) {
            out.add(MapBackend.FTBCHUNKS);
        }
        return List.copyOf(out);
    }

    /** Human-readable summary of the active map mod priority and integration status. */
    public static String formatPrioritySummary(List<String> configuredPriority,
                                               boolean jmAvailable,
                                               boolean ftbcAvailable) {
        List<MapBackend> active = resolveOrder(configuredPriority, jmAvailable, ftbcAvailable);
        if (active.isEmpty()) {
            return "AMCP记忆库(仅内置，未检测到小地图模组)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < active.size(); i++) {
            if (i > 0) sb.append(" > ");
            MapBackend b = active.get(i);
            sb.append(b.displayName()).append(i == 0 ? "(主)" : "(备)");
        }
        return sb.toString();
    }

    /** Parses raw coordinates like {@code "120, 70, -45"} or {@code "120 70 -45"} into {@code {x, y, z}}. */
    public static int[] parseCoordinateQuery(String text) {
        if (text == null || text.isBlank()) return null;
        Matcher m = RAW_COORDS_PATTERN.matcher(text.strip());
        if (!m.matches()) return null;
        try {
            int x = Integer.parseInt(m.group(1));
            int y = Integer.parseInt(m.group(2));
            int z = Integer.parseInt(m.group(3));
            if (y < -128 || y > 512
                    || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000) return null;
            return new int[]{x, y, z};
        } catch (NumberFormatException err) {
            return null;
        }
    }

    private static String normalizeKey(String token) {
        if (token == null) return "";
        String lower = token.strip().toLowerCase(Locale.ROOT);
        if (lower.equals("jm") || lower.equals("journeymap") || lower.equals("journey_map") || lower.contains("旅行地图")) {
            return "journeymap";
        }
        if (lower.equals("ftb") || lower.equals("ftbchunks") || lower.equals("ftb_chunks") || lower.contains("ftb区块")) {
            return "ftbchunks";
        }
        return "";
    }
}
