package io.github.amcp.vision;

import io.github.amcp.CharacterContext;
import io.github.amcp.SafetyGovernor;
import io.github.amcp.net.VisionFramePayload;
import io.github.amcp.net.VisionRequestPayload;
import io.github.amcp.snapshot.EventKind;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tier 0 vision for one character (vx1 §8.3/§8.7). Scans are sliced across
 * ticks; requests and spontaneous looks are the only reasons a scan runs, and
 * each is journaled. No client, no model, no image.
 */
public final class VisionService {
    private static final int INTEREST_PERIOD = 40;
    private static final int SPONTANEOUS_COOLDOWN = 600;
    private static final int SPONTANEOUS_SPEECH_GAP = 2400;
    private static final int THRESHOLD = 60;
    private static final int IDLE_REFRESH_TICKS = 400;

    private final CharacterContext owner;
    private HeadlessSceneScan job;
    private String jobReason = "";
    private SceneReport latest;
    private long latestTick = -10_000;
    private long lastCaptureTick = -10_000;
    private long lastSpontaneousTick = -10_000;
    private long lastInterestTick;
    private long lastJobTick = -10_000;
    private String lastBiome = "";
    private long lastBiomeChangeTick = -10_000;
    private int spontaneousCount;
    private boolean pendingSpontaneous;
    /** Tier 1 request awaiting a client frame (vx1 §8.4). */
    private static final int FRAME_TIMEOUT_TICKS = 60;
    private static final int FRAME_KEEP = 32;
    private static final int MAX_PNG_BYTES = 2 * 1024 * 1024;
    private volatile UUID pendingFrameId;
    private volatile UUID pendingFrameTarget;
    private long pendingFrameTick = -10_000;
    private String pendingFrameReason = "";
    private boolean frameTimeoutReported;
    private int tier1Frames;
    private String lastFramePath = "";
    private volatile Path lastFrameFile;
    private volatile byte[] lastFrameBytes;
    private volatile long lastFrameTick = -10_000;
    private volatile long lastFrameRequestTick = -10_000;
    private String lastFrameBy = "";

    public VisionService(CharacterContext owner) {
        this.owner = owner;
    }

    /** Server-thread tick: advance the scan, score interest, maybe speak. */
    public void tick(long now) {
        ServerPlayer body = owner.body();
        if (body == null || !body.isAlive()) return;
        if (pendingFrameId != null && now - pendingFrameTick > FRAME_TIMEOUT_TICKS) {
            if (!frameTimeoutReported) {
                frameTimeoutReported = true;
                journal(EventKind.VISION_FAILED, "tier1 frame timeout",
                        Map.of("tier", 1, "reason", "timeout"));
            }
            pendingFrameId = null;
            pendingFrameTarget = null;
        }
        if (job != null && job.advance(HeadlessSceneScan.RAY_BUDGET_PER_TICK)) {
            latest = job.build();
            latestTick = now;
            String reason = jobReason;
            job = null;
            if (!"idle".equals(reason) && !"spontaneous".equals(reason)) {
                journal(EventKind.VISION_CAPTURED,
                        "scene scan tier=0 reason=" + reason,
                        Map.of("tier", 0, "reason", reason, "yaw", latest.yaw(),
                                "pitch", latest.pitch(), "subjects", latest.subjects().size(),
                                "occluders", latest.occluderFraction()));
                lastCaptureTick = now;
            }
            trackBiome(now);
            if (pendingSpontaneous) {
                pendingSpontaneous = false;
                spontaneousCount++;
                lastSpontaneousTick = now;
                String line = shortLine();
                journal(EventKind.VISION_CAPTURED, "spontaneous look",
                        Map.of("tier", 0, "reason", "spontaneous"));
                io.github.amcp.AMCP.LOG.info("[AMCP] spontaneous look[{}]: {}",
                        owner.name(), line);
            }
        }
        if (job == null && now - lastJobTick >= IDLE_REFRESH_TICKS
                && now - lastInterestTick >= INTEREST_PERIOD) {
            // A cheap report keeps interest scoring and prompts scene-aware.
            request(now, body.getYRot(), body.getXRot(), "idle");
        }
        if (now - lastInterestTick >= INTEREST_PERIOD) {
            lastInterestTick = now;
            maybeSpontaneous(now);
        }
    }

