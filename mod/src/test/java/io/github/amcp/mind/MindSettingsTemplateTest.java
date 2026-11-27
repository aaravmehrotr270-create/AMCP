package io.github.amcp.mind;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-JVM tests for MindSettings first-boot template creation. */
final class MindSettingsTemplateTest {

    @Test
    void ensureTemplateCreatesCommentedDefaultsWithoutClobberingExistingFile(@TempDir Path tempDir) throws Exception {
        Path cfg = tempDir.resolve("config/amcp/mind.properties");
        assertTrue(MindSettings.ensureTemplate(cfg));
        assertTrue(Files.isRegularFile(cfg));
        String content = Files.readString(cfg);
        assertTrue(content.contains("AMCP_MODEL_BASE_URL="));
        assertTrue(content.contains("AMCP_MODEL_API_KEY="));
        assertTrue(content.contains("AMCP_MODEL_NAME="));

        MindSettings loaded = MindSettings.load(cfg);
        assertFalse(loaded.hasPrimary());

        Files.writeString(cfg, "AMCP_MODEL_BASE_URL=https://example.invalid/v1\n");
        assertFalse(MindSettings.ensureTemplate(cfg));
        assertEquals("https://example.invalid/v1", MindSettings.load(cfg).baseUrl());
    }
}
