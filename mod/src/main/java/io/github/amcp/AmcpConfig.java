package io.github.amcp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

/**
 * Server-wide settings, read once at startup from
 * {@code config/amcp/amcp.properties}. Vx1 §14: one file, one logged value per
 * key; a value that came from the default rather than the file says so.
 */
public final class AmcpConfig {
    private static final Logger LOG = LoggerFactory.getLogger("AMCP");
    /** The real account granted OP on join; empty means nobody. */
    private static final String OPERATOR_NAME = "operator.name";
    /** Whether AMCP companions are automatically granted server OP (>=2) for map teleport etc. */
    private static final String BOT_AUTO_OP = "bot.auto_op";
    /** Ordered minimap/worldmap backend priority (e.g. "journeymap,ftbchunks"). */
    private static final String MAP_PRIORITY = "map.priority";
    /** Whether marking a waypoint also pushes to secondary map mods in addition to the primary map mod. */
    private static final String MAP_SYNC_SECONDARY = "map.sync_secondary";

    private static volatile String operatorName = "";
    private static volatile boolean botAutoOp = true;
    private static volatile List<String> mapPriority = List.of("journeymap", "ftbchunks");
    private static volatile boolean mapSyncSecondary = false;

    private AmcpConfig() {
    }

    public static synchronized void bind(Path configDir) {
        Path file = configDir.resolve("amcp.properties");
        Properties props = new Properties();
        if (Files.isRegularFile(file)) {
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                props.load(reader);
            } catch (IOException error) {
                LOG.warn("[AMCP] could not read {}: {}", file, error.toString());
            }
        } else {
            props.setProperty(OPERATOR_NAME, "");
            props.setProperty(BOT_AUTO_OP, "true");
            props.setProperty(MAP_PRIORITY, "journeymap,ftbchunks");
            props.setProperty(MAP_SYNC_SECONDARY, "false");
            try {
                Files.createDirectories(configDir);
                try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                    props.store(writer, "AMCP server settings (vx1 §14)");
                }
            } catch (IOException error) {
                LOG.warn("[AMCP] could not create {}: {}", file, error.toString());
            }
        }
        operatorName = props.getProperty(OPERATOR_NAME, "").strip();
        String rawAutoOp = props.getProperty(BOT_AUTO_OP);
        boolean autoOpFromDefault = rawAutoOp == null || rawAutoOp.isBlank();
        botAutoOp = autoOpFromDefault || !"false".equalsIgnoreCase(rawAutoOp.strip());
        String rawMapPriority = props.getProperty(MAP_PRIORITY);
        boolean mapPriorityDefault = rawMapPriority == null || rawMapPriority.isBlank();
        mapPriority = WaypointPrioritySupport.parsePriorityList(rawMapPriority);
        String rawSyncSecondary = props.getProperty(MAP_SYNC_SECONDARY);
        boolean syncSecondaryDefault = rawSyncSecondary == null || rawSyncSecondary.isBlank();
        mapSyncSecondary = !syncSecondaryDefault && "true".equalsIgnoreCase(rawSyncSecondary.strip());
        LOG.info("[AMCP] config: operator.name={} ({})",
                operatorName.isBlank() ? "<none>" : operatorName,
                operatorName.isBlank() ? "default" : "set");
        LOG.info("[AMCP] config: bot.auto_op={} ({})",
                botAutoOp, autoOpFromDefault ? "default" : "set");
        LOG.info("[AMCP] config: map.priority={} ({})",
                String.join(",", mapPriority), mapPriorityDefault ? "default" : "set");
        LOG.info("[AMCP] config: map.sync_secondary={} ({})",
                mapSyncSecondary, syncSecondaryDefault ? "default" : "set");
    }

    public static String operatorName() {
        return operatorName;
    }

    /** True if AMCP should automatically grant OP permission to managed AI companions. */
    public static boolean isBotAutoOp() {
        return botAutoOp;
    }

    /** Normalized ordered map backend priority list (default {@code ["journeymap", "ftbchunks"]}). */
    public static List<String> mapPriority() {
        return mapPriority;
    }

    /** True if waypoint creation should also sync to secondary map mods beyond the primary backend. */
    public static boolean isMapSyncSecondary() {
        return mapSyncSecondary;
    }

    /** Sets map priority and secondary-sync policy cleanly for unit/gametests. */
    public static void setMapPolicyForTest(String priorityRaw, boolean syncSecondary) {
        mapPriority = WaypointPrioritySupport.parsePriorityList(priorityRaw);
        mapSyncSecondary = syncSecondary;
    }

    /** True only for the configured operator; an empty setting matches nobody. */
    public static boolean isOperator(String accountName) {
        return accountName != null && !operatorName.isBlank()
                && operatorName.equalsIgnoreCase(accountName);
    }
}
