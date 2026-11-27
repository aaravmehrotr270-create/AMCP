package io.github.amcp;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.time.Duration;

/**
 * v15 Phase 1 live endpoint check.
 *
 * Credentials come from the process environment only. When they are absent the
 * test records a skip and succeeds; CI/offline GameTests do not need a key.
 * Run with AMCP_MODEL_BASE_URL, AMCP_MODEL_API_KEY and AMCP_MODEL_NAME set to
 * exercise the real OpenAI-compatible endpoint and record first-response time.
 */
@GameTestHolder(AMCP.MODID)
@PrefixGameTestTemplate(false)
public class SmokeMindLiveTest {

    @GameTest(template = "platform", timeoutTicks = 1200)
    public void liveOpenAiCompatibleEndpoint(GameTestHelper helper) {
        String baseUrl = System.getenv("AMCP_MODEL_BASE_URL");
        String apiKey = System.getenv("AMCP_MODEL_API_KEY");
        String modelName = System.getenv("AMCP_MODEL_NAME");

        if (isBlank(baseUrl) || isBlank(apiKey) || isBlank(modelName)) {
            AMCP.LOG.info("[AMCP] Phase 1 live skipped: AMCP_MODEL_* not set");
            helper.succeed();
            return;
        }

        ChatModel model = OpenAiChatModel.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .timeout(Duration.ofSeconds(20))
                .maxRetries(0)
                .build();

        LiveAssistant assistant = AiServices.builder(LiveAssistant.class)
                .chatModel(model)
                .build();

        long start = System.nanoTime();
        String reply = assistant.chat("用一句中文回答：你现在能听见吗？");
        long latencyMs = (System.nanoTime() - start) / 1_000_000;

        helper.assertTrue(reply != null && !reply.isBlank(),
                "live model returned an empty reply");
        AMCP.LOG.info("[AMCP] Phase 1 live: backend={} latency_ms={} reply_chars={}",
                modelName, latencyMs, reply.length());
        helper.succeed();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    interface LiveAssistant {
        String chat(String message);
    }
}
