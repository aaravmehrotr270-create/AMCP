package io.github.amcp;

import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.behavior.LookBehavior;
import dev.anvilcraft.rg.sd.entity.PlayerActionPack;
import io.github.amcp.build.ScaffoldPlanner;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Per-character movement recovery helpers: fall-clutch catch, 1x1 pit escape,
 * stuck backup, and follow fall/water-bucket settings persistence.
 */
final class MovementRecovery {
    @FunctionalInterface
    interface MoveAction {
        void goTo(int x, int y, int z, int radius);
    }

    private final ServerPlayer player;
    private final CharacterContext owner;
    private final IBaritone baritone;
    private final PlayerActionPack pack;
    private int fallGuardCooldown;
    private BlockPos pitEscapeRim;
    private int pitEscapeTicks;
    private int savedFallHeight = Integer.MIN_VALUE;
    private int savedFallHeightBucket = Integer.MIN_VALUE;
    private int savedFollowRadius = Integer.MIN_VALUE;

    MovementRecovery(ServerPlayer player, CharacterContext owner, IBaritone baritone, PlayerActionPack pack) {
        this.player = player;
        this.owner = owner;
        this.baritone = baritone;
        this.pack = pack;
    }

    void clearPitEscape() {
        pitEscapeRim = null;
        pitEscapeTicks = 0;
    }

    boolean isPitEscapeActive() {
        BlockPos rim = this.pitEscapeRim;
        return rim != null && this.pitEscapeTicks > 0
                && (player.isInWater() || player.getY() < rim.getY() - 0.1);
    }

    void updateBuildFallGuard() {
        if (!owner.building() || (owner.safety() != null && owner.safety().isFallRescueActive())) {
            fallGuardCooldown = 0;
            return;
        }
        if (fallGuardCooldown > 0) {
            fallGuardCooldown--;
            return;
        }
        if (player.onGround() || player.isInWater() || player.isInLava()
                || player.getAbilities().flying || player.fallDistance < 4.0) {
            return;
        }
        if (FallClutchController.hasAnyClutchItem(player)) {
            return;
        }
        BlockPos below = player.blockPosition().below();
        if (!player.level().getBlockState(below).canBeReplaced()) return;
        if (player.level().getBlockState(below.below()).blocksMotion()) return;
        var item = ScaffoldPlanner.findDisposableBlock(player);
        if (item == null) return;
        fallGuardCooldown = 3;
        boolean placed = ScaffoldPlanner.placeBlockReal(player, below, item);
        if (placed) {
            if (baritone != null) {
                baritone.settings().markPlacedThrowaway(below.getX(), below.getY(), below.getZ());
            }
            owner.onBotPlacedBlock(below);
        }
        AMCP.LOG.info("[AMCP] fall-save target={} placed={} fall={} y={} item={}",
                below, placed, player.fallDistance, player.getY(), item.getDescriptionId());
    }

    void allowFollowFall(int height) {
        prepareWaterBucketForFollow();
        boolean hasClutch = FallClutchController.hasAnyClutchItem(player);
        int safeHeight = hasClutch ? Math.max(3, height) : Math.min(Math.max(1, height), 3);
        var setting = baritone.settings().maxFallHeightNoWater;
        if (savedFallHeight == Integer.MIN_VALUE) savedFallHeight = setting.get();
        if (hasClutch) {
            if (setting.get() < safeHeight) setting.set(safeHeight);
        } else {
            setting.set(safeHeight);
        }
        var bucketSetting = baritone.settings().maxFallHeightBucket;
        if (savedFallHeightBucket == Integer.MIN_VALUE) savedFallHeightBucket = bucketSetting.get();
        if (bucketSetting.get() < 255) bucketSetting.set(255);
        baritone.settings().allowDownward.set(true);
        baritone.settings().allowWaterBucketFall.set(true);
    }

    void setFollowRadius(int radius) {
        var setting = baritone.settings().followRadius;
        if (savedFollowRadius == Integer.MIN_VALUE) savedFollowRadius = setting.get();
        setting.set(Math.max(1, radius));
    }

