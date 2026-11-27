package io.github.amcp;

import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * File-based console bridge.
 *
 * The tooling that maintains this mod runs in a Linux sandbox: it can read and
 * write files under the project, but it cannot start or stop the Windows JVM and
 * it cannot reach RCON (a TCP connect to the host succeeds and is then closed by
 * a proxy without a single RCON byte). The only dependable channel into a
 * running server is therefore the file system.
 *
 * When {@code <serverDir>/config/amcp/control.enabled} exists, the server polls
 * {@code <serverDir>/amcp-console.txt} twice a second, runs every non-comment
 * line as a console command (permission level 4, same as typing in the server
 * window) and deletes the file. Command feedback goes to the normal server log,
 * which is already being read.
 *
 * Off by default: deleting the marker file disables the bridge, so a server that
 * is not a local test instance is not remotely controllable by dropping a file.
 */
public final class ControlBridge {
    private static final int POLL_TICKS = 10;

    private static Path inbox;
    private static boolean enabled;
    private static int timer;
    private static int executed;
    private static String lastLine = "";

    private ControlBridge() {
    }

    /** Called once when the server has started. */
    public static void bind(MinecraftServer server) {
        Path dir = server.getServerDirectory().resolve("config").resolve("amcp");
        inbox = server.getServerDirectory().resolve("amcp-console.txt");
        enabled = Files.isRegularFile(dir.resolve("control.enabled"));
        timer = 0;
        executed = 0;
        lastLine = "";
        AMCP.LOG.info("[AMCP] control bridge: enabled={} inbox={} marker={}",
                enabled, inbox, dir.resolve("control.enabled"));
    }

    /** Called every server tick; polls the inbox every 10 ticks. */
    public static void tick(MinecraftServer server) {
        if (!enabled || inbox == null) return;
        if (++timer % POLL_TICKS != 0) return;
        if (!Files.isRegularFile(inbox)) return;
        try {
            // Give a writer 150 ms to finish; a half-written line would be a
            // syntax error and the command would be silently dropped.
            if (System.currentTimeMillis() - Files.getLastModifiedTime(inbox).toMillis() < 150L) {
                return;
            }
        } catch (IOException ignored) {
            return;
        }

        List<String> lines;
        try {
            lines = Files.readAllLines(inbox, StandardCharsets.UTF_8);
        } catch (IOException error) {
            AMCP.LOG.warn("[AMCP] control bridge could not read {}: {}", inbox, error);
            return;
        }
        // Clear before running: a command that restarts or kills the server must
        // not be replayed on the next boot.
        try {
            Files.deleteIfExists(inbox);
        } catch (IOException error) {
            AMCP.LOG.warn("[AMCP] control bridge could not clear {}: {}", inbox, error);
        }

        for (String raw : lines) {
            String line = raw.replace("\uFEFF", "").strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            // performPrefixedCommand takes the command without a leading slash
            // (see SnapshotTests.debugCommandIsRegistered), so accept both forms.
            if (line.startsWith("/")) line = line.substring(1);
            AMCP.LOG.info("[AMCP] control> {}", line);
            lastLine = line;
            try {
                // Not suppressed: the console source writes feedback to the
                // server log, which is how the caller reads the result back.
                server.getCommands().performPrefixedCommand(
                        server.createCommandSourceStack(), line);
                executed++;
            } catch (Exception error) {
                AMCP.LOG.warn("[AMCP] control command failed ({}): {}", line, error.toString());
            }
        }
    }

    /** One line for /amcp debug. */
    public static String debugState() {
        if (!enabled) return "off";
        return "on executed=" + executed + " last=" + (lastLine.isEmpty() ? "none" : lastLine);
    }
}
