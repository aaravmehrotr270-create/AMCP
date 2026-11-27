package io.github.amcp.camera;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Allows offscreen Tier-1 capture to restore vanilla LevelRenderer culling state
 * so player-frame chunk visibility does not flicker after a bot screenshot.
 */
@Mixin(LevelRenderer.class)
public interface LevelRendererAccessorMixin {
    @Accessor("visibleSections")
    ObjectArrayList<SectionRenderDispatcher.RenderSection> amcp$getVisibleSections();

    @Accessor("cullingFrustum")
    Frustum amcp$getCullingFrustum();

    @Mutable
    @Accessor("cullingFrustum")
    void amcp$setCullingFrustum(Frustum frustum);
}