    private void request(long now, float yaw, float pitch, String reason) {
        if (owner.body() == null) return;
        if (job != null) {
            // An explicit look capture must not be shadowed by an in-flight idle scan.
            if ("idle".equals(jobReason) && !"idle".equals(reason)) {
                job = null;
            } else {
                return;
            }
        }
        job = new HeadlessSceneScan(owner.body(), now, yaw, pitch, 70f);
        jobReason = reason;
        lastJobTick = now;
        if (!"idle".equals(reason) && !"spontaneous".equals(reason)) {
            requestClientFrame(now, yaw, pitch, reason);
        }
    }

    /**
     * Ask one connected modded client to render the bot's eye view. Tier 1 is a
     * best-effort addition: the Tier-0 scan above always runs, so a refusal or a
     * timeout still leaves a truthful text answer.
     */
    private void requestClientFrame(long now, float yaw, float pitch, String reason) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return;
        if (pendingFrameId != null) return;
        ServerPlayer chosen = null;
        double best = Double.MAX_VALUE;
        for (ServerPlayer player : body.getServer().getPlayerList().getPlayers()) {
            if (player == body) continue;
            if (io.github.amcp.BodyAdapter.isAmcpBody(player)) continue;
            if (!player.connection.hasChannel(VisionRequestPayload.TYPE)) continue;
            double distance = player.distanceToSqr(body);
            if (distance < best) {
                best = distance;
                chosen = player;
            }
        }
        if (chosen == null) return;
        UUID id = UUID.randomUUID();
        pendingFrameId = id;
        pendingFrameTarget = chosen.getUUID();
        pendingFrameTick = now;
        pendingFrameReason = reason;
        frameTimeoutReported = false;
        int width = "look".equals(reason) ? 960 : 640;
        int height = "look".equals(reason) ? 540 : 360;
        long sent = System.currentTimeMillis();
        PacketDistributor.sendToPlayer(chosen, new VisionRequestPayload(
                id, owner.name(), body.level().dimension().location().toString(),
                body.getEyePosition().x, body.getEyePosition().y, body.getEyePosition().z,
                yaw, pitch, 70f, width, height, 6, sent));
        io.github.amcp.AMCP.LOG.info("[AMCP] vision tier1 request[{}] -> {} reason={}",
                owner.name(), chosen.getName().getString(), reason);
    }

    /** Called on the server thread when a client answers a capture request. */
    public void onFrame(ServerPlayer from, VisionFramePayload frame) {
        UUID expectedTarget = pendingFrameTarget;
        if (pendingFrameId == null || !pendingFrameId.equals(frame.requestId())
                || (expectedTarget != null && (from == null || !expectedTarget.equals(from.getUUID())))) {
            journal(EventKind.VISION_FAILED, "unexpected vision frame",
                    Map.of("tier", 1, "reason", "unexpected"));
            return;
        }
        String reason = pendingFrameReason;
        long requestedTick = pendingFrameTick;
        pendingFrameId = null;
        pendingFrameTarget = null;
        if (!frame.ok()) {
            journal(EventKind.VISION_FAILED,
                    "tier1 refused: " + frame.detail(),
                    Map.of("tier", 1, "reason", "client_refused", "detail", frame.detail()));
            io.github.amcp.AMCP.LOG.warn("[AMCP] vision tier1 refused[{}]: {}",
                    owner.name(), frame.detail());
            return;
        }
        byte[] png = frame.png();
        if (png == null || png.length < 100 || png.length > MAX_PNG_BYTES
                || (png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
            journal(EventKind.VISION_FAILED, "invalid vision frame",
                    Map.of("tier", 1, "reason", "invalid_png",
                            "bytes", png == null ? 0 : png.length));
            return;
        }
        Path file = saveFrame(png, requestedTick);
        if (file == null) {
            journal(EventKind.VISION_FAILED, "could not store vision frame",
                    Map.of("tier", 1, "reason", "store_failed"));
            return;
        }
        String path = file.toString();
        tier1Frames++;
        lastFrameFile = file;
        lastFrameBytes = png;
        lastFramePath = path;
        lastFrameTick = owner.tick();
        lastFrameRequestTick = requestedTick;
        lastFrameBy = from == null ? "?" : from.getName().getString();
        String scene = latest == null ? "" : shortLine();
        journal(EventKind.VISION_CAPTURED,
                "tier=1 by=" + lastFrameBy + " reason=" + reason + " path=" + path
                        + " bytes=" + png.length + " scene=" + scene,
                Map.of("tier", 1, "by", lastFrameBy, "reason", reason,
                        "path", path, "bytes", png.length, "scene", scene));
        io.github.amcp.AMCP.LOG.info(
                "[AMCP] VISION_CAPTURED tier=1 by={} reason={} path={} bytes={} scene={}",
                lastFrameBy, reason, path, png.length, scene);
    }

    private Path saveFrame(byte[] png, long requestedTick) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return null;
        Path dir = body.getServer().getServerDirectory().resolve("amcp").resolve("vision");
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve(owner.tick() + "-" + Long.toHexString(requestedTick) + ".png");
            Files.write(file, png);
            rotateFrames(dir, file);
            return file;
        } catch (IOException error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] could not store vision frame: {}", error.toString());
            return null;
        }
    }

    private static void rotateFrames(Path dir, Path keepNewest) {
        try (var stream = Files.list(dir)) {
            List<Path> files = new ArrayList<>(stream
                    .filter(path -> path.getFileName().toString().endsWith(".png"))
                    .sorted((a, b) -> {
                        if (a.equals(keepNewest)) return 1;
                        if (b.equals(keepNewest)) return -1;
                        return Long.compare(lastModifiedMillis(a), lastModifiedMillis(b));
                    })
                    .toList());
            while (files.size() > FRAME_KEEP) {
                Path victim = files.remove(0);
                if (!victim.equals(keepNewest)) {
                    Files.deleteIfExists(victim);
                }
            }
        } catch (IOException error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] could not rotate vision frames: {}",
                    error.toString());
        }
    }

    private static long lastModifiedMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException error) {
            return 0L;
        }
    }

    /** One line for /amcp debug. */
    public String debugState(long now) {
        String pending = pendingFrameId == null ? "none"
                : "waiting(" + (now - pendingFrameTick) + "t)";
        return "tier0_age=" + (latest == null ? -1 : now - latestTick)
                + " tier1_frames=" + tier1Frames
                + " last_frame=" + (lastFramePath.isBlank() ? "none" : lastFramePath)
                + " frame_age=" + (lastFramePath.isBlank() ? -1 : now - lastFrameTick)
                + " pending=" + pending;
    }

    /** Explicit capture at the body's current view (LookActuator, tools). */
    public long requestCapture(long now, float yaw, float pitch, String reason) {
        request(now, yaw, pitch, reason);
        return now;
    }

    public boolean capturePendingSince(long requestTick) {
        return job != null && job.requestTick() == requestTick;
    }

    public boolean isTier1Pending() {
        return pendingFrameId != null;
    }

    /**
     * Read the latest Tier-1 PNG captured at or after {@code minRequestTick}
     * (and within the §8.8 150-tick staleness limit), or null when unavailable.
     */
    public byte[] readFrameForCapture(long minRequestTick) {
        if (lastFrameRequestTick < minRequestTick) return null;
        if (owner.tick() - lastFrameTick > 150) return null;
        byte[] cached = lastFrameBytes;
        if (cached != null && cached.length >= 100 && cached.length <= MAX_PNG_BYTES) {
            return cached;
        }
        Path file = lastFrameFile;
        if (file == null || !Files.isRegularFile(file)) return null;
        try {
            byte[] bytes = Files.readAllBytes(file);
            return bytes.length >= 100 && bytes.length <= MAX_PNG_BYTES ? bytes : null;
        } catch (IOException error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] could not read vision frame {}: {}",
                    file, error.toString());
            return null;
        }
    }

    public SceneReport latest() {
        return latest;
    }

    public long latestTick() {
        return latestTick;
    }

    public boolean fresh(long now, int maxAgeTicks) {
        return latest != null && now - latestTick <= maxAgeTicks;
    }

    /** The paragraph every turn reads; empty when nothing has been scanned yet. */
    public String text() {
        return latest == null ? "" : SceneRenderer.render(latest);
    }

    public String shortLine() {
        return latest == null ? "" : SceneRenderer.shortLine(latest);
    }

    public int spontaneousCount() {
        return spontaneousCount;
    }

    private void trackBiome(long now) {
        if (latest == null || latest.sky() == null) return;
        String biome = latest.sky().biome();
        if (!biome.equals(lastBiome)) {
            lastBiome = biome;
            lastBiomeChangeTick = now;
        }
    }

    private void maybeSpontaneous(long now) {
        SceneReport report = latest;
        if (report == null) return;
        ServerPlayer body = owner.body();
        if (owner.safety().state() == SafetyGovernor.State.DANGER) return;
        if (owner.building()) return;
        if (owner.arbiter().hasActiveWork()) {
            return;
        }
        if (now - lastCaptureTick < SPONTANEOUS_COOLDOWN) return;
        if (now - lastSpontaneousTick < SPONTANEOUS_SPEECH_GAP) return;
        // Do not speak spontaneously before any real player has chatted or while chat is active.
        long sinceHost = io.github.amcp.AmcpChat.millisSinceHostChat();
        if (sinceHost == Long.MAX_VALUE || sinceHost < 10_000) return;
        if (io.github.amcp.AmcpChat.millisSinceAnyChat() < 15_000) return;

        int score = score(report, now);
        if (score < THRESHOLD) return;
        pendingSpontaneous = true;
        requestCapture(now, body.getYRot(), body.getXRot(), "spontaneous");
    }

    private int score(SceneReport report, long now) {
        int score = 0;
        if (now - lastBiomeChangeTick <= 200) score += 25;
        SceneReport.Sky sky = report.sky();
        if (sky != null) {
            if (sky.skyVisible() && ("DUSK".equals(sky.timeOfDay())
                    || "DAWN".equals(sky.timeOfDay()))) {
                score += 20;
            }
            double maxElevation = 0;
            for (SceneReport.SkylineSector sector : report.skyline()) {
                maxElevation = Math.max(maxElevation, sector.elevationDeg());
            }
            if (report.eyePos().y > 100 && maxElevation < 30) score += 15;
        }
        for (SceneReport.Cluster cluster : report.clusters()) {
            String id = cluster.blockId();
            double distance = cluster.distanceBucket() * 4;
            if (distance >= 8 && distance <= 40
                    && (id.contains("planks") || id.contains("log")
                    || id.contains("glass") || id.contains("bricks"))) {
                score += 20;
                break;
            }
        }
        for (SceneReport.Subject subject : report.subjects()) {
            if (subject.kind() == SceneReport.SubjectKind.PLAYER) {
                score += 15;
                break;
            }
        }
        for (SceneReport.Cluster cluster : report.clusters()) {
            String id = cluster.blockId();
            if (id.contains("_ore") || id.contains("amethyst") || id.contains("mushroom_block")) {
                score += 10;
                break;
            }
        }
        return score;
    }

    private void journal(EventKind kind, String detail, Map<String, Object> data) {
        owner.journal().append(owner.tick(), kind, detail, data);
    }
}
