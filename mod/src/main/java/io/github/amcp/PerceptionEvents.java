package io.github.amcp;

import io.github.amcp.snapshot.EventJournal;
import io.github.amcp.snapshot.EventKind;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Typed, changed-only events for one character. This class no longer reads the
 * world: SnapshotPublisher is the one sampler and feeds it what it saw (vx1
 * §7.2). One instance per character, so two bodies share neither debounce
 * buffers nor a journal.
 */
public final class PerceptionEvents {
    public record MobSeen(int id, String type, double distance, boolean targeting) {
    }

    public record DropSeen(int id, String item, int count, double distance) {
    }

    public record HostSeen(String name, double distance) {
    }

    private static final double HOST_NEAR = 8.0;
    private static final double HOST_FAR = 12.0;
    private static final double PATH_EPSILON = 0.04;

    private final Map<String, Double> hostDistance = new HashMap<>();
    private final Set<Integer> hostiles = new HashSet<>();
    private final Map<Integer, String> hostileTypes = new HashMap<>();
    private final Set<Integer> drops = new HashSet<>();
    private final Map<Integer, String> dropTypes = new HashMap<>();
    private final Map<Integer, Integer> dropMissedPolls = new HashMap<>();

    private final EventJournal eventJournal;
    private final LongSupplier serverTicks;

    private float lastHealth = 20.0f;
    private Vec3 lastPathPosition;
    private int stationaryPathTicks;
    private boolean stuckReported;
    private int lastStuckEventTick = -10000;

    public PerceptionEvents(EventJournal eventJournal, LongSupplier serverTicks) {
        this.eventJournal = eventJournal;
        this.serverTicks = serverTicks;
    }

    public void reset(float health, Vec3 position) {
        hostDistance.clear();
        hostiles.clear();
        hostileTypes.clear();
        drops.clear();
        dropTypes.clear();
        dropMissedPolls.clear();
        lastHealth = health;
        lastPathPosition = position;
        stationaryPathTicks = 0;
        stuckReported = false;
        lastStuckEventTick = -10000;
    }

    /** Per-tick inputs that need no world read: health, pathing flag, position. */
    public void tick(float health, boolean pathing, Vec3 position) {
        if (health < lastHealth - 0.01f) {
            emit(EventKind.DAMAGED, "受伤：血量 " + Math.round(lastHealth) + "→" + Math.round(health),
                    Map.of("from", lastHealth, "to", health));
        }
        lastHealth = health;
        trackPath(pathing, position);
    }

    /** The sampler's result: only the visibility-filtered entities the bot saw. */
    public void observe(List<MobSeen> seenHostiles, List<DropSeen> seenDrops,
                        List<HostSeen> seenHosts) {
        observeHostiles(seenHostiles);
        observeDrops(seenDrops);
        observeHosts(seenHosts);
    }

    private void observeHostiles(List<MobSeen> seen) {
        Set<Integer> current = new HashSet<>();
        for (MobSeen mob : seen) {
            current.add(mob.id());
            hostileTypes.put(mob.id(), mob.type());
            if (!hostiles.contains(mob.id())) {
                emit(EventKind.HOSTILE_APPROACHING,
                        "威胁出现：" + mob.type() + " " + round(mob.distance()) + "格"
                                + (mob.targeting() ? " 正盯着我" : ""),
                        Map.of("id", mob.id(), "type", mob.type(),
                                "distance", mob.distance(), "targeting", mob.targeting()));
            }
        }
        for (int id : hostiles) {
            if (current.contains(id)) continue;
            String type = hostileTypes.getOrDefault(id, "mob");
            emit(EventKind.HOSTILE_LOST, "威胁离开：" + type,
                    Map.of("id", id, "type", type));
            hostileTypes.remove(id);
        }
        hostiles.clear();
        hostiles.addAll(current);
    }

    private void observeDrops(List<DropSeen> seen) {
        Set<Integer> current = new HashSet<>();
        for (DropSeen drop : seen) {
            current.add(drop.id());
            dropTypes.put(drop.id(), drop.item());
            dropMissedPolls.remove(drop.id());
            if (!drops.contains(drop.id())) {
                emit(EventKind.ITEM_DROPPED_NEARBY,
                        "掉落物出现：" + drop.item() + " x" + drop.count()
                                + " " + round(drop.distance()) + "格",
                        Map.of("id", drop.id(), "type", drop.item(),
                                "count", drop.count(), "distance", drop.distance()));
            }
        }
        Set<Integer> vanished = new HashSet<>();
        for (int id : drops) {
            if (current.contains(id)) continue;
            int missed = dropMissedPolls.getOrDefault(id, 0) + 1;
            if (missed >= 3) {
                String type = dropTypes.getOrDefault(id, "item");
                emit(EventKind.PICKED_UP, "掉落物离开视野/已拾取：" + type,
                        Map.of("id", id, "type", type));
                vanished.add(id);
                dropTypes.remove(id);
                dropMissedPolls.remove(id);
            } else {
                dropMissedPolls.put(id, missed);
            }
        }
        drops.removeAll(vanished);
        drops.addAll(current);
    }

    private void observeHosts(List<HostSeen> seen) {
        Map<String, Double> current = new HashMap<>();
        for (HostSeen host : seen) {
            current.put(host.name(), host.distance());
            Double previous = hostDistance.get(host.name());
            if ((previous == null || previous > HOST_NEAR) && host.distance() <= HOST_NEAR) {
                emit(EventKind.HOST_NEAR,
                        "玩家靠近：" + host.name() + " " + round(host.distance()) + "格",
                        Map.of("who", host.name(), "distance", host.distance()));
            } else if (previous != null && previous <= HOST_NEAR && host.distance() > HOST_FAR) {
                emit(EventKind.HOST_FAR,
                        "玩家走远：" + host.name() + " " + round(host.distance()) + "格",
                        Map.of("who", host.name(), "distance", host.distance()));
            }
        }
        for (Map.Entry<String, Double> previous : hostDistance.entrySet()) {
            if (!current.containsKey(previous.getKey()) && previous.getValue() <= HOST_NEAR) {
                emit(EventKind.HOST_FAR, "玩家离开：" + previous.getKey(),
                        Map.of("who", previous.getKey()));
            }
        }
        hostDistance.clear();
        hostDistance.putAll(current);
    }

    private void trackPath(boolean pathing, Vec3 position) {
        if (!pathing) {
            stationaryPathTicks = 0;
            stuckReported = false;
            lastPathPosition = position;
            return;
        }
        if (lastPathPosition != null && position.distanceToSqr(lastPathPosition) < PATH_EPSILON) {
            stationaryPathTicks++;
        } else {
            stationaryPathTicks = 0;
            stuckReported = false;
            lastPathPosition = position;
        }
        long now = now();
        if (stationaryPathTicks >= 100 && !stuckReported && now - lastStuckEventTick >= 200) {
            emit(EventKind.PATH_STUCK, "路径可能卡住：原地约 5 秒",
                    Map.of("stationaryTicks", stationaryPathTicks));
            stuckReported = true;
            lastStuckEventTick = (int) now;
        }
    }

    /** Typed event sink for other server-thread producers (safety, intents, build). */
    public void event(EventKind kind, String detail, Map<String, Object> data) {
        emit(kind, detail, data);
    }

    public int stationaryPathTicks() {
        return stationaryPathTicks;
    }

    private void emit(EventKind kind, String detail, Map<String, Object> data) {
        if (eventJournal == null) return;
        eventJournal.append(now(), kind, detail, data);
    }

    private long now() {
        return serverTicks == null ? 0L : serverTicks.getAsLong();
    }

    private static String round(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }
}
