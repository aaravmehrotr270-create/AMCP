package io.github.amcp.snapshot;

import java.util.List;

/** Cheap terrain facts; strict visibility scans are populated in Phase 5. */
public record TerrainState(
        int lightLevel,
        String biome,
        boolean skyVisible,
        String standingBlock,
        int oxygen,
        List<NotableBlock> notableBlocks
) {
    public TerrainState {
        if (biome == null) biome = "";
        if (standingBlock == null) standingBlock = "";
        notableBlocks = notableBlocks == null ? List.of() : List.copyOf(notableBlocks);
    }
}
