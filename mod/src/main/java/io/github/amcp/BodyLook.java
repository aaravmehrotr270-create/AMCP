package io.github.amcp;

import com.player2.playerengine.automaton.behavior.LookBehavior;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Stateless head/body rotation helpers shared by actuators, safety, container access,
 * and embodiment without coupling those packages together.
 */
public final class BodyLook {
    public static final float MAX_DEGREES_PER_TICK = 18.0f;

    private BodyLook() {
    }

    /** Smoothly turn toward a world target, capped at {@link #MAX_DEGREES_PER_TICK} per tick. */
    public static void smoothLook(ServerPlayer bot, Vec3 target) {
        if (bot == null || target == null) return;
        Vec3 eye = bot.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        if (horizontal < 1.0e-4) return;

        float wantedYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float wantedPitch = (float) (-Math.toDegrees(Math.atan2(dy, horizontal)));
        smoothLookAngles(bot, wantedYaw, wantedPitch);
    }

    /** Snap head and torso rotation directly toward a world target point (for exact POV raycasts). */
    public static void facePoint(ServerPlayer bot, Vec3 target) {
        if (bot == null || target == null) return;
        Vec3 eye = bot.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw;
        float pitch;
        if (horizontal < 1.0e-4) {
            yaw = bot.getYRot();
            pitch = dy < 0.0 ? 90.0f : -90.0f;
        } else {
            yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            pitch = (float) (-Math.toDegrees(Math.atan2(dy, horizontal)));
        }
        LookBehavior.applyEntityRotation(bot, yaw, pitch, 0.0F, 0.0F);
    }

    /** Smoothly interpolate yaw/pitch toward target angles, capped at 18 degrees per tick. */
    public static void smoothLookAngles(ServerPlayer bot, float wantedYaw, float wantedPitch) {
        if (bot == null) return;
        float yaw = bot.getYRot() + clamp(wrapDegrees(wantedYaw - bot.getYRot()), MAX_DEGREES_PER_TICK);
        float pitch = bot.getXRot() + clamp(wantedPitch - bot.getXRot(), MAX_DEGREES_PER_TICK);
        LookBehavior.applyEntityRotation(bot, yaw, pitch, 0.0F, 0.0F);
    }

    /** Snap head and torso rotation directly toward an entity's eye level (used in combat counter). */
    public static void faceEntity(ServerPlayer bot, LivingEntity target) {
        if (bot == null || target == null) return;
        double dx = target.getX() - bot.getX();
        double dy = target.getEyeY() - bot.getEyeY();
        double dz = target.getZ() - bot.getZ();
        double horiz = Math.hypot(dx, dz);
        if (horiz < 1.0E-4) return;
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float pitch = (float) -(Math.atan2(dy, horiz) * (180.0 / Math.PI));
        LookBehavior.applyEntityRotation(bot, yaw, pitch, 0.0F, 0.0F);
    }

    public static float wrapDegrees(float degrees) {
        while (degrees > 180.0f) degrees -= 360.0f;
        while (degrees < -180.0f) degrees += 360.0f;
        return degrees;
    }

    public static float clamp(float value, float limit) {
        return Math.max(-limit, Math.min(limit, value));
    }
}
