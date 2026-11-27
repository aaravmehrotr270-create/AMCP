package io.github.amcp.mind;

import io.github.amcp.AMCP;
import io.github.amcp.snapshot.Snapshot;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Stateless prompt & persona formatting helpers for {@link MindRuntime} (AMCP Vx4).
 * Separated cleanly so persona loading, turn context assembly, and autonomous
 * recovery / 16s safe-idle autonomy instructions stay modular and ArchUnit-clean.
 */
final class MindPromptBuilder {

    private MindPromptBuilder() {
    }

    static String buildTurnPrompt(
            String turnInstruction,
            String publicChat,
            String taskState,
            String hiddenTodos,
            String questBriefing,
            String experienceHint,
            String radar,
            String dossier,
            Snapshot snapshot,
            String events,
            String scene) {
        return buildTurnPrompt(
                turnInstruction, publicChat, taskState, hiddenTodos, questBriefing,
                experienceHint, "", radar, dossier, snapshot, events, scene);
    }

    static String buildTurnPrompt(
            String turnInstruction,
            String publicChat,
            String taskState,
            String hiddenTodos,
            String questBriefing,
            String experienceHint,
            String aiNotes,
            String radar,
            String dossier,
            Snapshot snapshot,
            String events,
            String scene) {
        StringBuilder sb = new StringBuilder(1280);
        sb.append(turnInstruction == null ? "" : turnInstruction);
        if (publicChat != null && !publicChat.isBlank()) {
            sb.append("\n<最近公屏消息（注意发言人前缀与对话对象）>\n")
                    .append(publicChat)
                    .append("\n</最近公屏消息>");
        }
        if (taskState != null && !taskState.isBlank()) {
            sb.append("\n<当前任务状态>\n")
                    .append(taskState)
                    .append("\n</当前任务状态>");
        }
        if (hiddenTodos != null && !hiddenTodos.isBlank()) {
            sb.append("\n<HIDDEN_TODO>\n")
                    .append(hiddenTodos)
                    .append("\n</HIDDEN_TODO>");
        }
        if (questBriefing != null && !questBriefing.isBlank()) {
            sb.append("\n<整合包任务书与推荐目标>\n")
                    .append(questBriefing)
                    .append("\n</整合包任务书与推荐目标>");
        }
        if (experienceHint != null && !experienceHint.isBlank()) {
            sb.append("\n<整合包生存直觉提示>\n")
                    .append(experienceHint)
                    .append("\n</整合包生存直觉提示>");
        }
        if (aiNotes != null && !aiNotes.isBlank()) {
            sb.append("\n<我的经验笔记>\n")
                    .append(aiNotes)
                    .append("\n</我的经验笔记>");
        }
        if (radar != null && !radar.isBlank()) {
            sb.append("\n<HIGHLIGHT_RADAR>\n")
                    .append(radar)
                    .append("\n</HIGHLIGHT_RADAR>");
        }
        if (dossier != null && !dossier.isBlank()) {
            sb.append("\n<记忆档案>\n")
                    .append(dossier)
                    .append("\n</记忆档案>");
        }
        sb.append("\n当前世界：\n").append(SnapshotRenderer.render(snapshot));
        if (events != null && !events.isBlank()) {
            sb.append("\n本回合新事件：\n").append(events);
        }
        if (scene != null && !scene.isBlank()) {
            sb.append("\n眼前景象（文字扫描，看不到细节颜色）：\n").append(scene);
        }
        return sb.toString();
    }

