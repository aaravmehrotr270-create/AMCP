package io.github.amcp;

import io.github.amcp.exec.SlotRoleFormat;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-JVM verification for AMCP V5 Phase 2 guidebook parsing and GUI slot role compression. */
final class V5Phase2Test {

    @Test
    void patchouliMarkupStrippingAndEntryJsonParsingResolveTranslationsAndRecipes() {
        String cleaned = ModpackGuidebookBridge.stripPatchouliMarkup(
                "Use $(item)Osmium$()$(br)Steps:$(li)Place $(l:machines/infuser)Infuser$(/l)$(br2)Done.");
        assertEquals("Use Osmium\nSteps:\n- Place Infuser\n\nDone.", cleaned);

        String json = """
                {
                  "name": "book.testmod.entry.infuser",
                  "category": "testmod:machines",
                  "pages": [
                    {
                      "type": "text",
                      "title": "book.testmod.page_title",
                      "text": "book.testmod.page_text"
                    },
                    {
                      "type": "crafting",
                      "recipe": "testmod:metallurgic_infuser"
                    }
                  ]
                }
                """;
        Map<String, String> lang = Map.of(
                "book.testmod.entry.infuser", "Metallurgic Infuser",
                "book.testmod.page_title", "Overview",
                "book.testmod.page_text", "Combines $(item)Iron$() with $(item)Redstone$()."
        );
        ModpackGuidebookBridge.GuideEntry entry = ModpackGuidebookBridge.parsePatchouliEntryJson(
                "testmod", "testmod:guide", "Test Mod Guide", "machines/infuser.json", json, lang);
        assertNotNull(entry);
        assertEquals("Metallurgic Infuser", entry.title());
        assertEquals("machines", entry.category());
        assertTrue(entry.body().contains("**Overview**: Combines Iron with Redstone."),
                "Unexpected body: " + entry.body());
        assertEquals(1, entry.recipes().size());
        assertEquals("testmod:metallurgic_infuser", entry.recipes().get(0));
    }

    @Test
    void guideMeMarkdownCleanerStripsFrontmatterAndConvertsRecipeAndItemLinks() {
        String md = """
                ---
                navigation:
                  title: Autocrafting
                  icon: pattern_provider
                ---

                # Autocrafting

                <GameScene zoom="4">
                  <ImportStructure src="setup.snbt" />
                </GameScene>

                Craft <RecipeFor id="ae2:pattern_provider" /> and connect <ItemLink id="ae2:cable" />.
                """;
        String out = ModpackGuidebookBridge.cleanGuideMarkdown(md);
        assertFalse(out.contains("navigation:"));
        assertFalse(out.contains("<GameScene"));
        assertTrue(out.contains("# Autocrafting"));
        assertTrue(out.contains("[配方:ae2:pattern_provider]"));
        assertTrue(out.contains("[物品:ae2:cable]"));
    }

    @Test
    void slotRoleCompressionFormatsContiguousRangesAndSkipsPlayerSlots() {
        assertEquals("0:OUTPUT, 1-9:CRAFT", SlotRoleFormat.compressSlotRoles(Arrays.asList(
                "OUTPUT", "CRAFT", "CRAFT", "CRAFT", "CRAFT", "CRAFT", "CRAFT", "CRAFT", "CRAFT", "CRAFT",
                null, null, null
        )));
        assertEquals("0:INPUT, 1:FUEL, 2:OUTPUT", SlotRoleFormat.compressSlotRoles(Arrays.asList(
                "INPUT", "FUEL", "OUTPUT", null
        )));
        assertEquals("0-26:INPUT", SlotRoleFormat.compressSlotRoles(
                java.util.Collections.nCopies(27, "INPUT")));
    }
}
