package io.github.amcp.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import io.github.amcp.camera.CameraAccessorMixin;
import io.github.amcp.camera.LevelRendererAccessorMixin;
import io.github.amcp.camera.MinecraftAccessorMixin;
import io.github.amcp.net.AmcpNetwork;
import io.github.amcp.net.VisionRequestPayload;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tier 1 client capture (vx1 §8.4): render the bot's eye view into an offscreen
 * target, read it back as PNG, and leave the player's framebuffer and culling
 * state untouched so nothing flickers.
 */
public final class VisionCaptureClient {
    public record Result(boolean ok, String detail, byte[] png) {
    }

    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static TextureTarget target;

    private VisionCaptureClient() {
    }

    public static boolean allowed() {
        return Boolean.parseBoolean(System.getProperty("amcp.vision.allowClientCapture", "true"));
    }

    /** Called from the client render-thread, after the world and GUI passes. */
    public static Result capture(VisionRequestPayload request) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return fail("no_level");
        if (!allowed()) return fail("consent_disabled");
        String dimension = mc.level.dimension().location().toString();
        if (!dimension.equals(request.dimension())) return fail("wrong_dimension");
        if (System.currentTimeMillis() - request.sentMillis() > 2000L) return fail("stale");
        int chunkX = Math.floorDiv((int) Math.floor(request.x()), 16);
        int chunkZ = Math.floorDiv((int) Math.floor(request.z()), 16);
        if (!mc.level.getChunkSource().hasChunk(chunkX, chunkZ)) return fail("chunk_not_loaded");
        if (!BUSY.compareAndSet(false, true)) return fail("busy");

        Matrix4f savedProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting savedSorting = RenderSystem.getVertexSorting();
        RenderTarget savedMain = mc.getMainRenderTarget();
        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        FogShape savedFogShape = RenderSystem.getShaderFogShape();
        HitResult savedHitResult = mc.hitResult;
        Entity savedCrosshairPick = mc.crosshairPickEntity;
        LevelRendererAccessorMixin levelAccess = (LevelRendererAccessorMixin) mc.levelRenderer;
        List<SectionRenderDispatcher.RenderSection> savedSections = new ArrayList<>(
                levelAccess.amcp$getVisibleSections());
        Frustum savedFrustum = levelAccess.amcp$getCullingFrustum();

