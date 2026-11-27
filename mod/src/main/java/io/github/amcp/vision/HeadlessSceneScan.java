package io.github.amcp.vision;

import io.github.amcp.Visibility;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tier 0 headless scene scan (vx1 §8.3), sliced across ticks. One job belongs
 * to one character; VisionService advances it a bounded number of rays per tick.
 */
public final class HeadlessSceneScan {
    public static final int GRID_W = 12;
    public static final int GRID_H = 8;
    public static final int DENSE_LOW_X = 4;
    public static final int DENSE_HIGH_X = 7;
    public static final int DENSE_LOW_Y = 2;
    public static final int DENSE_HIGH_Y = 5;
    public static final double MAX_DISTANCE = 64.0;
    public static final int RAY_BUDGET_PER_TICK = 24;

    private static final java.util.Map<net.minecraft.world.level.block.Block, String> BLOCK_IDS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<net.minecraft.world.level.block.Block, Pass> PASS_BY_BLOCK =
            new java.util.concurrent.ConcurrentHashMap<>();

    private record Ray(double u, double v, boolean dense) {
    }

    private record Observation(String blockId, double distance, double u, double v,
                               String face, double weight, boolean stop,
                               double azimuthDeg, double elevationDeg) {
    }

    private final ServerPlayer bot;
    private final ServerLevel level;
    private final long requestTick;
    private final Vec3 eye;
    private final float yaw;
    private final float pitch;
    private final float fov;
    private final Vec3 right;
    private final Vec3 up;
    private final Vec3 look;
    private final double tanH;
    private final double tanV;
    private final List<Ray> rays;
    private final List<Observation> observations = new ArrayList<>();
    private final BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
    private int cursor;

    public HeadlessSceneScan(ServerPlayer bot, long requestTick, float yaw, float pitch, float fov) {
        this.bot = bot;
        this.level = (ServerLevel) bot.level();
        this.requestTick = requestTick;
        this.eye = bot.getEyePosition();
        this.yaw = yaw;
        this.pitch = pitch;
        this.fov = Math.max(20f, Math.min(110f, fov));
        double fovRad = Math.toRadians(this.fov);
        double aspect = 16.0 / 9.0;
        double vfovRad = 2 * Math.atan(Math.tan(fovRad / 2) / aspect);
        this.tanH = Math.tan(fovRad / 2);
        this.tanV = Math.tan(vfovRad / 2);
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        this.look = new Vec3(-Math.sin(yawRad) * Math.cos(pitchRad),
                -Math.sin(pitchRad), Math.cos(yawRad) * Math.cos(pitchRad));
        this.right = new Vec3(Math.cos(yawRad), 0, Math.sin(yawRad));
        this.up = look.cross(right).normalize();
        this.rays = buildRays();
    }

    private List<Ray> buildRays() {
        List<Ray> out = new ArrayList<>();
        for (int gy = 0; gy < GRID_H; gy++) {
            for (int gx = 0; gx < GRID_W; gx++) {
                double u = (gx + 0.5) / GRID_W * 2 - 1;
                double v = 1 - (gy + 0.5) / GRID_H * 2;
                boolean dense = gx >= DENSE_LOW_X && gx <= DENSE_HIGH_X
                        && gy >= DENSE_LOW_Y && gy <= DENSE_HIGH_Y;
                out.add(new Ray(u, v, dense));
            }
        }
        out.add(new Ray(0, 0, true));
        out.sort(Comparator.comparingDouble(ray -> ray.u() * ray.u() + ray.v() * ray.v()));
        return out;
    }

