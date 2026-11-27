package io.github.amcp;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 假玩家的挖掘进度机。
 *
 * <p>为什么需要它：原版挖掘是"客户端发 START → 客户端每 tick 自己攒进度 → 客户端发 STOP
 * → 服务端结算"。假玩家没有那个客户端，Baritone 只发一次 START，后面的都没有，
 * 所以要么方块瞬间消失（直接 destroyBlock），要么永远挖不掉（等 STOP 等到天荒地老）。
 *
 * <p>这个类把那一段"客户端该做的事"补在服务端：按原版公式
 * {@code getDestroyProgress} 逐 tick 累加，同时广播裂纹、挥手、敲击音，
 * 攒满才真正 destroyBlock。玩家看到的耗时、裂纹、动作就和真人一样了。
 *
 * <p>三个必须处理的边界（都会在这里清掉裂纹，不留残影）：
 * 目标是同一个就继续攒；方块中途没了（被别人挖/爆炸/变成空气）就放弃；
 * 人走远了够不着也放弃。
 */
public final class MiningTracker {

    /** 离目标超过这个距离就当作够不着（6 格，比原版 4.5 稍宽松）。 */
    private static final double REACH_SQR = 36.0;
    /** 每几 tick 挥一次手 + 播一次敲击音。 */
    private static final int SWING_INTERVAL = 4;

    private BlockPos pos;
    private float progress;
    private int ticks;
    private int lastSwing;
    private int lastStage = -1;

    /** Baritone 发了"开始挖"。同一个方块重复发不会重置进度。 */
    public void start(ServerPlayer player, BlockPos target) {
        if (this.pos != null && this.pos.equals(target)) {
            return;
        }
        this.clear(player);
        if (player != null && player.level() instanceof ServerLevel level) {
            ServerPlayerInventory.of(player).syncSelection();
            BlockState state = level.getBlockState(target);
            if (!state.isAir() && (player.isCreative() || state.getDestroyProgress(player, level, target) >= 1.0f)) {
                level.destroyBlockProgress(player.getId(), target, -1);
                player.gameMode.destroyBlock(target);
                ServerPlayerInteractionManager.collectDropsAt(level, target, player);
                return;
            }
        }
        this.pos = target.immutable();
        this.progress = 0f;
        this.ticks = 0;
        this.lastSwing = 0;
        this.lastStage = -1;
    }

    /** Baritone 发了"停"或"中断"。 */
    public void abort(ServerPlayer player) {
        this.clear(player);
    }

    /** 抹掉裂纹并重置状态。 */
    public void clear(ServerPlayer player) {
        if (this.pos != null && player != null) {
            try {
                ((ServerLevel) player.level()).destroyBlockProgress(player.getId(), this.pos, -1);
            } catch (Throwable error) {
                AMCP.LOG.warn("[AMCP] clear mining progress failed: {}", error.toString());
            }
            com.player2.playerengine.eventbus.EventBus.publish(
                    new com.player2.playerengine.eventbus.events.BlockBreakingCancelEvent());
        }
        this.pos = null;
        this.progress = 0f;
        this.ticks = 0;
        this.lastStage = -1;
    }

    /**
     * 每服务端 tick 调一次。攒进度、发动画，攒满才真破坏。
     */
    public void tick(ServerPlayer player) {
        BlockPos target = this.pos;
        if (target == null) {
            return;
        }
        ServerLevel level = (ServerLevel) player.level();
        ServerPlayerInventory.of(player).syncSelection();

        // ① 方块中途没了：被别的玩家挖掉、被爆炸炸掉、被自己挖掉、或者变成水/火之类
        BlockState state = level.getBlockState(target);
        if (state.isAir()) {
            this.clear(player);
            return;
        }

        // ② 人走远了 / 被击退 / 掉下去，够不着了（按眼睛到方块中心测距，与玩家 4.5-5 格真实触及一致）
        if (player.getEyePosition().distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(target)) > REACH_SQR) {
            this.clear(player);
            return;
        }

        this.ticks++;
        this.progress += state.getDestroyProgress(player, level, target);

        int stage = (int) (this.progress * 10f);
        if (stage > 9) {
            stage = 9;
        }
        if (stage != this.lastStage) {
            this.lastStage = stage;
            level.destroyBlockProgress(player.getId(), target, stage);
        }

        if (this.ticks - this.lastSwing >= SWING_INTERVAL) {
            this.lastSwing = this.ticks;
            player.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, target, state.getSoundType().getHitSound(), SoundSource.BLOCKS,
                    0.25f, 0.5f + player.getRandom().nextFloat() * 0.2f);
        }

        if (this.progress >= 1.0f) {
            // 先抹裂纹再破坏，否则客户端会留下一条永远不消失的裂痕
            level.destroyBlockProgress(player.getId(), target, -1);
            player.gameMode.destroyBlock(target);
            ServerPlayerInteractionManager.collectDropsAt(level, target, player);
            com.player2.playerengine.eventbus.EventBus.publish(
                    new com.player2.playerengine.eventbus.events.BlockBreakingCancelEvent());
            this.pos = null;
            this.progress = 0f;
            this.ticks = 0;
            this.lastStage = -1;
        }
    }

    public boolean isMining() {
        return this.pos != null;
    }

    public BlockPos currentPos() {
        return this.pos;
    }

    /** 给 amcp_status / 调试用。 */
    public String describe() {
        if (this.pos == null) {
            return "idle";
        }
        return this.pos.getX() + "," + this.pos.getY() + "," + this.pos.getZ()
                + " " + Math.round(this.progress * 100) + "%";
    }
}