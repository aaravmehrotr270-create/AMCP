package io.github.amcp.mind;

import io.github.amcp.snapshot.JournalEvent;
import io.github.amcp.snapshot.Snapshot;

import java.util.Locale;

/** Compact, hard-budgeted snapshot text. Text is produced only at the speech boundary. */
public final class SnapshotRenderer {
    private static final int BUDGET = Integer.getInteger("amcp.mind.contextBudget", 1800);

    private SnapshotRenderer() {
    }

    public static String render(Snapshot snapshot) {
        if (snapshot == null) return "世界状态：尚未发布";
        StringBuilder out = new StringBuilder(512);
        var self = snapshot.self();
        if (self != null) {
            out.append(String.format(Locale.ROOT,
                    "自己: pos=%.1f,%.1f,%.1f hp=%.1f food=%d held=%s offhand=%s armor=%d(%s) intent=%s%n",
                    self.pos().x, self.pos().y, self.pos().z, self.health(), self.food(),
                    self.heldItem(), self.offhandItem().isEmpty() ? "空" : self.offhandItem(),
                    self.armor(), self.armorSummary().isEmpty() ? "未穿戴" : self.armorSummary(),
                    self.intent() == null ? "none" : self.intent().kind()));
            if (self.health() <= 12.0f || self.food() <= 8) {
                boolean hasFood = self.inventorySummary().stream().anyMatch(SnapshotRenderer::looksLikeFood);
                out.append(String.format(Locale.ROOT,
                        "状态提醒: 血量=%.1f/20 饱食=%d/20%s%n",
                        self.health(), self.food(),
                        hasFood ? "（背包有食物，优先进食）" : "（背包无食物，请注意补给；不阻断当前移动）"));
            }
            if (!self.inventorySummary().isEmpty()) {
                out.append("身上: ")
                        .append(String.join(" ", self.inventorySummary()
                                .subList(0, Math.min(8, self.inventorySummary().size()))))
                        .append('\n');
            }
        }
        snapshot.host().ifPresent(host -> {
            out.append(String.format(Locale.ROOT,
                    "房主: %s dist=%.1f bearing=%s held=%s %s lookingAtMe=%s nearby=%dt%n",
                    host.name(), host.distance(), host.bearing(), host.heldItem(),
                    host.activity(), host.lookingAtMe(), host.nearbyTicks()));
            if (!host.recentBlockAction().isEmpty()) {
                out.append("房主刚动过方块: ").append(host.recentBlockAction()).append('\n');
            }
        });
        if (!snapshot.threats().isEmpty()) {
            out.append("威胁: ").append(snapshot.threats().size()).append(" 个");
            snapshot.threats().stream().limit(4).forEach(threat -> out.append(String.format(Locale.ROOT,
                    " %s@%.1f", threat.type(), threat.distance())));
            out.append('\n');
        }
        if (!snapshot.drops().isEmpty()) {
            out.append("掉落: ").append(snapshot.drops().size()).append(" 个");
            snapshot.drops().stream().limit(4).forEach(drop -> out.append(String.format(Locale.ROOT,
                    " %s x%d@%.1f", drop.item(), drop.count(), drop.distance())));
            out.append('\n');
        }
        var terrain = snapshot.terrain();
        if (terrain != null) {
            boolean hasTorch = self != null && self.inventorySummary().stream()
                    .anyMatch(s -> s.contains("torch") || s.contains("火把"));
            out.append("地形: light=").append(terrain.lightLevel())
                    .append(" sky=").append(terrain.skyVisible())
                    .append(terrain.lightLevel() == 0 && !terrain.skyVisible() && !hasTorch ? "（全黑且无火把）" : "")
                    .append(" standing=").append(terrain.standingBlock())
                    .append(" biome=").append(terrain.biome()).append('\n');
            if (!terrain.notableBlocks().isEmpty()) {
                out.append("附近看见的方块:");
                terrain.notableBlocks().stream().limit(6).forEach(block -> out.append(' ')
                        .append(block.block()).append('@').append(block.pos().getX())
                        .append(',').append(block.pos().getY()).append(',')
                        .append(block.pos().getZ())
                        .append("(d=").append(String.format(Locale.ROOT, "%.1f", block.distance()))
                        .append(')'));
                out.append('\n');
            }
        }
        var engine = snapshot.engine();
        if (engine != null) {
            out.append("引擎: ").append(engine.process())
                    .append(" goal=").append(engine.goal())
                    .append(" reflex=").append(engine.reflex()).append('\n');
        }
        if (out.length() > BUDGET) {
            return out.substring(0, BUDGET);
        }
        return out.toString();
    }

    private static boolean looksLikeFood(String summaryEntry) {
        if (summaryEntry == null || summaryEntry.isBlank()) return false;
        String lower = summaryEntry.toLowerCase(Locale.ROOT);
        return lower.contains("bread") || lower.contains("beef") || lower.contains("porkchop")
                || lower.contains("chicken") || lower.contains("mutton") || lower.contains("rabbit")
                || lower.contains("cod") || lower.contains("salmon") || lower.contains("apple")
                || lower.contains("carrot") || lower.contains("potato") || lower.contains("beetroot")
                || lower.contains("melon_slice") || lower.contains("berries") || lower.contains("cookie")
                || lower.contains("pumpkin_pie") || lower.contains("stew") || lower.contains("soup")
                || lower.contains("kelp") || lower.contains("honey_bottle");
    }

    /** Journal rows this turn consumed, oldest first, budgeted. */
    public static String renderEvents(java.util.List<JournalEvent> events) {
        if (events == null || events.isEmpty()) return "";
        StringBuilder out = new StringBuilder(256);
        int from = Math.max(0, events.size() - 16);
        for (JournalEvent event : events.subList(from, events.size())) {
            out.append('#').append(event.seq()).append(' ')
                    .append(event.kind()).append(" sal=").append(event.salience())
                    .append(' ').append(event.detail()).append('\n');
        }
        return out.toString();
    }
}
