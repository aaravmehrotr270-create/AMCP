package io.github.amcp.camera;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Allows offscreen Tier-1 capture to keep LevelRenderer's entity/particle
 * framebuffer re-binds inside the offscreen RenderTarget instead of jumping
 * back to the player's main framebuffer mid-renderLevel.
 */
@Mixin(Minecraft.class)
public interface MinecraftAccessorMixin {
    @Mutable
    @Accessor("mainRenderTarget")
    void amcp$setMainRenderTarget(RenderTarget target);
}
