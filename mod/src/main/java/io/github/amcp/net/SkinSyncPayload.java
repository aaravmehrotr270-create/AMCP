package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server → client: the raw PNG for a character's skin. The client registers it
 * as a dynamic texture, so no external URL or signature is involved.
 */
public record SkinSyncPayload(String character, byte[] png) implements CustomPacketPayload {
    public static final Type<SkinSyncPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "skin_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SkinSyncPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8, SkinSyncPayload::character,
                    ByteBufCodecs.BYTE_ARRAY, SkinSyncPayload::png,
                    SkinSyncPayload::new);

    @Override
    public Type<SkinSyncPayload> type() {
        return TYPE;
    }
}
