package io.github.amcp.snapshot;

import java.util.List;
import java.util.Optional;

/**
 * Immutable world view published by the server thread. The mind may read this
 * object but must not read Level/Entity itself (v15 9.2).
 */
public record Snapshot(
        long seq,
        long tick,
        SelfState self,
        Optional<HostState> host,
        List<Threat> threats,
        List<Drop> drops,
        TerrainState terrain,
        EngineState engine
) {
    public Snapshot {
        if (host == null) host = Optional.empty();
        threats = threats == null ? List.of() : List.copyOf(threats);
        drops = drops == null ? List.of() : List.copyOf(drops);
    }
}
