package io.github.amcp.mind;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression tests for single-utterance TurnSpeechGate invariants across multi-round tool calls. */
final class TurnSpeechGateTest {

    @Test
    void suppressesIntermediateToolRoundNarrationAndEmitsOnlyFinalReply() {
        TurnSpeechGate gate = new TurnSpeechGate(TurnSpeechGate.Mode.CHAT);

        // Round 1 narrated before calling a lookup tool (reproduces 12:43:20 multi-reply bug).
        gate.acceptPartialToken("我先查一下附近的水源位置，");
        gate.acceptPartialToken("马上看看能不能舀到。");
        gate.onRoundHasToolCalls();

        // Round 2 narrated again before another tool call.
        gate.acceptPartialToken("已经定位到河岸了，我现在过去试一下。");
        gate.onRoundHasToolCalls();

        assertFalse(gate.hasSpoken(), "intermediate tool rounds must never emit directly");
        assertEquals("已经定位到河岸了，我现在过去试一下。", gate.lastIntermediateText());

        // Final STOP round produces the authoritative answer.
        List<String> finalLines = gate.commitFinal("能了，刚才对准水源右键一次就装上了，水桶到手。");
        assertEquals(List.of("能了，刚才对准水源右键一次就装上了，水桶到手。"), finalLines);
        assertTrue(gate.hasSpoken());
        assertEquals(TurnSpeechGate.State.FINAL_SENT, gate.state());

        // Duplicate final commit returns nothing.
        assertTrue(gate.commitFinal("能了，水桶已经到手。").isEmpty());
    }

    @Test
    void workerToolSaySuppressesNearDuplicateFinalSummaryAndCapsMilestones() {
        TurnSpeechGate gate = new TurnSpeechGate(TurnSpeechGate.Mode.WORKER);
        List<String> emitted = new ArrayList<>();

        assertTrue(gate.tryEmitToolSay(
                "我背包里没有指南针，这包里只有 Nature's Compass，我先去西北村庄找图书馆。",
                emitted::add));
        assertEquals(1, emitted.size());
        assertEquals(TurnSpeechGate.State.PROGRESS_SENT, gate.state());

        // Paraphrased final summary in the same turn is suppressed (reproduces 12:46:05 bug).
        List<String> dupFinal = gate.commitFinal(
                "指南针我手里没有，不过我已经在去西北村庄图书馆的路上了。");
        assertTrue(dupFinal.isEmpty(), "paraphrased final wrap-up after say() must be suppressed: " + dupFinal);

        // Post-final tool say is rejected.
        assertFalse(gate.tryEmitToolSay("补充一句新的话。", emitted::add));
        assertEquals(1, emitted.size());
    }

    @Test
    void workerToolSayCapsAtTwoDistinctMilestonesPerTurn() {
        TurnSpeechGate gate = new TurnSpeechGate(TurnSpeechGate.Mode.WORKER);
        List<String> emitted = new ArrayList<>();

        assertTrue(gate.tryEmitToolSay("第一阶段：先去东北铁矿区挖 12 个粗铁。", emitted::add));
        assertTrue(gate.tryEmitToolSay("第二阶段：铁矿已经挖完，回基地熔炉烧炼铁锭。", emitted::add));
        assertFalse(gate.tryEmitToolSay("第三阶段：准备用工作台合成铁镐和铁头盔。", emitted::add));

        assertEquals(2, emitted.size());
    }

    @Test
    void commitFallbackFiresOnlyWhenSilent() {
        TurnSpeechGate silentGate = new TurnSpeechGate(TurnSpeechGate.Mode.CHAT);
        List<String> fallback = silentGate.commitFallback("好，我这就去河边试一下。");
        assertEquals(List.of("好，我这就去河边试一下。"), fallback);
        assertTrue(silentGate.commitFallback("重复兜底").isEmpty());

        TurnSpeechGate spokenGate = new TurnSpeechGate(TurnSpeechGate.Mode.WORKER);
        List<String> emitted = new ArrayList<>();
        assertTrue(spokenGate.tryEmitToolSay("已经出发去矿洞了。", emitted::add));
        assertTrue(spokenGate.commitFallback("兜底文本不应该再发").isEmpty());
    }

    @Test
    void commitFinalSuppressesInternalToolBridgePlaceholders() {
        TurnSpeechGate gate1 = new TurnSpeechGate(TurnSpeechGate.Mode.WORKER);
        assertTrue(gate1.commitFinal(CompactingChatMemory.INTERNAL_TOOL_BRIDGE).isEmpty());
        assertFalse(gate1.hasSpoken() && !gate1.fullSpokenText().isEmpty());

        TurnSpeechGate gate2 = new TurnSpeechGate(TurnSpeechGate.Mode.WORKER);
        assertTrue(gate2.commitFinal("（上一轮工具已执行，等待继续决策。）").isEmpty());
        assertTrue(gate2.fullSpokenText().isEmpty());

        // BUG-11: empty commitFinal (e.g. CHAT finish=LENGTH after tool calls) must still allow commitFallback.
        TurnSpeechGate lengthTruncatedChat = new TurnSpeechGate(TurnSpeechGate.Mode.CHAT);
        lengthTruncatedChat.onRoundHasToolCalls();
        assertTrue(lengthTruncatedChat.commitFinal("").isEmpty());
        assertFalse(lengthTruncatedChat.hasSpoken());
        List<String> truncatedFallback = lengthTruncatedChat.commitFallback("刚才查配方被截断了，请直接派后台执行。");
        assertEquals(List.of("刚才查配方被截断了，请直接派后台执行。"), truncatedFallback);
        assertTrue(lengthTruncatedChat.hasSpoken());
    }
}
