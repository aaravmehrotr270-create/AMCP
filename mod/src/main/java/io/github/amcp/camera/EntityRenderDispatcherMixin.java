package io.github.amcp.camera;

import io.github.amcp.net.AmcpNetwork;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Skips rendering the character whose eye is hosting the offscreen Tier-1 camera
 * so detached perspective capture never looks out through the inside of its own head.
 */
@Mixin(EntityRenderDispatcher.class)
public final class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void amcp$skipCaptureEyeEntity(Entity entity, Frustum frustum,
            double camX, double camY, double camZ, CallbackInfoReturnable<Boolean> cir) {
        int hiddenId = AmcpNetwork.hiddenCaptureEntityId();
        if (hiddenId != Integer.MIN_VALUE && entity != null && entity.getId() == hiddenId) {
            cir.setReturnValue(false);
        }
    }
}
