package io.github.amcp.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java two-tier long-term memory formatter: separates Dialogue Memory
 * (conversations & promises) from World Memory (homes/beds, functional blocks,
 * containers with contents, and active build plans).
 */
public final class MemoryBriefing {
    private MemoryBriefing() {
    }

    public static String format(MemoryStore store,
                                BuildPlanMemory activeBuild,
                                int respawnX, int respawnY, int respawnZ,
                                boolean hasRespawn) {
        if (store == null) return "";
        StringBuilder out = new StringBuilder();

        // 1. Dialogue Memory (对话记忆)
        StringBuilder dialogue = new StringBuilder();
        var episodes = store.recentEpisodes(6);
        if (!episodes.isEmpty()) {
            dialogue.append("  近期对话与告知: ");
            for (int i = 0; i < episodes.size(); i++) {
                if (i > 0) dialogue.append(" | ");
                String s = episodes.get(i).summary();
                dialogue.append(s.length() > 90 ? s.substring(0, 90) + "..." : s);
            }
            dialogue.append('\n');
        }
        var promises = store.openPromises(4);
        if (!promises.isEmpty()) {
            dialogue.append("  未完成约定: ");
            for (int i = 0; i < promises.size(); i++) {
                if (i > 0) dialogue.append("; ");
                dialogue.append(promises.get(i).text());
            }
            dialogue.append('\n');
        }
        if (!dialogue.isEmpty()) {
            out.append("【对话记忆】\n").append(dialogue);
        }

        // 2. World Memory (世界记忆)
        StringBuilder world = new StringBuilder();
        var places = store.places();
        List<String> bedsAndHomes = new ArrayList<>();
        List<String> workstations = new ArrayList<>();
        List<String> otherPlaces = new ArrayList<>();
        if (hasRespawn) {
            bedsAndHomes.add("重生床@" + respawnX + "," + respawnY + "," + respawnZ);
        }
        for (var p : places) {
            String k = p.kind() == null ? "" : p.kind();
            String entry = p.name() + "@" + p.x() + "," + p.y() + "," + p.z();
            if (k.startsWith("bed") || "home".equals(k) || "waypoint:home".equals(k)
                    || "chest".equals(k) || "home".equals(p.name()) || "家".equals(p.name())) {
                if (hasRespawn && respawnX == p.x() && respawnY == p.y() && respawnZ == p.z()
                        && "bed_respawn".equals(k)) {
                    continue;
                }
                if (bedsAndHomes.size() < 6) bedsAndHomes.add(entry);
            } else if (k.startsWith("workstation:")) {
                if (workstations.size() < 10) workstations.add(entry);
            } else {
                if (otherPlaces.size() < 8) otherPlaces.add(entry);
            }
        }
        if (!bedsAndHomes.isEmpty()) {
            world.append("  家与床位: ").append(String.join("; ", bedsAndHomes)).append('\n');
        }
        if (!workstations.isEmpty()) {
            world.append("  功能方块: ").append(String.join("; ", workstations)).append('\n');
        }
        if (!otherPlaces.isEmpty()) {
            world.append("  其他地点: ").append(String.join("; ", otherPlaces)).append('\n');
        }
        var containers = store.containers();
        if (!containers.isEmpty()) {
            world.append("  容器与物品: ");
            int limit = Math.min(6, containers.size());
            for (int i = 0; i < limit; i++) {
                if (i > 0) world.append("; ");
                var c = containers.get(i);
                world.append(c.x()).append(',').append(c.y()).append(',').append(c.z())
                        .append('(').append(renderContents(c.contents())).append(')');
            }
            world.append('\n');
        }
        if (activeBuild != null) {
            world.append("  未完成建筑计划: ").append(activeBuild.schematicId())
                    .append(" @ ").append(activeBuild.x()).append(',').append(activeBuild.y()).append(',').append(activeBuild.z())
                    .append(" stage=").append(activeBuild.progress() == null ? "INIT" : activeBuild.progress().stage())
                    .append('\n');
        }
        if (!world.isEmpty()) {
            out.append("【世界记忆】\n").append(world);
        }
        return out.toString().strip();
    }

    public static String renderContents(Map<String, Integer> contents) {
        if (contents == null || contents.isEmpty()) return "空的";
        StringBuilder sb = new StringBuilder();
        for (var e : contents.entrySet()) {
            if (e.getValue() == null || e.getValue() <= 0) continue;
            if (!sb.isEmpty()) sb.append(", ");
            String key = e.getKey() == null ? "air" : e.getKey();
            if (key.startsWith("minecraft:")) key = key.substring("minecraft:".length());
            sb.append(key).append('=').append(e.getValue());
        }
        return sb.isEmpty() ? "空的" : sb.toString();
    }
}
