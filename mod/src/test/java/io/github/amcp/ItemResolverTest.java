package io.github.amcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ItemResolverTest {

    @Test
    void resolvesChineseAliasesAndStrippedLogs() {
        assertEquals("cherry_log", ItemResolver.resolvePure("去皮樱花原木", w -> false));
        assertEquals("spruce_log", ItemResolver.resolvePure("minecraft:stripped_spruce_log", w -> false));
        assertEquals("dark_oak_log", ItemResolver.resolvePure("深色橡木原木", w -> false));
        assertEquals("stonecutter", ItemResolver.resolvePure("切石机", w -> false));
        assertEquals("blast_furnace", ItemResolver.resolvePure("高炉", w -> false));
        assertEquals("cherry_planks", ItemResolver.resolvePure("木板", "cherry"::equals));
    }

    @Test
    void preservesModdedIdsChineseAliasesAndTags() {
        assertEquals("modpack:custom_ingot",
                ItemResolver.resolvePure("modpack:custom_ingot", w -> false));
        assertEquals("create:zinc_ore",
                ItemResolver.resolvePure("create:zinc_ore", w -> false));
        assertEquals("#c:ores",
                ItemResolver.resolvePure("#c:ores", w -> false));
        assertEquals("amethyst_shard",
                ItemResolver.resolvePure("紫水晶碎片", w -> false));
        assertEquals("oak_log",
                ItemResolver.resolvePure("去皮橡木", w -> false));
    }
}
