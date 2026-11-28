package io.github.amcp.net;

import io.github.amcp.AmcpConfigService;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** Payload registration shared by both sides; client work goes through {@link ClientDispatch}. */
public final class AmcpNetwork {
    private static volatile ClientDispatch clientDispatch;
    private static volatile VisionFrameSink visionFrameSink;
    private static volatile int hiddenCaptureEntityId = Integer.MIN_VALUE;

    private AmcpNetwork() {
    }

    /** Called once from the client package; absent on a dedicated server. */
    public static void setClientDispatch(ClientDispatch dispatch) {
        clientDispatch = dispatch;
    }

    /** Temporarily hides the capture eye entity during offscreen Tier-1 renders. */
    public static void setHiddenCaptureEntityId(int entityId) {
        hiddenCaptureEntityId = entityId;
    }

    public static int hiddenCaptureEntityId() {
        return hiddenCaptureEntityId;
    }

    /** Called once from the server runtime; routes frames to their character. */
    public static void setVisionFrameSink(VisionFrameSink sink) {
        visionFrameSink = sink;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        // Optional: a vanilla-style client without AMCP can still join; only the
        // right-click config UI needs the channels.
        PayloadRegistrar registrar = event.registrar("5").optional();
        registrar.playToClient(OpenConfigPayload.TYPE, OpenConfigPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    ClientDispatch dispatch = clientDispatch;
                    if (dispatch != null) dispatch.open(payload);
                }));
        registrar.playToClient(ConfigResultPayload.TYPE, ConfigResultPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    ClientDispatch dispatch = clientDispatch;
                    if (dispatch != null) dispatch.result(payload);
                }));
        registrar.playToClient(SkinSyncPayload.TYPE, SkinSyncPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    ClientDispatch dispatch = clientDispatch;
                    if (dispatch != null) dispatch.skin(payload);
                }));
        registrar.playToServer(SaveConfigPayload.TYPE, SaveConfigPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> AmcpConfigService.apply(context.player(), payload)));
        registrar.playToServer(AddSkinPayload.TYPE, AddSkinPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
                        AmcpConfigService.addSkin(serverPlayer, payload);
                    }
                }));
        registrar.playToServer(SelectCharacterPayload.TYPE, SelectCharacterPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
                        AmcpConfigService.selectCharacter(serverPlayer, payload.character());
                    }
                }));
        registrar.playToServer(SkinAckPayload.TYPE, SkinAckPayload.STREAM_CODEC,
                (payload, context) -> io.github.amcp.AMCP.LOG.info(
                        "[AMCP] client skin ack: {} ok={} detail={}",
                        payload.character(), payload.ok(), payload.detail()));
        // Tier 1 vision (vx1 §8.4): request to the client, PNG or refusal back.
        registrar.playToClient(VisionRequestPayload.TYPE, VisionRequestPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    ClientDispatch dispatch = clientDispatch;
                    if (dispatch != null) dispatch.vision(payload);
                }));
        registrar.playToServer(VisionFramePayload.TYPE, VisionFramePayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    if (!(context.player() instanceof net.minecraft.server.level.ServerPlayer player)) {
                        return;
                    }
                    VisionFrameSink sink = visionFrameSink;
                    if (sink == null) {
                        io.github.amcp.AMCP.LOG.warn(
                                "[AMCP] vision frame with no sink: {}", payload.character());
                        return;
                    }
                    sink.accept(player, payload);
                }));
        // Build projection (vx1 §9.5b): blueprint first, then remaining-bit diffs.
        registrar.playToClient(BuildProjectionPayload.TYPE, BuildProjectionPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    ClientDispatch dispatch = clientDispatch;
                    if (dispatch != null) dispatch.projection(payload);
                }));
        registrar.playToServer(FetchModelsPayload.TYPE, FetchModelsPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
                        AmcpConfigService.fetchModels(serverPlayer, payload);
                    }
                }));
        registrar.playToClient(ModelsListPayload.TYPE, ModelsListPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    ClientDispatch dispatch = clientDispatch;
                    if (dispatch != null) dispatch.models(payload);
                }));
    }
}
