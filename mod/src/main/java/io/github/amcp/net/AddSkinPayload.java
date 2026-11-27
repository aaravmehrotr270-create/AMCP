package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client → server: a PNG picked from the player's disk becomes a local skin. */
public record AddSkinPayload(String character, String fileName, byte[] png)
        implements CustomPacketPayload {
    public static final Type<AddSkinPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "add_skin"));

    public static final StreamCodec<RegistryFriendlyByteBuf, AddSkinPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8, AddSkinPayload::character,
                    ByteBufCodecs.STRING_UTF8, AddSkinPayload::fileName,
                    ByteBufCodecs.BYTE_ARRAY, AddSkinPayload::png,
                    AddSkinPayload::new);

    @Override
    public Type<AddSkinPayload> type() {
        return TYPE;
    }
}
