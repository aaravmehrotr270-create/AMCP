package io.github.amcp.mind;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import io.github.amcp.CharacterRuntime;

import java.util.List;
import java.util.Locale;

/**
 * AMCP V5 orthogonal tool surface exposed to {@link MindLane.Kind#WORKER} (17 {@code @Tool}
 * primitives). Legacy granular methods remain non-{@code @Tool} package helpers for existing tests.
 */
public final class ActionTools {

    private final CharacterRuntime owner;

    public ActionTools(CharacterRuntime owner) {
        this.owner = owner;
    }

    // ==================== V5 17 ORTHOGONAL WORKER TOOLS ====================

    @Tool("只读感知自身与周围：scope 支持 'self'(状态/装备/背包), 'inventory'(target填物品查数量), 'area'(附近扫描 radius 4..12), 'survey'(区域普查 radius 8..48), 'look'(转头看 target=玩家名/'最近'/'x y z', radius=0/1/2对应近/中/远), 'containers'(附近容器), 'build'(建造进度), 'backpack'(背囊与配饰)。")
    public String observe(
            @P(name = "scope", value = "self|inventory|area|survey|look|containers|build|backpack") String scope,
            @P(name = "target", value = "optional item id, player name, '最近', or 'x y z'") String target,
            @P(name = "radius", value = "optional scan/survey radius, or 0=close/1=mid/2=far for look") int radius) {
        String s = norm(scope, "self");
        return switch (s) {
            case "self", "status" -> selfStatus();
            case "inventory", "inv" -> inventory(target == null ? "" : target);
            case "area", "scan" -> scanArea(radius <= 0 ? 8 : radius);
            case "survey" -> surveyArea(radius <= 0 ? 32 : radius);
            case "look" -> look(target, radius <= 0 ? "close" : radius == 1 ? "mid" : "far");
            case "containers", "container" -> containers();
            case "build" -> buildStatus();
            case "backpack", "bag" -> useBackpack("inspect", "", 0);
            default -> "未知 observe scope: " + scope + "（支持 self/inventory/area/survey/look/containers/build/backpack）";
        };
    }

