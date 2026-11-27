package io.github.amcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-JVM unit tests for AmcpConfig bot.auto_op defaults and salience tier definitions. */
final class ModpackSalienceEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void botAutoOpDefaultsTrueAndRespectsPropertyOverrides() throws Exception {
        assertTrue(AmcpConfig.isBotAutoOp());
        Path defaultDir = tempDir.resolve("defaultCfg");
        Path falseDir = tempDir.resolve("falseCfg");
        Path restoreDir = tempDir.resolve("restoreCfg");
        try {
            AmcpConfig.bind(defaultDir);
            assertTrue(AmcpConfig.isBotAutoOp());
            String written = Files.readString(defaultDir.resolve("amcp.properties"), StandardCharsets.UTF_8);
            assertTrue(written.contains("bot.auto_op=true"), "missing default bot.auto_op=true in:\n" + written);

            Files.createDirectories(falseDir);
            Files.writeString(falseDir.resolve("amcp.properties"),
                    "operator.name=TestHost\nbot.auto_op=false\n", StandardCharsets.UTF_8);
            AmcpConfig.bind(falseDir);
            assertFalse(AmcpConfig.isBotAutoOp());
            assertTrue(AmcpConfig.isOperator("testhost"));

            AmcpConfig.bind(restoreDir);
            assertTrue(AmcpConfig.isBotAutoOp());
        } finally {
            AmcpConfig.bind(restoreDir);
        }
    }

    @Test
    void salienceTiersExposeThreeDistinctLevels() {
        var tiers = Arrays.asList(ModpackSalienceEngine.SalienceTier.values());
        assertEquals(3, tiers.size());
        assertTrue(tiers.contains(ModpackSalienceEngine.SalienceTier.TIER_S));
        assertTrue(tiers.contains(ModpackSalienceEngine.SalienceTier.TIER_A));
        assertTrue(tiers.contains(ModpackSalienceEngine.SalienceTier.TIER_C));
    }
}
