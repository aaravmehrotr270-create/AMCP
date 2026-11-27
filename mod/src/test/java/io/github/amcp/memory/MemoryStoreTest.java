package io.github.amcp.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MemoryStoreTest {

    @Test
    void survivesReopenAndSearchesEpisodes(@TempDir Path temp) throws Exception {
        Path db = temp.resolve("memory").resolve("world.db");
        String progressJson = BuildPlanMemory.serializeProgress("IN_PROGRESS", "LAYERS", 12, 24, 2);
        String scaffoldJson = BuildPlanMemory.serializeScaffolds(java.util.List.of(
                new BuildPlanMemory.Pos(10, 64, -5),
                new BuildPlanMemory.Pos(10, 65, -5)
        ));
        try (MemoryStore store = new MemoryStore(db)) {
            store.rememberPlace(new PlaceMemory("home", "minecraft:overworld", 10, 64, -5,
                    "home", 100L));
            store.rememberContainer(new ContainerMemory("minecraft:overworld", 10, 64, -4,
                    Map.of("minecraft:bread", 5), 100L));
            store.rememberEpisode("found a village near home", 7, "village home");
            store.addPromise("bring 10 iron", 100L);
            store.savePlan(new BuildPlanMemory("house", "procedural:shelter", "small house",
                    10, 64, -5, progressJson, scaffoldJson, 100L));
        }

        try (MemoryStore reopened = new MemoryStore(db)) {
            assertEquals("home", reopened.place("home").orElseThrow().name());
            assertEquals("home", reopened.placeByKind("home").orElseThrow().name());
            assertEquals(1, reopened.containers().size());
            assertEquals(5, reopened.container("minecraft:overworld", 10, 64, -4)
                    .orElseThrow().contents().get("minecraft:bread"));
            assertEquals(1, reopened.searchEpisodes("village", 5).size());
            assertEquals("procedural:shelter", reopened.latestPlan().orElseThrow().schematicId());
            var active = reopened.activePlan();
            assertTrue(active.isPresent());
            assertEquals("LAYERS", active.get().progress().stage());
            assertEquals(2, active.get().scaffoldPositions().size());
            assertTrue(reopened.recentEpisodes(5).get(0).summary().contains("village"));

            // Mark plan completed and verify activePlan() is now empty
            reopened.savePlan(new BuildPlanMemory("house", "procedural:shelter", "small house",
                    10, 64, -5, BuildPlanMemory.serializeProgress("COMPLETED", "VERIFY", 24, 24, 2),
                    "[]", 200L));
            assertTrue(reopened.activePlan().isEmpty());

            // Verify World Memory places & containers format cleanly alongside Dialogue Memory and can be forgotten.
            reopened.rememberPlace(new PlaceMemory("crafting_table@12,64,-5", "minecraft:overworld",
                    12, 64, -5, "workstation:crafting_table", 300L));
            reopened.rememberPlace(new PlaceMemory("绑定床@11,64,-5", "minecraft:overworld",
                    11, 64, -5, "bed_respawn", 300L));
            String briefing = MemoryBriefing.format(reopened, null, 11, 64, -5, true);
            assertTrue(briefing.contains("【对话记忆】"), "missing dialogue memory header: " + briefing);
            assertTrue(briefing.contains("【世界记忆】"), "missing world memory header: " + briefing);
            assertTrue(briefing.contains("crafting_table@12,64,-5"), "missing workstation: " + briefing);
            assertTrue(briefing.contains("重生床@11,64,-5"), "missing respawn bed: " + briefing);
            assertTrue(briefing.contains("10,64,-4("), "missing container: " + briefing);

            reopened.forgetPlace("crafting_table@12,64,-5");
            reopened.forgetContainer("minecraft:overworld", 10, 64, -4);
            assertTrue(reopened.place("crafting_table@12,64,-5").isEmpty());
            assertTrue(reopened.containers().isEmpty());
        }
    }
}
