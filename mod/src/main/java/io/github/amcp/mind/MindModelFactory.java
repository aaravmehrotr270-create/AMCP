package io.github.amcp.mind;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;
import io.github.amcp.AMCP;
import io.github.amcp.CharacterRuntime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Factory for LangChain4j OpenAI chat, streaming, and vision models and AiServices
 * companions for both {@link MindLane.Kind#CHAT} and {@link MindLane.Kind#WORKER} lanes,
 * including history summarization and tool-error handling.
 */
final class MindModelFactory {
    record Client(Companion companion, ChatModel rawModel, String label, boolean streaming) {
    }

    private MindModelFactory() {
    }

    static boolean shouldDisableThinkingForChat(String modelName) {
        String envOverride = System.getenv("AMCP_CHAT_DISABLE_THINKING");
        String propOverride = System.getProperty("amcp.chat.disableThinking");
        String override = (envOverride != null && !envOverride.isBlank()) ? envOverride : propOverride;
        if (override != null && !override.isBlank()) {
            String norm = override.strip().toLowerCase(Locale.ROOT);
            if ("true".equals(norm) || "1".equals(norm) || "yes".equals(norm)) return true;
            if ("false".equals(norm) || "0".equals(norm) || "no".equals(norm)) return false;
        }
        if (modelName == null || modelName.isBlank()) return false;
        String lower = modelName.toLowerCase(Locale.ROOT);
        return lower.contains("deepseek")
                || lower.contains("glm")
                || lower.contains("qwen")
                || lower.contains("doubao")
                || lower.contains("seed");
    }

    static Client buildChatClient(CharacterRuntime owner,
                                  CompactingChatMemory chatMemory,
                                  Supplier<String> personaSupplier,
                                  String baseUrl, String apiKey, String modelName) {
        boolean disableThinking = shouldDisableThinkingForChat(modelName);
        return buildRoleClient(
                owner,
                chatMemory,
                () -> personaSupplier.get() + "\n\n" + MindPromptBuilder.chatLaneSystemAddendum(),
                new ChatTools(owner),
                "chat",
                4,
                2048,
                Duration.ofSeconds(30),
                Duration.ofSeconds(40),
                disableThinking,
                baseUrl,
                apiKey,
                modelName);
    }

    static Client buildWorkerClient(CharacterRuntime owner,
                                    CompactingChatMemory workerMemory,
                                    Supplier<String> personaSupplier,
                                    String baseUrl, String apiKey, String modelName) {
        return buildRoleClient(
                owner,
                workerMemory,
                () -> personaSupplier.get() + "\n\n" + MindPromptBuilder.workerLaneSystemAddendum(),
                new ActionTools(owner),
                "worker",
                28,
                4096,
                Duration.ofSeconds(60),
                Duration.ofSeconds(75),
                false,
                baseUrl,
                apiKey,
                modelName);
    }

    private static Client buildRoleClient(CharacterRuntime owner,
                                          CompactingChatMemory memory,
                                          Supplier<String> systemPromptSupplier,
                                          Object toolsObject,
                                          String laneTag,
                                          int maxSequentialTools,
                                          int maxTokens,
                                          Duration blockingTimeout,
                                          Duration streamingTimeout,
                                          boolean disableThinking,
                                          String baseUrl,
                                          String apiKey,
                                          String modelName) {
        var blockingBuilder = OpenAiChatModel.builder()
                .httpClientBuilder(JdkHttpClient.builder())
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.4)
                .maxTokens(maxTokens)
                .timeout(blockingTimeout)
                .maxRetries(0)
                .listeners(new ChatModelListener() {
                    @Override
                    public void onRequest(ChatModelRequestContext ctx) {
                        var request = ctx.chatRequest();
                        int chars = 0;
                        for (var message : request.messages()) {
                            chars += message.toString().length();
                        }
                        AMCP.LOG.info("[AMCP] mind {} request[{}]: model={} messages={} chars={} tools={}",
                                laneTag, owner.name(), request.modelName(), request.messages().size(), chars,
                                request.toolSpecifications() == null
                                        ? 0 : request.toolSpecifications().size());
                    }

                    @Override
                    public void onResponse(ChatModelResponseContext ctx) {
                        var usage = ctx.chatResponse().tokenUsage();
                        if (usage != null && usage.inputTokenCount() != null) {
                            memory.recordProviderInputTokens(usage.inputTokenCount());
                        }
                        var aiMsg = ctx.chatResponse().aiMessage();
                        AMCP.LOG.info("[AMCP] mind {} response[{}]: usage={} finish={} toolCalls={}",
                                laneTag, owner.name(), usage,
                                ctx.chatResponse().finishReason(),
                                aiMsg != null && aiMsg.hasToolExecutionRequests());
                    }

                    @Override
                    public void onError(ChatModelErrorContext ctx) {
                        AMCP.LOG.warn("[AMCP] mind {} error[{}]: {}",
                                laneTag, owner.name(), ctx.error().toString());
                    }
                });
        var streamingBuilder = OpenAiStreamingChatModel.builder()
                .httpClientBuilder(JdkHttpClient.builder())
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.4)
                .maxTokens(maxTokens)
                .timeout(streamingTimeout);
        if (disableThinking) {
            Map<String, Object> noThinking = Map.of("thinking", Map.of("type", "disabled"));
            blockingBuilder.customParameters(noThinking);
            streamingBuilder.customParameters(noThinking);
        }
        ChatModel blocking = blockingBuilder.build();
        StreamingChatModel streaming = streamingBuilder.build();
        ChatModel summarizerModel = OpenAiChatModel.builder()
                .httpClientBuilder(JdkHttpClient.builder())
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.2)
                .maxTokens(1024)
                .timeout(Duration.ofSeconds(25))
                .maxRetries(0)
                .build();
        memory.setSummarizer(segment -> summarizeHistory(summarizerModel, segment));
        Companion companion = AiServices.builder(Companion.class)
                .chatModel(blocking)
                .streamingChatModel(streaming)
                .chatMemory(memory)
                .systemMessageProvider(id -> systemPromptSupplier.get())
                .tools(toolsObject)
                .hallucinatedToolNameStrategy(request -> ToolExecutionResultMessage.from(
                        request, "工具名称无效: " + request.name() + "（请每次只调用一个真实存在的工具名，不要拼接多个工具名）"))
                .toolExecutionErrorHandler((error, ctx) -> {
                    if (MindRuntime.isStoppedByUserError(error)) {
                        throw error instanceof RuntimeException re
                                ? re : new RuntimeException("STOPPED_BY_USER", error);
                    }
                    String msg = error == null ? null : error.getMessage();
                    return ToolErrorHandlerResult.text(
                            msg != null && !msg.isBlank() ? msg : String.valueOf(error));
                })
                .toolArgumentsErrorHandler((error, ctx) -> ToolErrorHandlerResult.text(
                        "工具参数解析失败，请检查参数名与类型后重试: "
                                + (error == null ? "invalid arguments" : error.getMessage())))
                .maxSequentialToolsInvocations(maxSequentialTools)
                .build();
        List<String> toolNames = new ArrayList<>();
        for (var method : toolsObject.getClass().getMethods()) {
            if (method.isAnnotationPresent(dev.langchain4j.agent.tool.Tool.class)) {
                toolNames.add(method.getName());
            }
        }
        AMCP.LOG.info("[AMCP] mind {} tools[{}] (disableThinking={}): {}",
                laneTag, owner.name(), disableThinking, toolNames);
        return new Client(companion, blocking, modelName, true);
    }

    static ChatModel buildVisionModel(String baseUrl, String apiKey, String modelName) {
        return OpenAiChatModel.builder()
                .httpClientBuilder(JdkHttpClient.builder())
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .temperature(0.2)
                .maxTokens(1500)
                .timeout(Duration.ofSeconds(25))
                .maxRetries(0)
                .customParameters(Map.of("thinking", Map.of("type", "disabled")))
                .build();
    }

    private static String summarizeHistory(ChatModel model, List<ChatMessage> segment) {
        if (model == null || segment == null || segment.isEmpty()) return null;
        String transcript = CompactingChatMemory.renderSegmentForSummary(segment);
        String instruction = "请把下面这段你与玩家先前的早期对话压缩成简洁但信息完整的中文记忆摘要，保留所有关键事实："
                + "玩家身份与约定、坐标/家/床/箱子位置、材料数量、未完成任务与重要决定。"
                + "直接输出摘要正文，不要多余寒暄：\n\n" + transcript;
        ChatResponse response = model.chat(UserMessage.from(instruction));
        if (response != null && response.aiMessage() != null && response.aiMessage().text() != null) {
            return response.aiMessage().text().strip();
        }
        return null;
    }
}
