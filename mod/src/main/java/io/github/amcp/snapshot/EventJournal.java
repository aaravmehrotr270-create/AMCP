package io.github.amcp.snapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded server-thread journal. The mind only reads it; all appends happen on
 * the server thread (vx1 §7.3). Debounce windows, severities and salience live
 * in one table here, keyed by {@link EventKind} - not in a prefix switch.
 */
public final class EventJournal {
    public static final int DEFAULT_CAPACITY = 512;

    /** Kinds debounced per entity/subject type rather than per kind. */
    private static final java.util.Set<EventKind> PER_TYPE = java.util.EnumSet.of(
            EventKind.HOSTILE_APPROACHING, EventKind.HOSTILE_LOST,
            EventKind.ITEM_DROPPED_NEARBY, EventKind.PICKED_UP);

    private final int capacity;
    private final Deque<JournalEvent> events = new ArrayDeque<>();
    private final Map<String, Long> lastByKey = new HashMap<>();
    private long seq;

    public EventJournal() {
        this(DEFAULT_CAPACITY);
    }

    public EventJournal(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    /**
     * Append one debounced event. Returns null when the same key arrived inside
     * its window; the caller must not emit a second journal row.
     */
    public synchronized JournalEvent append(long tick, EventKind kind, String detail) {
        return append(tick, kind, detail, Map.of());
    }

    public synchronized JournalEvent append(long tick, EventKind kind, String detail,
                                            Map<String, Object> data) {
        String key = key(kind, data);
        long window = debounceTicks(kind);
        Long last = lastByKey.get(key);
        if (window > 0 && last != null && tick - last < window) {
            return null;
        }
        lastByKey.put(key, tick);
        JournalEvent event = new JournalEvent(++seq, tick, kind, severityOf(kind),
                detail, salienceOf(kind), data);
        events.addLast(event);
        while (events.size() > capacity) {
            events.removeFirst();
        }
        return event;
    }

    public static long debounceTicks(EventKind kind) {
        return switch (kind) {
            case DAMAGED -> 10;
            case HOSTILE_APPROACHING, HOSTILE_LOST -> 60;
            case ITEM_DROPPED_NEARBY -> 20;
            case PICKED_UP -> 20;
            case HOST_NEAR, HOST_FAR -> 200;
            case PATH_STUCK -> 100;
            case SAFETY_STATE_CHANGED -> 20;
            case TIME_OF_DAY -> 2000;
            default -> 0;
        };
    }

    public static Severity severityOf(EventKind kind) {
        if (kind == null) return Severity.INFO;
        return switch (kind) {
            case DIED -> Severity.CRITICAL;
            case DAMAGED, HOSTILE_APPROACHING, SAFETY_STATE_CHANGED, PATH_STUCK,
                 RESPAWNED, MIND_ERROR, VISION_FAILED, MEMORY_MISMATCH -> Severity.WARN;
            default -> Severity.INFO;
        };
    }

    public static int salienceOf(EventKind kind) {
        if (kind == null) return 30;
        return switch (kind) {
            case DIED -> 90;
            case DAMAGED -> 80;
            case RESPAWNED -> 80;
            case MIND_ERROR -> 75;
            case HOSTILE_APPROACHING, BUILD_RESULT -> 70;
            case PATH_STUCK -> 65;
            case SAFETY_STATE_CHANGED, PLAN_RESUMABLE -> 60;
            case BUILD_STAGE -> 55;
            case HOSTILE_LOST, VISION_FAILED, MEMORY_MISMATCH -> 50;
            case ITEM_DROPPED_NEARBY -> 45;
            case PICKED_UP, PROMISE_DUE -> 40;
            case HOST_NEAR, HOST_FAR -> 35;
            case HOST_SPOKE, HOST_CHAT, VISION_CAPTURED -> 30;
            case INTENT_STARTED, INTENT_FINISHED, WEATHER -> 20;
            case TIME_OF_DAY -> 15;
            default -> 30;
        };
    }

    private static String key(EventKind kind, Map<String, Object> data) {
        if (!PER_TYPE.contains(kind)) return kind.name();
        Object type = data == null ? null : data.get("type");
        return kind.name() + "|" + (type == null ? "-" : type);
    }

    /** Events strictly after the supplied cursor, oldest first. */
    public synchronized List<JournalEvent> since(long cursor) {
        List<JournalEvent> out = new ArrayList<>();
        for (JournalEvent event : events) {
            if (event.seq() > cursor) out.add(event);
        }
        return List.copyOf(out);
    }

    /** The newest limit events, oldest first. */
    public synchronized List<JournalEvent> recent(int limit) {
        int n = Math.max(0, limit);
        if (n == 0) return List.of();
        List<JournalEvent> all = new ArrayList<>(events);
        int from = Math.max(0, all.size() - n);
        return List.copyOf(all.subList(from, all.size()));
    }

    public synchronized long lastSeq() {
        return seq;
    }

    public synchronized void clear() {
        events.clear();
        lastByKey.clear();
        seq = 0;
    }
}
