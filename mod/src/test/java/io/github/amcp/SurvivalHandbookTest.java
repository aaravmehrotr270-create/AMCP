package io.github.amcp;

import io.github.amcp.memory.MemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests externalized survival handbook sync, hot reload preservation, topic routing, and ai_notes recall. */
final class SurvivalHandbookTest {

    @TempDir
    Path tempDir;

    @Test
    void bindsHandbookPreservesUserEditsHotReloadsAndReadsAiNotes() throws Exception {
        try {
            SurvivalHandbook.bindAndSync(tempDir);
            Path handbookDir = tempDir.resolve("handbook");

            assertTrue(Files.isRegularFile(handbookDir.resolve(SurvivalHandbook.EARLY_FILE)));
            assertTrue(Files.isRegularFile(handbookDir.resolve(SurvivalHandbook.BACKPACK_FILE)));
            assertTrue(Files.isRegularFile(handbookDir.resolve(SurvivalHandbook.GEAR_FILE)));
            assertTrue(Files.isRegularFile(handbookDir.resolve(SurvivalHandbook.QUEST_FILE)));
            assertTrue(Files.isRegularFile(handbookDir.resolve(SurvivalHandbook.AUTO_PROFILE_FILE)));
            assertTrue(Files.isRegularFile(handbookDir.resolve(SurvivalHandbook.CUSTOM_OVERRIDES_FILE)));

            // Customize one card and custom-overrides.md, then re-bind to confirm user edits survive.
            String customCardMarker = "CUSTOM_USER_BACKPACK_RULE: prioritize diamond upgrade ASAP";
            Files.writeString(handbookDir.resolve(SurvivalHandbook.BACKPACK_FILE),
                    "# Custom Backpack\n" + customCardMarker + "\n", StandardCharsets.UTF_8);
            Files.writeString(handbookDir.resolve(SurvivalHandbook.CUSTOM_OVERRIDES_FILE),
                    "# header comment only\n优先做出传送石碑传送回家\n", StandardCharsets.UTF_8);

            SurvivalHandbook.bindAndSync(tempDir);

            try (MemoryStore store = new MemoryStore(tempDir.resolve("notes.db"))) {
                store.saveAiNote("toms_storage_tip", "连接器放在箱子墙背面");
                var notes = store.allAiNotes(5);
                assertTrue(notes.containsKey("toms_storage_tip"));

                String index = SurvivalHandbook.readHandbook("", store);
                assertTrue(index.contains("生存手册目录"), "missing index header: " + index);
                assertTrue(index.contains("本整合包实用生态速查"), "missing auto pack profile: " + index);
                assertTrue(index.contains("amcp-pack-fingerprint:"), "missing auto pack fingerprint: " + index);
                assertTrue(index.contains("优先做出传送石碑传送回家"), "missing custom rule: " + index);
                assertFalse(index.contains("# header comment only"), "comment line leaked: " + index);
                assertTrue(index.contains("连接器放在箱子墙背面"), "missing ai_note in index: " + index);

                String backpack = SurvivalHandbook.readHandbook("backpack", store);
                assertTrue(backpack.contains(customCardMarker), "hot reload edit lost: " + backpack);

                // Default card (fresh dir without user override) explicitly puts upgrading main backpack first.
                SurvivalHandbook.bindForTest(null);
                String defaultBackpack = SurvivalHandbook.readHandbook("backpack", store);
                assertTrue(defaultBackpack.contains("升级主背囊"), "default card should prioritize upgrading: " + defaultBackpack);

                String gear = SurvivalHandbook.readHandbook("gear", store);
                assertTrue(gear.contains("配饰"), "missing gear guide: " + gear);

                String quest = SurvivalHandbook.readHandbook("quest", store);
                assertTrue(quest.contains("FTB Quests"), "missing quest guide: " + quest);

                // Verify legacy V4 cards auto-upgrade on bindAndSync without clobbering user custom edits.
                SurvivalHandbook.bindForTest(null);
                Path upgradeDir = tempDir.resolve("legacyUpgrade");
                Path upgradeHandbookDir = upgradeDir.resolve("handbook");
                Files.createDirectories(upgradeHandbookDir);
                Files.writeString(upgradeHandbookDir.resolve(SurvivalHandbook.EARLY_FILE),
                        "# Old V4 Early Card\nUse questOverview(\"\") and useBlock().\n",
                        StandardCharsets.UTF_8);
                Files.writeString(upgradeHandbookDir.resolve(SurvivalHandbook.GEAR_FILE),
                        "# Custom Admin Gear Card\nCustom rule without V4 legacy calls.\n",
                        StandardCharsets.UTF_8);
                // Also verify backticked V4 legacy names without '(' in 02-backpack-storage.md auto-upgrade.
                Files.writeString(upgradeHandbookDir.resolve(SurvivalHandbook.BACKPACK_FILE),
                        "# Old 02\nUse `lookupRecipe` and `modpackOverview`.\n",
                        StandardCharsets.UTF_8);

                SurvivalHandbook.bindAndSync(upgradeDir);
                String upgradedEarly = Files.readString(upgradeHandbookDir.resolve(SurvivalHandbook.EARLY_FILE), StandardCharsets.UTF_8);
                assertTrue(upgradedEarly.contains("amcp-card-version: " + SurvivalHandbook.BUNDLED_CARD_VERSION),
                        "legacy V4 card should upgrade automatically: " + upgradedEarly);
                assertFalse(upgradedEarly.contains("questOverview("));

                String upgradedBackpack = Files.readString(upgradeHandbookDir.resolve(SurvivalHandbook.BACKPACK_FILE), StandardCharsets.UTF_8);
                assertTrue(upgradedBackpack.contains("amcp-card-version: " + SurvivalHandbook.BUNDLED_CARD_VERSION),
                        "backtick V4 card should upgrade automatically: " + upgradedBackpack);
                assertFalse(upgradedBackpack.contains("`lookupRecipe`"));

                String preservedGear = Files.readString(upgradeHandbookDir.resolve(SurvivalHandbook.GEAR_FILE), StandardCharsets.UTF_8);
                assertTrue(preservedGear.contains("Custom rule without V4 legacy calls"),
                        "custom card without V4 signatures must survive upgrade");

                // All bundled handbook cards and persona.md must be V5-clean.
                String[] v4Names = {"useBackpack(", "questOverview(", "questAct(", "readHandbook(",
                        "searchRegistry(", "lookupRecipe(", "mineVein(", "scanArea(",
                        "todoWrite(", "useBlock(", "modpackOverview("};
                for (String card : new String[]{
                        SurvivalHandbook.EARLY_FILE, SurvivalHandbook.BACKPACK_FILE,
                        SurvivalHandbook.GEAR_FILE, SurvivalHandbook.QUEST_FILE}) {
                    try (var cardIn = SurvivalHandbook.class.getResourceAsStream("/amcp/handbook/" + card)) {
                        assertTrue(cardIn != null, "bundled card missing: " + card);
                        String content = new String(cardIn.readAllBytes(), StandardCharsets.UTF_8);
                        assertTrue(content.contains("amcp-card-version: " + SurvivalHandbook.BUNDLED_CARD_VERSION),
                                card + " missing version header");
                        for (String v4 : v4Names) {
                            assertFalse(content.contains(v4), card + " leaked legacy V4 call " + v4);
                        }
                    }
                }
                try (var in = SurvivalHandbook.class.getResourceAsStream("/amcp/persona.md")) {
                    assertTrue(in != null, "bundled persona.md missing");
                    String persona = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    assertTrue(persona.contains("plan(\"note\""), "persona.md should encourage plan(\"note\")");
                    for (String v4 : v4Names) {
                        assertFalse(persona.contains(v4), "persona.md leaked legacy V4 call " + v4);
                    }
                }
            }
        } finally {
            SurvivalHandbook.bindForTest(null);
        }
    }
}
