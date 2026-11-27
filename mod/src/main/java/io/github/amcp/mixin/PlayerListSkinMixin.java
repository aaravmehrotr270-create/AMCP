package io.github.amcp.mixin;

import dev.anvilcraft.rg.sd.entity.FakePlayer;
import io.github.amcp.SkinPool;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Inject the signed skin before the first player-info packet is built. */
@Mixin(PlayerList.class)
abstract class PlayerListSkinMixin {
    @Inject(method = "placeNewPlayer", at = @At("HEAD"))
    private void amcp$applySkin(Connection connection, ServerPlayer player,
                                CommonListenerCookie cookie, CallbackInfo ci) {
        if (player instanceof FakePlayer) {
            String name = player.getGameProfile().getName();
            String stored = io.github.amcp.CharacterStore.skin(name);
            io.github.amcp.AMCP.LOG.info("[AMCP] skin request: player={} stored={} poolSize={}",
                    name, stored, SkinPool.size());
            SkinPool.apply(player.getGameProfile(), stored);
        }
    }
}
