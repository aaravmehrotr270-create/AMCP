package io.github.amcp.memory;

import io.github.amcp.AMCP;
import io.github.amcp.AmcpContainer;
import io.github.amcp.CharacterContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Per-character memory and hidden-todo facade: episodic recall, world memory lookup,
 * memory dossier formatting, and hidden todo board operations.
 */
public final class MemoryFacade {
    private final CharacterContext owner;
    private final Supplier<BuildPlanMemory> resumablePlanSupplier;

    public MemoryFacade(CharacterContext owner, Supplier<BuildPlanMemory> resumablePlanSupplier) {
        this.owner = owner;
        this.resumablePlanSupplier = resumablePlanSupplier;
    }

    /** §11.8 "who told me what": a fact the host asked to remember. */
    public void rememberHostFact(String who, String fact) {
        MemoryStore store = owner.memory();
        if (store == null || fact == null || fact.isBlank()) return;
        store.rememberEpisode("from " + who + ": " + fact.strip(), 5, "host:" + who);
        AMCP.LOG.info("[AMCP] memory[{}] host fact from {}: {}", owner.name(), who, fact);
    }

    /** §11.8: compact two-tier recall across Dialogue Memory and World Memory. */
    public String recallMemory(String query) {
        MemoryStore store = owner.memory();
        if (store == null) return "还没有打开记忆库";
        String raw = query == null ? "" : query.strip();
        String lower = raw.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        StringBuilder dialogue = new StringBuilder();
        var episodes = new ArrayList<EpisodeMemory>();
        if (!raw.isBlank()) {
            try {
                episodes.addAll(store.searchEpisodes(raw, 5));
            } catch (RuntimeException error) {
                AMCP.LOG.warn("[AMCP] FTS recall fallback for {}: {}", raw, error.toString());
            }
        }
        var recent = store.recentEpisodes(12);
        if (episodes.isEmpty()) {
            for (var ep : recent) {
                if (lower.isEmpty()
                        || ep.summary().toLowerCase(Locale.ROOT).contains(lower)
                        || ep.tags().toLowerCase(Locale.ROOT).contains(lower)
                        || ep.tags().startsWith("host:")) {
                    episodes.add(ep);
                    if (episodes.size() >= 6) break;
                }
            }
        }
        if (episodes.isEmpty() && !recent.isEmpty()) {
            episodes.addAll(recent.subList(0, Math.min(4, recent.size())));
        }
        for (var ep : episodes) {
            dialogue.append("[").append(ep.tags()).append("] ").append(ep.summary()).append('\n');
        }
        for (var pr : store.openPromises(4)) {
            if (lower.isEmpty() || pr.text().toLowerCase(Locale.ROOT).contains(lower)) {
                dialogue.append("约定: ").append(pr.text()).append('\n');
            }
        }
        if (!dialogue.isEmpty()) {
            out.append("【对话记忆】\n").append(dialogue);
        }

        StringBuilder world = new StringBuilder();
        ServerPlayer bot = owner.body();
        if (bot != null && bot.getRespawnPosition() != null) {
            BlockPos r = bot.getRespawnPosition();
            world.append("重生床@").append(r.getX()).append(',').append(r.getY()).append(',').append(r.getZ()).append('\n');
        }
        if (!raw.isBlank()) {
            store.place(raw).ifPresent(place -> world.append("地点 ")
                    .append(place.name()).append('@')
                    .append(place.x()).append(',').append(place.y()).append(',').append(place.z())
                    .append('\n'));
        }
        for (var place : store.places()) {
            String k = place.kind() == null ? "" : place.kind();
            boolean matchesQuery = lower.isEmpty()
                    || place.name().toLowerCase(Locale.ROOT).contains(lower)
                    || k.toLowerCase(Locale.ROOT).contains(lower);
            if (matchesQuery) {
                world.append(k.isEmpty() ? "地点" : k).append(' ').append(place.name()).append('@')
                        .append(place.x()).append(',').append(place.y()).append(',').append(place.z()).append('\n');
            }
        }
        var containers = store.containers();
        int shown = 0;
        for (var c : containers) {
            String rendered = AmcpContainer.render(c.contents());
            if (!lower.isEmpty() && !rendered.toLowerCase(Locale.ROOT).contains(lower)
                    && !"容器".contains(lower) && !"箱子".contains(lower)) {
                continue;
            }
            world.append("容器@").append(c.x()).append(',').append(c.y()).append(',').append(c.z())
                    .append(": ").append(rendered).append('\n');
            if (++shown >= 8) break;
        }
        if (shown == 0 && !containers.isEmpty()) {
            for (int i = 0; i < Math.min(4, containers.size()); i++) {
                var c = containers.get(i);
                world.append("容器@").append(c.x()).append(',').append(c.y()).append(',').append(c.z())
                        .append(": ").append(AmcpContainer.render(c.contents())).append('\n');
            }
        }
        for (var route : store.routes()) {
            world.append("路线 ").append(route.name()).append('@').append(route.dimension()).append(": ");
            for (int i = 0; i < route.waypoints().size(); i++) {
                if (i > 0) world.append(" -> ");
                BlockPos wp = route.waypoints().get(i);
                world.append(wp.getX()).append(',').append(wp.getY()).append(',').append(wp.getZ());
            }
            world.append('\n');
        }
        if (!world.isEmpty()) {
            out.append("【世界记忆】\n").append(world);
        }
        return out.isEmpty() ? "记不起来了" : out.toString().strip();
    }

