package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client → server: switch the config screen to another character. */
public record SelectCharacterPayload(String character) implements CustomPacketPayload {
    public static final Type<SelectCharacterPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "select_character"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SelectCharacterPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8, SelectCharacterPayload::character,
                    SelectCharacterPayload::new);

    @Override
    public Type<SelectCharacterPayload> type() {
        return TYPE;
    }
}
