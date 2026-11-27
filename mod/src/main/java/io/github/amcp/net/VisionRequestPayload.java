package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Server -> client: render the given eye view once and send a PNG back (vx1 §8.4b). */
public record VisionRequestPayload(
        UUID requestId,
        String character,
        String dimension,
        double x, double y, double z,
        float yaw, float pitch, float fov,
        int width, int height, int quality,
        long sentMillis
) implements CustomPacketPayload {
    public static final Type<VisionRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "vision_request"));

    public static final StreamCodec<RegistryFriendlyByteBuf, VisionRequestPayload> STREAM_CODEC =
            StreamCodec.of(VisionRequestPayload::encode, VisionRequestPayload::decode);

    private static void encode(RegistryFriendlyByteBuf buf, VisionRequestPayload payload) {
        buf.writeUUID(payload.requestId);
        buf.writeUtf(payload.character);
        buf.writeUtf(payload.dimension);
        buf.writeDouble(payload.x);
        buf.writeDouble(payload.y);
        buf.writeDouble(payload.z);
        buf.writeFloat(payload.yaw);
        buf.writeFloat(payload.pitch);
        buf.writeFloat(payload.fov);
        buf.writeVarInt(payload.width);
        buf.writeVarInt(payload.height);
        buf.writeVarInt(payload.quality);
        buf.writeLong(payload.sentMillis);
    }

    private static VisionRequestPayload decode(RegistryFriendlyByteBuf buf) {
        return new VisionRequestPayload(buf.readUUID(), buf.readUtf(), buf.readUtf(),
                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                buf.readLong());
    }

    @Override
    public Type<VisionRequestPayload> type() {
        return TYPE;
    }
}
