package io.github.amcp;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class WaypointPrioritySupportTest {

    @Test
    void resolvesDefaultAndCustomPriorityWithFallbacks() {
        assertEquals(
                List.of(WaypointPrioritySupport.MapBackend.JOURNEYMAP,
                        WaypointPrioritySupport.MapBackend.FTBCHUNKS),
                WaypointPrioritySupport.resolveOrder(
                        WaypointPrioritySupport.parsePriorityList("journeymap,ftbchunks"),
                        true, true));

        assertEquals(
                List.of(WaypointPrioritySupport.MapBackend.FTBCHUNKS,
                        WaypointPrioritySupport.MapBackend.JOURNEYMAP),
                WaypointPrioritySupport.resolveOrder(
                        WaypointPrioritySupport.parsePriorityList("ftbchunks,journeymap"),
                        true, true));

        assertEquals(
                List.of(WaypointPrioritySupport.MapBackend.FTBCHUNKS),
                WaypointPrioritySupport.resolveOrder(
                        WaypointPrioritySupport.parsePriorityList("journeymap,ftbchunks"),
                        false, true));

        assertEquals(
                "JourneyMap(主) > FTB Chunks(备)",
                WaypointPrioritySupport.formatPrioritySummary(
                        WaypointPrioritySupport.parsePriorityList(""), true, true));
    }

    @Test
    void parsesInlineCoordinateStringsCleanly() {
        assertArrayEquals(new int[]{120, 70, -45},
                WaypointPrioritySupport.parseCoordinateQuery("120, 70, -45"));
        assertArrayEquals(new int[]{-10, 64, 25},
                WaypointPrioritySupport.parseCoordinateQuery("(-10 64 25)"));
        assertArrayEquals(new int[]{11421878, -58, 6168344},
                WaypointPrioritySupport.parseCoordinateQuery("11421878, -58, 6168344"));
        assertNull(WaypointPrioritySupport.parseCoordinateQuery("家"));
        assertNull(WaypointPrioritySupport.parseCoordinateQuery("120, 9999, -45"));
    }
}
