package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import com.player2.playerengine.automaton.utils.schematic.SchematicSystem;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Local library under <gameDir>/amcp/schematics; filename search, no network. */
public final class LocalLibrarySource implements SchematicSource {
    private final Path root;

    public LocalLibrarySource(Path root) {
        this.root = root;
    }

    @Override
    public List<SchematicCandidate> search(String query, int limit) {
        List<SchematicCandidate> out = new ArrayList<>();
        if (root == null || !Files.isDirectory(root) || limit <= 0) return out;
        String raw = query == null ? "" : query.strip();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.startsWith("online:") || lower.startsWith("procedural:")) return out;
        String needle = lower.startsWith("local:") ? raw.substring("local:".length()).strip().toLowerCase(Locale.ROOT) : lower;
        Path onlineDir = root.resolve("online").normalize();
        try (var files = Files.walk(root)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> !path.normalize().startsWith(onlineDir))
                    .filter(path -> SchematicSystem.INSTANCE.getByFile(path.toFile()).isPresent())
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).contains(needle))
                    .sorted()
                    .limit(Math.max(1, limit))
                    .forEach(path -> out.add(new SchematicCandidate(
                            root.relativize(path).toString(), "local", path)));
        } catch (Exception error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] schematic library scan failed: {}", error.toString());
        }
        return out;
    }

    @Override
    public Optional<IStaticSchematic> load(SchematicCandidate candidate) {
        if (candidate == null || candidate.path() == null) return Optional.empty();
        try (InputStream in = Files.newInputStream(candidate.path())) {
            return SchematicSystem.INSTANCE.getByFile(candidate.path().toFile())
                    .map(format -> {
                        try {
                            return format.parse(in);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    });
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