    public long requestTick() {
        return requestTick;
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    /** Advance up to `budget` ray traces; true when the scan is complete. */
    public boolean advance(int budget) {
        int traced = 0;
        while (traced < budget && cursor < rays.size()) {
            Ray ray = rays.get(cursor++);
            if (ray.dense()) {
                // Thickness for the part of the frame the caller looks at.
                trace(ray.u(), ray.v());
                trace(ray.u() + 0.02, ray.v());
                trace(ray.u() - 0.02, ray.v());
                trace(ray.u(), ray.v() + 0.02);
                trace(ray.u(), ray.v() - 0.02);
                traced += 5;
            } else {
                trace(ray.u(), ray.v());
                traced++;
            }
        }
        return cursor >= rays.size();
    }

    public boolean done() {
        return cursor >= rays.size();
    }

    private void trace(double u, double v) {
        Vec3 dir = look.add(right.scale(u * tanH)).add(up.scale(v * tanV)).normalize();
        double px = eye.x;
        double py = eye.y;
        double pz = eye.z;
        int x = (int) Math.floor(px);
        int y = (int) Math.floor(py);
        int z = (int) Math.floor(pz);
        int stepX = dir.x > 0 ? 1 : dir.x < 0 ? -1 : 0;
        int stepY = dir.y > 0 ? 1 : dir.y < 0 ? -1 : 0;
        int stepZ = dir.z > 0 ? 1 : dir.z < 0 ? -1 : 0;
        double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dir.x);
        double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dir.y);
        double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dir.z);
        double tMaxX = stepX == 0 ? Double.POSITIVE_INFINITY
                : ((stepX > 0 ? x + 1 - px : px - x) * tDeltaX);
        double tMaxY = stepY == 0 ? Double.POSITIVE_INFINITY
                : ((stepY > 0 ? y + 1 - py : py - y) * tDeltaY);
        double tMaxZ = stepZ == 0 ? Double.POSITIVE_INFINITY
                : ((stepZ > 0 ? z + 1 - pz : pz - z) * tDeltaZ);
        String face = "none";
        double t = 0;
        while (t <= MAX_DISTANCE) {
            probe.set(x, y, z);
            BlockState state = level.getBlockState(probe);
            if (!state.isAir()) {
                var block = state.getBlock();
                Pass pass = classifyBlock(block);
                double azimuth = Math.toDegrees(Math.atan2(dir.x, dir.z));
                double elevation = Math.toDegrees(Math.atan2(dir.y,
                        Math.sqrt(dir.x * dir.x + dir.z * dir.z)));
                observations.add(new Observation(blockId(block), t, u, v, face,
                        pass.weight(), pass.stop(), azimuth, elevation));
                if (pass.stop()) return;
            }
            if (tMaxX < tMaxY && tMaxX < tMaxZ) {
                x += stepX;
                t = tMaxX;
                tMaxX += tDeltaX;
                face = stepX > 0 ? "west" : "east";
            } else if (tMaxY < tMaxZ) {
                y += stepY;
                t = tMaxY;
                tMaxY += tDeltaY;
                face = stepY > 0 ? "down" : "up";
            } else {
                z += stepZ;
                t = tMaxZ;
                tMaxZ += tDeltaZ;
                face = stepZ > 0 ? "north" : "south";
            }
        }
    }

    private record Pass(boolean stop, double weight) {
    }

    private static String blockId(net.minecraft.world.level.block.Block block) {
        return BLOCK_IDS.computeIfAbsent(block,
                b -> BuiltInRegistries.BLOCK.getKey(b).toString());
    }

    private static Pass classifyBlock(net.minecraft.world.level.block.Block block) {
        return PASS_BY_BLOCK.computeIfAbsent(block, b -> classify(blockId(b)));
    }

    private static Pass classify(String id) {
        if (id.contains("water")) return new Pass(false, 0.6);
        if (id.contains("glass") || id.contains("ice")) return new Pass(false, 0.8);
        if (id.contains("leaves")) return new Pass(false, 0.5);
        if (id.contains("grass") && !id.contains("block")
                || id.contains("flower") || id.contains("fern") || id.contains("sapling")) {
            return new Pass(false, 0.3);
        }
        return new Pass(true, 1.0);
    }

    /** Turn the accumulated observations plus live facts into the report. */
    public SceneReport build() {
        List<SceneReport.Hit> hits = new ArrayList<>();
        for (Observation obs : observations) {
            if (!obs.stop()) continue;
            hits.add(new SceneReport.Hit(obs.blockId(), obs.distance(), obs.u(), obs.v(),
                    obs.face(), obs.weight(), obs.azimuthDeg(), obs.elevationDeg()));
        }
        return new SceneReport(requestTick, eye, yaw, pitch, fov,
                level.dimension().location().toString(), sky(), ground(), hits,
                clusters(), skyline(), subjects(), occluderFraction());
    }

    private SceneReport.Sky sky() {
        BlockPos pos = bot.blockPosition();
        long dayTime = level.getDayTime() % 24000L;
        String bucket = dayTime < 1000 || dayTime >= 22000 ? "DAWN"
                : dayTime < 11000 ? "DAY" : dayTime < 13000 ? "DUSK" : "NIGHT";
        String weather = level.isThundering() ? "THUNDER" : level.isRaining() ? "RAIN" : "CLEAR";
        String biome = level.getBiome(pos).unwrapKey()
                .map(key -> key.location().toString()).orElse("");
        return new SceneReport.Sky(level.canSeeSky(pos),
                level.getMaxLocalRawBrightness(pos),
                level.getBrightness(LightLayer.SKY, pos), bucket, weather, biome);
    }

    private SceneReport.Ground ground() {
        BlockPos feet = bot.blockPosition();
        String under = blockId(level.getBlockState(feet.below()).getBlock());
        String at = blockId(level.getBlockState(feet).getBlock());
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int h = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                        feet.getX() + dx, feet.getZ() + dz);
                min = Math.min(min, h);
                max = Math.max(max, h);
            }
        }
        double slope = max == Integer.MIN_VALUE ? 0 : Math.min(1.0, (max - min) / 4.0);
        return new SceneReport.Ground(under, at, slope);
    }

    private List<SceneReport.Cluster> clusters() {
        double raySolidAngle = Math.toRadians(fov) / GRID_W * Math.toRadians(41.1) / GRID_H;
        Map<String, double[]> groups = new LinkedHashMap<>();
        Map<String, String[]> meta = new LinkedHashMap<>();
        for (Observation obs : observations) {
            int distanceBucket = (int) Math.min(15, Math.floor(obs.distance() / 4.0));
            int angularBucket = (int) Math.floorDiv((int) Math.toDegrees(Math.atan2(obs.u(), obs.v())) + 180, 45);
            String key = obs.blockId() + "|" + distanceBucket + "|" + angularBucket;
            double[] agg = groups.computeIfAbsent(key, ignored -> new double[5]);
            agg[0] += obs.weight() * raySolidAngle;
            agg[1] = agg[1] == 0 ? obs.distance() : Math.min(agg[1], obs.distance());
            agg[2] += obs.u();
            agg[3] += obs.v();
            agg[4] += 1;
            meta.put(key, new String[]{obs.blockId(), String.valueOf(distanceBucket),
                    String.valueOf(angularBucket)});
        }
        List<SceneReport.Cluster> out = new ArrayList<>();
        for (Map.Entry<String, double[]> entry : groups.entrySet()) {
            double[] agg = entry.getValue();
            String[] parts = meta.get(entry.getKey());
            out.add(new SceneReport.Cluster(parts[0], Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]), agg[0], agg[1],
                    agg[2] / agg[4], agg[3] / agg[4], (int) agg[4]));
        }
        out.sort(Comparator.comparingDouble(SceneReport.Cluster::solidAngle).reversed());
        return out;
    }

    private List<SceneReport.SkylineSector> skyline() {
        double[] elevation = new double[16];
        int[] counts = new int[16];
        Map<Integer, Map<String, Integer>> blocks = new LinkedHashMap<>();
        for (Observation obs : observations) {
            if (!obs.stop()) continue;
            int sector = Math.floorMod((int) Math.floor((obs.azimuthDeg() + 180) / 22.5), 16);
            elevation[sector] = Math.max(elevation[sector], obs.elevationDeg());
            counts[sector]++;
            blocks.computeIfAbsent(sector, ignored -> new LinkedHashMap<>())
                    .merge(obs.blockId(), 1, Integer::sum);
        }
        List<SceneReport.SkylineSector> out = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            String dominant = "";
            int best = 0;
            for (var entry : blocks.getOrDefault(i, Map.<String, Integer>of()).entrySet()) {
                if (entry.getValue() > best) {
                    best = entry.getValue();
                    dominant = entry.getKey();
                }
            }
            out.add(new SceneReport.SkylineSector(i, elevation[i], dominant, counts[i]));
        }
        return out;
    }

    private List<SceneReport.Subject> subjects() {
        List<SceneReport.Subject> out = new ArrayList<>();
        double coneCos = Math.cos(Math.toRadians(fov / 2 + 10));
        var box = bot.getBoundingBox().inflate(48.0);
        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != bot && e.isAlive())) {
            Vec3 to = entity.getEyePosition().subtract(eye);
            double distance = to.length();
            if (distance < 1.0e-3 || distance > 48) continue;
            if (to.normalize().dot(look) < coneCos) continue;
            if (!Visibility.entityVisible(bot, entity)) continue;
            SceneReport.SubjectKind kind = kindOf(entity);
            if (kind == SceneReport.SubjectKind.NONE) continue;
            double angular = Math.toDegrees(2 * Math.atan(
                    entity.getBbHeight() / 2 / Math.max(0.5, distance)));
            out.add(new SceneReport.Subject(kind, entity.getUUID().toString(),
                    BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                    distance, angular, directionWord(to),
                    entity instanceof Mob mob && mob.getTarget() == bot));
        }
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box,
                e -> e.isAlive())) {
            Vec3 to = item.position().subtract(eye);
            double distance = to.length();
            if (distance < 1.0e-3 || distance > 48) continue;
            if (to.normalize().dot(look) < coneCos) continue;
            if (!Visibility.entityVisible(bot, item)) continue;
            out.add(new SceneReport.Subject(SceneReport.SubjectKind.ITEM,
                    item.getUUID().toString(),
                    BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).toString(),
                    distance, Math.toDegrees(2 * Math.atan(0.125 / Math.max(0.5, distance))),
                    directionWord(to), false));
        }
        out.sort(Comparator.comparingDouble(SceneReport.Subject::angularSize).reversed());
        return out.size() > 6 ? List.copyOf(out.subList(0, 6)) : List.copyOf(out);
    }

    private static SceneReport.SubjectKind kindOf(LivingEntity entity) {
        if (entity instanceof ServerPlayer) return SceneReport.SubjectKind.PLAYER;
        if (entity instanceof Mob mob) {
            return mob.getType().getCategory() == MobCategory.MONSTER
                    ? SceneReport.SubjectKind.MONSTER : SceneReport.SubjectKind.ANIMAL;
        }
        return SceneReport.SubjectKind.NONE;
    }

    private String directionWord(Vec3 to) {
        double forward = to.dot(look);
        double lateral = to.dot(right);
        double angle = Math.toDegrees(Math.atan2(lateral, forward));
        String[] words = {"正前方", "右前方", "右侧", "右后方", "正后方", "左后方", "左侧", "左前方"};
        int index = Math.floorMod((int) Math.round(angle / 45.0), 8);
        if ("正前方".equals(words[index]) && to.length() < 2) return "脚边";
        return words[index];
    }

    private double occluderFraction() {
        int stops = 0;
        int near = 0;
        for (Observation obs : observations) {
            if (!obs.stop()) continue;
            stops++;
            if (obs.distance() <= 2.0) near++;
        }
        return stops == 0 ? 0 : (double) near / stops;
    }
}