    static String buildChatTurnPrompt(
            String turnInstruction,
            String publicChat,
            String taskState,
            String workerOutcomes,
            String hiddenTodos,
            String questBriefing,
            String radar,
            String dossier,
            Snapshot snapshot,
            String events,
            String scene) {
        StringBuilder sb = new StringBuilder(1280);
        sb.append(turnInstruction == null ? "" : turnInstruction);
        if (publicChat != null && !publicChat.isBlank()) {
            sb.append("\n<最近公屏消息（注意发言人前缀与对话对象）>\n")
                    .append(publicChat)
                    .append("\n</最近公屏消息>");
        }
        if (taskState != null && !taskState.isBlank()) {
            sb.append("\n<当前任务状态>\n")
                    .append(taskState)
                    .append("\n</当前任务状态>");
        }
        if (workerOutcomes != null && !workerOutcomes.isBlank()) {
            sb.append("\n<后台行动最新进展>\n")
                    .append(workerOutcomes)
                    .append("\n</后台行动最新进展>");
        }
        if (hiddenTodos != null && !hiddenTodos.isBlank()) {
            sb.append("\n<HIDDEN_TODO>\n")
                    .append(hiddenTodos)
                    .append("\n</HIDDEN_TODO>");
        }
        if (questBriefing != null && !questBriefing.isBlank()) {
            sb.append("\n<整合包任务书与推荐目标>\n")
                    .append(questBriefing)
                    .append("\n</整合包任务书与推荐目标>");
        }
        if (radar != null && !radar.isBlank()) {
            sb.append("\n<HIGHLIGHT_RADAR>\n")
                    .append(radar)
                    .append("\n</HIGHLIGHT_RADAR>");
        }
        if (dossier != null && !dossier.isBlank()) {
            sb.append("\n<记忆档案>\n")
                    .append(dossier)
                    .append("\n</记忆档案>");
        }
        sb.append("\n当前世界：\n").append(SnapshotRenderer.render(snapshot));
        if (events != null && !events.isBlank()) {
            sb.append("\n本回合新事件：\n").append(events);
        }
        if (scene != null && !scene.isBlank()) {
            sb.append("\n眼前景象（文字扫描，看不到细节颜色）：\n").append(scene);
        }
        return sb.toString();
    }

