package io.github.amcp.build;

import io.github.amcp.BodyAdapter;
import io.github.amcp.net.BuildProjectionPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Publishes the projection to operator clients (vx1 §9.5b). Geometry goes once
 * per client; afterwards only the remaining bits that toggled, at most once a
 * second, plus immediately on a stage or target change. The projection never
 * decides placement.
 */
public final class ProjectionPublisher {
    private static final int SEND_PERIOD_TICKS = 20;

    private final String planId;
    private final String schematicId;
    private final int originX, originY, originZ;
    private final int width, height, length;
    private final List<String> paletteIds;
    private final int[] paletteColors;
    private final byte[] geometry;
    private final int volume;
    private final Map<UUID, long[]> sent = new HashMap<>();

    private String lastStage = "";
    private int lastLayer = Integer.MIN_VALUE;
    private int lastNext = Integer.MIN_VALUE;
    private long lastSendTick = Long.MIN_VALUE / 2;
    private long lastSendMillis;
    private int sends;

    public ProjectionPublisher(BuildProjection projection) {
        this.planId = projection.planId();
        this.schematicId = projection.schematicId();
        this.originX = projection.originX();
        this.originY = projection.originY();
        this.originZ = projection.originZ();
        this.width = projection.width();
        this.height = projection.height();
        this.length = projection.length();
        this.paletteIds = projection.paletteIds();
        this.paletteColors = projection.paletteColors();
        this.geometry = BuildProjectionPayload.compressInts(projection.cellPalette());
        this.volume = projection.volume();
    }

    public void tick(ServerLevel level, long[] remaining, String stage, long now) {
        if (level == null || level.getServer() == null) return;
        List<ServerPlayer> players = level.getServer().getPlayerList().getPlayers();
        boolean eligible = false;
        for (ServerPlayer player : players) {
            if (!BodyAdapter.isAmcpBody(player)
                    && player.connection.hasChannel(BuildProjectionPayload.TYPE)) {
                eligible = true;
                break;
            }
        }
        if (!eligible) {
            sent.clear();
            return;
        }
        boolean stageChanged = !stage.equals(lastStage);
        if (!stageChanged && now - lastSendTick < SEND_PERIOD_TICKS && !sent.isEmpty()) return;
        // Layer/target scans cost O(volume); only do them when a send can happen.
        int currentLayer = currentLayerOf(remaining);
        int nextIndex = nextIndexOf(remaining);
        boolean force = stageChanged || currentLayer != lastLayer || nextIndex != lastNext;
        long sentAt = System.currentTimeMillis();
        for (ServerPlayer player : players) {
            if (BodyAdapter.isAmcpBody(player)) continue;
            if (!player.connection.hasChannel(BuildProjectionPayload.TYPE)) continue;
            long[] previous = sent.get(player.getUUID());
            boolean full = previous == null;
            long[] diff = full ? padBits(remaining) : xor(remaining, previous);
            if (!full && !force && allZero(diff)) {
                continue;
            }
            PacketDistributor.sendToPlayer(player, new BuildProjectionPayload(
                    planId, schematicId, originX, originY, originZ, width, height, length,
                    full, true, currentLayer, nextIndex, paletteIds, paletteColors,
                    full ? geometry : new byte[0],
                    BuildProjectionPayload.compressLongs(diff)));
            sent.put(player.getUUID(), padBits(remaining));
            sends++;
        }
        sent.keySet().removeIf(id -> players.stream()
                .noneMatch(player -> player.getUUID().equals(id)));
        if (sentAt > 0) lastSendMillis = sentAt;
        lastSendTick = now;
        lastStage = stage;
        lastLayer = currentLayer;
        lastNext = nextIndex;
    }

    /** Stop drawing: tell every client that received a projection. */
    public void clear(ServerLevel level) {
        if (level == null || level.getServer() == null) return;
        for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
            if (!sent.containsKey(player.getUUID())) continue;
            if (!player.connection.hasChannel(BuildProjectionPayload.TYPE)) continue;
            PacketDistributor.sendToPlayer(player, new BuildProjectionPayload(
                    planId, schematicId, originX, originY, originZ, width, height, length,
                    false, false, -1, -1, List.of(), new int[0], new byte[0], new byte[0]));
        }
        sent.clear();
        lastStage = "";
        lastLayer = Integer.MIN_VALUE;
        lastNext = Integer.MIN_VALUE;
    }

    public String debugState() {
        return "plan=" + planId + " receivers=" + sent.size() + " sends=" + sends
                + " lastSendMs=" + (lastSendMillis == 0 ? -1 : System.currentTimeMillis() - lastSendMillis);
    }

    /** Forces the next tick to resend the full schematic & mismatch snapshot to all online players. */
    public void forceFullResync() {
        sent.clear();
    }

    private int currentLayerOf(long[] bits) {
        int layerSize = width * length;
        for (int y = 0; y < height; y++) {
            int start = y * layerSize;
            for (int i = start; i < start + layerSize; i++) {
                if ((bits[i >>> 6] & (1L << (i & 63))) != 0) return y;
            }
        }
        return -1;
    }

    private int nextIndexOf(long[] bits) {
        for (int i = 0; i < volume; i++) {
            if ((bits[i >>> 6] & (1L << (i & 63))) != 0) return i;
        }
        return -1;
    }

    private long[] padBits(long[] bits) {
        long[] out = new long[(volume + 63) / 64];
        System.arraycopy(bits, 0, out, 0, Math.min(bits.length, out.length));
        return out;
    }

    private long[] xor(long[] a, long[] b) {
        long[] out = padBits(a);
        for (int i = 0; i < out.length; i++) {
            out[i] ^= i < b.length ? b[i] : 0L;
        }
        return out;
    }

    private static boolean allZero(long[] bits) {
        for (long word : bits) if (word != 0L) return false;
        return true;
    }
}
