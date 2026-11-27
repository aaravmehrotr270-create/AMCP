package io.github.amcp.mind;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CompactingChatMemoryTest {

    @Test
    void defaultWindowIs512kWith384kCompactionThresholdAndFiresNotice() {
        assertEquals(512_000, CompactingChatMemory.DEFAULT_MAX_CONTEXT_TOKENS);
        assertEquals(384_000, CompactingChatMemory.DEFAULT_COMPRESS_TRIGGER_TOKENS);

        AtomicInteger notices = new AtomicInteger();
        CompactingChatMemory memory = new CompactingChatMemory("XiaoJing", 1024, 512, 2,
                segment -> "摘要: 玩家需求已保留");
        memory.setOnCompactionStart(notices::incrementAndGet);
        memory.add(SystemMessage.from("你是小静。"));
        memory.add(UserMessage.from("你好，记得我住在山脚下的小屋。"));
        memory.add(AiMessage.from("记住了。"));
        memory.add(UserMessage.from("先去采点铁矿石。"));
        memory.add(AiMessage.from("好的，我去采铁矿石。"));
        memory.add(UserMessage.from("采完回来合铁装备。"));

        assertTrue(memory.forceCompactForOverflow(), "overflow compaction should shrink non-system messages");
        assertEquals(1, notices.get(), "compaction notice should fire once");
        assertTrue(memory.messages().stream().anyMatch(m ->
                CompactingChatMemory.extractText(m).contains("[先前对话压缩摘要]")));
    }

    @Test
    void multiTurnHistoryCompressesAtThresholdAndKeepsToolGroupsIntact() {
        AtomicInteger summarizeCalls = new AtomicInteger();
        CompactingChatMemory memory = new CompactingChatMemory(
                "XiaoJing",
                256,
                250,
                4,
                segment -> {
                    summarizeCalls.incrementAndGet();
                    return "玩家叫jiuqio，家里箱子在(10,70,20)，还需采集橡木原木。";
                });

        memory.add(SystemMessage.from("你是小静。"));
        memory.add(UserMessage.from("玩家 jiuqio 说：记住我叫jiuqio，我家箱子在 10 70 20。".repeat(3)));
        memory.add(AiMessage.from("好的，我记下箱子坐标在 10 70 20 了。".repeat(2)));

        ToolExecutionRequest req = ToolExecutionRequest.builder()
                .id("call_1")
                .name("collect")
                .arguments("{\"item\":\"oak_log\",\"count\":10}")
                .build();
        memory.add(AiMessage.from(List.of(req)));
        memory.add(ToolExecutionResultMessage.from(req, "accepted oak_log"));
        memory.add(AiMessage.from("我去砍树啦。"));

        // Push past the 250-token threshold so model compression triggers.
        memory.add(UserMessage.from("那你现在记得刚才说过箱子在哪以及还要做什么吗？".repeat(4)));
        memory.add(AiMessage.from("当然记得，箱子在 10 70 20，我还在继续采集原木。"));

        assertTrue(summarizeCalls.get() >= 1, "expected summarizer to run at >= 250 threshold");
        List<ChatMessage> after = memory.messages();
        assertEquals(ChatMessageType.SYSTEM, after.get(0).type(), "system persona must stay first");
        assertTrue(after.stream().anyMatch(m ->
                CompactingChatMemory.extractText(m).contains("[先前对话压缩摘要]")),
                "compressed summary message missing");

        // Ensure no AI tool request is orphaned from its tool result.
        for (int i = 0; i < after.size(); i++) {
            ChatMessage m = after.get(i);
            if (m instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
                assertTrue(i + 1 < after.size()
                                && after.get(i + 1).type() == ChatMessageType.TOOL_EXECUTION_RESULT,
                        "tool call group was split during compaction");
            }
            if (m.type() == ChatMessageType.TOOL_EXECUTION_RESULT) {
                assertTrue(i > 0 && after.get(i - 1) instanceof AiMessage prev
                                && prev.hasToolExecutionRequests(),
                        "orphan tool execution result left in memory");
            }
        }
        assertFalse(memory.estimatedTokens() > 256,
                "compacted memory exceeded hard context cap: " + memory.estimatedTokens());
    }

    @Test
    void sanitizeBeforeNewTurnStripsSnapshotsClosesDanglingToolsAndDeduplicatesRetries() {
        CompactingChatMemory memory = new CompactingChatMemory("LingLing", null);
        memory.add(SystemMessage.from("你是玲玲。"));
        memory.add(UserMessage.from("玩家 jiuqio 说：继续\n<当前任务状态>\nbuild=resumable\n</当前任务状态>\n<HIDDEN_TODO>\n#t1\n</HIDDEN_TODO>\n当前世界：\nhp=20"));
        ToolExecutionRequest craftReq = ToolExecutionRequest.builder()
                .id("call_craft")
                .name("craft")
                .arguments("{\"item\":\"loom\",\"count\":1}")
                .build();
        memory.add(AiMessage.from(List.of(craftReq)));
        memory.add(ToolExecutionResultMessage.from(craftReq, "PARTIAL (have=0, wanted=1, reason=shortfall=1)"));

        // Close dangling tool-result tail cleanly before next UserMessage arrives
        memory.sanitizeBeforeNewTurn();
        List<ChatMessage> afterToolRepair = memory.messages();
        assertEquals(ChatMessageType.AI, afterToolRepair.get(afterToolRepair.size() - 1).type(),
                "dangling tool result must be closed by an assistant bridge message");
        String strippedUser = CompactingChatMemory.extractText(afterToolRepair.get(1));
        assertTrue(strippedUser.startsWith("玩家 jiuqio 说：继续"));
        assertFalse(strippedUser.contains("<当前任务状态>"));
        assertFalse(strippedUser.contains("当前世界："));

        // Duplicate unanswered user turns collapse cleanly
        memory.add(UserMessage.from("继续"));
        memory.dropTrailingUserMessageIfUnanswered();
        memory.add(UserMessage.from("继续"));
        memory.add(UserMessage.from("继续"));
        memory.sanitizeBeforeNewTurn();
        assertEquals(ChatMessageType.USER, memory.messages().get(memory.messages().size() - 1).type());
        assertEquals(ChatMessageType.AI, memory.messages().get(memory.messages().size() - 2).type(),
                "duplicate trailing user retries must collapse to one");

        // <我的经验笔记> ephemeral injection is also stripped from historical user turns
        memory.add(AiMessage.from("好的。"));
        memory.add(UserMessage.from("玩家 jiuqio 说：去挖矿\n<我的经验笔记>\n- blood_altar: right click\n</我的经验笔记>"));
        memory.sanitizeBeforeNewTurn();
        String strippedNotes = CompactingChatMemory.extractText(memory.messages().get(memory.messages().size() - 1));
        assertFalse(strippedNotes.contains("<我的经验笔记>"));
        assertTrue(strippedNotes.startsWith("玩家 jiuqio 说：去挖矿"));
    }

    @Test
    void repeatedFallbackCompactionDoesNotNestSummaryHeadersOrKeepToolNoise() {
        CompactingChatMemory memory = new CompactingChatMemory("XiaoJing", 220, 120, 2, null);
        memory.add(SystemMessage.from("你是小静。"));
        ToolExecutionRequest toolReq = ToolExecutionRequest.builder()
                .id("c1").name("mine").arguments("{\"target\":\"oak_log\"}").build();
        for (int round = 0; round < 5; round++) {
            memory.add(UserMessage.from("玩家 jiuqio 说：第" + round + "轮帮我收集橡木原木和石材，记得标好家坐标。"));
            memory.add(AiMessage.from(List.of(toolReq)));
            memory.add(ToolExecutionResultMessage.from(toolReq, "ok"));
            memory.add(AiMessage.from("第" + round + "轮完成，已经记在家旁边箱子里。"));
        }

        assertTrue(memory.compactionCount() >= 2, "expected multiple compactions, got " + memory.compactionCount());
        long summaryMessages = memory.messages().stream()
                .map(CompactingChatMemory::extractText)
                .filter(t -> t.contains("[先前对话压缩摘要]"))
                .count();
        assertTrue(summaryMessages <= 2, "too many summary messages: " + summaryMessages);
        for (ChatMessage msg : memory.messages()) {
            String text = CompactingChatMemory.extractText(msg);
            if (text.contains("[先前对话压缩摘要]")) {
                int first = text.indexOf("[先前对话压缩摘要]");
                int second = text.indexOf("[先前对话压缩摘要]", first + 1);
                assertEquals(-1, second, "nested [先前对话压缩摘要] detected in: " + text);
                assertFalse(text.contains("- 玩家: [先前对话压缩摘要]"), "nested player summary wrapper in: " + text);
                assertFalse(text.contains("[tools:"), "raw tool call metadata leaked into summary: " + text);
            }
        }
    }
}
