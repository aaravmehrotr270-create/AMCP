package io.github.amcp.mixin;

import io.github.amcp.BodyAdapter;
import net.minecraft.network.chat.Component;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The fake body is a real ServerPlayer, so vanilla broadcasts "joined/left the
 * game" on every respawn. Keep the death line and drop only the presence noise,
 * so the body dies like a player and respawns silently.
 */
@Mixin(PlayerList.class)
abstract class PlayerListMessageMixin {
    @Inject(method = "broadcastSystemMessage(Lnet/minecraft/network/chat/Component;Z)V",
            at = @At("HEAD"), cancellable = true)
    private void amcp$hideBodyPresence(Component message, boolean bypassHiddenChat, CallbackInfo ci) {
        if (BodyAdapter.isBodyPresenceMessage(message)) {
            ci.cancel();
        }
    }
}
