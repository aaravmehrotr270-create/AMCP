package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Client → server: did that character's skin PNG actually load on the client? */
public record SkinAckPayload(String character, boolean ok, String detail)
        implements CustomPacketPayload {
    public static final Type<SkinAckPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "skin_ack"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SkinAckPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8, SkinAckPayload::character,
                    ByteBufCodecs.BOOL, SkinAckPayload::ok,
                    ByteBufCodecs.STRING_UTF8, SkinAckPayload::detail,
                    SkinAckPayload::new);

    @Override
    public Type<SkinAckPayload> type() {
        return TYPE;
    }
}
