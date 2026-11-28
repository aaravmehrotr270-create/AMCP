package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.Arrays;
import java.util.List;

/** Server → client: model IDs discovered at the endpoint, or a concise error message. */
public record ModelsListPayload(int requestId, List<String> models, String error)
        implements CustomPacketPayload {
    public static final Type<ModelsListPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "models_list"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ModelsListPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.VAR_INT, ModelsListPayload::requestId,
                    ByteBufCodecs.STRING_UTF8, p -> String.join("\n", p.models()),
                    ByteBufCodecs.STRING_UTF8, ModelsListPayload::error,
                    (id, packed, err) -> new ModelsListPayload(id, unpack(packed), err));

    private static List<String> unpack(String packed) {
        if (packed == null || packed.isEmpty()) {
            return List.of();
        }
        return Arrays.stream(packed.split("\n"))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    @Override
    public Type<ModelsListPayload> type() {
        return TYPE;
    }
}
