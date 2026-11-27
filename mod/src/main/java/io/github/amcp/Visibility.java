package io.github.amcp;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The one visibility rule (vx1 §7.2/§7.5): blocks need an exposed face and a
 * reaching eye ray; entities need to be within 32 blocks and in line of sight,
 * or to have damaged the bot recently. Every sampler calls this; no feature
 * re-implements it.
 */
public final class Visibility {
    /** Operator capability: -Damcp.perception.fullTruth=true bypasses visibility. */
    private static final boolean FULL_TRUTH = Boolean.getBoolean("amcp.perception.fullTruth");

    private Visibility() {
    }

    public static boolean blockVisible(ServerPlayer bot, BlockPos pos) {
        if (bot == null || pos == null) return false;
        if (FULL_TRUTH) return true;
        ServerLevel level = (ServerLevel) bot.level();
        boolean exposed = false;
        for (Direction direction : Direction.values()) {
            if (level.getBlockState(pos.relative(direction)).isAir()) {
                exposed = true;
                break;
            }
        }
        if (!exposed) return false;
        Vec3 target = Vec3.atCenterOf(pos);
        var hit = level.clip(new ClipContext(bot.getEyePosition(), target,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
        return hit.getType() == HitResult.Type.BLOCK && pos.equals(hit.getBlockPos());
    }

    public static boolean entityVisible(ServerPlayer bot, Entity entity) {
        if (bot == null || entity == null) return false;
        if (FULL_TRUTH || entity == bot) return true;
        if (!sameLevel(bot, entity)) return false;
        if (entity == bot.getLastHurtByMob()) return true;
        return bot.hasLineOfSight(entity);
    }

    /** Same rule without the bot-self special case; used for host players. */
    public static boolean hostVisible(ServerPlayer bot, ServerPlayer host) {
        return host != null && entityVisible(bot, host);
    }

    /** One 6-degree aim cone plus line-of-sight clip within 16 blocks (vx1 §11.1/§11.4). */
    public static boolean isLookingAt(ServerPlayer viewer, ServerPlayer target) {
        if (viewer == null || target == null || viewer.level() != target.level()) return false;
        Vec3 eye = viewer.getEyePosition();
        Vec3 targetEye = target.getEyePosition();
        Vec3 toTarget = targetEye.subtract(eye);
        double distance = toTarget.length();
        if (distance < 1.0e-4 || distance > 16.0) return false;
        Vec3 view = viewer.getViewVector(1.0f);
        if (view.lengthSqr() < 1.0e-6) return false;
        if (view.normalize().dot(toTarget.normalize()) < Math.cos(Math.toRadians(6.0))) return false;
        var clip = viewer.level().clip(new ClipContext(eye, targetEye,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, viewer));
        return clip.getType() == HitResult.Type.MISS
                || clip.getLocation().distanceToSqr(eye) >= distance * distance - 0.05;
    }

    private static boolean sameLevel(ServerPlayer bot, Entity entity) {
        if (entity.level() != bot.level()) return false;
        return entity.distanceToSqr(bot) <= 32.0 * 32.0;
    }
}
