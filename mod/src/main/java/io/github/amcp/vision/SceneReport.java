package io.github.amcp.vision;

import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Structured result of one headless scene scan (vx1 §8.3d). No prose here: the
 * renderer is the only place that turns this into language.
 */
public record SceneReport(
        long tick,
        Vec3 eyePos,
        float yaw,
        float pitch,
        float fov,
        String dimension,
        Sky sky,
        Ground ground,
        List<Hit> hits,
        List<Cluster> clusters,
        List<SkylineSector> skyline,
        List<Subject> subjects,
        double occluderFraction
) {
    public enum SubjectKind { PLAYER, ANIMAL, MONSTER, BUILDING, TERRAIN, ITEM, VEHICLE, NONE }

    public record Sky(boolean skyVisible, int lightLevel, int lightFromSky,
                      String timeOfDay, String weather, String biome) {
    }

    public record Ground(String standingBlock, String blockUnderFeet, double slope) {
    }

    /** First solid block a ray found. u,v are frame coordinates in [-1,1]. */
    public record Hit(String blockId, double distance, double u, double v,
                      String face, double weight, double azimuthDeg, double elevationDeg) {
    }

    /** Rays grouped by block id, distance bucket and 8-way angular bucket. */
    public record Cluster(String blockId, int distanceBucket, int angularBucket,
                          double solidAngle, double minDistance, double u, double v, int count) {
    }

    public record SkylineSector(int index, double elevationDeg, String dominantBlockId, int count) {
    }

    public record Subject(SubjectKind kind, String entityId, String type, double distance,
                          double angularSize, String direction, boolean targetingBot) {
    }

    public SceneReport {
        hits = hits == null ? List.of() : List.copyOf(hits);
        clusters = clusters == null ? List.of() : List.copyOf(clusters);
        skyline = skyline == null ? List.of() : List.copyOf(skyline);
        subjects = subjects == null ? List.of() : List.copyOf(subjects);
    }
}
