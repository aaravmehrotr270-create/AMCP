package io.github.amcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-JVM regression tests for modpack backpack/block/handbook filters (P0). */
final class ModpackFilterRulesTest {

    @Test
    void backpackFilterAcceptsRealBagsAndRejectsBundlesAndDummies() {
        assertTrue(ModpackFilterRules.isLikelyBackpackItemId("sophisticatedbackpacks", "backpack"));
        assertTrue(ModpackFilterRules.isLikelyBackpackItemId("sophisticatedbackpacks", "netherite_backpack"));
        assertTrue(ModpackFilterRules.isLikelyBackpackItemId("travelersbackpack", "standard"));
        assertTrue(ModpackFilterRules.isLikelyBackpackItemId("backpacked", "backpack"));
        assertTrue(ModpackFilterRules.isLikelyBackpackItemId("inmis", "frayed_backpack"));
        assertTrue(ModpackFilterRules.isLikelyBackpackItemId("enderstorage", "ender_pouch"));
        assertTrue(ModpackFilterRules.isLikelyBackpackItemId("minecraft", "bundle"));
        assertTrue(ModpackFilterRules.isLikelyBackpackItemId("minecraft", "blue_shulker_box"));

        assertFalse(ModpackFilterRules.isLikelyBackpackItemId("chipped", "bundled_black_carpet"));
        assertFalse(ModpackFilterRules.isLikelyBackpackItemId("chipped", "bundled_birch_log"));
        assertFalse(ModpackFilterRules.isLikelyBackpackItemId("morered", "bundled_cable_post"));
        assertFalse(ModpackFilterRules.isLikelyBackpackItemId("occultism", "ritual_dummy/craft_upgrade_ritual_satchel"));
        assertFalse(ModpackFilterRules.isLikelyBackpackItemId("refinedstorage", "pink_creative_controller"));
    }

    @Test
    void interactiveBlockPathFilterRejectsStainsAndAcceptsMachines() {
        assertFalse(ModpackFilterRules.isInteractiveBlockPath("evilcraft", "blood_stain"));
        assertFalse(ModpackFilterRules.isInteractiveBlockPath("chipped", "mossy_cobblestone"));

        assertTrue(ModpackFilterRules.isInteractiveBlockPath("waystones", "waystone"));
        assertTrue(ModpackFilterRules.isInteractiveBlockPath("mekanism", "metallurgic_infuser"));
        assertTrue(ModpackFilterRules.isInteractiveBlockPath("ars_nouveau", "enchanting_apparatus"));
    }

    @Test
    void backpackPriorityRanksDedicatedBackpacksBeforeGenericOrVanilla() {
        int soph = ModpackFilterRules.backpackProfilePriority("sophisticatedbackpacks", "backpack");
        int ender = ModpackFilterRules.backpackProfilePriority("enderstorage", "ender_pouch");
        int vanilla = ModpackFilterRules.backpackProfilePriority("minecraft", "shulker_box");
        int generic = ModpackFilterRules.backpackProfilePriority("somemod", "travel_satchel");

        assertEquals(0, soph);
        assertTrue(soph < ender && ender < vanilla && vanilla < generic);
    }

    @Test
    void legacyBacktickV4NamesTriggerAutoUpgradeWithoutBreakingCustomCards() {
        assertTrue(ModpackFilterRules.shouldAutoUpgradeHandbookCard(
                "# 03 Gear\nUse `searchRegistry` and `lookupRecipe` before crafting.\n", 2));
        assertTrue(ModpackFilterRules.shouldAutoUpgradeHandbookCard(
                "Call `inspectItem` and `modpackOverview` first.", 2));
        assertFalse(ModpackFilterRules.shouldAutoUpgradeHandbookCard(
                "# Custom Admin Guide\nAlways carry ender chest and torch.\n", 2));
        assertFalse(ModpackFilterRules.shouldAutoUpgradeHandbookCard(
                "<!-- amcp-card-version: 2 -->\n# Custom\nUse `searchRegistry` note.\n", 2));
    }
}
