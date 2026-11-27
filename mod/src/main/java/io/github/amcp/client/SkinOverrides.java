package io.github.amcp.client;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side skin overrides for AMCP characters: the server sends the raw PNG,
 * we register it as a texture and hand that texture to the player renderer.
 * This avoids skin URLs, signatures and HTTP entirely.
 */
public final class SkinOverrides {
    private static final Map<String, PlayerSkin> SKINS = new ConcurrentHashMap<>();
    private static final Map<String, ResourceLocation> TEXTURES = new ConcurrentHashMap<>();

    private SkinOverrides() {
    }

    /** Called on the client thread with the PNG bytes of one character's skin.
     *  Returns null on success, otherwise the reason it was rejected. */
    public static String accept(String character, byte[] png) {
        if (character == null || png == null || png.length == 0) return "empty payload";
        String key = key(character);
        NativeImage image;
        try {
            image = NativeImage.read(png);
        } catch (Exception error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] client could not read skin for {}: {}",
                    character, error.toString());
            return "decode: " + error;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        if (width != 64 || (height != 64 && height != 32)) {
            image.close();
            io.github.amcp.AMCP.LOG.warn("[AMCP] client skin for {} is {}x{}, expected 64x64",
                    character, width, height);
            return "size " + width + "x" + height;
        }
        var textures = Minecraft.getInstance().getTextureManager();
        ResourceLocation id = textures.register("amcp_skin", new DynamicTexture(image));
        ResourceLocation old = TEXTURES.put(key, id);
        SKINS.put(key, new PlayerSkin(id, "", null, null, PlayerSkin.Model.WIDE, false));
        if (old != null) {
            try {
                textures.release(old);
            } catch (RuntimeException error) {
                io.github.amcp.AMCP.LOG.warn("[AMCP] could not release old skin texture {}: {}",
                        old, error.toString());
            }
        }
        io.github.amcp.AMCP.LOG.info("[AMCP] client skin loaded for {}: {}", character, id);
        return null;
    }

    /** Null when the character uses the normal profile skin. */
    public static PlayerSkin get(String character) {
        return character == null ? null : SKINS.get(key(character));
    }

    /** Fake-player profile names may differ in case from the character name. */
    private static String key(String name) {
        return name.toLowerCase(java.util.Locale.ROOT);
    }
}
