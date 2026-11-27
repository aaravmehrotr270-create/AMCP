package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client → server: the edited config. A masked apiKey means "keep the stored one". */
public record SaveConfigPayload(
        String character,
        String baseUrl,
        String model,
        String apiKey,
        String persona
) implements CustomPacketPayload {
    public static final Type<SaveConfigPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "save_config"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SaveConfigPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8, SaveConfigPayload::character,
                    ByteBufCodecs.STRING_UTF8, SaveConfigPayload::baseUrl,
                    ByteBufCodecs.STRING_UTF8, SaveConfigPayload::model,
                    ByteBufCodecs.STRING_UTF8, SaveConfigPayload::apiKey,
                    ByteBufCodecs.STRING_UTF8, SaveConfigPayload::persona,
                    SaveConfigPayload::new);

    @Override
    public Type<SaveConfigPayload> type() {
        return TYPE;
    }
}
