package io.github.amcp;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.level.ServerPlayer;

import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Skin pool: signed entries from skins.json. Local PNG files are not exposed as
 * profile URLs any more; {@link SkinSync} pushes their bytes to the client.
 * The bundled default skin wins when a character has no explicit choice.
 */
public final class SkinPool {
    public record Entry(String id, String value, String signature, String model,
                        String source, String licence, String attribution) {
        public boolean valid() {
            if (id == null || id.isBlank()
                    || value == null || value.isBlank()) {
                return false;
            }
            try {
                byte[] decoded = Base64.getDecoder().decode(value);
                String json = new String(decoded, StandardCharsets.UTF_8);
                if (!json.contains("textures")) {
                    return false;
                }
            } catch (Exception e) {
                return false;
            }
            if (signature != null && !signature.isBlank()) {
                try {
                    Base64.getDecoder().decode(signature);
                } catch (Exception e) {
                    return false;
                }
            }
            // A blank signature means an unsigned custom skin (offline server).
            return true;
        }
    }

    public static final String DEFAULT_ID = "ai_default";

    private static final Gson GSON = new Gson();
    private static final Type TYPE = new TypeToken<List<Entry>>() { }.getType();
    /** Signed entries from skins.json. */
    private static volatile List<Entry> signed = List.of();
    private static volatile Path source;
    private static volatile Path localDir;

    private SkinPool() {
    }

    public static int size() {
        return signed.size();
    }

    public static List<Entry> entries() {
        return signed;
    }

    public static Entry get(String id) {
        if (id == null) return null;
        for (Entry entry : signed) {
            if (id.equalsIgnoreCase(entry.id())) return entry;
        }
        return null;
    }

    public static int load(Path file) {
        source = file;
        if (file != null && !Files.isRegularFile(file)) {
            // Seed from bundled resource if available
            try (InputStream in = SkinPool.class.getResourceAsStream("/config/amcp/skins.json")) {
                if (in != null) {
                    if (file.getParent() != null) Files.createDirectories(file.getParent());
                    Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                    AMCP.LOG.info("[AMCP] seeded default skin pool to {}", file);
                }
            } catch (Exception e) {
                AMCP.LOG.warn("[AMCP] could not seed default skin pool: {}", e.getMessage());
            }
        }

        if (file != null && Files.isRegularFile(file)) {
            try {
                signed = parse(Files.readString(file));
                AMCP.LOG.info("[AMCP] skin pool loaded: {} entries", signed.size());
                return signed.size();
            } catch (Exception error) {
                AMCP.LOG.error("[AMCP] failed to read skin pool {}", file, error);
            }
        }

        // Fallback directly to classpath resource if file is missing/unreadable
        try (InputStream in = SkinPool.class.getResourceAsStream("/config/amcp/skins.json")) {
            if (in != null) {
                signed = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                AMCP.LOG.info("[AMCP] skin pool loaded from classpath resource: {} entries", signed.size());
                return signed.size();
            }
        } catch (Exception e) {
            AMCP.LOG.error("[AMCP] failed to read fallback skin pool", e);
        }

        signed = List.of();
        return 0;
    }

    public static List<Entry> parse(String json) {
        List<Entry> parsed = GSON.fromJson(json, TYPE);
        if (parsed == null) return List.of();
        List<Entry> valid = new ArrayList<>();
        for (Entry entry : parsed) {
            if (entry != null && entry.valid()) {
                valid.add(entry);
            } else {
                AMCP.LOG.warn("[AMCP] SKIN_INVALID entry skipped: {}",
                        entry == null ? "null" : entry.id());
            }
        }
        return List.copyOf(valid);
    }

    public static void install(String json) {
        signed = parse(json);
    }

