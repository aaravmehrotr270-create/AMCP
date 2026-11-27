package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Client -> server: the captured PNG, or a typed refusal (vx1 §8.4c). */
public record VisionFramePayload(
        UUID requestId,
        String character,
        boolean ok,
        String detail,
        byte[] png
) implements CustomPacketPayload {
    public static final Type<VisionFramePayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "vision_frame"));

    public static final StreamCodec<RegistryFriendlyByteBuf, VisionFramePayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8.map(UUID::fromString, UUID::toString),
                    VisionFramePayload::requestId,
                    ByteBufCodecs.STRING_UTF8, VisionFramePayload::character,
                    ByteBufCodecs.BOOL, VisionFramePayload::ok,
                    ByteBufCodecs.STRING_UTF8, VisionFramePayload::detail,
                    ByteBufCodecs.BYTE_ARRAY, VisionFramePayload::png,
                    VisionFramePayload::new);

    @Override
    public Type<VisionFramePayload> type() {
        return TYPE;
    }
}
