package io.github.amcp.snapshot;

import java.util.Map;

/**
 * One immutable row of the server-owned event journal. `detail` is a short
 * human string; `data` carries the machine fields (entity id, block pos, item
 * id, counts) so a tool or renderer never re-parses text (vx1 §7.3).
 */
public record JournalEvent(long seq, long tick, EventKind kind, Severity severity,
                           String detail, int salience, Map<String, Object> data) {
    public JournalEvent {
        if (kind == null) kind = EventKind.MIND_ERROR;
        if (severity == null) severity = Severity.INFO;
        if (detail == null) detail = "";
        salience = Math.max(0, Math.min(100, salience));
        data = data == null ? Map.of() : Map.copyOf(data);
    }
}