    /**
     * Prepares config/amcp/skins: copies the bundled default PNG there so
     * {@link #bytesFor} and {@link #readLocalPng} have a file to read.
     */
    public static synchronized void ensureLocal(Path directory) {
        localDir = directory;
        try {
            Files.createDirectories(directory);
            Path def = directory.resolve(DEFAULT_ID + ".png");
            if (!Files.isRegularFile(def)) {
                try (InputStream in = SkinPool.class
                        .getResourceAsStream("/assets/amcp/textures/skin/default.png")) {
                    if (in != null) {
                        Files.copy(in, def, StandardCopyOption.REPLACE_EXISTING);
                        AMCP.LOG.info("[AMCP] seeded default skin to {}", def);
                    }
                }
            }
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] could not prepare skin directory {}: {}",
                    directory, error.toString());
        }
    }

    /** Saves a picked PNG; delivery is byte-wise through {@link SkinSync}. */
    public static synchronized boolean addLocal(String id, byte[] png) {
        Path directory = localDir;
        if (directory == null || id == null || png == null || png.length == 0) return false;
        try {
            Files.createDirectories(directory);
            Files.write(directory.resolve(id + ".png"), png);
            return true;
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] could not write skin {}: {}", id, error.toString());
            return false;
        }
    }

    /** PNG bytes the client should render for this character (stored choice, else default). */
    public static byte[] bytesFor(String character) {
        String stored = CharacterStore.skin(character);
        byte[] bytes = stored == null ? null : readLocalPng(stored);
        if (bytes == null) bytes = readLocalPng(DEFAULT_ID);
        if (bytes == null) bytes = bundledDefault();
        return bytes;
    }

    /** PNG bytes of one skin id from the local directory, or null. */
    public static byte[] readLocalPng(String id) {
        Path directory = localDir;
        if (directory == null || id == null) return null;
        Path file = directory.resolve(id + ".png");
        try {
            return Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] could not read skin {}: {}", file, error.toString());
            return null;
        }
    }

    private static byte[] bundledDefault() {
        try (InputStream in = SkinPool.class
                .getResourceAsStream("/assets/amcp/textures/skin/default.png")) {
            return in == null ? null : in.readAllBytes();
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] could not read bundled default skin: {}", error.toString());
            return null;
        }
    }

    public static Entry select(String name) {
        Entry fallback = get(DEFAULT_ID);
        if (fallback != null) return fallback;
        List<Entry> all = entries();
        if (all.isEmpty()) return null;
        Entry named = get(name);
        if (named != null) return named;
        return all.get(Math.floorMod(name == null ? 0 : name.hashCode(), all.size()));
    }

    /** Returns true when a signed textures property was installed. */
    public static boolean apply(GameProfile profile) {
        if (profile == null) return false;
        Entry entry = select(profile.getName());
        return applyEntry(profile, entry);
    }

    /** Returns true when the specific signed skin was installed on the profile. */
    public static boolean apply(GameProfile profile, String skinId) {
        if (profile == null) return false;
        if (skinId == null) return applyEntry(profile, select(profile.getName()));
        Entry entry = get(skinId);
        return entry != null && applyEntry(profile, entry);
    }

    private static boolean applyEntry(GameProfile profile, Entry entry) {
        if (profile == null || entry == null) return false;
        profile.getProperties().removeAll("textures");
        profile.getProperties().put("textures", new Property("textures", entry.value(), entry.signature()));
        AMCP.LOG.info("[AMCP] skin applied: {} model={} source={}",
                entry.id(), entry.model(), entry.source());
        return true;
    }

    /** Runtime refresh through player-info remove/add; do not recreate the body. */
    public static boolean refresh(ServerPlayer player) {
        return refresh(player, null);
    }

    /** Runtime switch to specific skin through player-info remove/add within 2 s. */
    public static boolean refresh(ServerPlayer player, String skinId) {
        if (player == null) return false;
        boolean applied = (skinId != null)
                ? apply(player.getGameProfile(), skinId)
                : apply(player.getGameProfile());
        if (!applied) return false;

        var server = player.getServer();
        if (server != null) {
            var list = server.getPlayerList();
            list.broadcastAll(new ClientboundPlayerInfoRemovePacket(List.of(player.getUUID())));
            list.broadcastAll(new ClientboundPlayerInfoUpdatePacket(
                    ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER, player));
        }
        return true;
    }
}
