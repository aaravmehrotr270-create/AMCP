package io.github.amcp.snapshot;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class EventJournalTest {

    @Test
    void cursorAndBoundedCapacity() {
        EventJournal journal = new EventJournal(3);
        journal.append(1, EventKind.HOST_NEAR, "first");
        journal.append(2, EventKind.BUILD_STAGE, "second");
        assertEquals(2, journal.lastSeq());
        assertEquals(1, journal.since(1).size());
        assertEquals("second", journal.since(1).get(0).detail());
        assertEquals(EventKind.BUILD_STAGE, journal.since(1).get(0).kind());

        journal.append(3, EventKind.MEMORY_MISMATCH, "third");
        journal.append(4, EventKind.DIED, "fourth");
        assertTrue(journal.recent(10).get(2).seq() == 4);

        // DAMAGED is debounced per kind: one row inside 10 ticks.
        journal.append(10, EventKind.DAMAGED, "hit");
        assertNull(journal.append(15, EventKind.DAMAGED, "hit again"));
        assertNotNull(journal.append(20, EventKind.DAMAGED, "third hit"));
    }

    /** vx1 §7.6: for each kind, two inside the window give one row, two outside give two. */
    @Test
    void debounceTableIsPerKind() {
        for (EventKind kind : EventKind.values()) {
            long window = EventJournal.debounceTicks(kind);
            EventJournal journal = new EventJournal(16);
            Map<String, Object> data = Map.of("type", "subject");
            assertNotNull(journal.append(100, kind, "first", data),
                    "first row was dropped for " + kind);
            if (window == 0) {
                assertNotNull(journal.append(100, kind, "second", data),
                        "zero-window kind dropped a row: " + kind);
                continue;
            }
            assertNull(journal.append(100 + window - 1, kind, "inside", data),
                    "row inside the window was kept for " + kind);
            assertNotNull(journal.append(100 + window, kind, "outside", data),
                    "row outside the window was dropped for " + kind);
            assertEquals(2, journal.lastSeq(), "row count for " + kind);
        }
    }
}
