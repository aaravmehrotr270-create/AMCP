package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server → client: everything the config screen needs for the selected
 * character, plus the roster shown on the skin tab. The key is masked.
 */
public record OpenConfigPayload(String character, Core core, Look look)
        implements CustomPacketPayload {
    /** Config tab and persona tab. */
    public record Core(String baseUrl, String model, String keyMasked, String status, String persona) {
        public static final StreamCodec<RegistryFriendlyByteBuf, Core> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.STRING_UTF8, Core::baseUrl,
                        ByteBufCodecs.STRING_UTF8, Core::model,
                        ByteBufCodecs.STRING_UTF8, Core::keyMasked,
                        ByteBufCodecs.STRING_UTF8, Core::status,
                        ByteBufCodecs.STRING_UTF8, Core::persona,
                        Core::new);
    }

    /** Skin tab: the selected body plus every character name, '\n'-separated. */
    public record Look(int entityId, String characters) {
        public static final StreamCodec<RegistryFriendlyByteBuf, Look> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, Look::entityId,
                        ByteBufCodecs.STRING_UTF8, Look::characters,
                        Look::new);
    }

    public static final Type<OpenConfigPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "open_config"));

    public static final StreamCodec<RegistryFriendlyByteBuf, OpenConfigPayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8, OpenConfigPayload::character,
                    Core.CODEC, OpenConfigPayload::core,
                    Look.CODEC, OpenConfigPayload::look,
                    OpenConfigPayload::new);

    @Override
    public Type<OpenConfigPayload> type() {
        return TYPE;
    }
}
