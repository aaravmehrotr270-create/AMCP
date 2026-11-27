package io.github.amcp;

import io.github.amcp.net.SkinSyncPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/** Pushes each character's skin PNG to the clients that need to render it. */
public final class SkinSync {
    private SkinSync() {
    }

    /** Send every active character's skin to one player (on join). */
    public static void pushAll(ServerPlayer player) {
        if (player == null) return;
        for (CharacterRuntime runtime : AMCP.REGISTRY.all()) {
            push(player, runtime.name());
        }
    }

    /** Send one character's skin to everyone online (spawn or skin change). */
    public static void broadcast(String character) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null || character == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            push(player, character);
        }
    }

    private static void push(ServerPlayer player, String character) {
        if (!player.connection.hasChannel(SkinSyncPayload.TYPE)) return;
        byte[] png = SkinPool.bytesFor(character);
        if (png == null || png.length == 0) return;
        PacketDistributor.sendToPlayer(player, new SkinSyncPayload(character, png));
    }
}
