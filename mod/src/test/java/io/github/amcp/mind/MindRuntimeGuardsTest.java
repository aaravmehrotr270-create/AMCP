package io.github.amcp.mind;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression tests guarding against silent stream retry loops after tool calls and STOP preemption. */
final class MindRuntimeGuardsTest {

    @Test
    void streamErrorAfterToolCallsDoesNotReplayPrompt() {
        assertTrue(MindRuntime.shouldSkipBlockingFallback(true));
        assertFalse(MindRuntime.shouldSkipBlockingFallback(false));
    }

    @Test
    void detectsMaxToolCallingRoundTripsErrorsEvenWhenWrapped() {
        var exact = new RuntimeException(
                "Something is wrong, exceeded 12 tool calling round trips (maxToolCallingRoundTrips)");
        var wrapped = new IllegalStateException("stream aborted", exact);
        var unrelated = new RuntimeException("connection reset");

        assertTrue(MindRuntime.isToolRoundLimitError(exact));
        assertTrue(MindRuntime.isToolRoundLimitError(wrapped));
        assertFalse(MindRuntime.isToolRoundLimitError(unrelated));
    }

    @Test
    void detectsStoppedByUserErrorWhenWrapped() {
        var direct = new RuntimeException("STOPPED_BY_USER");
        var wrapped = new IllegalStateException("tool aborted", direct);
        var other = new RuntimeException("network error");

        assertTrue(MindRuntime.isStoppedByUserError(direct));
        assertTrue(MindRuntime.isStoppedByUserError(wrapped));
        assertFalse(MindRuntime.isStoppedByUserError(other));
    }

    @Test
    void suppressesNearDuplicateSpeechWithinSameTurnWithoutBlockingDistinctUpdates() {
        String first = "在挖铁矿石，凑够铁做头盔和靴子，头和脚还空着。";
        String paraphraseA = "在挖矿——下面几格就是铁矿，我挖点上来，好把铁头盔和铁靴子补上，头脚还空着呢。";
        String paraphraseB = "在挖铁矿石补装备，还缺铁头盔和铁靴子。刚合了几块木板和木棍做了把石镐。";
        String distinctNextStep = "原铁已经烧成铁锭，现在回基地合成头盔。";

        assertTrue(MindRuntime.isNearDuplicateSpeech(paraphraseA, List.of(first)));
        assertTrue(MindRuntime.isNearDuplicateSpeech(paraphraseB, List.of(first)));
        assertFalse(MindRuntime.isNearDuplicateSpeech(distinctNextStep, List.of(first)));
        assertFalse(MindRuntime.isNearDuplicateSpeech("我先看看任务书里的章节。", List.of("背包里的铁锭已经放进箱子了。")));
    }

    @Test
    void detectsContextOverflowAndModelUnavailableErrors() {
        assertTrue(MindRuntime.isContextLengthOverflowError(
                new RuntimeException("This model's maximum context length is 131072 tokens")));
        assertTrue(MindRuntime.isContextLengthOverflowError(
                new IllegalStateException("wrapper", new RuntimeException("context_length_exceeded"))));
        assertFalse(MindRuntime.isContextLengthOverflowError(new RuntimeException("connection reset")));

        assertTrue(MindRuntime.isModelUnavailableError(new java.net.ConnectException("Connection refused")));
        assertTrue(MindRuntime.isModelUnavailableError(new java.net.http.HttpTimeoutException("request timed out")));
        assertTrue(MindRuntime.isModelUnavailableError(
                new RuntimeException("Chat completion failed: no choices returned in response")));
        assertTrue(MindRuntime.isModelUnavailableError(new RuntimeException("error code: 520")));
        assertTrue(MindRuntime.isModelUnavailableError(new RuntimeException("HTTP 522 timed out")));
        assertFalse(MindRuntime.isModelUnavailableError(new IllegalArgumentException("invalid tool arg")));
    }

    @Test
    void disablesThinkingForReasoningChatModelsAndStripsDualLaneEphemeralBlocks() {
        assertTrue(MindModelFactory.shouldDisableThinkingForChat("deepseek-v4.1-flash"));
        assertTrue(MindModelFactory.shouldDisableThinkingForChat("qwen3-32b"));
        assertTrue(MindModelFactory.shouldDisableThinkingForChat("glm-4.5-air"));
        assertFalse(MindModelFactory.shouldDisableThinkingForChat("gpt-4o-mini"));

        String rawPrompt = "[玩家 jiuqio]：我在河边等你\n"
                + "<最近公屏消息（注意发言人前缀与对话对象）>\n[玩家 a] hi\n</最近公屏消息>\n"
                + "<后台行动最新进展>\n[dispatch] last_tool=goto\n</后台行动最新进展>\n"
                + "<整合包任务书与推荐目标>\nchapter 1\n</整合包任务书与推荐目标>\n"
                + "当前世界：\nhp=20";
        String stripped = CompactingChatMemory.stripEphemeralSnapshot(rawPrompt);
        assertTrue(stripped.equals("[玩家 jiuqio]：我在河边等你"),
                "expected ephemeral markers stripped cleanly, got: " + stripped);
    }
}
