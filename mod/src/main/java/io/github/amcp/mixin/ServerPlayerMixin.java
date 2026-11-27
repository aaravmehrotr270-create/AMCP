package io.github.amcp.mixin;

import com.player2.playerengine.automaton.api.entity.IInteractionManagerProvider;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInteractionManager;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import io.github.amcp.ServerPlayerInteractionManager;
import io.github.amcp.ServerPlayerInventory;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 让真玩家（含 Carpet 假玩家）真正实现 PlayerEngine 的 IInventoryProvider。
 *
 * 为什么必须用 mixin 而不是"在源码里打补丁 + 单类替换 jar"：
 * PlayerEngine 里有 7 处 `entity instanceof IInventoryProvider` 的硬判断，补一处
 * 另一处照样返回 null；而跨 mod 模块做接口强转会直接
 * ClassCastException（carpet module → playerengine module，实测过）。
 * mixin 在运行时把接口加到同一个 Class 对象上，没有跨模块类型问题。
 *
 * 目标选 ServerPlayer 而不是 EntityPlayerMPFake：前者是 MC 自己的类，
 * Carpet 的假玩家和真客户端玩家都继承它，一次覆盖两种。
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin implements IInventoryProvider, IInteractionManagerProvider {

    @Override
    public LivingEntityInventory getLivingInventory() {
        return ServerPlayerInventory.of((ServerPlayer) (Object) this);
    }

    @Override
    public LivingEntityInteractionManager getInteractionManager() {
        return ServerPlayerInteractionManager.of((ServerPlayer) (Object) this);
    }
}