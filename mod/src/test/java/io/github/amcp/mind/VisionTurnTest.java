package io.github.amcp.mind;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** vx1 §8.6 Shape B: vision config fallback and stateless image UserMessage turn. */
final class VisionTurnTest {

    @Test
    void visionSettingsInheritPrimaryEndpointAndAllowOverride(@TempDir Path dir) throws Exception {
        Path inherited = dir.resolve("inherited.properties");
        Files.writeString(inherited, """
                AMCP_MODEL_BASE_URL=https://primary.example/v1
                AMCP_MODEL_API_KEY=sk-primary
                AMCP_MODEL_NAME=deep-model
                AMCP_VISION_MODEL=qwen-vl-plus
                """, StandardCharsets.UTF_8);
        MindSettings s1 = MindSettings.load(inherited);
        assertTrue(s1.hasVision());
        assertEquals("qwen-vl-plus", s1.visionModel());
        assertEquals("https://primary.example/v1", s1.effectiveVisionBaseUrl());
        assertEquals("sk-primary", s1.effectiveVisionApiKey());

        Path overridden = dir.resolve("overridden.properties");
        Files.writeString(overridden, """
                AMCP_MODEL_BASE_URL=https://primary.example/v1
                AMCP_MODEL_API_KEY=sk-primary
                AMCP_MODEL_NAME=deep-model
                AMCP_VISION_BASE_URL=https://vision.example/v1
                AMCP_VISION_API_KEY=sk-vision
                AMCP_VISION_MODEL=vl-pro
                """, StandardCharsets.UTF_8);
        MindSettings s2 = MindSettings.load(overridden);
        assertTrue(s2.hasVision());
        assertEquals("https://vision.example/v1", s2.effectiveVisionBaseUrl());
        assertEquals("sk-vision", s2.effectiveVisionApiKey());

        Path disabled = dir.resolve("disabled.properties");
        Files.writeString(disabled, """
                AMCP_MODEL_BASE_URL=https://primary.example/v1
                AMCP_MODEL_API_KEY=sk-primary
                AMCP_MODEL_NAME=deep-model
                """, StandardCharsets.UTF_8);
        assertFalse(MindSettings.load(disabled).hasVision());
    }

    @Test
    void describeVisionPngSendsBase64ImageAndTextUserMessage() {
        byte[] fakePng = new byte[]{(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4};
        ChatRequest[] captured = {null};
        ChatModel stub = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest chatRequest) {
                captured[0] = chatRequest;
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("身穿蓝色钻石胸甲，手持铁剑"))
                        .build();
            }
        };

        String reply = MindRuntime.describeVisionPng(
                stub, fakePng, "看看我这身打扮", "正前方 3 格有玩家");

        assertEquals("身穿蓝色钻石胸甲，手持铁剑", reply);
        assertNotNull(captured[0]);
        assertEquals(1, captured[0].messages().size());
        assertTrue(captured[0].messages().get(0) instanceof UserMessage);
        UserMessage user = (UserMessage) captured[0].messages().get(0);
        ImageContent img = user.contents().stream()
                .filter(c -> c instanceof ImageContent)
                .map(c -> (ImageContent) c)
                .findFirst().orElse(null);
        TextContent txt = user.contents().stream()
                .filter(c -> c instanceof TextContent)
                .map(c -> (TextContent) c)
                .findFirst().orElse(null);
        assertNotNull(img);
        assertNotNull(txt);
        assertEquals("image/png", img.image().mimeType());
        assertEquals(Base64.getEncoder().encodeToString(fakePng), img.image().base64Data());
        assertTrue(txt.text().contains("看看我这身打扮"));
        assertTrue(txt.text().contains("正前方 3 格有玩家"));
    }

    @Test
    void blankVisionReplyReturnsNullForShapeAFallback() {
        byte[] fakePng = new byte[]{(byte) 0x89, 'P', 'N', 'G', 9, 8};
        ChatModel blankStub = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest chatRequest) {
                return ChatResponse.builder().aiMessage(AiMessage.from("   ")).build();
            }
        };
        assertNull(MindRuntime.describeVisionPng(blankStub, fakePng, "看看风景", "平原"));
        assertNull(MindRuntime.describeVisionPng(blankStub, null, "看看风景", "平原"));
    }

    @Test
    void perCharacterConfigInheritsSharedVisionFromGlobalDefaults(@TempDir Path dir) throws Exception {
        Path globalFile = dir.resolve("mind.properties");
        Files.writeString(globalFile, """
                AMCP_MODEL_BASE_URL=https://shared.example/v1
                AMCP_MODEL_API_KEY=sk-shared
                AMCP_MODEL_NAME=deepseek-v4.1-flash
                AMCP_VISION_MODEL=deepseek-v4.1-flash
                """, StandardCharsets.UTF_8);
        Path charFile = dir.resolve("LingLing.properties");
        Files.writeString(charFile, """
                AMCP_MODEL_BASE_URL=https://shared.example/v1
                AMCP_MODEL_API_KEY=sk-shared
                AMCP_MODEL_NAME=deepseek-v4.1-flash
                """, StandardCharsets.UTF_8);
        Path newCharMissingFile = dir.resolve("NewBot.properties");

        MindSettings existingChar = MindSettings.load(charFile, globalFile);
        assertTrue(existingChar.hasPrimary());
        assertTrue(existingChar.hasVision());
        assertEquals("deepseek-v4.1-flash", existingChar.visionModel());

        MindSettings newlyCreatedChar = MindSettings.load(newCharMissingFile, globalFile);
        assertTrue(newlyCreatedChar.hasPrimary());
        assertTrue(newlyCreatedChar.hasVision());
        assertEquals("deepseek-v4.1-flash", newlyCreatedChar.visionModel());
    }
}
