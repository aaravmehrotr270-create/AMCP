package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client → server: fetch available model IDs from the configured /models endpoint. */
public record FetchModelsPayload(int requestId, String character, String baseUrl, String apiKey)
        implements CustomPacketPayload {
    public static final Type<FetchModelsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "fetch_models"));

    public static final StreamCodec<RegistryFriendlyByteBuf, FetchModelsPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.VAR_INT, FetchModelsPayload::requestId,
                    ByteBufCodecs.STRING_UTF8, FetchModelsPayload::character,
                    ByteBufCodecs.STRING_UTF8, FetchModelsPayload::baseUrl,
                    ByteBufCodecs.STRING_UTF8, FetchModelsPayload::apiKey,
                    FetchModelsPayload::new);

    @Override
    public Type<FetchModelsPayload> type() {
        return TYPE;
    }
}