    boolean prepareWaterBucketForFollow() {
        if (player == null) return false;
        var inv = player.getInventory();
        for (int hotbar = 0; hotbar < 9; hotbar++) {
            if (inv.getItem(hotbar).is(Items.WATER_BUCKET)) return true;
        }
        int found = -1;
        for (int slot = 9; slot < inv.getContainerSize(); slot++) {
            if (inv.getItem(slot).is(Items.WATER_BUCKET)) {
                found = slot;
                break;
            }
        }
        if (found < 0) return false;
        int targetSlot = 8;
        for (int hotbar = 0; hotbar < 9; hotbar++) {
            if (inv.getItem(hotbar).isEmpty()) {
                targetSlot = hotbar;
                break;
            }
        }
        var displaced = inv.getItem(targetSlot).copy();
        inv.setItem(targetSlot, inv.getItem(found).copy());
        inv.setItem(found, displaced);
        return true;
    }

    void restoreFollowFall() {
        if (savedFallHeight != Integer.MIN_VALUE) {
            baritone.settings().maxFallHeightNoWater.set(savedFallHeight);
            savedFallHeight = Integer.MIN_VALUE;
        }
        if (savedFallHeightBucket != Integer.MIN_VALUE) {
            baritone.settings().maxFallHeightBucket.set(savedFallHeightBucket);
            savedFallHeightBucket = Integer.MIN_VALUE;
        }
        if (savedFollowRadius != Integer.MIN_VALUE) {
            baritone.settings().followRadius.set(savedFollowRadius);
            savedFollowRadius = Integer.MIN_VALUE;
        }
    }

    boolean isInPowderSnow() {
        if (player == null || !(player.level() instanceof ServerLevel level)) return false;
        BlockPos feet = player.blockPosition();
        return player.isInPowderSnow
                || level.getBlockState(feet).is(Blocks.POWDER_SNOW)
                || level.getBlockState(feet.above()).is(Blocks.POWDER_SNOW);
    }

