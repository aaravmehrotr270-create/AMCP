package io.github.amcp;

import io.github.amcp.memory.PlaceMemory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Stateless bed-geometry, ground-snapping, and host-proximity helpers shared by
 * {@code Embodiment}, {@code InteractActuator}, and coordinators.
 */
public final class BedSupport {

    private BedSupport() {
    }

    public static BlockPos bedHeadAt(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return null;
        var state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof BedBlock)) return null;
        var facing = state.getValue(BedBlock.FACING);
        BlockPos headPos = state.getValue(BedBlock.PART) == BedPart.HEAD
                ? pos.immutable() : pos.relative(facing).immutable();
        var headState = level.getBlockState(headPos);
        return (headState.getBlock() instanceof BedBlock) ? headPos : null;
    }

    public static BlockPos bedFootPos(ServerLevel level, BlockPos headPos) {
        if (level == null || headPos == null) return null;
        var state = level.getBlockState(headPos);
        if (!(state.getBlock() instanceof BedBlock)) return null;
        var facing = state.getValue(BedBlock.FACING);
        return headPos.relative(facing.getOpposite()).immutable();
    }

    public static boolean bedWithinVanillaRange(ServerPlayer bot, BlockPos partPos) {
        if (bot == null || partPos == null) return false;
        return Math.abs(bot.getX() - (partPos.getX() + 0.5)) <= 2.8
                && Math.abs(bot.getZ() - (partPos.getZ() + 0.5)) <= 2.8
                && Math.abs(bot.getY() - partPos.getY()) <= 2.0;
    }

    public static boolean bedVisible(ServerPlayer bot, BlockPos headPos, BlockPos footPos) {
        if (Visibility.blockVisible(bot, headPos) || Visibility.blockVisible(bot, footPos)) {
            return true;
        }
        if (!(bot.level() instanceof ServerLevel level)) return false;
        Vec3 eye = bot.getEyePosition();
        for (BlockPos part : new BlockPos[]{headPos, footPos}) {
            if (part == null) continue;
            Vec3 top = new Vec3(part.getX() + 0.5, part.getY() + 0.85, part.getZ() + 0.5);
            var hit = level.clip(new ClipContext(eye, top,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
            if (hit.getType() == HitResult.Type.MISS || part.equals(hit.getBlockPos())) {
                return true;
            }
        }
        return false;
    }

    public static boolean standable(ServerPlayer bot, BlockPos p) {
        if (bot == null || p == null) return false;
        var level = bot.level();
        var feet = level.getBlockState(p);
        var head = level.getBlockState(p.above());
        if (!feet.canBeReplaced() && !feet.isAir()) return false;
        if (!head.canBeReplaced() && !head.isAir()) return false;
        var below = level.getBlockState(p.below());
        if (!below.isSolid()) return false;
        return feet.getFluidState().isEmpty() && below.getFluidState().isEmpty();
    }

    public static Vec3 standableBesideBed(ServerPlayer bot, BlockPos headPos, BlockPos footPos) {
        if (bot == null) return null;
        Vec3 best = null;
        double bestCost = Double.MAX_VALUE;
        for (int radius = 1; radius <= 2 && best == null; radius++) {
            for (int dy : new int[]{0, -1, 1}) {
                for (BlockPos part : new BlockPos[]{footPos, headPos}) {
                    if (part == null) continue;
                    for (int dx = -radius; dx <= radius; dx++) {
                        for (int dz = -radius; dz <= radius; dz++) {
                            if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                            if (radius == 1 && dx != 0 && dz != 0) continue;
                            BlockPos candidate = part.offset(dx, dy, dz);
                            if (!standable(bot, candidate)) continue;
                            double cost = candidate.distSqr(bot.blockPosition()) + (dy == 0 ? 0.0 : 9.0);
                            if (cost < bestCost) {
                                bestCost = cost;
                                best = Vec3.atBottomCenterOf(candidate);
                            }
                        }
                    }
                }
            }
        }
        return best;
    }

    /** Nearest non-AMCP player in the same level within range. */
    public static ServerPlayer nearestHost(ServerPlayer bot, double range) {
        if (bot == null || bot.getServer() == null) return null;
        ServerPlayer nearest = null;
        double best = range >= Double.MAX_VALUE / 2 ? Double.MAX_VALUE : range * range;
        for (ServerPlayer player : bot.getServer().getPlayerList().getPlayers()) {
            if (player == bot || player.level() != bot.level() || BodyAdapter.isAmcpBody(player)) {
                continue;
            }
            double distance = player.distanceToSqr(bot);
            if (distance < best) {
                best = distance;
                nearest = player;
            }
        }
        return nearest;
    }

    public static int snapGroundY(Level level, int x, int refY, int z) {
        if (level == null) return refY;
        for (int y = refY + 6; y >= refY - 8; y--) {
            BlockPos ground = new BlockPos(x, y - 1, z);
            BlockPos above = new BlockPos(x, y, z);
            var gState = level.getBlockState(ground);
            var aState = level.getBlockState(above);
            if (!gState.isAir() && gState.getFluidState().isEmpty()
                    && (aState.isAir() || aState.canBeReplaced())) {
                return y;
            }
        }
        return refY;
    }

    public static BlockPos findNearestBedHead(ServerPlayer bot, ServerPlayer speaker, int radius) {
        if (bot == null || !(bot.level() instanceof ServerLevel level)) {
            return null;
        }
        if (speaker != null && speaker.level() == level) {
            Vec3 eye = speaker.getEyePosition();
            Vec3 end = eye.add(speaker.getViewVector(1.0F).scale(6.0));
            var hit = level.clip(new ClipContext(eye, end,
                    ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, speaker));
            if (hit.getType() == HitResult.Type.BLOCK) {
                BlockPos lookedHead = bedHeadAt(level, hit.getBlockPos());
                if (lookedHead != null) return lookedHead;
            }
        }
        BlockPos center = (speaker != null && speaker.level() == level)
                ? speaker.blockPosition() : bot.blockPosition();
        BlockPos best = null;
        double bestPrimary = Double.MAX_VALUE;
        double bestTie = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(
                center.offset(-radius, -3, -radius), center.offset(radius, 3, radius))) {
            if (!level.isLoaded(pos)) continue;
            BlockPos headPos = bedHeadAt(level, pos);
            if (headPos == null) continue;
            double primary = headPos.distSqr(center);
            double tie = headPos.distSqr(bot.blockPosition());
            if (primary < bestPrimary || (primary == bestPrimary && tie < bestTie)) {
                bestPrimary = primary;
                bestTie = tie;
                best = headPos;
            }
        }
        return best;
    }

    public static BlockPos reachableBedPart(ServerPlayer bot, BlockPos headPos, BlockPos footPos) {
        if (bot == null) return null;
        Vec3 eye = bot.getEyePosition();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos part : new BlockPos[]{headPos, footPos}) {
            if (part == null) continue;
            if (Math.abs(bot.getY() - part.getY()) > 2.2) continue;
            double dSq = eye.distanceToSqr(Vec3.atCenterOf(part));
            if (dSq <= 4.2 * 4.2 && dSq < bestDist) {
                bestDist = dSq;
                best = part;
            }
        }
        return best;
    }

    public static void clickBedBlock(ServerPlayer bot, ServerLevel level,
                                     BlockPos partPos, ServerPlayer speaker) {
        BodyLook.smoothLook(bot, Vec3.atCenterOf(partPos));
        if (bot.isShiftKeyDown()) bot.setShiftKeyDown(false);
        bot.swing(InteractionHand.MAIN_HAND, true);
        var hit = new BlockHitResult(Vec3.atCenterOf(partPos), Direction.UP, partPos, false);
        bot.gameMode.useItemOn(bot, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
        if (bot.isSleeping() && (speaker == null || !speaker.isSleeping())) {
            bot.stopSleepInBed(false, false);
        }
    }

    private record BindBedOutcome(UUID walkIntentId, String summary) {}

    public static void requestBindBedAndHome(CharacterContext owner,
                                             ServerQueryBridge queryBridge,
                                             ServerPlayer speaker,
                                             Consumer<String> speakerRecorder,
                                             Function<Intent, IntentResult> submitter) {
        ServerPlayer bot = owner.body();
        if (bot == null) return;
        if (speaker != null && speakerRecorder != null) {
            speakerRecorder.accept(speaker.getName().getString());
        }
        var server = bot.getServer();
        if (server != null && server.isSameThread()) {
            executeBindBedAndHome(owner, speaker, submitter);
            return;
        }
        queryBridge.await(server, "bindBedChat", () -> {
            executeBindBedAndHome(owner, speaker, submitter);
            return Boolean.TRUE;
        }, 4_000L, Boolean.FALSE);
    }

    public static String bindBedAndHomeFromTool(CharacterContext owner,
                                                ServerQueryBridge queryBridge,
                                                Supplier<ServerPlayer> speakerResolver,
                                                Function<Intent, IntentResult> submitter,
                                                BiFunction<UUID, Long, IntentResult> awaiter) {
        ServerPlayer body = owner.body();
        if (body == null || body.getServer() == null) return "身体还没准备好";
        BindBedOutcome out = queryBridge.await(body.getServer(), "bindBedTool",
                () -> executeBindBedAndHome(owner, speakerResolver.get(), submitter), 4_000L, null);
        if (out == null) return "绑定床超时";
        if (out.walkIntentId() == null) return out.summary();
        IntentResult walked = awaiter.apply(out.walkIntentId(), 13_000L);
        if (walked == null) return "正在走向床边绑定重生点" + out.summary();
        return walked.summary() + out.summary();
    }

    private static BindBedOutcome executeBindBedAndHome(CharacterContext owner,
                                                        ServerPlayer speaker,
                                                        Function<Intent, IntentResult> submitter) {
        ServerPlayer bot = owner.body();
        if (bot == null || !bot.isAlive() || !(bot.level() instanceof ServerLevel level)) {
            return new BindBedOutcome(null, "身体还没准备好");
        }
        String dim = level.dimension().location().toString();
        long nowMs = System.currentTimeMillis();
        var store = owner.memory();
        BlockPos headPos = findNearestBedHead(bot, speaker, 16);
        BlockPos homeAnchor = headPos != null ? headPos
                : ((speaker != null && speaker.level() == level)
                        ? speaker.blockPosition().immutable() : bot.blockPosition().immutable());
        if (store != null) {
            store.rememberPlace(new PlaceMemory("home", dim,
                    homeAnchor.getX(), homeAnchor.getY(), homeAnchor.getZ(), "home", nowMs));
        }
        BlockPos chestPos = ContainerService.findNearestContainerAround(level, homeAnchor, 12, 4);
        if (chestPos == null && speaker != null && speaker.level() == level) {
            chestPos = ContainerService.findNearestContainerAround(level, speaker.blockPosition(), 12, 4);
        }
        if (chestPos == null) {
            chestPos = ContainerService.findNearestContainerAround(level, bot.blockPosition(), 12, 4);
        }
        String chestNote = "";
        if (chestPos != null && store != null) {
            store.rememberPlace(new PlaceMemory("home_chest", dim,
                    chestPos.getX(), chestPos.getY(), chestPos.getZ(), "chest", nowMs));
            chestNote = "，并记下家旁边的箱子(" + chestPos.toShortString() + ")";
        }
        if (headPos == null) {
            String msg = "附近没有找到床，已把当前位置(" + homeAnchor.toShortString() + ")记作家的位置" + chestNote;
            AMCP.LOG.info("[AMCP] bindHome[{}]: {}", owner.name(), msg);
            return new BindBedOutcome(null, msg);
        }
        bot.setRespawnPosition(level.dimension(), headPos, bot.getYRot(), false, true);
        BlockPos footPos = bedFootPos(level, headPos);
        BlockPos reachablePart = reachableBedPart(bot, headPos, footPos);
        if (reachablePart != null) {
            clickBedBlock(bot, level, reachablePart, speaker);
            bot.setRespawnPosition(level.dimension(), headPos, bot.getYRot(), false, true);
            String msg = "已绑定床(" + headPos.toShortString() + ")为重生点并记作家的位置" + chestNote;
            AMCP.LOG.info("[AMCP] bindHome[{}]: {}", owner.name(), msg);
            return new BindBedOutcome(null, msg);
        }
        Map<String, Object> args = new HashMap<>();
        args.put("op", "bind_bed");
        args.put("x", headPos.getX());
        args.put("y", headPos.getY());
        args.put("z", headPos.getZ());
        if (speaker != null) args.put("speaker", speaker.getName().getString());
        Intent intent = Intent.command(Intent.Kind.INTERACT, "java.bind_bed", 65, args,
                "beside bed " + headPos.toShortString(), owner.tick() + 260);
        IntentResult submitted = submitter.apply(intent);
        AMCP.LOG.info("[AMCP] bindHome[{}]: queued bind_bed walk head={} accepted={}",
                owner.name(), headPos.toShortString(), submitted.isAccepted());
        return new BindBedOutcome(submitted.isAccepted() ? submitted.intentId() : null, chestNote);
    }
}
