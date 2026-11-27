package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Server → client: the outcome of a save, shown in chat. */
public record ConfigResultPayload(String character, boolean ok, String message)
        implements CustomPacketPayload {
    public static final Type<ConfigResultPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "config_result"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ConfigResultPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8, ConfigResultPayload::character,
                    ByteBufCodecs.BOOL, ConfigResultPayload::ok,
                    ByteBufCodecs.STRING_UTF8, ConfigResultPayload::message,
                    ConfigResultPayload::new);

    @Override
    public Type<ConfigResultPayload> type() {
        return TYPE;
    }
}
