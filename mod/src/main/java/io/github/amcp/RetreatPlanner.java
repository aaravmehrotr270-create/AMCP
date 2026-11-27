package io.github.amcp;

import com.player2.playerengine.automaton.api.IBaritone;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Per-character retreat candidate scorer and path-progress tracker. Never calls
 * {@code hardStop} directly; the caller stops active motion before delegating here.
 */
final class RetreatPlanner {
    private record RetreatPlan(BlockPos target, long startedTick, double lastDistance, int stuckTicks) {
    }

    private static final long FAILED_TARGET_COOLDOWN_TICKS = 200L;

    private final ServerPlayer player;
    private final CharacterContext owner;
    private final IBaritone baritone;
    private final Map<BlockPos, Long> recentlyFailedTargets = new HashMap<>();
    private RetreatPlan retreatPlan;
    private BlockPos lastSafePoint;

    RetreatPlanner(ServerPlayer player, CharacterContext owner, IBaritone baritone) {
        this.player = player;
        this.owner = owner;
        this.baritone = baritone;
    }

    void clearPlan() {
        retreatPlan = null;
    }

    BlockPos activeTarget() {
        return retreatPlan == null ? null : retreatPlan.target();
    }

    void recordSafePointIfStanding() {
        if (owner.safety().state() != SafetyGovernor.State.DANGER
                && safeStand((ServerLevel) player.level(), player.blockPosition())) {
            lastSafePoint = player.blockPosition().immutable();
        }
    }

    RetreatResult startRetreat(Entity threat, Consumer<BlockPos> goalSetter) {
        ServerLevel level = (ServerLevel) player.level();
        List<BlockPos> candidates = retreatCandidates(level, threat);
        if (candidates.isEmpty()) {
            retreatPlan = null;
            return RetreatResult.failed(null, "NO_CANDIDATE");
        }
        BlockPos target = candidates.get(0);
        double distance = player.position().distanceTo(Vec3.atCenterOf(target));
        retreatPlan = new RetreatPlan(target, level.getGameTime(), distance, 0);
        goalSetter.accept(target);
        return RetreatResult.running(target);
    }

    RetreatResult status() {
        RetreatPlan plan = retreatPlan;
        if (plan == null) return null;
        ServerLevel level = (ServerLevel) player.level();
        double distance = player.position().distanceTo(Vec3.atCenterOf(plan.target()));
        if (distance <= 1.5 && safeStand(level, player.blockPosition()) && safeStand(level, plan.target())) {
            recentlyFailedTargets.clear();
            retreatPlan = null;
            return RetreatResult.arrived(plan.target());
        }
        var pathing = baritone.getPathingBehavior();
        long nowTick = level.getGameTime();
        long elapsed = nowTick - plan.startedTick();
        if (elapsed > 200) {
            retreatPlan = null;
            return RetreatResult.failed(plan.target(), "PATH_TIMEOUT");
        }
        if (distance < plan.lastDistance() - 0.05) {
            retreatPlan = new RetreatPlan(plan.target(), plan.startedTick(), distance, 0);
        } else if (elapsed > 40) {
            int stuck = plan.stuckTicks() + 1;
            if (stuck >= 100) {
                rememberFailedTarget(plan.target(), nowTick);
                retreatPlan = null;
                return RetreatResult.stuck(plan.target(), "NO_PROGRESS");
            }
            retreatPlan = new RetreatPlan(plan.target(), plan.startedTick(), plan.lastDistance(), stuck);
        }
        if (!pathing.isPathing() && !pathing.hasPath() && elapsed > 40) {
            rememberFailedTarget(plan.target(), nowTick);
            retreatPlan = null;
            return RetreatResult.failed(plan.target(), "PATH_FAILED");
        }
        return RetreatResult.running(plan.target());
    }

    private void rememberFailedTarget(BlockPos target, long nowTick) {
        if (target == null) return;
        recentlyFailedTargets.entrySet().removeIf(e -> nowTick >= e.getValue());
        recentlyFailedTargets.put(target.immutable(), nowTick + FAILED_TARGET_COOLDOWN_TICKS);
    }

