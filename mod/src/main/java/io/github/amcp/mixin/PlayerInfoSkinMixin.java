package io.github.amcp.mixin;

import io.github.amcp.client.SkinOverrides;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** AMCP characters use the skin PNG pushed by the server, not the profile property. */
@Mixin(PlayerInfo.class)
abstract class PlayerInfoSkinMixin {
    @Inject(method = "getSkin", at = @At("HEAD"), cancellable = true)
    private void amcp$overrideSkin(CallbackInfoReturnable<PlayerSkin> cir) {
        PlayerInfo info = (PlayerInfo) (Object) this;
        PlayerSkin skin = SkinOverrides.get(info.getProfile().getName());
        if (skin != null) {
            cir.setReturnValue(skin);
        }
    }
}
