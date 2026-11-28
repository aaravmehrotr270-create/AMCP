package io.github.amcp.client;

import io.github.amcp.net.AmcpNetwork;
import io.github.amcp.net.ClientDispatch;
import io.github.amcp.net.ConfigResultPayload;
import io.github.amcp.net.ModelsListPayload;
import io.github.amcp.net.OpenConfigPayload;
import io.github.amcp.net.VisionFramePayload;
import io.github.amcp.net.VisionRequestPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.ArrayDeque;

/** Client-only bridge so the shared payload handlers never touch client classes. */
public final class ClientBridge implements ClientDispatch {
    private static final ClientBridge INSTANCE = new ClientBridge();
    private static final int MAX_PENDING = 4;
    private static final int MAX_FRAME_BYTES = 2 * 1024 * 1024;
    private static final ArrayDeque<VisionRequestPayload> PENDING = new ArrayDeque<>(MAX_PENDING);

    private ClientBridge() {
    }

    /** Called from the mod entry on the client only. */
    public static void install() {
        AmcpNetwork.setClientDispatch(INSTANCE);
    }

    @Override
    public void open(OpenConfigPayload payload) {
        Minecraft.getInstance().setScreen(new AmcpConfigScreen(payload));
    }

    @Override
    public void result(ConfigResultPayload payload) {
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.displayClientMessage(Component.literal("[AMCP] " + payload.message()), false);
        }
        if (Minecraft.getInstance().screen instanceof AmcpConfigScreen config) {
            config.setStatus(payload.message());
        }
    }

    @Override
    public void skin(io.github.amcp.net.SkinSyncPayload payload) {
        String detail = SkinOverrides.accept(payload.character(), payload.png());
        try {
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(
                    new io.github.amcp.net.SkinAckPayload(
                            payload.character(), detail == null, detail == null ? "ok" : detail));
        } catch (RuntimeException error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] could not ack skin {}: {}",
                    payload.character(), error.toString());
        }
    }

    @Override
    public void projection(io.github.amcp.net.BuildProjectionPayload payload) {
        BuildProjectionClient.accept(payload);
    }

    @Override
    public void models(ModelsListPayload payload) {
        if (Minecraft.getInstance().screen instanceof AmcpConfigScreen config) {
            config.onModelsList(payload);
        }
    }

    @Override
    public void vision(VisionRequestPayload payload) {
        synchronized (PENDING) {
            if (PENDING.size() >= MAX_PENDING) PENDING.removeFirst();
            PENDING.addLast(payload);
        }
    }

    /** One capture per rendered frame, after the main pass has finished. */
    public static void onRenderFramePost(
            net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
        VisionRequestPayload request;
        synchronized (PENDING) {
            request = PENDING.pollFirst();
        }
        if (request == null) return;
        VisionCaptureClient.Result result = VisionCaptureClient.capture(request);
        byte[] png = result.png() == null ? new byte[0] : result.png();
        String detail = result.detail();
        if (png.length > MAX_FRAME_BYTES) {
            png = new byte[0];
            detail = "too_large";
        }
        try {
            net.neoforged.neoforge.network.PacketDistributor.sendToServer(
                    new VisionFramePayload(request.requestId(), request.character(),
                            result.ok() && png.length > 0, detail, png));
        } catch (RuntimeException error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] could not send vision frame {}: {}",
                    request.requestId(), error.toString());
        }
    }
}
