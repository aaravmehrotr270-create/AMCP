package io.github.amcp.mind;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-JVM argument parsers for consolidated V5 tools ({@code x y z} coordinates,
 * region bounds, integer options, and {@code ui("batch", ...)} multi-step scripts).
 */
final class ToolArgParser {

    record UiStep(String op, String target, int slot, int button, String clickType) {
    }

    private ToolArgParser() {
    }

    static int[] parseCoords3(String raw) {
        int[] parsed = parseInts(raw, 3);
        return parsed.length == 3 ? parsed : null;
    }

    static int[] parseCoords6(String raw) {
        int[] parsed = parseInts(raw, 6);
        return parsed.length == 6 ? parsed : null;
    }

    static int parseIntOr(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Integer.parseInt(raw.strip());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    static String[] splitCsvParts(String raw, int expected) {
        String[] out = new String[expected];
        for (int i = 0; i < expected; i++) out[i] = "";
        if (raw == null || raw.isBlank()) return out;
        String[] parts = raw.split(",", -1);
        for (int i = 0; i < Math.min(expected, parts.length); i++) {
            out[i] = parts[i].strip();
        }
        return out;
    }

    /**
     * Parses a semicolon- or newline-delimited UI macro such as:
     * {@code open:10 64 20; click:36:0:QUICK_MOVE; button:2; close}
     */
    static List<UiStep> parseUiBatch(String script) {
        List<UiStep> steps = new ArrayList<>();
        if (script == null || script.isBlank()) return steps;
        for (String line : script.split("[;\\n]+")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) continue;
            int colon = trimmed.indexOf(':');
            String op = (colon >= 0 ? trimmed.substring(0, colon) : firstWord(trimmed))
                    .strip().toLowerCase(Locale.ROOT);
            String rest = (colon >= 0 ? trimmed.substring(colon + 1) : afterFirstWord(trimmed)).strip();
            switch (op) {
                case "open" -> steps.add(new UiStep("open", rest, 0, 0, ""));
                case "click" -> {
                    String[] p = rest.split(":", -1);
                    int slot = p.length >= 1 ? parseIntOr(p[0], 0) : 0;
                    int button = p.length >= 2 ? parseIntOr(p[1], 0) : 0;
                    String clickType = (p.length >= 3 && !p[2].isBlank()) ? p[2].strip() : "PICKUP";
                    steps.add(new UiStep("click", "", slot, button, clickType));
                }
                case "button" -> steps.add(new UiStep("button", "", parseIntOr(rest, 0), 0, ""));
                case "close" -> steps.add(new UiStep("close", "", 0, 0, ""));
                default -> steps.add(new UiStep(op, rest, 0, 0, ""));
            }
        }
        return steps;
    }

    private static String firstWord(String s) {
        int sp = s.indexOf(' ');
        return sp < 0 ? s : s.substring(0, sp);
    }

    private static String afterFirstWord(String s) {
        int sp = s.indexOf(' ');
        return sp < 0 ? "" : s.substring(sp + 1);
    }

    private static int[] parseInts(String raw, int count) {
        if (raw == null || raw.isBlank()) return new int[0];
        String cleaned = raw.replace(',', ' ').replace(';', ' ').strip();
        String[] tokens = cleaned.split("\\s+");
        if (tokens.length < count) return new int[0];
        int[] vals = new int[count];
        try {
            for (int i = 0; i < count; i++) {
                vals[i] = Integer.parseInt(tokens[i]);
            }
            return vals;
        } catch (NumberFormatException ignored) {
            return new int[0];
        }
    }

    static int parseCombatKillGoal(String raw) {
        if (raw == null || raw.isBlank()) return 1;
        String clean = raw.strip();
        int starIdx = Math.max(clean.lastIndexOf('*'), clean.lastIndexOf('×'));
        if (starIdx < 0) {
            int lowerX = clean.toLowerCase(Locale.ROOT).lastIndexOf(" x");
            if (lowerX > 0) starIdx = lowerX + 1;
        }
        if (starIdx > 0 && starIdx < clean.length() - 1) {
            int parsed = parseIntOr(clean.substring(starIdx + 1).strip(), 1);
            if (parsed >= 1) return Math.min(6, parsed);
        }
        return 1;
    }
}
