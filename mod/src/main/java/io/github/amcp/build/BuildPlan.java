package io.github.amcp.build;

import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import net.minecraft.core.Vec3i;

import java.util.List;

/** Ordered build stages; 7c executes LAYERS and verifies the region; 7d adds scaffolding and teardown. */
public record BuildPlan(
        String schematicId,
        Vec3i origin,
        IStaticSchematic schematic,
        MaterialPlan materials,
        List<Stage> stages,
        ScaffoldPlan scaffoldPlan
) {
    public enum Stage { PREPARE, SCAFFOLD, LAYERS, LIGHT, TEARDOWN, VERIFY }

    public BuildPlan {
        stages = stages == null ? List.of() : List.copyOf(stages);
    }

    public BuildPlan(String schematicId, Vec3i origin, IStaticSchematic schematic,
                     MaterialPlan materials, List<Stage> stages) {
        this(schematicId, origin, schematic, materials, stages, null);
    }
}