    static String buildWorkerDispatchInstruction(
            String speaker,
            String goal,
            boolean replaceCurrent,
            String recentDialogue) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("【玩家派发的异步行动任务");
        if (speaker != null && !speaker.isBlank()) {
            sb.append("（来自 ").append(speaker.strip()).append("）");
        }
        sb.append("】\n");
        sb.append("目标：").append(goal == null ? "" : goal.strip()).append('\n');
        sb.append("模式：").append(replaceCurrent
                ? "替换当前行动（优先立即转向执行本目标）"
                : "顺延队列（当前步骤收尾后立即执行本目标）").append('\n');
        if (recentDialogue != null && !recentDialogue.isBlank()) {
            sb.append("<近期对话上下文（我刚才已经答应过玩家的事情，只做行动别重复复读）>\n")
                    .append(recentDialogue)
                    .append("\n</近期对话上下文>\n");
        }
        sb.append("执行要求：\n")
                .append("1) 直接调用 V5 工具完成目标（严禁只口头答应不行动），复杂多步用 `plan` 记录与更新；\n")
                .append("2) 工具执行过程中保持沉默，**禁止每调一次工具就向公屏播报一句**；\n")
                .append("3) 仅在目标真正完成、确实缺稀缺料或遇硬性阻断需要玩家协助时，在最终总结用 1 句真实结果简短告诉玩家。");
        return sb.toString();
    }

    static String chatLaneSystemAddendum() {
        return """
                ### 对话快车道（Chat Lane）运行规范
                - 你处于**异步对话快车道**：普通提问与闲聊绝不能打断后台身体动作，只用只读工具核实事实后给出 **1~2 句自然完整中文答复**。
                - 工具与后台能力对应：`observe`（查状态/库存/周边/背囊/建造/待办）、`inspect`（查方块/物品）、`lookup`（查配方/注册表/手册/记忆/蓝图）、`locate`（查资源/群系/雷达）、`quest`（只读看任务）、`map`（只读/标记地图；支持 JourneyMap > FTB Chunks 与 OP 传送）。
                - **仅当玩家发出明确新行动请求**（去某地、地图 `tp` 传送、采矿、合成、建造、打怪、存取箱子、交任务、穿装备、绑定床等）时，调用 `dispatchAction(goal, replaceCurrent)` 异步派单，立刻口头确认你要去办并结束回复；严禁在动作完成前提前宣称已经做到。
                - 聊天通道每轮最多做 **1~2 次只读查询**；多配方查料或多步骤行动请直接 `dispatchAction` 交给后台 Worker，切勿在 CHAT 连调多个 `lookup`。
                """;
    }

    static String workerLaneSystemAddendum() {
        return """
                ### 后台行动车道（Worker Lane）运行规范
                - 你处于**后台行动车道**，负责在世界中移动、采集、建造、合成、容器背囊存取、UI 机器操作、战斗与任务推进。
                - 执行中间保持沉默，只在完成或遇硬阻断时用最终回复简短报结果；勿随意调用 `move("stop", "")`。
                - **17 个 V5 核心原语**：`observe` / `inspect` / `lookup` / `locate` / `quest` / `move` / `mine` / `craft` / `worldInteract` / `combat` / `gear` / `storage` / `ui`(含多步 `batch`) / `build` / `map` / `plan` / `say`。
                - 离开箱子前按 `<HIDDEN_TODO>` 与下一步配方带足常备套件；主包空位紧时优先 `storage("backpack", "store", "surplus", 0, "")` 入囊并优先升级背囊；遇到未知模组机器优先 `inspect("block", ...)` + `lookup("recipe", ...)` + `ui("batch", ...)` 解决。
                """;
    }

    static String buildIdleRecoveryInstruction(String summary, String taskState) {
        return "【空闲/打断状态自动恢复】\n"
                + "触发原因：" + summary + "\n"
                + (taskState == null || taskState.isBlank() ? "" : "当前任务状态：" + taskState + "\n")
                + "你已回到空闲状态，请以独立整合包老玩家身份主动推进：\n"
                + "1) 若 <HIDDEN_TODO> 有未完成任务（或缺料续建），立刻调工具继续（所需材料直接 `storage` 从箱/背囊取用）；\n"
                + "2) 查看 `<整合包生存直觉提示>` 与 `<整合包任务书与推荐目标>`：有可勾选/领奖先调 `quest(\"act\", \"all\")`，不熟本包路线调 `lookup(\"guide\", \"\")` + `lookup(\"recipe\", ...)`；\n"
                + "3) 只有确实缺少周围和箱子都没有的稀缺方块时，用 `plan(\"update\", ...)` 设为 BLOCKED 并简短告知。";
    }

    static String buildSafeIdleAutonomyInstruction(long idleTicks, String taskState) {
        long seconds = Math.max(1L, idleTicks / 20L);
        return "【安全空闲自主活动（已安全空闲 " + seconds + " 秒）】\n"
                + (taskState == null || taskState.isBlank() ? "" : "当前任务状态：" + taskState + "\n")
                + "你目前处于安全区域，请以独立生存玩家习惯自主推进发育：\n"
                + "1) 优先推进 `<HIDDEN_TODO>` 中的未完成计划；\n"
                + "2) 响应 `<整合包生存直觉提示>`：空位紧时优先 `storage(\"backpack\", \"store\", \"surplus\", 0, \"\")` 腾空间，有升级组件调 `install_upgrade`，金属够优先把主背囊往高阶升级，穿好未装备配饰 `gear(\"equip\", id, \"accessory\")`；\n"
                + "3) 结合 `<整合包任务书与推荐目标>` 先调 `quest(\"act\", \"all\")`，待办空时用 `quest(\"overview\", \"\")` 挑任务用 `plan(\"write\", ...)` 立项推进；取坟墓用 `move(\"grave\", \"\")`，远距赶路用 `map(\"tp\", ...)`；\n"
                + "4) 初到新区域用 `observe(\"survey\", \"\", 32)` 盘点未探索箱子与模组机器，积极搜刮可用战利品、就近采集 `#c:ores` 与原木。";
    }

    /** Per-character persona.md if present, else the bundled resource, always prefixed with character identity. */
    static String loadPersona(String characterName, Path personaPath) {
        String identity = characterName == null || characterName.isBlank()
                ? "" : "你的角色名是「" + characterName + "」。\n";
        try {
            if (personaPath != null && Files.isRegularFile(personaPath)) {
                String text = Files.readString(personaPath, StandardCharsets.UTF_8);
                if (!text.isBlank()) return identity + text;
            }
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] could not read persona {}: {}", personaPath, error.toString());
        }
        try (InputStream in = MindRuntime.class.getResourceAsStream("/amcp/persona.md")) {
            if (in != null) {
                return identity + new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] could not read bundled persona: {}", error.toString());
        }
        return identity + "你是一个 Minecraft 里的陪伴型 AI 玩家。";
    }
}
