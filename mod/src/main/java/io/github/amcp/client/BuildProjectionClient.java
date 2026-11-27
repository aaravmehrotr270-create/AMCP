package io.github.amcp.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.amcp.net.BuildProjectionPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Viewer 1 of the projection (vx1 §9.5b): draws the cells that are still
 * remaining as translucent outlines, brighter on the current layer, and marks
 * the origin and the next target. Correctly placed cells are not drawn.
 */
public final class BuildProjectionClient {
    private static final int MAX_STATES = 4;
    private static final double MAX_DISTANCE_SQ = 48.0 * 48.0;
    private static final Map<String, State> STATES = new LinkedHashMap<>(MAX_STATES);

    private record State(
            String planId,
            int originX, int originY, int originZ,
            int width, int height, int length,
            int[] paletteColors,
            int[] geometry,
            long[] remaining,
            int currentLayer,
            int nextIndex
    ) {
    }

    private BuildProjectionClient() {
    }

    public static void accept(BuildProjectionPayload payload) {
        synchronized (STATES) {
            if (!payload.active()) {
                STATES.remove(payload.planId());
                return;
            }
            State previous = STATES.get(payload.planId());
            if (!payload.full() && previous == null) {
                // A diff without its base is useless; the next full send repairs it.
                return;
            }
            long[] bits;
            if (payload.full()) {
                bits = BuildProjectionPayload.decompressLongs(payload.bits());
            } else {
                bits = previous.remaining.clone();
                long[] diff = BuildProjectionPayload.decompressLongs(payload.bits());
                for (int i = 0; i < bits.length; i++) {
                    bits[i] ^= i < diff.length ? diff[i] : 0L;
                }
            }
            int[] geometry = payload.full()
                    ? BuildProjectionPayload.decompressInts(payload.geometry())
                    : previous.geometry;
            State state = new State(payload.planId(), payload.originX(), payload.originY(),
                    payload.originZ(), payload.width(), payload.height(), payload.length(),
                    payload.paletteColors(), geometry, bits,
                    payload.currentLayer(), payload.nextIndex());
            STATES.remove(payload.planId());
            STATES.put(payload.planId(), state);
            Iterator<String> eldest = STATES.keySet().iterator();
            while (STATES.size() > MAX_STATES && eldest.hasNext()) {
                eldest.next();
                eldest.remove();
            }
        }
    }

    /** Registered on the NeoForge bus from the client branch of the mod entry. */
    public static void onRenderStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        if (STATES.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Vec3 camera = event.getCamera().getPosition();
        // The camera rotation already lives in RenderSystem's model-view matrix
        // for the whole world pass; applying the event matrix here would rotate
        // the ghost a second time and make it swim with the view.
        PoseStack pose = new PoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        int budget = Math.max(1, Integer.getInteger("amcp.projection.maxCells", 20000));
        synchronized (STATES) {
            for (State state : STATES.values()) {
                budget = draw(state, pose, lines, camera, budget);
                if (budget <= 0) break;
            }
        }
        buffers.endBatch(RenderType.lines());
    }

    private static int draw(State state, PoseStack pose, VertexConsumer lines,
                            Vec3 camera, int budget) {
        int layerSize = state.width * state.length;
        int volume = layerSize * state.height;
        int limit = Math.min(volume, state.remaining.length * 64);
        for (int i = 0; i < limit && budget > 0; i++) {
            if ((state.remaining[i >>> 6] & (1L << (i & 63))) == 0) continue;
            int x = state.originX + (i % state.width);
            int y = state.originY + (i / layerSize);
            int z = state.originZ + ((i / state.width) % state.length);
            double dx = x + 0.5 - camera.x;
            double dy = y + 0.5 - camera.y;
            double dz = z + 0.5 - camera.z;
            if (dx * dx + dy * dy + dz * dz > MAX_DISTANCE_SQ) continue;
            int palette = state.geometry[i];
            int color = palette >= 0 && palette < state.paletteColors.length
                    ? state.paletteColors[palette] : 0xFF888888;
            float red = ((color >> 16) & 0xFF) / 255.0f;
            float green = ((color >> 8) & 0xFF) / 255.0f;
            float blue = (color & 0xFF) / 255.0f;
            float alpha = y - state.originY == state.currentLayer ? 0.85f : 0.28f;
            AABB box = new AABB(x - camera.x + 0.002, y - camera.y + 0.002,
                    z - camera.z + 0.002,
                    x + 1 - camera.x - 0.002, y + 1 - camera.y - 0.002,
                    z + 1 - camera.z - 0.002);
            LevelRenderer.renderLineBox(pose, lines, box, red, green, blue, alpha);
            budget--;
        }
        if (state.nextIndex >= 0 && state.nextIndex < volume) {
            int x = state.originX + (state.nextIndex % state.width);
            int y = state.originY + (state.nextIndex / layerSize);
            int z = state.originZ + ((state.nextIndex / state.width) % state.length);
            AABB target = new AABB(x - camera.x - 0.02, y - camera.y - 0.02,
                    z - camera.z - 0.02,
                    x + 1 - camera.x + 0.02, y + 1 - camera.y + 0.02,
                    z + 1 - camera.z + 0.02);
            LevelRenderer.renderLineBox(pose, lines, target, 1.0f, 1.0f, 1.0f, 0.9f);
        }
        AABB origin = new AABB(state.originX - camera.x, state.originY - camera.y,
                state.originZ - camera.z,
                state.originX + 0.35 - camera.x, state.originY + 2.0 - camera.y,
                state.originZ + 0.35 - camera.z);
        LevelRenderer.renderLineBox(pose, lines, origin, 1.0f, 0.85f, 0.2f, 0.9f);
        return budget;
    }

    /** Drop every ghost, e.g. on disconnect. */
    public static void clear() {
        synchronized (STATES) {
            STATES.clear();
        }
    }
}