    boolean isTrappedInVerticalPit(int goalY) {
        if (player == null || !(player.level() instanceof ServerLevel level)) return false;
        BlockPos feet = player.blockPosition();
        if (goalY < feet.getY() + 2) return false;
        if (findOneBlockPitRim() != null) return true;
        BlockPos above2 = feet.above(2);
        if (!level.isLoaded(above2)) return false;
        var headClear = level.getBlockState(above2);
        if (headClear.blocksMotion()) return false;
        int blockedDirs = 0;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            boolean dirHasExit = false;
            for (int step = 1; step <= 2; step++) {
                BlockPos stepUpFeet = feet.relative(dir, step).above();
                if (!level.isLoaded(stepUpFeet)) continue;
                if (RetreatPlanner.safeStand(level, stepUpFeet)) {
                    dirHasExit = true;
                    break;
                }
                BlockPos flatFeet = feet.relative(dir, step);
                if (step == 1 && RetreatPlanner.safeStand(level, flatFeet)) {
                    BlockPos step2Up = flatFeet.relative(dir).above();
                    if (level.isLoaded(step2Up) && RetreatPlanner.safeStand(level, step2Up)) {
                        dirHasExit = true;
                        break;
                    }
                }
            }
            if (!dirHasExit) {
                blockedDirs++;
            }
        }
        return blockedDirs == 4;
    }

    BlockPos findOneBlockPitRim() {
        if (player == null || !(player.level() instanceof ServerLevel level)) return null;
        BlockPos feet = player.blockPosition();
        if (isInPowderSnow()) {
            for (int dy = 0; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        BlockPos rim = feet.offset(dx, dy, dz);
                        if (level.isLoaded(rim)
                                && !level.getBlockState(rim).is(Blocks.POWDER_SNOW)
                                && !level.getBlockState(rim.below()).is(Blocks.POWDER_SNOW)
                                && RetreatPlanner.safeStand(level, rim)) {
                            return rim.immutable();
                        }
                    }
                }
            }
        }
        BlockPos above2 = feet.above(2);
        if (!level.isLoaded(above2)) return null;
        var headClear = level.getBlockState(above2);
        if (!headClear.isAir() && !headClear.canBeReplaced()) return null;
        int solidAtHead = 0;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos sidePos = feet.relative(dir);
            if (!level.isLoaded(sidePos)) return null;
            var side = level.getBlockState(sidePos);
            if (!side.blocksMotion()) return null;
            var upper = level.getBlockState(sidePos.above());
            if (upper.blocksMotion()) solidAtHead++;
        }
        if (solidAtHead < 3) return null;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos rim = feet.above().relative(dir);
            if (level.isLoaded(rim) && RetreatPlanner.safeStand(level, rim)) return rim;
        }
        return null;
    }

    boolean backUp(MoveAction moveAction) {
        if (player == null || !(player.level() instanceof ServerLevel level)) return false;
        BlockPos origin = player.blockPosition();
        Vec3 forward = player.getViewVector(1.0f);
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int hSq = dx * dx + dz * dz;
                    if (hSq == 0 || hSq > 9) continue;
                    BlockPos cand = origin.offset(dx, dy, dz);
                    if (!RetreatPlanner.safeStand(level, cand)) continue;
                    double awayDot = (-dx * forward.x - dz * forward.z);
                    double score = (hSq >= 2 && hSq <= 9 ? 12.0 : 2.0) - Math.abs(dy) * 4.0 + awayDot * 0.5;
                    if (score > bestScore) {
                        bestScore = score;
                        best = cand.immutable();
                    }
                }
            }
        }
        if (best == null) return false;
        moveAction.goTo(best.getX(), best.getY(), best.getZ(), 1);
        return true;
    }

    BlockPos findWaterShoreRim() {
        if (player == null || !(player.level() instanceof ServerLevel level)) return null;
        BlockPos origin = player.blockPosition();
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (int dy = -1; dy <= 3; dy++) {
            for (int dx = -6; dx <= 6; dx++) {
                for (int dz = -6; dz <= 6; dz++) {
                    int hSq = dx * dx + dz * dz;
                    if (hSq == 0 || hSq > 36) continue;
                    BlockPos cand = origin.offset(dx, dy, dz);
                    if (!level.isLoaded(cand) || !RetreatPlanner.safeStand(level, cand)) continue;
                    if (!level.getFluidState(cand).isEmpty() || !level.getFluidState(cand.below()).isEmpty()) continue;
                    boolean hasApproach = false;
                    for (Direction dir : Direction.Plane.HORIZONTAL) {
                        BlockPos adj = cand.relative(dir);
                        if (!level.isLoaded(adj)) continue;
                        boolean adjWater = !level.getFluidState(adj).isEmpty()
                                || !level.getFluidState(adj.below()).isEmpty();
                        boolean passable = !level.getBlockState(adj).blocksMotion()
                                && !level.getBlockState(adj.above()).blocksMotion();
                        if (adjWater && passable) {
                            hasApproach = true;
                            break;
                        }
                    }
                    if (!hasApproach) continue;
                    double score = hSq + Math.max(0, dy) * 2.5 + (dy < 0 ? 1.5 : 0.0);
                    if (score < bestScore) {
                        bestScore = score;
                        best = cand.immutable();
                    }
                }
            }
        }
        return best;
    }

    boolean startPitEscape(MoveAction moveAction) {
        BlockPos rim = findOneBlockPitRim();
        if (rim != null) {
            this.pitEscapeRim = rim;
            this.pitEscapeTicks = 35;
            moveAction.goTo(rim.getX(), rim.getY(), rim.getZ(), 1);
            return true;
        }
        if (player != null && player.isInWater()) {
            BlockPos shore = findWaterShoreRim();
            if (shore != null) {
                int dx = shore.getX() - player.getBlockX();
                int dz = shore.getZ() - player.getBlockZ();
                int hSq = dx * dx + dz * dz;
                ServerLevel sl = (ServerLevel) player.level();
                boolean headroomClear = !sl.getBlockState(player.blockPosition().above(2)).blocksMotion()
                        && !sl.getBlockState(shore.above()).blocksMotion();
                if (hSq <= 2 && headroomClear && shore.getY() <= player.getBlockY() + 2) {
                    this.pitEscapeRim = shore;
                    this.pitEscapeTicks = 40;
                }
                moveAction.goTo(shore.getX(), shore.getY(), shore.getZ(), 1);
                return true;
            }
        }
        return false;
    }

    void applyPitEscapeOverride() {
        BlockPos rim = this.pitEscapeRim;
        if (rim == null || this.pitEscapeTicks <= 0) {
            this.pitEscapeRim = null;
            this.pitEscapeTicks = 0;
            return;
        }
        if (!player.isInWater() && player.getY() >= rim.getY() - 0.1) {
            this.pitEscapeRim = null;
            this.pitEscapeTicks = 0;
            return;
        }
        this.pitEscapeTicks--;
        Vec3 center = Vec3.atCenterOf(rim);
        double dx = center.x - player.getX();
        double dz = center.z - player.getZ();
        if (dx * dx + dz * dz > 1.0e-4) {
            float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            LookBehavior.applyEntityRotation(player, yaw, -10.0f, 0.0F, 0.0F);
        }
        this.pack.setForward(1.0f);
        this.pack.setStrafing(0.0f);
        this.pack.setSneaking(false);
        if (player.onGround() || player.isInWater()) player.setJumping(true);
    }
}
