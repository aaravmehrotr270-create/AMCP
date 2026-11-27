package io.github.amcp.mind;

import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.github.amcp.AMCP;

import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-character Shape B (§8.6) Tier-1 PNG vision observation gate: limits each
 * turn to at most one ephemeral vision call so screenshots never pollute chat memory.
 */
final class MindVisionClient {
    private record TurnVisionState(String userText, AtomicBoolean imageUsed, AtomicBoolean imageSucceeded) {
    }

    private volatile ChatModel visionModel;
    private volatile String visionModelName = "none";
    private volatile TurnVisionState activeTurnVision;

    void configure(ChatModel model, String name) {
        this.visionModel = model;
        this.visionModelName = (name == null || name.isBlank()) ? "none" : name;
    }

    void clear() {
        this.visionModel = null;
        this.visionModelName = "none";
        this.activeTurnVision = null;
    }

    String modelName() {
        return visionModelName;
    }

    void beginTurn(String userText) {
        this.activeTurnVision = new TurnVisionState(userText, new AtomicBoolean(false), new AtomicBoolean(false));
    }

    boolean usedImageInTurn() {
        TurnVisionState tv = activeTurnVision;
        return tv != null && tv.imageSucceeded().get();
    }

    String describeVisionFrame(String ownerName, byte[] png, String tier0Summary) {
        ChatModel model = visionModel;
        if (model == null || png == null || png.length == 0) return null;
        TurnVisionState turnState = activeTurnVision;
        if (turnState != null && !turnState.imageUsed().compareAndSet(false, true)) {
            AMCP.LOG.info("[AMCP] vision model skipped[{}]: max 1 image per turn", ownerName);
            return null;
        }
        try {
            long t0 = System.nanoTime();
            String desc = describeVisionPng(model, png,
                    turnState == null ? "" : turnState.userText(), tier0Summary);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            if (desc != null && turnState != null) {
                turnState.imageSucceeded().set(true);
                AMCP.LOG.info("[AMCP] vision model ok[{}]: model={} ms={} bytes={} desc={}",
                        ownerName, visionModelName, ms, png.length, desc);
            }
            return desc;
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] vision model failed[{}], falling back to tier0: {}",
                    ownerName, error.toString());
            return null;
        }
    }

    static String describeVisionPng(ChatModel model, byte[] png,
                                    String userQuestion, String tier0Summary) {
        if (model == null || png == null || png.length == 0) return null;
        String base64 = Base64.getEncoder().encodeToString(png);
        String prompt = "这张图是你在 Minecraft 里第一人称看到的实景截图。"
                + "请用两三句简洁准确的中文直接描述图中可见内容：如果面前有玩家，说明其穿戴的头盔/胸甲/护腿/靴子材质与颜色、皮肤外观与手持物品；如果是风景/建筑，说明方块、地形、光线与朝向。只说图里能看清的事实，不要编造。"
                + (userQuestion == null || userQuestion.isBlank() ? "" : "\n玩家提问：" + userQuestion)
                + (tier0Summary == null || tier0Summary.isBlank() ? "" : "\n文字扫描辅助：" + tier0Summary);
        UserMessage message = UserMessage.from(
                ImageContent.from(base64, "image/png"),
                TextContent.from(prompt));
        ChatResponse response = model.chat(message);
        if (response == null || response.aiMessage() == null) return null;
        String text = response.aiMessage().text();
        return text == null || text.isBlank() ? null : text.strip();
    }
}
