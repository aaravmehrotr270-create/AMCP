package io.github.amcp;

import com.player2.playerengine.automaton.api.entity.IInteractionManagerProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInteractionManager;

import java.util.Map;
import java.util.WeakHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

/**
 * 让 Baritone 的"打方块"动作落到真玩家的 ServerPlayerGameMode 上。
 *
 * 为什么需要：物品栏接上以后 Baritone 终于肯挖了，但走到方块前会崩在
 * EntityInteractionController.clickBlock →
 * getInteractionManager() 返回 null（和物品栏同一个病因：ServerPlayer 没有实现
 * IInteractionManagerProvider）。这一步接上，破坏才有真实进度、瞄准、掉落。
 *
 * 实现思路：不自己算破坏进度，全部转发给 ServerPlayerGameMode ——
 * 那是原版服务端处理玩家挖掘的类，别人的客户端看到的就是正常挖掘。
 *
 * 许可：PlayerEngine (LGPL-3.0) 的衍生修改，同样按 LGPL-3.0 使用和分发。
 */
public final class ServerPlayerInteractionManager extends LivingEntityInteractionManager
        implements IInteractionManagerProvider {

    private static final Map<ServerPlayer, ServerPlayerInteractionManager> CACHE = new WeakHashMap<>();

    private final ServerPlayer player;

    private ServerPlayerInteractionManager(ServerPlayer player) {
        super(player);
        this.player = player;
    }

    public static ServerPlayerInteractionManager of(ServerPlayer player) {
        synchronized (CACHE) {
            return CACHE.computeIfAbsent(player, ServerPlayerInteractionManager::new);
        }
    }

    @Override
    public LivingEntityInteractionManager getInteractionManager() {
        return this;
    }

    private final MiningTracker mining = new MiningTracker();

    /**
     * Baritone 的挖/停挖都走这里。
     *
     * <p>不直接 destroyBlock：交给 MiningTracker 按原版公式逐 tick 攒进度，
     * 顺带广播裂纹/挥手/敲击音。攒满由 it 自己调 destroyBlock。
     * 假玩家没有"客户端每 tick 发破坏包"这回事，所以只能这么补。
     */
    @Override
    public void processBlockBreakingAction(BlockPos pos,
                                           ServerboundPlayerActionPacket.Action action,
                                           Direction direction,
                                           int worldHeight,
                                           int sequence) {
        boolean wasAir = this.player.level().getBlockState(pos).isAir();
        this.player.gameMode.handleBlockBreakAction(pos, action, direction, worldHeight, sequence);
        switch (action) {
            case START_DESTROY_BLOCK -> {
                if (!wasAir
                        && this.player.level().getBlockState(pos).isAir()
                        && this.player.level() instanceof net.minecraft.server.level.ServerLevel srv) {
                    collectDropsAt(srv, pos, this.player);
                } else {
                    this.mining.start(this.player, pos);
                    com.player2.playerengine.eventbus.EventBus.publish(
                            new com.player2.playerengine.eventbus.events.BlockBreakingEvent(pos));
                }
            }
            case ABORT_DESTROY_BLOCK, STOP_DESTROY_BLOCK -> this.mining.abort(this.player);
            default -> {
            }
        }
    }

    /** 每服务端 tick 由 CharacterRuntime 调。 */
    public void tickMining() {
        this.mining.tick(this.player);
    }

    public String miningState() {
        return this.mining.describe();
    }

    public boolean isMining() {
        return this.mining.isMining();
    }

    public BlockPos currentMiningPos() {
        return this.mining.currentPos();
    }

    @Override
    public boolean tryBreakBlock(BlockPos pos) {
        boolean broken = this.player.gameMode.destroyBlock(pos);
        if (broken) collectDropsAt((net.minecraft.server.level.ServerLevel) this.player.level(), pos, this.player);
        return broken;
    }

    /**
     * A break made by the body must return its drop to the body. Vanilla relies
     * on the client walking over the item; the fake player has no such step, so
     * every break path in the mod funnels its drop back here.
     *
     * @return number of alive item drop entities left uncollected near {@code pos}
     */
    public static int collectDropsAt(net.minecraft.server.level.ServerLevel level,
                                     BlockPos pos, ServerPlayer bot) {
        if (level == null || pos == null || bot == null) return 0;
        var box = new net.minecraft.world.phys.AABB(pos).inflate(1.25);
        int leftoverDrops = 0;
        for (var drop : level.getEntitiesOfClass(
                net.minecraft.world.entity.item.ItemEntity.class, box,
                e -> e.isAlive() && !e.getItem().isEmpty())) {
            if (!InventoryPolicy.shouldCollectDrop(bot, drop)) {
                if (drop.getAge() <= 20) {
                    leftoverDrops++;
                }
                continue;
            }
            drop.setNoPickUpDelay();
            drop.playerTouch(bot);
            if (drop.isAlive() && !drop.getItem().isEmpty()) {
                leftoverDrops++;
            }
        }
        ServerPlayerInventory.of(bot);
        return leftoverDrops;
    }

    @Override
    public GameType getGameMode() {
        return this.player.gameMode.getGameModeForPlayer();
    }

    @Override
    public boolean isCreative() {
        return this.player.isCreative();
    }

    @Override
    public boolean isSurvivalLike() {
        return this.player.gameMode.getGameModeForPlayer().isSurvival();
    }

    @Override
    public net.minecraft.world.InteractionResult interactBlock(net.minecraft.world.entity.LivingEntity player,
                                                               net.minecraft.world.level.Level world,
                                                               net.minecraft.world.item.ItemStack stack,
                                                               net.minecraft.world.InteractionHand hand,
                                                               net.minecraft.world.phys.BlockHitResult hitResult) {
        if (this.player != null && this.player.gameMode != null && world instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            ServerPlayerInventory.of(this.player).syncSelection();
            net.minecraft.world.item.ItemStack held = this.player.getItemInHand(hand);
            if (held.isEmpty()) return net.minecraft.world.InteractionResult.PASS;
            net.minecraft.world.InteractionResult result = this.player.gameMode.useItemOn(this.player, serverLevel, held, hand, hitResult);
            if (result.consumesAction()) {
                this.player.swing(hand, true);
            }
            return result;
        }
        return super.interactBlock(player, world, stack, hand, hitResult);
    }

    @Override
    public net.minecraft.world.InteractionResult interactItem(net.minecraft.world.entity.LivingEntity player,
                                                             net.minecraft.world.level.Level world,
                                                             net.minecraft.world.item.ItemStack stack,
                                                             net.minecraft.world.InteractionHand hand) {
        if (this.player != null && this.player.gameMode != null && world instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            ServerPlayerInventory.of(this.player).syncSelection();
            net.minecraft.world.item.ItemStack held = this.player.getItemInHand(hand);
            if (held.isEmpty()) return net.minecraft.world.InteractionResult.PASS;
            net.minecraft.world.InteractionResult result = this.player.gameMode.useItem(this.player, serverLevel, held, hand);
            if (result.consumesAction()) {
                this.player.swing(hand, true);
            }
            return result;
        }
        return super.interactItem(player, world, stack, hand);
    }

    /** 原版自己每 tick 会推进挖掘，不需要额外动作。 */
    @Override
    public void update() {
        // no-op
    }
}