package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;

import java.util.List;
import java.util.Optional;

public interface SchematicSource {
    List<SchematicCandidate> search(String query, int limit);

    Optional<IStaticSchematic> load(SchematicCandidate candidate);
}
