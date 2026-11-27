package io.github.amcp.mind;

import dev.langchain4j.agent.tool.Tool;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies AMCP V5 orthogonal tool surface discipline (67 -> 18 tools) and pure-JVM arg parsing.
 */
final class V5ToolSurfaceTest {

    @Test
    void v5ToolSurfaceIsConsolidatedTo17Worker7Chat18UniqueAndLeanSchema() {
        Set<String> workerTools = new LinkedHashSet<>();
        int workerDocChars = 0;
        for (Method m : ActionTools.class.getMethods()) {
            Tool ann = m.getAnnotation(Tool.class);
            if (ann != null) {
                assertTrue(workerTools.add(m.getName()), "Duplicate @Tool overload in ActionTools: " + m.getName());
                for (String s : ann.value()) workerDocChars += s.length();
            }
        }
        Set<String> chatTools = new LinkedHashSet<>();
        for (Method m : ChatTools.class.getMethods()) {
            Tool ann = m.getAnnotation(Tool.class);
            if (ann != null) {
                assertTrue(chatTools.add(m.getName()), "Duplicate @Tool overload in ChatTools: " + m.getName());
            }
        }

        assertEquals(Set.of(
                "observe", "inspect", "lookup", "locate", "quest",
                "move", "mine", "craft", "worldInteract", "combat",
                "gear", "storage", "ui", "build", "map", "plan", "say"
        ), workerTools);
        assertEquals(Set.of(
                "dispatchAction", "observe", "inspect", "lookup", "locate", "quest", "map"
        ), chatTools);

        Set<String> uniqueAll = new LinkedHashSet<>(workerTools);
        uniqueAll.addAll(chatTools);
        assertEquals(18, uniqueAll.size(), "V5 total unique tools must equal 18");
        assertTrue(workerDocChars < 3500, "ActionTools @Tool descriptions should stay <3500 chars, was " + workerDocChars);
    }

    @Test
    void argParserHandlesCoordsBoundsAndUiBatchScripts() {
        assertArrayEquals(new int[]{12, 64, -30}, ToolArgParser.parseCoords3("12 64 -30"));
        assertArrayEquals(new int[]{12, 64, -30}, ToolArgParser.parseCoords3("12, 64, -30"));
        assertNull(ToolArgParser.parseCoords3("12 64"));
        assertArrayEquals(new int[]{1, 2, 3, 4, 5, 6}, ToolArgParser.parseCoords6("1 2 3, 4 5 6"));
        assertArrayEquals(new String[]{"diamond_pickaxe", "netherite_ingot", ""}, ToolArgParser.splitCsvParts("diamond_pickaxe, netherite_ingot", 3));

        List<ToolArgParser.UiStep> steps = ToolArgParser.parseUiBatch("open:10 64 20; click:36:0:QUICK_MOVE; button:2; close");
        assertEquals(4, steps.size());
        assertEquals("open", steps.get(0).op());
        assertEquals("10 64 20", steps.get(0).target());
        assertEquals("click", steps.get(1).op());
        assertEquals(36, steps.get(1).slot());
        assertEquals(0, steps.get(1).button());
        assertEquals("QUICK_MOVE", steps.get(1).clickType());
        assertEquals("button", steps.get(2).op());
        assertEquals(2, steps.get(2).slot());
        assertEquals("close", steps.get(3).op());
    }
}