    private List<BlockPos> retreatCandidates(ServerLevel level, Entity threat) {
        List<BlockPos> candidates = new ArrayList<>();
        Set<BlockPos> hostCandidates = new HashSet<>();
        BlockPos center = player.blockPosition();
        BlockPos direct = null;
        if (threat != null) {
            int dx = (int) Math.signum(player.getX() - threat.getX());
            int dz = (int) Math.signum(player.getZ() - threat.getZ());
            if (dx == 0 && dz == 0) dz = 1;
            BlockPos candidate = center.offset(dx * 12, 0, dz * 12);
            if (safeStand(level, candidate)) direct = candidate.immutable();
        }
        if (lastSafePoint != null && safeStand(level, lastSafePoint) && center.distSqr(lastSafePoint) > 9) {
            candidates.add(lastSafePoint);
        }
        if (player.getServer() != null) {
            for (var other : player.getServer().getPlayerList().getPlayers()) {
                if (other != player && other.isAlive() && other.level() == level
                        && other.distanceToSqr(player) <= 32.0 * 32.0
                        && safeStand(level, other.blockPosition())) {
                    BlockPos host = other.blockPosition().immutable();
                    candidates.add(host);
                    hostCandidates.add(host);
                }
            }
        }
        long nowTick = level.getGameTime();
        recentlyFailedTargets.entrySet().removeIf(e -> nowTick >= e.getValue());
        int recentFailCount = recentlyFailedTargets.size();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        Set<BlockPos> preVerifiedSafe = new HashSet<>();
        int outerRadius = recentFailCount >= 2 ? 24 : 16;
        int outerStep = recentFailCount >= 2 ? 3 : 2;
        for (int dx = -outerRadius; dx <= outerRadius; dx += outerStep) {
            for (int dz = -outerRadius; dz <= outerRadius; dz += outerStep) {
                for (int dy = -6; dy <= 6; dy += 2) {
                    cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!safeStand(level, cursor)) continue;
                    if (!level.canSeeSky(cursor) && level.getMaxLocalRawBrightness(cursor) < 8) continue;
                    BlockPos imm = cursor.immutable();
                    candidates.add(imm);
                    preVerifiedSafe.add(imm);
                }
            }
        }
        // When coarse retreat points fail inside narrow pits/ravines, scan 1-block-wide walkable exits nearby.
        if (recentFailCount >= 1) {
            for (int dx = -6; dx <= 6; dx++) {
                for (int dz = -6; dz <= 6; dz++) {
                    for (int dy = -2; dy <= 3; dy++) {
                        cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                        if (!safeStand(level, cursor)) continue;
                        BlockPos imm = cursor.immutable();
                        if (preVerifiedSafe.add(imm)) {
                            candidates.add(imm);
                        }
                    }
                }
            }
        }
        for (int y = center.getY(); y <= Math.min(level.getMaxBuildHeight() - 2, center.getY() + 24); y++) {
            cursor.set(center.getX(), y, center.getZ());
            if (level.canSeeSky(cursor) && safeStand(level, cursor)) {
                BlockPos imm = cursor.immutable();
                candidates.add(imm);
                preVerifiedSafe.add(imm);
                break;
            }
        }
        boolean inWater = player.isInWater() || player.isEyeInFluid(net.minecraft.tags.FluidTags.WATER);
        if (inWater) {
            for (int dx = -8; dx <= 8; dx++) {
                for (int dz = -8; dz <= 8; dz++) {
                    for (int dy = -2; dy <= 4; dy++) {
                        cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                        if (safeStand(level, cursor)) {
                            BlockPos imm = cursor.immutable();
                            candidates.add(imm);
                            preVerifiedSafe.add(imm);
                        }
                    }
                }
            }
            for (int dx = -8; dx <= 8; dx += 2) {
                for (int dz = -8; dz <= 8; dz += 2) {
                    for (int dy = 1; dy <= 16; dy++) {
                        cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                        if (cursor.getY() >= level.getMaxBuildHeight() - 1) break;
                        if (level.getBlockState(cursor).isAir() && level.getBlockState(cursor.above()).isAir()
                                && level.getFluidState(cursor).isEmpty()) {
                            candidates.add(cursor.immutable());
                            break;
                        }
                    }
                }
            }
        }
        if (threat != null || !inWater) {
            candidates.removeIf(pos -> center.distSqr(pos) <= 9 && !hostCandidates.contains(pos));
        }
        if (candidates.isEmpty()) {
            int dx = threat == null ? 1 : (int) Math.signum(player.getX() - threat.getX());
            int dz = threat == null ? 0 : (int) Math.signum(player.getZ() - threat.getZ());
            if (dx == 0 && dz == 0) dz = 1;
            for (int steps = 4; steps >= 2; steps--) {
                BlockPos digOut = center.offset(dx * steps, 0, dz * steps);
                if (level.isInWorldBounds(digOut) && level.hasChunkAt(digOut)) {
                    candidates.add(digOut.immutable());
                    break;
                }
            }
        }
        if (!recentlyFailedTargets.isEmpty() && candidates.size() > 1) {
            List<BlockPos> nonFailed = new ArrayList<>(candidates.size());
            for (BlockPos pos : candidates) {
                if (!recentlyFailedTargets.containsKey(pos)) {
                    nonFailed.add(pos);
                }
            }
            if (!nonFailed.isEmpty()) {
                candidates = nonFailed;
            }
        }
        List<Mob> nearbyHostiles = level.getEntitiesOfClass(
                Mob.class, new AABB(center).inflate(32.0),
                mob -> mob.getType().getCategory() == MobCategory.MONSTER && mob.isAlive());
        boolean penalizeElevation = recentFailCount >= 1;
        Map<BlockPos, Double> scores = new HashMap<>(candidates.size() * 2);
        for (BlockPos pos : candidates) {
            boolean knownSafe = preVerifiedSafe.contains(pos) || hostCandidates.contains(pos) || pos.equals(lastSafePoint);
            scores.put(pos, score(level, pos, threat, nearbyHostiles, knownSafe, penalizeElevation));
        }
        candidates.sort((a, b) -> Double.compare(scores.get(b), scores.get(a)));
        if (direct != null && !recentlyFailedTargets.containsKey(direct)) {
            candidates.remove(direct);
            candidates.add(0, direct);
        }
        return candidates;
    }

    static boolean safeStand(ServerLevel level, BlockPos pos) {
        if (!level.isInWorldBounds(pos) || !level.isInWorldBounds(pos.above()) || !level.hasChunkAt(pos)) return false;
        var below = level.getBlockState(pos.below());
        var feet = level.getBlockState(pos);
        var head = level.getBlockState(pos.above());
        return below.isFaceSturdy(level, pos.below(), Direction.UP)
                && !below.is(Blocks.MAGMA_BLOCK)
                && !below.is(Blocks.CAMPFIRE)
                && !below.is(Blocks.SOUL_CAMPFIRE)
                && !below.is(Blocks.POWDER_SNOW)
                && !below.is(Blocks.SWEET_BERRY_BUSH)
                && below.getFluidState().isEmpty()
                && feet.isAir() && head.isAir()
                && feet.getFluidState().isEmpty() && head.getFluidState().isEmpty();
    }

    private double score(ServerLevel level, BlockPos pos, Entity threat,
                         List<Mob> nearbyHostiles, boolean knownSafe, boolean penalizeElevation) {
        double score = threat == null ? 0.0 : Math.sqrt(pos.distSqr(threat.blockPosition()));
        score -= 0.75 * Math.sqrt(pos.distSqr(player.blockPosition()));
        if (penalizeElevation) {
            score -= 2.5 * Math.abs(pos.getY() - player.blockPosition().getY());
        }
        if (knownSafe || safeStand(level, pos)) score += 12.0;
        if (level.canSeeSky(pos)) score += 2.0;
        AABB candidateBox = new AABB(pos).inflate(16.0);
        int hostiles = 0;
        for (var mob : nearbyHostiles) {
            if (candidateBox.intersects(mob.getBoundingBox())) hostiles++;
        }
        return score - hostiles * 8.0;
    }
}