    @Tool("通用探测器(WAILA/属性组件)：kind='block'(target='x y z'查方块与流体/能量/容器能力), 'item'(target=物品ID/'hand'/'offhand'查属性组件/配饰槽位), 'container'(target='x y z'打开并读取容器库存)。")
    public String inspect(
            @P(name = "kind", value = "block|item|container") String kind,
            @P(name = "target", value = "'x y z' coordinates, item id, 'hand', or 'offhand'") String target) {
        String k = norm(kind, "item");
        return switch (k) {
            case "block" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 方块坐标" : inspectBlock(c[0], c[1], c[2]);
            }
            case "item" -> inspectItem(target);
            case "container", "chest" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 容器坐标" : readContainer(c[0], c[1], c[2]);
            }
            default -> "未知 inspect kind: " + kind + "（支持 block/item/container）";
        };
    }

    @Tool("通用知识库与记忆：kind 支持 'recipe'(JEI R+U配方与用途), 'registry'(搜物品/方块/实体/#标签), 'guide'(生存手册/速查卡: early/backpack/gear/quest/pack/空), 'modpack'(已装模组或模组ID详情), 'memory'(查对话与家/箱/石碑/坟墓记忆), 'schematic'(搜在线/本地建筑蓝图)。")
    public String lookup(
            @P(name = "kind", value = "recipe|registry|guide|modpack|memory|schematic") String kind,
            @P(name = "query", value = "item id, keyword, mod id, #tag, topic, or schematic name") String query) {
        String k = norm(kind, "recipe");
        String q = query == null ? "" : query;
        return switch (k) {
            case "recipe", "craft" -> lookupRecipe(q);
            case "registry", "search" -> {
                String regKind = "all";
                String regQuery = q.strip();
                int colon = regQuery.indexOf(':');
                if (colon > 0) {
                    String prefix = regQuery.substring(0, colon).toLowerCase(Locale.ROOT);
                    if ("item".equals(prefix) || "block".equals(prefix) || "entity".equals(prefix)) {
                        regKind = prefix;
                        regQuery = regQuery.substring(colon + 1).strip();
                    }
                }
                yield searchRegistry(regQuery, regKind, 15);
            }
            case "guide", "handbook" -> readHandbook(q);
            case "modpack", "mods" -> modpackOverview(q);
            case "memory", "recall" -> recall(q);
            case "schematic", "schematics" -> listSchematics(q, 6);
            default -> "未知 lookup kind: " + kind + "（支持 recipe/registry/guide/modpack/memory/schematic）";
        };
    }

    @Tool("空间检索与高亮雷达：kind 支持 'resource'(全图检索矿木/结构/库存), 'biome'(查最近群系), 'watch'(挂载方块/#标签/entity:生物 到雷达), 'unwatch'(取消挂载或'all'), 'radar'(查询已挂载坐标与危险标注)。")
    public String locate(
            @P(name = "kind", value = "resource|biome|watch|unwatch|radar") String kind,
            @P(name = "query", value = "resource/biome/target list, or empty for radar") String query,
            @P(name = "radius", value = "optional radius for watch (8..64) or limit for radar") int radius) {
        String k = norm(kind, "resource");
        String q = query == null ? "" : query;
        return switch (k) {
            case "resource", "res" -> locateResource(q);
            case "biome" -> locateBiome(q);
            case "watch" -> highlightWatch(q, radius <= 0 ? 32 : radius);
            case "unwatch" -> highlightUnwatch(q);
            case "radar", "query" -> highlightQuery(q, radius <= 0 ? 6 : radius);
            default -> "未知 locate kind: " + kind + "（支持 resource/biome/watch/unwatch/radar）";
        };
    }

    @Tool("整合包 FTB Quests 任务书：action='overview'(章节进度与推荐任务, 可传章节名), 'inspect'(查具体 #任务ID/标题详情), 'act'(自动勾选阅读/提交物品进度/领取奖励, query 传 '#ID' 或 'all'/'claim')。")
    public String quest(
            @P(name = "action", value = "overview|inspect|act") String action,
            @P(name = "query", value = "optional chapter, #questCode, keyword, or 'all'") String query) {
        String a = norm(action, "overview");
        String q = query == null ? "" : query;
        return switch (a) {
            case "overview", "list" -> questOverview(q);
            case "inspect", "detail" -> questInspect(q);
            case "act", "claim", "sync" -> questAct(q.isBlank() ? "all" : q);
            default -> "未知 quest action: " + action + "（支持 overview/inspect/act）";
        };
    }

    @Tool("身体移动与寻路（支持陆地与3D游泳/下潜）：mode='goto'(target='x y z'), 'follow'(target=玩家名), 'biome'(target=群系/资源名), 'grave'(自动跨维度寻路或OP传送找回坟墓遗物), 'stop'(停止移动)。")
    public String move(
            @P(name = "mode", value = "goto|follow|biome|grave|stop") String mode,
            @P(name = "target", value = "'x y z' coordinates, player name, or biome keyword") String target) {
        String m = norm(mode, "goto");
        return switch (m) {
            case "goto", "go" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 坐标" : goTo(c[0], c[1], c[2]);
            }
            case "follow" -> follow(target);
            case "biome" -> goToBiome(target);
            case "grave", "recover_grave" -> recoverGrave();
            case "stop" -> stop();
            default -> "未知 move mode: " + mode + "（支持 goto/follow/biome/grave/stop）";
        };
    }

    @Tool("挖掘与采集：mode='collect'(target=物品ID/中文名, count<=32), 'block'(target='x y z'挖单块), 'vein'(target='x y z'连锁挖矿脉/原木, count<=32), 'area'(target='x1 y1 z1 x2 y2 z2'挖<=5x5x5区域), 'pickup'(拾取附近掉落物, count=半径4..32)。")
    public String mine(
            @P(name = "mode", value = "collect|block|vein|area|pickup") String mode,
            @P(name = "target", value = "item name, 'x y z', or 'x1 y1 z1 x2 y2 z2'") String target,
            @P(name = "count", value = "batch count (1..32) or pickup radius") int count) {
        String m = norm(mode, "collect");
        return switch (m) {
            case "collect" -> collect(target, count <= 0 ? 16 : count);
            case "block" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 方块坐标" : mineBlock(c[0], c[1], c[2]);
            }
            case "vein" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 矿脉起点" : mineVein(c[0], c[1], c[2], count <= 0 ? 16 : count);
            }
            case "area" -> {
                int[] b = ToolArgParser.parseCoords6(target);
                yield b == null ? "请提供 target='x1 y1 z1 x2 y2 z2' 区域坐标" : digArea(b[0], b[1], b[2], b[3], b[4], b[5]);
            }
            case "pickup" -> pickup(count <= 0 ? 16 : count);
            default -> "未知 mine mode: " + mode + "（支持 collect/block/vein/area/pickup）";
        };
    }

    @Tool("原版及工作站加工：mode='auto'|'craft'(工作台/烧炼自动合成), 'smelt'(熔炉/高炉/烟熏炉, extra=可选原料), 'stonecut'(切石机, extra=可选原料), 'smith'(锻造台保留附魔升级, extra='base,addition,template')。")
    public String craft(
            @P(name = "mode", value = "auto|craft|smelt|stonecut|smith") String mode,
            @P(name = "item", value = "target output item id or Chinese name") String item,
            @P(name = "count", value = "additional count to produce") int count,
            @P(name = "extra", value = "optional input material id, or 'base,addition,template' for smith") String extra) {
        String m = norm(mode, "auto");
        int n = Math.max(1, count);
        return switch (m) {
            case "auto", "craft" -> craftItem(item, n);
            case "smelt", "cook" -> smelt(item, n, extra == null ? "" : extra);
            case "stonecut" -> stonecut(item, n, extra == null ? "" : extra);
            case "smith" -> {
                String[] parts = ToolArgParser.splitCsvParts(extra, 3);
                yield smith(item, parts[0], parts[1], parts[2]);
            }
            default -> "未知 craft mode: " + mode + "（支持 auto/craft/smelt/stonecut/smith）";
        };
    }

    @Tool("世界方块/物品/实体通用交互：action='place'(放置 item 到 target='x y z'), 'use_block'(右键 target='x y z'), 'use_item'(手持/指定 item 右键, target 可空或'x y z', 支持桶/锄/打火石/模组道具), 'use_entity'(右键交互实体 target 如 'cow'/'villager'), 'sleep'(睡 target='x y z' 或空自动找床), 'bind_bed'(设重生点并记家)。")
    public String worldInteract(
            @P(name = "action", value = "place|use_block|use_item|use_entity|sleep|bind_bed") String action,
            @P(name = "target", value = "'x y z', entity id/name, or empty") String target,
            @P(name = "item", value = "optional item id or empty for held/none") String item,
            @P(name = "sneak", value = "true to sneak while using item") boolean sneak) {
        String a = norm(action, "use_block");
        return switch (a) {
            case "place" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 放置坐标" : placeBlock(item, c[0], c[1], c[2]);
            }
            case "use_block" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 方块坐标" : useBlock(c[0], c[1], c[2]);
            }
            case "use_item" -> useItem(item == null ? "" : item, "mainhand", target == null ? "" : target, sneak);
            case "use_entity" -> interactEntity(target == null ? "" : target, item == null ? "" : item);
            case "sleep" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? sleepInBed(0, -999, 0) : sleepInBed(c[0], c[1], c[2]);
            }
            case "bind_bed" -> bindBed();
            default -> "未知 worldInteract action: " + action + "（支持 place/use_block/use_item/use_entity/sleep/bind_bed）";
        };
    }

    @Tool("实时追击战斗与狩猎：自动挂载目标类型及其掉落物至雷达并实时追踪击杀后自动拾取返回掉落物。target 可填 'cow'/'cow*3'/'auto'/'hostile'/'animal' 或实体 ID。")
    public String combat(
            @P(name = "target", value = "entity type/Chinese name (e.g. 'cow', 'cow*3'), 'auto', 'hostile', 'animal'") String target,
            @P(name = "weapon", value = "optional weapon item id, empty for auto best") String weapon) {
        return attackEntity(target, weapon == null ? "" : weapon);
    }

    @Tool("装备穿卸、进食与丢弃：action='equip'(slot 可填 hand/offhand/armor/curios/accessory/backpack/upgrade 或具体 Curios 槽位), 'unequip'(卸下饰品/背囊/护甲), 'eat'(吃指定或最佳食物), 'drop'(slot 填数量字符串, <=0 全丢)。")
    public String gear(
            @P(name = "action", value = "equip|unequip|eat|drop") String action,
            @P(name = "item", value = "item id, Chinese name, or empty for auto eat") String item,
            @P(name = "slot", value = "target slot for equip, or numeric count string for drop") String slot) {
        String a = norm(action, "equip");
        return switch (a) {
            case "equip" -> equip(item == null ? "" : item, slot == null ? "" : slot);
            case "unequip" -> equip(item == null ? "" : item, "unequip");
            case "eat" -> eat(item == null ? "" : item);
            case "drop" -> dropItem(item == null ? "" : item, ToolArgParser.parseIntOr(slot, 0));
            default -> "未知 gear action: " + action + "（支持 equip/unequip/eat/drop）";
        };
    }

    @Tool("统一仓储（随身背囊 + 箱子容器）：target='backpack' 时 action 支持 inspect/store/take/install_upgrade/remove_upgrade/toggle_upgrade/smelt/trash/untrash（item 可填 'surplus'/'all'/'collect'/具体物品ID）；target='container' 时传 pos='x y z'，action 支持 read/take/store。")
    public String storage(
            @P(name = "target", value = "backpack|container") String target,
            @P(name = "action", value = "inspect|store|take|read|install_upgrade|remove_upgrade|toggle_upgrade|smelt|trash|untrash") String action,
            @P(name = "item", value = "item id, 'surplus', 'all', 'collect', upgrade id, or comma-separated list") String item,
            @P(name = "count", value = "count, <= 0 for all") int count,
            @P(name = "pos", value = "optional 'x y z' coordinates when target='container'") String pos) {
        String t = norm(target, (pos != null && !pos.isBlank()) ? "container" : "backpack");
        if ("container".equals(t) || "chest".equals(t)) {
            int[] c = ToolArgParser.parseCoords3(pos);
            if (c == null) return "操作容器请提供 pos='x y z' 坐标";
            String a = norm(action, "read");
            return switch (a) {
                case "read", "inspect" -> readContainer(c[0], c[1], c[2]);
                case "take", "withdraw" -> takeFromContainer(c[0], c[1], c[2], item == null ? "all" : item, count);
                case "store", "deposit" -> storeInContainer(c[0], c[1], c[2], item == null ? "surplus" : item, count);
                default -> "未知容器 action: " + action + "（支持 read/take/store）";
            };
        }
        return useBackpack(action, item == null ? "" : item, count);
    }

    @Tool("通用模组机器/GUI 操作器（支持单步或批处理）：action='open'(target='x y z'), 'click'(slot, button=0/1, clickType=PICKUP/QUICK_MOVE/SWAP), 'button'(slot 填 buttonId), 'close', 或 'batch'(target 填分号脚本如 'open:10 64 20;click:36:0:QUICK_MOVE;button:0;close')。")
    public String ui(
            @P(name = "action", value = "open|click|button|close|batch") String action,
            @P(name = "target", value = "'x y z' for open, or semicolon batch script for batch") String target,
            @P(name = "slot", value = "slot index for click, or buttonId for button") int slot,
            @P(name = "button", value = "mouse button 0=left, 1=right") int button,
            @P(name = "clickType", value = "PICKUP|QUICK_MOVE|SWAP|CLONE|THROW|QUICK_CRAFT|PICKUP_ALL") String clickType) {
        String a = norm(action, "open");
        return switch (a) {
            case "open" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 方块坐标" : openMenu(c[0], c[1], c[2]);
            }
            case "click" -> clickMenuSlot(slot, button, clickType == null || clickType.isBlank() ? "PICKUP" : clickType);
            case "button" -> clickMenuButton(slot);
            case "close" -> closeMenu();
            case "batch" -> runUiBatch(target);
            default -> "未知 ui action: " + action + "（支持 open/click/button/close/batch）";
        };
    }

    private String runUiBatch(String script) {
        List<ToolArgParser.UiStep> steps = ToolArgParser.parseUiBatch(script);
        if (steps.isEmpty()) {
            return "请提供分号分隔的 batch 脚本，例如 open:x y z;click:36:0:QUICK_MOVE;close";
        }
        StringBuilder log = new StringBuilder();
        String lastRes = "";
        int executed = 0;
        for (ToolArgParser.UiStep step : steps) {
            String stepRes = switch (step.op()) {
                case "open" -> {
                    int[] c = ToolArgParser.parseCoords3(step.target());
                    yield c == null ? "FAILED: invalid open coords '" + step.target() + "'" : openMenu(c[0], c[1], c[2]);
                }
                case "click" -> clickMenuSlot(step.slot(), step.button(), step.clickType());
                case "button" -> clickMenuButton(step.slot());
                case "close" -> closeMenu();
                default -> "FAILED: unknown ui batch op '" + step.op() + "'";
            };
            executed++;
            lastRes = stepRes == null ? "" : stepRes;
            log.append(executed).append(". ").append(step.op()).append(" -> ");
            if (lastRes.startsWith("FAILED") || lastRes.startsWith("PARTIAL") || lastRes.contains("UNREACHABLE") || lastRes.contains("NO_MENU")) {
                log.append(lastRes);
                return "UI_BATCH_STOPPED (" + executed + "/" + steps.size() + "):\n" + log;
            }
            String oneLine = lastRes.replace('\n', ' ');
            log.append(oneLine.length() > 90 ? oneLine.substring(0, 90) + "..." : oneLine).append('\n');
        }
        return "UI_BATCH_DONE (" + executed + "/" + steps.size() + "):\n" + log.toString().stripTrailing() + "\n最终状态:\n" + lastRes;
    }

    @Tool("建筑投影与施工：action='start'(按 target='x y z' 施工 query 蓝图), 'near'(在玩家 target 方位 distance 格施工), 'resume'(继续施工), 'refresh'(重检投影返工), 'status'(查进度)。开工返回 build started 后立刻停手等通知。")
    public String build(
            @P(name = "action", value = "start|near|resume|refresh|status") String action,
            @P(name = "query", value = "schematic id or name (e.g. online:..., procedural:shelter)") String query,
            @P(name = "target", value = "'x y z' for start, or direction front/back/left/right/beside for near") String target,
            @P(name = "distance", value = "distance in blocks for near (default 5)") int distance) {
        String a = norm(action, "status");
        return switch (a) {
            case "start" -> {
                int[] c = ToolArgParser.parseCoords3(target);
                yield c == null ? "请提供 target='x y z' 建造原点坐标" : buildAt(query, c[0], c[1], c[2]);
            }
            case "near", "near_player" -> buildNearPlayer(query, target == null ? "front" : target, distance <= 0 ? 5 : distance);
            case "resume" -> resumeBuild();
            case "refresh" -> refreshBuildProjection();
            case "status" -> buildStatus();
            default -> "未知 build action: " + action + "（支持 start/near/resume/refresh/status）";
        };
    }

    @Tool("小地图标记与 OP 传送（JourneyMap 主 > FTB Chunks 备）：action='list'(列标记), 'mark'(标 name 到 pos='x y z' 或空用当前位置), 'delete'(删 name), 'go'(寻路至标记), 'tp'(跨维度传送到地标 name 或坐标 pos)。")
    public String map(
            @P(name = "action", value = "list|mark|delete|go|tp") String action,
            @P(name = "name", value = "waypoint name or coordinate string for tp") String name,
            @P(name = "pos", value = "optional 'x y z' for mark/tp, empty uses current position") String pos) {
        String a = norm(action, "list");
        int[] c = ToolArgParser.parseCoords3(pos);
        String resolvedName = name == null ? "" : name;
        if ("tp".equals(a) && resolvedName.isBlank() && pos != null && !pos.isBlank()) {
            resolvedName = pos.strip();
        }
        int x = c != null ? c[0] : 0;
        int y = c != null ? c[1] : ("mark".equals(a) ? -999 : 0);
        int z = c != null ? c[2] : 0;
        return waypoints(a, resolvedName, x, y, z);
    }

    @Tool("隐藏待办与跨局笔记（对玩家不可见）：action='write'/'update'/'list'/'clear' 管理待办；'note'(id=标签, detail=模组经验笔记)/'notes'(列跨局笔记，自动并入 guide)。")
    public String plan(
            @P(name = "action", value = "write|update|list|clear|note|notes") String action,
            @P(name = "id", value = "todo item id for update, or note key for note") String id,
            @P(name = "status", value = "PENDING|IN_PROGRESS|COMPLETED|BLOCKED|CANCELLED, or 'completed' for clear") String status,
            @P(name = "detail", value = "todo items, progress note, or playbook note content") String detail) {
        String a = norm(action, "list");
        return switch (a) {
            case "write" -> todoWrite(detail == null ? "" : detail);
            case "update" -> todoUpdate(id == null ? "" : id, status == null ? "IN_PROGRESS" : status, detail == null ? "" : detail);
            case "list" -> todoList();
            case "clear" -> todoClear("completed".equalsIgnoreCase(status == null ? "" : status.strip()));
            case "note", "save_note" -> {
                checkNotStopped();
                yield owner.savePlaybookNote(id, detail);
            }
            case "notes", "list_notes" -> {
                checkNotStopped();
                yield owner.listPlaybookNotes(id != null && !id.isBlank() ? id : detail);
            }
            default -> "未知 plan action: " + action + "（支持 write/update/list/clear/note/notes）";
        };
    }

    @Tool("仅在连续调用多个耗时工具且中途需报一句进度时使用；平时直接输出文本，禁止同回合重复发言。")
    public String say(@P(name = "text", value = "Chinese chat line") String text) {
        checkNotStopped();
        var mind = owner.mind();
        if (mind != null) {
            return mind.trySpeakFromTool(text) ? "queued" : "already_spoken";
        }
        owner.queueSpeech(text);
        return "queued";
    }

    private static String norm(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        return raw.strip().toLowerCase(Locale.ROOT);
    }

    // ==================== NON-@Tool JAVA HELPERS (Test & Internal Dispatch) ====================

    public String stop() {
        checkNotStopped();
        owner.stopFromTool();
        return "stopped";
    }

    private void checkNotStopped() {
        if (owner.mind() != null && owner.mind().isTurnCanceledOrStopped()) {
            throw new RuntimeException("STOPPED_BY_USER");
        }
    }

    public String follow(String player) {
        checkNotStopped();
        return owner.followPlayer(player).summary();
    }

    public String goTo(int x, int y, int z) {
        checkNotStopped();
        if (owner.building()) {
            return "BUILD_ACTIVE (当前正在建造 " + owner.buildStatus()
                    + "，请勿调用 move 打断建造，等待建造通知即可)";
        }
        var accepted = owner.goTo(x, y, z);
        if (!accepted.isAccepted()) return accepted.summary();
        final int maxSlices = 4;
        for (int slice = 0; slice < maxSlices; slice++) {
            var done = owner.awaitIntent(accepted.intentId(), 30_000L);
            checkNotStopped();
            if (done != null) {
                return done.summary();
            }
            if (slice + 1 < maxSlices && owner.isMoveMakingProgress()) {
                continue;
            }
            owner.cancelIntentIfActive(accepted.intentId(), "goto_timeout");
            double rem = owner.moveDistanceToGoal();
            String distNote = rem >= 0 ? " distance=" + (Math.round(rem * 10.0) / 10.0) : "";
            return "PARTIAL (walk timed out at " + owner.botBlockPosString() + distNote + ")";
        }
        owner.cancelIntentIfActive(accepted.intentId(), "goto_timeout");
        return "PARTIAL (walk timed out after 120s at " + owner.botBlockPosString() + ")";
    }

    public String collect(String item, int count) {
        checkNotStopped();
        String spaceBlocker = owner.ensureInventorySpaceForCollection(item);
        if (spaceBlocker != null) return spaceBlocker;
        checkNotStopped();
        int requested = Math.max(1, count);
        int batch = Math.min(requested, 32);
        var accepted = owner.collect(item, batch);
        if (!accepted.isAccepted()) return accepted.summary();
        var done = owner.awaitIntent(accepted.intentId(), 65_000L);
        checkNotStopped();
        if (done == null) {
            owner.cancelIntentIfActive(accepted.intentId(), "collect_timeout");
            return "PARTIAL (采集超过65秒已安全停止于 " + owner.botBlockPosString()
                    + "; 当前库存 " + owner.inventoryCount(item) + ")\n" + owner.locateResource(item);
        }
        String summary = done.summary();
        if (!summary.startsWith("SUCCEEDED")) {
            return summary + "\n" + owner.locateResource(item);
        }
        if (requested > batch) {
            return summary + " (本批上限 " + batch + " 已完成，原需求 " + requested + "，可检查背包后再继续下一批)";
        }
        return summary;
    }

    private String craftItem(String item, int count) {
        int requested = Math.max(1, count);
        long timeoutMs = owner.isCookingItem(item) ? cookingTimeoutMs(requested) : 45_000L;
        return runSpacedWork(item, () -> owner.craft(item, requested), timeoutMs);
    }

    public String smelt(String item, int count, String material) {
        int requested = Math.max(1, count);
        return runSpacedWork(item, () -> owner.smelt(item, requested, material), cookingTimeoutMs(requested));
    }

    private static long cookingTimeoutMs(int count) {
        return Math.min(300_000L, Math.max(90_000L, Math.max(1, count) * 12_000L + 35_000L));
    }

    public String stonecut(String item, int count, String inputItem) {
        return runSpacedWork(item, () -> owner.stonecut(item, Math.max(1, count), inputItem), 45_000L);
    }

    public String smith(String outputItem, String baseItem, String additionItem, String templateItem) {
        return runSpacedWork(outputItem, () -> owner.smith(outputItem, baseItem, additionItem, templateItem), 45_000L);
    }

    private String runSpacedWork(String itemQuery,
                                 java.util.function.Supplier<io.github.amcp.IntentResult> starter,
                                 long timeoutMs) {
        checkNotStopped();
        String spaceBlocker = owner.ensureInventorySpaceForWork(itemQuery);
        if (spaceBlocker != null) return spaceBlocker;
        checkNotStopped();
        return awaitWorkIntent(starter.get(), itemQuery, timeoutMs);
    }

    public String lookupRecipe(String item) {
        checkNotStopped();
        return owner.lookupRecipe(item);
    }

    public String selfStatus() {
        checkNotStopped();
        return owner.selfStatusReport();
    }

    public String equip(String item, String slot) {
        checkNotStopped();
        return awaitSimpleInteract(owner.equipItem(item, slot), 5_000L);
    }

    public String dropItem(String item, int count) {
        checkNotStopped();
        return awaitSimpleInteract(owner.dropItems(item, count), 5_000L);
    }

    public String placeBlock(String item, int x, int y, int z) {
        checkNotStopped();
        return awaitSimpleInteract(owner.placeBlockAt(item, x, y, z), 15_000L);
    }

    public String useBlock(int x, int y, int z) {
        checkNotStopped();
        return awaitSimpleInteract(owner.useBlockAt(x, y, z), 15_000L);
    }

    public String scanArea(int radius) {
        checkNotStopped();
        return owner.scanArea(radius);
    }

    public String surveyArea(int radius) {
        checkNotStopped();
        return owner.surveyArea(radius);
    }

    public String mineBlock(int x, int y, int z) {
        checkNotStopped();
        return awaitSimpleInteract(owner.mineBlock(x, y, z), 30_000L);
    }

    public String mineVein(int x, int y, int z, int maxBlocks) {
        checkNotStopped();
        return awaitSimpleInteract(owner.mineVein(x, y, z, maxBlocks), 60_000L);
    }

    public String digArea(int x1, int y1, int z1, int x2, int y2, int z2) {
        checkNotStopped();
        return awaitSimpleInteract(owner.digArea(x1, y1, z1, x2, y2, z2), 90_000L);
    }

    public String eat(String item) {
        checkNotStopped();
        return awaitSimpleInteract(owner.eat(item), 15_000L);
    }

    public String sleepInBed(int x, int y, int z) {
        checkNotStopped();
        boolean hasCoords = y >= -64;
        return awaitSimpleInteract(owner.sleepInBed(x, y, z, hasCoords), 30_000L);
    }

    public String attackEntity(String target, String weapon) {
        checkNotStopped();
        int killGoal = ToolArgParser.parseCombatKillGoal(target);
        long timeoutMs = Math.min(75_000L, 35_000L + Math.max(0, killGoal - 1) * 14_000L);
        return awaitSimpleInteract(owner.attackEntity(target, weapon), timeoutMs);
    }

    public String interactEntity(String target, String item) {
        checkNotStopped();
        return awaitSimpleInteract(owner.interactEntity(target, item), 25_000L);
    }

    public String openMenu(int x, int y, int z) {
        checkNotStopped();
        return awaitSimpleInteract(owner.openMenu(x, y, z), 30_000L);
    }

    public String clickMenuSlot(int slot, int button, String clickType) {
        checkNotStopped();
        return awaitSimpleInteract(owner.clickMenuSlot(slot, button, clickType), 10_000L);
    }

    public String clickMenuButton(int buttonId) {
        checkNotStopped();
        return awaitSimpleInteract(owner.clickMenuButton(buttonId), 10_000L);
    }

    public String useItem(String item, String hand, String target, boolean sneak) {
        checkNotStopped();
        return awaitSimpleInteract(owner.useItem(item, hand, target, sneak), 30_000L);
    }

    public String closeMenu() {
        checkNotStopped();
        return awaitSimpleInteract(owner.closeMenu(), 5_000L);
    }

    private String awaitWorkIntent(io.github.amcp.IntentResult accepted, String item, long timeoutMs) {
        if (!accepted.isAccepted()) return accepted.summary();
        var done = owner.awaitIntent(accepted.intentId(), timeoutMs);
        checkNotStopped();
        if (done == null) {
            owner.cancelIntentIfActive(accepted.intentId(), "craft_timeout");
            return "PARTIAL (work timed out after " + (timeoutMs / 1000)
                    + "s and cancelled cleanly — check missing ingredients, fuel, or inventory space)\n"
                    + owner.locateResource(item);
        }
        return done.summary();
    }

    private String awaitSimpleInteract(io.github.amcp.IntentResult accepted, long timeoutMs) {
        if (!accepted.isAccepted()) return accepted.summary();
        var done = owner.awaitIntent(accepted.intentId(), timeoutMs);
        checkNotStopped();
        if (done == null) {
            owner.cancelIntentIfActive(accepted.intentId(), "interact_timeout");
            return "PARTIAL (interact timed out after " + (timeoutMs / 1000) + "s)";
        }
        return done.summary();
    }

    public String pickup(int radius) {
        checkNotStopped();
        String spaceBlocker = owner.ensureInventorySpaceForCollection(null);
        if (spaceBlocker != null) return spaceBlocker;
        checkNotStopped();
        var accepted = owner.pickup(radius);
        if (!accepted.isAccepted()) return accepted.summary();
        var done = owner.awaitIntent(accepted.intentId(), 30_000L);
        checkNotStopped();
        if (done == null) {
            owner.cancelIntentIfActive(accepted.intentId(), "pickup_timeout");
            return "PARTIAL (拾取超过30秒已安全停止于 " + owner.botBlockPosString() + ")";
        }
        return done.summary();
    }

    public String look(String target, String closeness) {
        checkNotStopped();
        if (owner.building()) {
            return "建造正在自动进行中（" + owner.buildStatus() + "），无需调用 observe(look)/move，否则会打断建造。";
        }
        java.util.Map<String, Object> args = new java.util.HashMap<>();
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
        io.github.amcp.Intent intent = io.github.amcp.Intent.command(
                io.github.amcp.Intent.Kind.LOOK, "mind.look", 60, args,
                "crosshair within 3 degrees and a tier-0 scene captured",
                io.github.amcp.Intent.deadlineFor(io.github.amcp.Intent.Kind.LOOK, submittedTick));
        var accepted = owner.submit(intent);
        if (!accepted.isAccepted()) return accepted.summary();
        var done = owner.awaitIntent(accepted.intentId(), 10_000L);
        checkNotStopped();
        return owner.describeLookOutcome(submittedTick, done);
    }

    private static boolean isViewRequest(String target) {
        return "最近".equals(target) || "nearest".equalsIgnoreCase(target)
                || target.contains("前面") || target.contains("前方")
                || target.contains("周围") || target.contains("四周")
                || target.contains("旁边") || target.contains("风景")
                || target.contains("景色") || target.contains("看看");
    }

    private String buildAt(String query, int x, int y, int z) {
        checkNotStopped();
        return owner.startBuildFromTool(query, x, y, z);
    }

    public String buildNearPlayer(String query, String direction, int distance) {
        checkNotStopped();
        return owner.startBuildNearPlayerFromTool(query, direction, distance);
    }

    public String listSchematics(String query, int limit) {
        checkNotStopped();
        return owner.listSchematics(query, Math.max(1, Math.min(limit, 8)));
    }

    public String containers() {
        checkNotStopped();
        return owner.nearbyContainers();
    }

    public String locateResource(String query) {
        checkNotStopped();
        return owner.locateResource(query);
    }

    public String locateBiome(String query) {
        checkNotStopped();
        return owner.locateBiome(query);
    }

    public String todoWrite(String items) {
        checkNotStopped();
        return owner.todoWrite(items);
    }

    public String todoUpdate(String id, String status, String detail) {
        checkNotStopped();
        return owner.todoUpdate(id, status, detail);
    }

    public String todoList() {
        return owner.todoList();
    }

    public String todoClear(boolean onlyCompleted) {
        return owner.todoClear(onlyCompleted);
    }

    public String goToBiome(String query) {
        checkNotStopped();
        return owner.goToBiome(query);
    }

    public String readContainer(int x, int y, int z) {
        checkNotStopped();
        return owner.readContainerAt(x, y, z);
    }

    public String takeFromContainer(int x, int y, int z, String item, int count) {
        checkNotStopped();
        return owner.takeFromContainerAt(x, y, z, item, count);
    }

    public String storeInContainer(int x, int y, int z, String item, int count) {
        checkNotStopped();
        return owner.storeInContainerAt(x, y, z, item, count);
    }

    public String recall(String query) {
        checkNotStopped();
        return owner.recallMemory(query);
    }

    public String highlightWatch(String targets, int radius) {
        checkNotStopped();
        return owner.highlightWatch(targets, radius);
    }

    public String highlightUnwatch(String targets) {
        checkNotStopped();
        return owner.highlightUnwatch(targets);
    }

    public String highlightQuery(String target, int limit) {
        checkNotStopped();
        return owner.highlightQuery(target, limit);
    }

    public String inspectBlock(int x, int y, int z) {
        checkNotStopped();
        return owner.inspectBlock(x, y, z);
    }

    public String inspectItem(String item) {
        checkNotStopped();
        return owner.inspectItem(item);
    }

    public String searchRegistry(String query, String kind, int limit) {
        checkNotStopped();
        return owner.searchRegistry(query, kind, limit);
    }

    public String bindBed() {
        checkNotStopped();
        return owner.bindBedAndHomeFromTool();
    }

    public String buildStatus() {
        checkNotStopped();
        String status = owner.buildStatus();
        if (owner.building()) {
            return status + " [BUILD_ACTIVE: 建造正在自动行走施工中，禁止调用 move/observe(look)，否则会打断建造；请直接结束本轮回复，等系统自动通知结果。]";
        }
        return status;
    }

    public String inventory(String item) {
        checkNotStopped();
        return owner.inventoryCount(item);
    }

    public String resumeBuild() {
        checkNotStopped();
        return owner.resumeBuildFromTool();
    }

    public String refreshBuildProjection() {
        checkNotStopped();
        return owner.refreshBuildProjectionFromTool();
    }

    public String questOverview(String chapterOrQuery) {
        checkNotStopped();
        return owner.questOverview(chapterOrQuery);
    }

    public String questInspect(String questIdOrQuery) {
        checkNotStopped();
        return owner.questInspect(questIdOrQuery);
    }

    public String questAct(String questIdOrQuery) {
        checkNotStopped();
        return owner.questAct(questIdOrQuery);
    }

    public String modpackOverview(String categoryOrQuery) {
        checkNotStopped();
        return owner.modpackOverview(categoryOrQuery);
    }

    public String readHandbook(String topic) {
        checkNotStopped();
        return owner.readHandbook(topic);
    }

    public String useBackpack(String action, String item, int count) {
        checkNotStopped();
        return owner.useBackpack(action, item, count);
    }

    public String waypoints(String action, String name, int x, int y, int z) {
        checkNotStopped();
        String act = action == null ? "list" : action.strip().toLowerCase(Locale.ROOT);
        if ("tp".equals(act) || "teleport".equals(act) || "传送".equals(act)) {
            return owner.waypoints("tp", name, x, y, z);
        }
        if ("go".equals(act) || "goto".equals(act) || "navigate".equals(act)) {
            var targetOpt = owner.resolveWaypoint(name);
            if (targetOpt.isEmpty()) {
                return "未找到匹配的地图标记: " + (name == null ? "" : name) + "\n" + owner.waypoints("list", "", 0, 0, 0);
            }
            var wp = targetOpt.get();
            String curDim = owner.currentDimensionId();
            if (!curDim.equals(wp.dimension())) {
                return "地图标记「" + wp.name() + "」位于不同维度 " + wp.dimension()
                        + " @ (" + wp.x() + "," + wp.y() + "," + wp.z()
                        + ")，当前维度为 " + curDim + "；若需直接传送请调用 map(\"tp\", \"" + wp.name() + "\", \"\")。";
            }
            String moveRes = goTo(wp.x(), wp.y(), wp.z());
            return "导航前往地图标记「" + wp.name() + "」(" + wp.x() + "," + wp.y() + "," + wp.z() + "): " + moveRes;
        }
        return owner.waypoints(action, name, x, y, z);
    }

    public String recoverGrave() {
        checkNotStopped();
        var graveOpt = owner.resolveWaypoint("坟墓");
        if (graveOpt.isEmpty()) {
            graveOpt = owner.resolveWaypoint("死亡点");
        }
        if (graveOpt.isEmpty()) {
            return "未在墓碑钥匙或地图记忆中找到待领回的坟墓记录。\n" + owner.locateResource("grave 坟墓");
        }
        var grave = graveOpt.get();
        String curDim = owner.currentDimensionId();
        int gx = grave.x();
        int gy = grave.y();
        int gz = grave.z();
        boolean crossDim = !curDim.equals(grave.dimension());
        double dist = crossDim ? Double.MAX_VALUE : owner.distanceTo(gx + 0.5, gy + 0.5, gz + 0.5);
        String moveRes;
        if (crossDim || dist > 64.0) {
            String tpRes = owner.waypoints("tp", grave.name(), gx, gy, gz);
            if (tpRes.startsWith("SUCCEEDED")) {
                moveRes = tpRes;
            } else if (crossDim) {
                return "坟墓位于维度 " + grave.dimension() + " @ ("
                        + gx + "," + gy + "," + gz
                        + ")，当前在 " + curDim + "；自动传送失败(" + tpRes + ")，请先切换维度。";
            } else {
                moveRes = goTo(gx, gy, gz);
            }
        } else {
            moveRes = goTo(gx, gy, gz);
            checkNotStopped();
            if (owner.distanceTo(gx + 0.5, gy + 0.5, gz + 0.5) > 5.0) {
                String tpFallback = owner.waypoints("tp", grave.name(), gx, gy, gz);
                if (tpFallback.startsWith("SUCCEEDED")) {
                    moveRes = moveRes + " -> 兜底传送: " + tpFallback;
                }
            }
        }
        checkNotStopped();
        String claimed = owner.claimGraveNear(gx, gy, gz);
        if (claimed != null) {
            return claimed;
        }
        String useRes = useBlock(gx, gy, gz);
        String pickRes = pickup(8);
        return "已到达坟墓/死亡点 (" + gx + "," + gy + "," + gz + ") [赶路=" + moveRes
                + "]，交互结果=" + useRes + "，拾取结果=" + pickRes;
    }
}
