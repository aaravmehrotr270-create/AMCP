package io.github.amcp.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TodoBoardTest {

    @Test
    void jsonAndLineParsingEnforcesSingleInProgressAndPersistsAcrossReopen(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("todos.db");
        String json = "["
                + "{\"id\":\"t1\",\"title\":\"拿铁镐与面包\",\"status\":\"IN_PROGRESS\",\"priority\":1,\"detail\":\"home chest\"},"
                + "{\"id\":\"t2\",\"title\":\"挖铁矿\",\"status\":\"IN_PROGRESS\",\"priority\":2,\"detail\":\"y=32\"},"
                + "{\"id\":\"t3\",\"title\":\"切石机做楼梯\",\"status\":\"PENDING\",\"priority\":3}"
                + "]";
        List<TodoItem> parsed = TodoBoard.parseItems(json, 1000L);
        assertEquals(3, parsed.size());
        assertEquals(TodoItem.IN_PROGRESS, parsed.get(0).status());
        assertEquals(TodoItem.PENDING, parsed.get(1).status());
        assertEquals(TodoItem.PENDING, parsed.get(2).status());

        try (MemoryStore store = new MemoryStore(db)) {
            store.replaceTodos(parsed);
            assertTrue(TodoBoard.hasRunnable(store.todos()));
            store.updateTodo("t1", "COMPLETED", "已从箱子取出");
            store.updateTodo("t2", "IN_PROGRESS", "挖掘中");
        }

        try (MemoryStore reopened = new MemoryStore(db)) {
            List<TodoItem> afterReopen = reopened.todos();
            assertEquals(3, afterReopen.size());
            assertEquals(TodoItem.COMPLETED, afterReopen.get(0).status());
            assertEquals("已从箱子取出", afterReopen.get(0).detail());
            assertEquals(TodoItem.IN_PROGRESS, afterReopen.get(1).status());
            assertEquals(1, reopened.clearTodos(true));
            assertEquals(2, reopened.todos().size());
            assertEquals(2, reopened.clearTodos(false));
            assertFalse(TodoBoard.hasRunnable(reopened.todos()));
        }

        List<TodoItem> lines = TodoBoard.parseItems("1. [IN_PROGRESS] 备料\n2. 盖房子 | 坐标 10,64,10", 2000L);
        assertEquals(2, lines.size());
        assertEquals("备料", lines.get(0).title());
        assertEquals("坐标 10,64,10", lines.get(1).detail());
    }
}
