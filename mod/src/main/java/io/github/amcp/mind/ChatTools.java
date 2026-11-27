package io.github.amcp.mind;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import io.github.amcp.CharacterRuntime;
import io.github.amcp.Intent;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * AMCP V5 fast read-only and non-blocking dispatch surface for {@link MindLane.Kind#CHAT}
 * (7 {@code @Tool} primitives aligned 1:1 with {@link ActionTools} plus {@link #dispatchAction}).
 */
public final class ChatTools {

    private final CharacterRuntime owner;

    public ChatTools(CharacterRuntime owner) {
        this.owner = Objects.requireNonNull(owner, "owner");
    }

    private void checkChatNotCanceled() {
        MindRuntime mind = owner.mind();
        if (mind != null && mind.isChatTurnCanceled()) {
            throw new RuntimeException("STOPPED_BY_USER");
        }
    }

    // ==================== V5 7 CHAT-LANE TOOLS ====================

    @Tool("将真实行动异步派发到后台行动车道，不阻塞聊天。仅在玩家发出明确行动指令（去某地/传送/采矿/合成/建造/战斗/存取箱子/领任务奖/穿装备/绑定床等）时调用；闲聊或问答禁调。replaceCurrent=true 立即切换。")
    public String dispatchAction(
            @P(name = "goal", value = "clear action goal for the worker lane") String goal,
            @P(name = "replaceCurrent", value = "true to preempt current action, false to queue") boolean replaceCurrent) {
        checkChatNotCanceled();
        MindRuntime mind = owner.mind();
        if (mind == null) {
            return "大脑尚未就绪，暂时无法派发行动。";
        }
        return mind.dispatchActionFromChat(goal, replaceCurrent);
    }

    @Tool("只读感知自身与周围：scope 支持 'self', 'inventory'(target填物品), 'area'(radius 4..12), 'survey'(radius 8..48), 'look'(仅空闲时转身看 target), 'containers', 'build', 'backpack', 'plan'。")
    public String observe(
            @P(name = "scope", value = "self|inventory|area|survey|look|containers|build|backpack|plan") String scope,
            @P(name = "target", value = "optional item id, player name, '最近', or 'x y z'") String target,
            @P(name = "radius", value = "optional scan/survey radius, or 0=close/1=mid/2=far for look") int radius) {
        checkChatNotCanceled();
        String s = norm(scope, "self");
        return switch (s) {
            case "self", "status" -> owner.selfStatusReport();
            case "inventory", "inv" -> owner.inventoryCount(target == null ? "" : target);
            case "area", "scan" -> owner.scanArea(radius <= 0 ? 8 : radius);
            case "survey" -> owner.surveyArea(radius <= 0 ? 32 : radius);
            case "look" -> look(target, radius <= 0 ? "close" : radius == 1 ? "mid" : "far");
            case "containers", "container" -> owner.nearbyContainers();
            case "build" -> owner.buildStatus();
            case "backpack", "bag" -> owner.useBackpack("inspect", "", 0);
            case "plan", "todo" -> owner.todoList();
            default -> "未知 observe scope: " + scope + "（支持 self/inventory/area/survey/look/containers/build/backpack/plan）";
        };
    }

    @Tool("只读探测方块或物品属性：kind='block'(target='x y z'), 'item'(target=物品ID/'hand'/'offhand')。")
    public String inspect(
            @P(name = "kind", value = "block|item") String kind,
            @P(name = "target", value = "'x y z' coordinates or item id/'hand'/'offhand'") String target) {
        checkChatNotCanceled();
        String k = norm(kind, "item");
        return switch (k) {
            case "block" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 方块坐标" : owner.inspectBlock(c[0], c[1], c[2]);
            }
            case "item" -> owner.inspectItem(target);
            default -> "未知 inspect kind: " + kind + "（聊天车道支持 block/item）";
        };
    }

    @Tool("只读查知识库与记忆：kind 支持 'recipe'(JEI R+U配方/用途), 'registry'(注册表/#标签), 'guide'(生存手册), 'modpack'(模组总览/详情), 'memory'(长期记忆), 'schematic'(建筑蓝图)。")
    public String lookup(
            @P(name = "kind", value = "recipe|registry|guide|modpack|memory|schematic") String kind,
            @P(name = "query", value = "item id, keyword, mod id, #tag, topic, or schematic name") String query) {
        checkChatNotCanceled();
        String k = norm(kind, "recipe");
        String q = query == null ? "" : query;
        return switch (k) {
            case "recipe", "craft" -> owner.lookupRecipe(q);
            case "registry", "search" -> owner.searchRegistry(q, "all", 15);
            case "guide", "handbook" -> owner.readHandbook(q);
            case "modpack", "mods" -> owner.modpackOverview(q);
            case "memory", "recall" -> owner.recallMemory(q);
            case "schematic", "schematics" -> owner.listSchematics(q, 6);
            default -> "未知 lookup kind: " + kind + "（支持 recipe/registry/guide/modpack/memory/schematic）";
        };
    }

    @Tool("只读空间检索与雷达：kind='resource'(全图资源检索), 'biome'(最近群系), 'watch'(挂载雷达), 'unwatch'(取消挂载), 'radar'(查雷达坐标)。")
    public String locate(
            @P(name = "kind", value = "resource|biome|watch|unwatch|radar") String kind,
            @P(name = "query", value = "resource/biome/target list, or empty for radar") String query,
            @P(name = "radius", value = "optional radius for watch (8..64) or limit for radar") int radius) {
        checkChatNotCanceled();
        String k = norm(kind, "resource");
        String q = query == null ? "" : query;
        return switch (k) {
            case "resource", "res" -> owner.locateResource(q);
            case "biome" -> owner.locateBiome(q);
            case "watch" -> owner.highlightWatch(q, radius <= 0 ? 32 : radius);
            case "unwatch" -> owner.highlightUnwatch(q);
            case "radar", "query" -> owner.highlightQuery(q, radius <= 0 ? 6 : radius);
            default -> "未知 locate kind: " + kind + "（支持 resource/biome/watch/unwatch/radar）";
        };
    }

    @Tool("只读查 FTB Quests 任务书：action='overview'(章节进度与推荐) 或 'inspect'(查具体任务说明)；若需勾选/领奖请调 dispatchAction。")
    public String quest(
            @P(name = "action", value = "overview|inspect") String action,
            @P(name = "query", value = "optional chapter, #questCode, or keyword") String query) {
        checkChatNotCanceled();
        String a = norm(action, "overview");
        String q = query == null ? "" : query;
        if ("act".equals(a) || "claim".equals(a) || "sync".equals(a)) {
            return "请调用 dispatchAction(\"使用 quest(\\\"act\\\", \\\"" + (q.isBlank() ? "all" : q) + "\\\")\", false) 在后台提交任务进度或领取奖励。";
        }
        return switch (a) {
            case "overview", "list" -> owner.questOverview(q);
            case "inspect", "detail" -> owner.questInspect(q);
            default -> "未知 quest action: " + action + "（聊天车道只读支持 overview/inspect）";
        };
    }

    @Tool("只读管理小地图标记（JourneyMap 主 > FTB Chunks 备）：action='list'/'mark'(标 name 到 pos='x y z' 或空标当前位置)/'delete'；若要 tp 传送或 go 前往请调 dispatchAction。")
    public String map(
            @P(name = "action", value = "list|mark|delete") String action,
            @P(name = "name", value = "waypoint name or empty for list") String name,
            @P(name = "pos", value = "optional 'x y z' for mark, empty uses current position") String pos) {
        checkChatNotCanceled();
        String act = norm(action, "list");
        String wpName = name == null ? "" : name;
        int[] c = ToolArgParser.parseCoords3(pos);
        int x = c != null ? c[0] : 0;
        int y = c != null ? c[1] : ("mark".equals(act) ? -999 : 0);
        int z = c != null ? c[2] : 0;
        if ("tp".equals(act) || "teleport".equals(act) || "传送".equals(act)
                || "go".equals(act) || "goto".equals(act)) {
            String targetName = !wpName.isBlank() ? wpName : (pos == null ? "" : pos.strip());
            return "当前为聊天快车道，请立即调用 dispatchAction(\"使用 map(\\\""
                    + ("go".equals(act) || "goto".equals(act) ? "go" : "tp")
                    + "\\\", \\\"" + targetName + "\\\", \\\"" + (pos == null ? "" : pos) + "\\\") 前往\", true) 让后台执行！";
        }
        return owner.waypoints(act, wpName, x, y, z);
    }

    private static String norm(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        return raw.strip().toLowerCase(Locale.ROOT);
    }

    // ==================== NON-@Tool COMPATIBILITY HELPERS ====================

    public String selfStatus() {
        checkChatNotCanceled();
        return owner.selfStatusReport();
    }

    public String inventory(String item) {
        checkChatNotCanceled();
        return owner.inventoryCount(item);
    }

    public String look(String target, String closeness) {
        checkChatNotCanceled();
        if (owner.building() || owner.hasActiveBodyWork()) {
            return "当前身体正在忙（" + owner.currentTaskSummary()
                    + "），暂不转身截屏以免打断动作；请直接依据当前文字视野回答，或如玩家明确要求停下来查看再调用 dispatchAction。";
        }
        Map<String, Object> args = new HashMap<>();
        args.put("closeness", closeness == null || closeness.isBlank() ? "mid" : closeness);
        String cleaned = target == null ? "" : target.strip();
        String[] parts = cleaned.split("[ ,]+");
        if (parts.length == 3) {
            try {
                args.put("x", Integer.parseInt(parts[0]));
                args.put("y", Integer.parseInt(parts[1]));
                args.put("z", Integer.parseInt(parts[2]));
            } catch (NumberFormatException notCoords) {
                args.put("player", cleaned);
            }
        } else if (!cleaned.isBlank() && isViewRequest(cleaned)) {
            args.put("view", true);
        } else if (!cleaned.isBlank()) {
            args.put("player", cleaned);
        }
        long submittedTick = owner.tick();
        Intent intent = Intent.command(
                Intent.Kind.LOOK, "mind.look", 60, args,
                "crosshair within 3 degrees and a tier-0 scene captured",
                Intent.deadlineFor(Intent.Kind.LOOK, submittedTick));
        var accepted = owner.submit(intent);
        if (!accepted.isAccepted()) {
            return accepted.summary();
        }
        var done = owner.awaitIntent(accepted.intentId(), 10_000L);
        checkChatNotCanceled();
        return owner.describeLookOutcome(submittedTick, done);
    }

    private static boolean isViewRequest(String target) {
        return "最近".equals(target) || "nearest".equalsIgnoreCase(target)
                || target.contains("前面") || target.contains("前方")
                || target.contains("周围") || target.contains("四周")
                || target.contains("旁边") || target.contains("风景")
                || target.contains("景色") || target.contains("看看");
    }
}
