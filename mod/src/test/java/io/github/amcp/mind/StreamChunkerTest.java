package io.github.amcp.mind;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** vx1 §10.1: first-eight buffering, sentence flush and the duplicate guard. */
final class StreamChunkerTest {

    @Test
    void firstChunkWaitsForEightCharsAndASentenceEnd() {
        StreamChunker chunker = new StreamChunker();
        assertTrue(chunker.accept("你").isEmpty());
        assertTrue(chunker.accept("好").isEmpty());
        assertTrue(chunker.accept("，").isEmpty());
        assertTrue(chunker.accept("我是小鲸").isEmpty(), "flush before eight chars");
        List<String> chunks = chunker.accept("。");
        assertEquals(1, chunks.size(), "sentence end did not flush: " + chunks);
        assertEquals("你好，我是小鲸。", chunks.get(0));
    }

    @Test
    void shortReplyFlushesOnFinish() {
        StreamChunker chunker = new StreamChunker();
        assertTrue(chunker.accept("Hi").isEmpty());
        assertTrue(chunker.accept(" there").isEmpty());
        List<String> done = chunker.finish();
        assertEquals(1, done.size());
        assertEquals("Hi there", done.get(0));
    }

    @Test
    void replayedPrefixIsDropped() {
        StreamChunker chunker = new StreamChunker();
        String sentence = "你好，我是小鲸。";
        for (String token : sentence.split("")) {
            chunker.accept(token);
        }
        for (String token : sentence.split("")) {
            chunker.accept(token);
        }
        assertTrue(chunker.finish().isEmpty(), "replayed prefix was spoken twice");
        assertEquals(sentence, chunker.spokenText());
    }

    @Test
    void longRunFlushesWithoutPunctuation() {
        StreamChunker chunker = new StreamChunker();
        List<String> chunks = chunker.accept("a".repeat(StreamChunker.MAX_CHUNK));
        assertEquals(1, chunks.size());
    }

    @Test
    void splitForSpeechKeepsNaturalReplyIntactAndRespectsWordBoundaries() {
        String single = "我背包里没有指南针，这包注册表里也只有 Nature's Compass 和 Traveler's Compass，没有“探险指南针”。";
        List<String> singleOut = StreamChunker.splitForSpeech(single);
        assertEquals(List.of(single), singleOut);

        String longEnglishMix = "我刚刚把基地附近几个箱子、背包以及整合包注册表全部翻找检查了一遍，"
                + "目前确认里面既没有常规探险指南针也没有现成替代品，如果现在要定位远处的结构或村庄图书馆，接下来大概只能先试试看 "
                + "Traveler's Compass 或者顺便自己凑齐铁锭和红石再合成自然指南针，这样效率才比较高。";
        assertTrue(longEnglishMix.length() > StreamChunker.MAX_CHUNK, "test input must exceed MAX_CHUNK");
        List<String> parts = StreamChunker.splitForSpeech(longEnglishMix);
        assertTrue(parts.size() >= 2, "expected semantic split for >120 chars: " + parts);
        for (String part : parts) {
            assertTrue(part.length() <= StreamChunker.MAX_CHUNK, "chunk exceeded MAX_CHUNK: " + part);
        }
        assertTrue(parts.stream().anyMatch(p -> p.contains("Traveler's Compass")),
                "English phrase 'Traveler's Compass' must not be sliced across chunks: " + parts);
    }
}
