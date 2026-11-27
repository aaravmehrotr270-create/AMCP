package io.github.amcp.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Server -> client projection (vx1 §9.5b): geometry and palette on the first
 * send, then only the cells whose remaining bit toggled. Payloads are zlib
 * compressed; the client keeps its own bitset and XORs each diff in.
 */
public record BuildProjectionPayload(
        String planId,
        String schematicId,
        int originX, int originY, int originZ,
        int width, int height, int length,
        boolean full,
        boolean active,
        int currentLayer,
        int nextIndex,
        List<String> paletteIds,
        int[] paletteColors,
        byte[] geometry,
        byte[] bits
) implements CustomPacketPayload {
    public static final Type<BuildProjectionPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("amcp", "build_projection"));

    public static final StreamCodec<RegistryFriendlyByteBuf, BuildProjectionPayload> STREAM_CODEC =
            StreamCodec.of(BuildProjectionPayload::encode, BuildProjectionPayload::decode);

    private static void encode(RegistryFriendlyByteBuf buf, BuildProjectionPayload payload) {
        buf.writeUtf(payload.planId);
        buf.writeUtf(payload.schematicId);
        buf.writeVarInt(payload.originX);
        buf.writeVarInt(payload.originY);
        buf.writeVarInt(payload.originZ);
        buf.writeVarInt(payload.width);
        buf.writeVarInt(payload.height);
        buf.writeVarInt(payload.length);
        buf.writeBoolean(payload.full);
        buf.writeBoolean(payload.active);
        buf.writeVarInt(payload.currentLayer);
        buf.writeVarInt(payload.nextIndex + 1);
        buf.writeVarInt(payload.paletteIds.size());
        for (String id : payload.paletteIds) buf.writeUtf(id);
        buf.writeVarInt(payload.paletteColors.length);
        for (int color : payload.paletteColors) buf.writeInt(color);
        buf.writeByteArray(payload.geometry);
        buf.writeByteArray(payload.bits);
    }

    private static BuildProjectionPayload decode(RegistryFriendlyByteBuf buf) {
        String planId = buf.readUtf();
        String schematicId = buf.readUtf();
        int ox = buf.readVarInt();
        int oy = buf.readVarInt();
        int oz = buf.readVarInt();
        int width = buf.readVarInt();
        int height = buf.readVarInt();
        int length = buf.readVarInt();
        boolean full = buf.readBoolean();
        boolean active = buf.readBoolean();
        int currentLayer = buf.readVarInt();
        int nextIndex = buf.readVarInt() - 1;
        int paletteSize = Math.max(0, buf.readVarInt());
        List<String> ids = new ArrayList<>(paletteSize);
        for (int i = 0; i < paletteSize; i++) ids.add(buf.readUtf());
        int colorCount = Math.max(0, buf.readVarInt());
        int[] colors = new int[colorCount];
        for (int i = 0; i < colorCount; i++) colors[i] = buf.readInt();
        byte[] geometry = buf.readByteArray();
        byte[] bits = buf.readByteArray();
        return new BuildProjectionPayload(planId, schematicId, ox, oy, oz,
                width, height, length, full, active, currentLayer, nextIndex,
                ids, colors, geometry, bits);
    }

    @Override
    public Type<BuildProjectionPayload> type() {
        return TYPE;
    }

    // ---- compression (§9.5b: zlib-compressed bitsets) -------------------------

    public static byte[] compressInts(int[] values) {
        byte[] raw = new byte[values.length * 4];
        for (int i = 0; i < values.length; i++) {
            int v = values[i];
            raw[i * 4] = (byte) (v >>> 24);
            raw[i * 4 + 1] = (byte) (v >>> 16);
            raw[i * 4 + 2] = (byte) (v >>> 8);
            raw[i * 4 + 3] = (byte) v;
        }
        return compress(raw);
    }

    public static int[] decompressInts(byte[] packed) {
        byte[] raw = decompress(packed);
        int[] values = new int[raw.length / 4];
        for (int i = 0; i < values.length; i++) {
            values[i] = ((raw[i * 4] & 0xFF) << 24) | ((raw[i * 4 + 1] & 0xFF) << 16)
                    | ((raw[i * 4 + 2] & 0xFF) << 8) | (raw[i * 4 + 3] & 0xFF);
        }
        return values;
    }

    public static byte[] compressLongs(long[] values) {
        byte[] raw = new byte[values.length * 8];
        for (int i = 0; i < values.length; i++) {
            long v = values[i];
            for (int b = 0; b < 8; b++) raw[i * 8 + b] = (byte) (v >>> (56 - b * 8));
        }
        return compress(raw);
    }

    public static long[] decompressLongs(byte[] packed) {
        byte[] raw = decompress(packed);
        long[] values = new long[raw.length / 8];
        for (int i = 0; i < values.length; i++) {
            long v = 0;
            for (int b = 0; b < 8; b++) v = (v << 8) | (raw[i * 8 + b] & 0xFFL);
            values[i] = v;
        }
        return values;
    }

    private static byte[] compress(byte[] raw) {
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        deflater.setInput(raw);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(32, raw.length / 2));
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) {
            int n = deflater.deflate(buffer);
            out.write(buffer, 0, n);
        }
        deflater.end();
        return out.toByteArray();
    }

    private static byte[] decompress(byte[] packed) {
        if (packed == null || packed.length == 0) return new byte[0];
        Inflater inflater = new Inflater();
        inflater.setInput(packed);
        ByteArrayOutputStream out = new ByteArrayOutputStream(packed.length * 4);
        byte[] buffer = new byte[8192];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                out.write(buffer, 0, n);
            }
        } catch (DataFormatException error) {
            throw new IllegalArgumentException("corrupt projection payload", error);
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }
}
