package io.github.amcp.build;

import java.nio.file.Path;

public record SchematicCandidate(String id, String source, Path path) {
}
