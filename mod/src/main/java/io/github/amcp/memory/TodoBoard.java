package io.github.amcp.memory;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hidden Claude-Code-style AI Todo Board formatting, parsing, and invariants.
 * Ensures at most one item is IN_PROGRESS at any time and never writes to chat.
 */
public final class TodoBoard {
    private static final Gson GSON = new Gson();
    private static final Pattern LINE_PATTERN = Pattern.compile(
            "^(?:\\d+[.)、]\\s*|[-*]\\s*)?(?:\\[([A-Za-z_\\-\\s]+)\\]\\s*)?(.+?)(?:\\s*\\|\\s*(.+))?$");

    private TodoBoard() {
    }

    /**
     * Parse either a JSON array of todo objects or a newline-separated list into
     * normalized {@link TodoItem}s, enforcing at most one IN_PROGRESS item.
     */
    public static List<TodoItem> parseItems(String raw, long now) {
        if (raw == null || raw.isBlank()) return List.of();
        String trimmed = raw.strip();
        List<TodoItem> parsed = new ArrayList<>();
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            try {
                JsonElement root = JsonParser.parseString(trimmed);
                JsonArray arr;
                if (root.isJsonArray()) {
                    arr = root.getAsJsonArray();
                } else if (root.isJsonObject() && root.getAsJsonObject().has("items")) {
                    arr = root.getAsJsonObject().getAsJsonArray("items");
                } else {
                    arr = new JsonArray();
                    arr.add(root);
                }
                int seq = 1;
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) continue;
                    JsonObject obj = el.getAsJsonObject();
                    String title = str(obj, "title", str(obj, "content", str(obj, "task", "")));
                    if (title.isBlank()) continue;
                    String id = str(obj, "id", "t" + seq);
                    String status = TodoItem.normalizeStatus(str(obj, "status", TodoItem.PENDING));
                    int priority = obj.has("priority") && obj.get("priority").isJsonPrimitive()
                            ? clampPriority(obj.get("priority").getAsInt()) : 2;
                    String detail = str(obj, "detail", str(obj, "note", ""));
                    String parentId = str(obj, "parentId", str(obj, "parent_id", ""));
                    parsed.add(new TodoItem(id, seq++, title.strip(), status, priority,
                            detail.strip(), parentId.isBlank() ? null : parentId.strip(), now, now));
                }
            } catch (Exception notJson) {
                parsed.clear();
            }
        }
        if (parsed.isEmpty()) {
            int seq = 1;
            for (String line : trimmed.split("\\R+")) {
                String clean = line.strip();
                if (clean.isEmpty()) continue;
                Matcher m = LINE_PATTERN.matcher(clean);
                if (!m.matches()) continue;
                String status = TodoItem.normalizeStatus(m.group(1));
                String title = m.group(2) == null ? "" : m.group(2).strip();
                String detail = m.group(3) == null ? "" : m.group(3).strip();
                if (title.isEmpty()) continue;
                parsed.add(new TodoItem("t" + seq, seq, title, status, 2, detail, null, now, now));
                seq++;
            }
        }
        return enforceSingleInProgress(parsed);
    }

    /** Guarantee at most one item has status IN_PROGRESS (subsequent ones become PENDING). */
    public static List<TodoItem> enforceSingleInProgress(List<TodoItem> items) {
        if (items == null || items.isEmpty()) return List.of();
        List<TodoItem> out = new ArrayList<>(items.size());
        boolean seenInProgress = false;
        int seq = 1;
        for (TodoItem item : items) {
            if (item == null || item.title() == null || item.title().isBlank()) continue;
            String id = (item.id() == null || item.id().isBlank()) ? "t" + seq : item.id().strip();
            String status = TodoItem.normalizeStatus(item.status());
            if (TodoItem.IN_PROGRESS.equals(status)) {
                if (seenInProgress) {
                    status = TodoItem.PENDING;
                } else {
                    seenInProgress = true;
                }
            }
            out.add(new TodoItem(
                    id,
                    seq++,
                    item.title().strip(),
                    status,
                    clampPriority(item.priority()),
                    item.detail() == null ? "" : item.detail().strip(),
                    item.parentId(),
                    item.createdAt(),
                    item.updatedAt()));
        }
        return out;
    }

    /** True if there is at least one PENDING or IN_PROGRESS item to act on. */
    public static boolean hasRunnable(List<TodoItem> items) {
        if (items == null || items.isEmpty()) return false;
        for (TodoItem item : items) {
            if (TodoItem.IN_PROGRESS.equals(item.status()) || TodoItem.PENDING.equals(item.status())) {
                return true;
            }
        }
        return false;
    }

    /** Render compact hidden todo context for MindRuntime DEEP turns and debug inspection. */
    public static String render(List<TodoItem> items) {
        if (items == null || items.isEmpty()) return "(空)";
        StringBuilder sb = new StringBuilder();
        for (TodoItem item : items) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append("- [").append(item.status()).append("] #").append(item.id())
                    .append(" (p").append(item.priority()).append(") ").append(item.title());
            if (item.detail() != null && !item.detail().isBlank()) {
                sb.append(" — ").append(item.detail());
            }
        }
        return sb.toString();
    }

    private static int clampPriority(int p) {
        return Math.max(1, Math.min(3, p));
    }

    private static String str(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        return obj.get(key).getAsString();
    }

    public static String toJson(List<TodoItem> items) {
        return GSON.toJson(items == null ? List.of() : items);
    }
}
