package io.github.amcp;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * v15 Phase 1 gate: prove LangChain4j + Jackson load inside a NeoForge GameTest.
 *
 * This test does not call a network backend. A stub ChatModel records the
 * ChatRequest that AiServices builds, so we can assert that the @Tool method was
 * converted into a ToolSpecification with a real JSON schema (the Jackson path).
 * The live endpoint is exercised separately.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public class SmokeMindTest {

    @GameTest(template = "platform", timeoutTicks = 200)
    public void langchain4jLoadsAndGeneratesToolSchema(GameTestHelper helper) {
        RecordingChatModel model = new RecordingChatModel();

        SmokeAssistant assistant = AiServices.builder(SmokeAssistant.class)
                .chatModel(model)
                .tools(new SmokeTools())
                .build();

        String answer = assistant.chat("smoke");

        helper.assertTrue("stub-ok".equals(answer),
                "AiServices returned " + answer);
        helper.assertTrue(model.request != null,
                "stub ChatModel was not called");
        helper.assertTrue(model.request.toolSpecifications() != null
                        && model.request.toolSpecifications().size() == 1,
                "expected exactly one tool specification, got "
                        + (model.request.toolSpecifications() == null
                        ? "null"
                        : model.request.toolSpecifications().size()));

        var spec = model.request.toolSpecifications().get(0);
        helper.assertTrue("ping".equals(spec.name()),
                "unexpected tool name: " + spec.name());
        helper.assertTrue(spec.parameters() != null
                        && spec.parameters().properties() != null
                        && spec.parameters().properties().containsKey("text"),
                "tool schema is missing the text parameter: " + spec.parameters());

        AMCP.LOG.info("[AMCP] Phase 1 smoke: LangChain4j loaded, tool schema={}", spec);
        helper.succeed();
    }

    interface SmokeAssistant {
        @SystemMessage("You are an AMCP smoke test.")
        String chat(@UserMessage String message);
    }

    static class SmokeTools {
        @Tool("Echo a test string")
        public String ping(@P(name = "text", value = "text to echo") String text) {
            return "pong:" + text;
        }
    }

    static class RecordingChatModel implements ChatModel {
        ChatRequest request;

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            this.request = chatRequest;
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from("stub-ok"))
                    .build();
        }
    }
}