        try {
            int width = clamp(request.width(), 160, 1280);
            int height = clamp(request.height(), 90, 720);
            if (target == null) {
                target = new TextureTarget(width, height, true, true);
            } else if (target.width != width || target.height != height) {
                target.resize(width, height, false);
            }
            target.setClearColor(0.0f, 0.0f, 0.0f, 1.0f);
            target.clear(true);

            Vec3 eye = new Vec3(request.x(), request.y(), request.z());
            Entity cameraEntity = findCharacterEntity(mc, request.character());
            boolean fallbackDetached = cameraEntity == null;
            if (cameraEntity != null && cameraEntity != mc.player) {
                // Keep the bot's own model from rendering over its eye near plane.
                AmcpNetwork.setHiddenCaptureEntityId(cameraEntity.getId());
            }
            if (cameraEntity == null) cameraEntity = mc.player;

            Camera camera = new Camera();
            camera.setup(mc.level, cameraEntity, fallbackDetached, false,
                    mc.getTimer().getGameTimeDeltaPartialTick(true));
            ((CameraAccessorMixin) (Object) camera).amcp$setPosition(eye);
            ((CameraAccessorMixin) (Object) camera).amcp$setRotation(
                    request.yaw(), request.pitch());

            Matrix4f projection = new Matrix4f().perspective(
                    (float) Math.toRadians(clampF(request.fov(), 20f, 110f)),
                    width / (float) height, 0.05f, 1000f);
            Quaternionf camRotation = new Quaternionf(camera.rotation());
            Quaternionf viewRotation = camRotation.conjugate(new Quaternionf());

            boolean renderedWithVeil = tryRenderWithVeil(
                    mc, target, cameraEntity, projection, eye, camRotation, viewRotation);
            if (!renderedWithVeil) {
                renderVanilla(mc, target, camera, eye, viewRotation, projection, savedMain);
            }

            try (NativeImage image = Screenshot.takeScreenshot(target)) {
                byte[] png = image.asByteArray();
                if (png == null || png.length == 0) return fail("empty_image");
                io.github.amcp.AMCP.LOG.info("[AMCP] vision capture ok {}x{} {} bytes (veil={})",
                        width, height, png.length, renderedWithVeil);
                return new Result(true, "ok", png);
            }
        } catch (Throwable error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] vision capture failed: {}", error.toString());
            return fail(error.getClass().getSimpleName() + ":" + error.getMessage());
        } finally {
            AmcpNetwork.setHiddenCaptureEntityId(Integer.MIN_VALUE);
            ((MinecraftAccessorMixin) (Object) mc).amcp$setMainRenderTarget(savedMain);
            RenderSystem.setProjectionMatrix(savedProjection, savedSorting);
            RenderSystem.setShaderFogStart(savedFogStart);
            RenderSystem.setShaderFogEnd(savedFogEnd);
            RenderSystem.setShaderFogShape(savedFogShape);
            mc.hitResult = savedHitResult;
            mc.crosshairPickEntity = savedCrosshairPick;
            Camera mainCamera = mc.gameRenderer.getMainCamera();
            mc.getBlockEntityRenderDispatcher().prepare(mc.level, mainCamera, savedHitResult);
            mc.getEntityRenderDispatcher().prepare(mc.level, mainCamera, savedCrosshairPick);
            levelAccess.amcp$getVisibleSections().clear();
            levelAccess.amcp$getVisibleSections().addAll(savedSections);
            if (savedFrustum != null) {
                levelAccess.amcp$setCullingFrustum(savedFrustum);
            }
            if (target != null) target.unbindWrite();
            savedMain.bindWrite(true);
            BUSY.set(false);
        }
    }

    private static boolean tryRenderWithVeil(
            Minecraft mc, TextureTarget offscreen, Entity cameraEntity,
            Matrix4f projection, Vec3 eye, Quaternionf camRotation, Quaternionf viewRotation) {
        if (!VeilBridge.AVAILABLE) return false;
        try {
            Object advancedFbo = VeilBridge.WRAP_FBO.invoke(offscreen);
            // Veil computes frustumMatrix = modelView * orientation and uses orientation as
            // camera.rotation(), so (viewRotation^2) * camRotation = viewRotation gives both.
            Quaternionf doubledView = viewRotation.mul(viewRotation, new Quaternionf());
            Matrix4f modelView = new Matrix4f().rotation(doubledView);
            float renderDistanceChunks = (float) mc.options.getEffectiveRenderDistance();
            VeilBridge.RENDER_PERSPECTIVE.invoke(
                    advancedFbo,
                    cameraEntity,
                    (Matrix4fc) modelView,
                    (Matrix4fc) projection,
                    (Vector3dc) new Vector3d(eye.x, eye.y, eye.z),
                    (Quaternionfc) camRotation,
                    renderDistanceChunks,
                    mc.getTimer(),
                    false);
            return true;
        } catch (Throwable error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] Veil perspective capture fallback: {}", error.toString());
            return false;
        }
    }

    private static void renderVanilla(
            Minecraft mc, TextureTarget offscreen, Camera camera, Vec3 eye,
            Quaternionf viewRotation, Matrix4f projection, RenderTarget savedMain) {
        mc.renderBuffers().bufferSource().endBatch();
        ((MinecraftAccessorMixin) (Object) mc).amcp$setMainRenderTarget(offscreen);
        offscreen.bindWrite(true);
        Matrix4f frustum = new Matrix4f().rotation(viewRotation);
        LevelRenderer levelRenderer = mc.levelRenderer;
        GameRenderer gameRenderer = mc.gameRenderer;
        Matrix4fStack modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        modelView.identity();
        RenderSystem.applyModelViewMatrix();
        try {
            // Reset the shared projection matrix away from the 2D HUD ortho pass so
            // entity RenderBuffers project into 3D instead of clipping outside ortho Z.
            gameRenderer.resetProjectionMatrix(projection);
            levelRenderer.prepareCullFrustum(eye, frustum, projection);
            levelRenderer.renderLevel(mc.getTimer(), false, camera, gameRenderer,
                    gameRenderer.lightTexture(), frustum, projection);
            mc.renderBuffers().bufferSource().endBatch();
        } finally {
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
            ((MinecraftAccessorMixin) (Object) mc).amcp$setMainRenderTarget(savedMain);
        }
    }

    private static Entity findCharacterEntity(Minecraft mc, String character) {
        if (mc.level == null || character == null || character.isBlank()) return null;
        for (var player : mc.level.players()) {
            if (player.getName().getString().equalsIgnoreCase(character)) {
                return player;
            }
        }
        return null;
    }

    private static Result fail(String detail) {
        return new Result(false, detail == null ? "error" : detail, new byte[0]);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clampF(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    /** Optional reflection bridge for Veil (bundled by Sable) when present on the client. */
    private static final class VeilBridge {
        private static final boolean AVAILABLE;
        private static final MethodHandle WRAP_FBO;
        private static final MethodHandle RENDER_PERSPECTIVE;

        static {
            boolean ok = false;
            MethodHandle wrap = null;
            MethodHandle render = null;
            try {
                Class<?> bridge = Class.forName("foundry.veil.api.client.render.VeilRenderBridge");
                Class<?> perspective = Class.forName("foundry.veil.api.client.render.VeilLevelPerspectiveRenderer");
                Class<?> advFbo = Class.forName("foundry.veil.api.client.render.framebuffer.AdvancedFbo");
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                wrap = lookup.findStatic(bridge, "wrap",
                        MethodType.methodType(advFbo, RenderTarget.class));
                render = lookup.findStatic(perspective, "render",
                        MethodType.methodType(advFbo, advFbo, Entity.class,
                                Matrix4fc.class, Matrix4fc.class, Vector3dc.class,
                                Quaternionfc.class, float.class, DeltaTracker.class, boolean.class));
                ok = true;
            } catch (Throwable error) {
                io.github.amcp.AMCP.LOG.info("[AMCP] Veil perspective bridge inactive: {}",
                        error.toString());
            }
            AVAILABLE = ok;
            WRAP_FBO = wrap;
            RENDER_PERSPECTIVE = render;
        }
    }
}
