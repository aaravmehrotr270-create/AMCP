package io.github.amcp;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-JVM unit tests for FTB Quests 1.21.1 chapter filename reflection fallbacks. */
final class ModpackQuestBridgeTest {

    public static final class PathOnlyChapter {
        public Optional<Path> getPath() {
            return Optional.of(Path.of("quests/chapters/getting_started.snbt"));
        }

        public String getCodeString() {
            return "ABC123";
        }
    }

    public static final class CodeOnlyChapter {
        public String getCodeStringForFilename() {
            return "chapter_77aabb";
        }

        public String getCodeString() {
            return "77AABB";
        }
    }

    public static final class LegacyChapter {
        public String getFilename() {
            return "legacy_intro.snbt";
        }

        public String getCodeString() {
            return "000111";
        }
    }

    @Test
    void stripQuestExtensionRemovesSnbtAndJsonSuffixes() {
        assertEquals("getting_started", QuestReflectionSupport.stripQuestExtension("getting_started.snbt"));
        assertEquals("allthemodium", QuestReflectionSupport.stripQuestExtension(" allthemodium.JSON "));
        assertEquals("plain_name", QuestReflectionSupport.stripQuestExtension("plain_name"));
        assertEquals("", QuestReflectionSupport.stripQuestExtension(null));
    }

    @Test
    void extractChapterFilenameSupportsGetPathAndCodeStringFallbacks() {
        assertEquals("getting_started", QuestReflectionSupport.extractChapterFilename(
                new PathOnlyChapter(), null, null, null, null, null));
        assertEquals("chapter_77aabb", QuestReflectionSupport.extractChapterFilename(
                new CodeOnlyChapter(), null, null, null, null, null));
        assertEquals("legacy_intro", QuestReflectionSupport.extractChapterFilename(
                new LegacyChapter(), null, null, null, null, null));
        assertEquals("", QuestReflectionSupport.extractChapterFilename(
                null, null, null, null, null, null));
    }

    @Test
    void filterPlaceholderDetectionSkipsSmartFilters() {
        assertTrue(QuestReflectionSupport.isFilterPlaceholderId("ftbfiltersystem:smart_filter"));
        assertTrue(QuestReflectionSupport.isFilterPlaceholderId("itemfilters:or"));
        assertTrue(QuestReflectionSupport.isFilterPlaceholderId("mod:custom_smart_filter"));
        assertFalse(QuestReflectionSupport.isFilterPlaceholderId("ironchest:iron_chest"));
        assertFalse(QuestReflectionSupport.isFilterPlaceholderId(""));
        assertFalse(QuestReflectionSupport.isFilterPlaceholderId(null));
    }

    @Test
    void extractFilterTargetsParsesItemsTagsModsAndExcludesNotClauses() {
        assertEquals(
                List.of("ironchest:iron_chest", "sophisticatedstorage:iron_chest"),
                QuestReflectionSupport.extractFilterTargets(
                        "or(item(ironchest:iron_chest)item(sophisticatedstorage:iron_chest))",
                        tag -> List.of(),
                        4));

        Map<String, List<String>> tags = Map.of(
                "c:chests/gold", List.of("ironchest:gold_chest", "sophisticatedstorage:gold_chest"),
                "c:chests", List.of("minecraft:chest", "ironchest:iron_chest")
        );
        assertEquals(
                List.of("ironchest:gold_chest", "sophisticatedstorage:gold_chest"),
                QuestReflectionSupport.extractFilterTargets("item_tag(#c:chests/gold)", tags::get, 4));

        assertEquals(
                List.of("ironchest:iron_chest", "sophisticatedstorage:iron_chest"),
                QuestReflectionSupport.extractFilterTargets(
                        "and(item(ironchest:iron_chest)not(item(minecraft:chest))item(sophisticatedstorage:iron_chest))",
                        tags::get,
                        4));

        assertEquals(
                List.of("mod:ironchest"),
                QuestReflectionSupport.extractFilterTargets("mod(ironchest)", tag -> List.of(), 4));
    }
}