    /** Persistent two-tier memory briefing (Dialogue Memory + World Memory) injected into mind turns. */
    public String memoryBriefing() {
        MemoryStore store = owner.memory();
        if (store == null) return "";
        ServerPlayer bot = owner.body();
        BlockPos respawn = bot != null ? bot.getRespawnPosition() : null;
        BuildPlanMemory cachedPlan = resumablePlanSupplier == null ? null : resumablePlanSupplier.get();
        var activeBuild = cachedPlan != null ? java.util.Optional.of(cachedPlan) : store.activePlan();
        return formatMemoryBriefing(store, activeBuild.orElse(null), respawn);
    }

    public static String formatMemoryBriefing(MemoryStore store,
                                              BuildPlanMemory activeBuild,
                                              BlockPos respawnPos) {
        return formatMemoryBriefing(store, activeBuild,
                respawnPos != null ? respawnPos.getX() : 0,
                respawnPos != null ? respawnPos.getY() : 0,
                respawnPos != null ? respawnPos.getZ() : 0,
                respawnPos != null);
    }

    public static String formatMemoryBriefing(MemoryStore store,
                                              BuildPlanMemory activeBuild,
                                              int respawnX, int respawnY, int respawnZ, boolean hasRespawn) {
        try {
            return MemoryBriefing.format(store, activeBuild, respawnX, respawnY, respawnZ, hasRespawn);
        } catch (RuntimeException error) {
            AMCP.LOG.warn("[AMCP] memoryBriefing failed: {}", error.toString());
            return "";
        }
    }

    public String todoWrite(String items) {
        MemoryStore store = owner.memory();
        if (store == null) return "记忆未就绪";
        var parsed = TodoBoard.parseItems(items, System.currentTimeMillis());
        var saved = store.replaceTodos(parsed);
        return "已更新隐藏待办:\n" + TodoBoard.render(saved);
    }

    public String todoUpdate(String id, String status, String detail) {
        MemoryStore store = owner.memory();
        if (store == null) return "记忆未就绪";
        var updated = store.updateTodo(id, status, detail);
        if (updated.isEmpty()) {
            return "未找到待办条目 id=" + id + "\n当前待办:\n" + TodoBoard.render(store.todos());
        }
        return "已更新待办 #" + updated.get().id() + ":\n" + TodoBoard.render(store.todos());
    }

    public String todoList() {
        MemoryStore store = owner.memory();
        if (store == null) return "(空)";
        return TodoBoard.render(store.todos());
    }

    public String todoClear(boolean onlyCompleted) {
        MemoryStore store = owner.memory();
        if (store == null) return "记忆未就绪";
        int removed = store.clearTodos(onlyCompleted);
        return "已清理 " + removed + " 条待办；剩余:\n" + TodoBoard.render(store.todos());
    }

    /** Saves a persistent cross-session modpack playbook note surfaced in {@code lookup("guide", ...)}. */
    public String savePlaybookNote(String topicKey, String noteDetail) {
        MemoryStore store = owner.memory();
        if (store == null) return "记忆未就绪";
        String body = noteDetail == null ? "" : noteDetail.strip();
        if (body.isBlank()) return "请提供 detail 参数填写模组经验笔记内容";
        String key = (topicKey == null || topicKey.isBlank())
                ? "note_" + Integer.toHexString(body.hashCode())
                : topicKey.strip();
        store.saveAiNote(key, body);
        return "已持久化跨局模组笔记 [" + key + "]: " + body + "（以后新会话可通过 lookup(\"guide\", \"" + key + "\") 检索）";
    }

    /** Lists persistent cross-session modpack playbook notes saved in {@code ai_notes}. */
    public String listPlaybookNotes(String filter) {
        MemoryStore store = owner.memory();
        if (store == null) return "记忆未就绪";
        var all = store.allAiNotes(30);
        if (all.isEmpty()) return "暂无已记录的跨局模组经验笔记（可用 plan(\"note\", \"关键词\", \"\", \"内容\") 保存）";
        String q = filter == null ? "" : filter.strip().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder("【跨局模组经验笔记 (").append(all.size()).append(" 条)】\n");
        int shown = 0;
        for (var e : all.entrySet()) {
            if (!q.isEmpty() && !e.getKey().toLowerCase(Locale.ROOT).contains(q)
                    && !e.getValue().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            shown++;
        }
        return shown == 0 ? "未找到匹配 \"" + filter + "\" 的跨局笔记" : sb.toString().stripTrailing();
    }

    /** Hidden AI-only todo briefing injected into DEEP mind turns and `/amcp debug todos` (never chat). */
    public String hiddenTodoBriefing() {
        MemoryStore store = owner.memory();
        if (store == null) return "";
        var list = store.todos();
        return list.isEmpty() ? "" : TodoBoard.render(list);
    }

    /** Compact cross-session modpack playbook notes injected into Worker turns. */
    public String aiNotesBriefing(int maxNotes) {
        MemoryStore store = owner.memory();
        if (store == null || maxNotes <= 0) return "";
        var all = store.allAiNotes(maxNotes);
        if (all.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (var e : all.entrySet()) {
            String key = e.getKey() == null ? "" : e.getKey().strip();
            String val = e.getValue() == null ? "" : e.getValue().replace('\n', ' ').strip();
            if (key.isEmpty() || val.isEmpty()) continue;
            if (val.length() > 100) {
                val = val.substring(0, 97) + "...";
            }
            if (!sb.isEmpty()) sb.append('\n');
            sb.append("- ").append(key).append(": ").append(val);
            if (++shown >= maxNotes) break;
        }
        return sb.toString();
    }
}
