package io.github.amcp.camera;

import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accessor mixin in its own package. Mixin refuses to load any non-mixin class
 * from a mixin package, so this cannot live beside ClientBridge.
 */
@Mixin(Camera.class)
public interface CameraAccessorMixin {
    @Invoker("setPosition")
    void amcp$setPosition(Vec3 position);

    @Invoker("setRotation")
    void amcp$setRotation(float yaw, float pitch);
}
