package io.github.amcp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Small persistent roster of AI characters for one save: name plus last known
 * position. Kept as a properties file under the world folder so a restart can
 * re-spawn the default XiaoJing and any extra characters at the same spot.
 */
public final class CharacterStore {
    public record Entry(String name, double x, double y, double z, String skin) {
    }

    private static Path file;
    private static final Properties PROPS = new Properties();

    private CharacterStore() {
    }

    public static synchronized void bind(Path worldRoot) {
        file = worldRoot.resolve("amcp").resolve("characters.properties");
        PROPS.clear();
        if (Files.isRegularFile(file)) {
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                PROPS.load(reader);
            } catch (IOException error) {
                AMCP.LOG.warn("[AMCP] could not read character roster {}: {}", file, error.toString());
            }
        }
    }

    public static synchronized List<Entry> entries() {
        List<Entry> list = new ArrayList<>();
        for (String key : PROPS.stringPropertyNames()) {
            if (!key.endsWith(".x")) continue;
            String name = key.substring(0, key.length() - 2);
            try {
                list.add(new Entry(name,
                        Double.parseDouble(PROPS.getProperty(name + ".x")),
                        Double.parseDouble(PROPS.getProperty(name + ".y")),
                        Double.parseDouble(PROPS.getProperty(name + ".z")),
                        PROPS.getProperty(name + ".skin")));
            } catch (RuntimeException malformed) {
                AMCP.LOG.warn("[AMCP] skip malformed roster row {}", name);
            }
        }
        return list;
    }

    public static synchronized Entry entry(String name) {
        String owner = canonicalName(name);
        if (owner == null || !PROPS.containsKey(owner + ".x")) return null;
        try {
            return new Entry(owner,
                    Double.parseDouble(PROPS.getProperty(owner + ".x")),
                    Double.parseDouble(PROPS.getProperty(owner + ".y")),
                    Double.parseDouble(PROPS.getProperty(owner + ".z")),
                    PROPS.getProperty(owner + ".skin"));
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    public static synchronized boolean contains(String name) {
        String owner = canonicalName(name);
        return owner != null && PROPS.containsKey(owner + ".x");
    }

    public static synchronized void upsert(String name, double x, double y, double z) {
        String owner = canonicalName(name);
        if (owner == null || owner.isBlank()) return;
        PROPS.setProperty(owner + ".x", Double.toString(x));
        PROPS.setProperty(owner + ".y", Double.toString(y));
        PROPS.setProperty(owner + ".z", Double.toString(z));
        save();
    }

    /** The chosen skin id, or null when the character still uses the default. */
    public static synchronized String skin(String name) {
        if (name == null) return null;
        String direct = PROPS.getProperty(name + ".skin");
        if (direct != null) return direct;
        // Fake-player profiles may differ in case from the roster key
        // (SiliconeDolls lowercases some names), so match ignoring case.
        for (String key : PROPS.stringPropertyNames()) {
            if (!key.endsWith(".skin")) continue;
            String owner = key.substring(0, key.length() - ".skin".length());
            if (owner.equalsIgnoreCase(name)) return PROPS.getProperty(key);
        }
        return null;
    }

    public static synchronized void setSkin(String name, String skinId) {
        String owner = canonicalName(name);
        if (skinId == null || skinId.isBlank()) {
            PROPS.remove(owner + ".skin");
        } else {
            PROPS.setProperty(owner + ".skin", skinId);
        }
        save();
    }

    /** The roster key matching this name, so casing never creates a duplicate row. */
    private static String canonicalName(String name) {
        if (name == null) return null;
        if (PROPS.containsKey(name + ".x")) return name;
        for (String key : PROPS.stringPropertyNames()) {
            if (!key.endsWith(".x")) continue;
            String owner = key.substring(0, key.length() - 2);
            if (owner.equalsIgnoreCase(name)) return owner;
        }
        return name;
    }

    public static synchronized void remove(String name) {
        String owner = canonicalName(name);
        if (owner == null) return;
        PROPS.remove(owner + ".x");
        PROPS.remove(owner + ".y");
        PROPS.remove(owner + ".z");
        PROPS.remove(owner + ".skin");
        save();
    }

    private static void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                PROPS.store(writer, "AMCP character roster");
            }
        } catch (IOException error) {
            AMCP.LOG.warn("[AMCP] could not write character roster {}: {}", file, error.toString());
        }
    }
}
