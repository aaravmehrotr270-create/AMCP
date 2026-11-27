package io.github.amcp;

import dev.anvilcraft.rg.sd.SiliconeDollsServerRules;
import dev.anvilcraft.rg.sd.entity.FakePlayer;
import dev.anvilcraft.rg.sd.entity.PlayerActionPack;
import dev.anvilcraft.rg.sd.util.IServerPlayerInjector;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.function.Consumer;

import dev.anvilcraft.rg.sd.entity.FakePlayer;

/**
 * AMCP 与具体假玩家实现之间的唯一边界。
 *
 * 主体执行器只依赖 ServerPlayer；SiliconeDolls 的 FakePlayer 和 ActionPack
 * 只在这里出现。以后保留 Carpet 后备实现时，只需增加另一个 adapter。
 */
public final class BodyAdapter {
    private BodyAdapter() {
    }

    public static void configure() {
        // AMCP 使用离线 ASCII 名称，不依赖 Mojang 账号查询。
        SiliconeDollsServerRules.allowSpawningOfflinePlayers = true;
        SiliconeDollsServerRules.allowListingFakePlayers = true;
    }

    public static boolean isAmcpBody(ServerPlayer player) {
        return player instanceof FakePlayer;
    }

    /**
     * True for the body's own "joined/left the game" system line. Death lines
     * ("was slain by ...") are deliberately not matched, so the body dies like
     * a player and only the reconnect noise disappears.
     */
    public static boolean isBodyPresenceMessage(net.minecraft.network.chat.Component message) {
        if (message == null) return false;
        if (!(message.getContents()
                instanceof net.minecraft.network.chat.contents.TranslatableContents contents)) {
            return false;
        }
        String key = contents.getKey();
        if (!"multiplayer.player.joined".equals(key)
                && !"multiplayer.player.joined.renamed".equals(key)
                && !"multiplayer.player.left".equals(key)) {
            return false;
        }
        Object[] args = contents.getArgs();
        if (args.length == 0) return false;
        Object first = args[0];
        String name = first instanceof net.minecraft.network.chat.Component component
                ? component.getString() : String.valueOf(first);
        return isBodyName(name);
    }

    public static boolean isBodyName(String name) {
        if (name == null || name.isBlank()) return false;
        if (ServerHooks.BOT_NAME.equalsIgnoreCase(name)) return true;
        for (CharacterRuntime runtime : AMCP.REGISTRY.all()) {
            ServerPlayer bound = runtime.bot();
            if (bound != null && bound.getName().getString().equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    public static PlayerActionPack actionPack(ServerPlayer player) {
        if (!(player instanceof IServerPlayerInjector injected)) {
            throw new IllegalStateException("ServerPlayer 没有 SiliconeDolls ActionPack");
        }
        return injected.getActionPack();
    }

    /**
     * SiliconeDolls 的 profile 查询是异步的；callback 在服务端线程执行。
     */
    public static boolean spawn(MinecraftServer server, String name, ServerLevel level,
                                Vec3 position, Consumer<FakePlayer> callback) {
        configure();
        return FakePlayer.createFake(
                server,
                name,
                position,
                Vec2.ZERO,
                level,
                GameType.SURVIVAL,
                false,
                callback
        );
    }

    /** Remove an AMCP body from the player list (a fake player has no client to disconnect). */
    public static void despawn(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return;
        server.getPlayerList().remove(player);
    }
}
