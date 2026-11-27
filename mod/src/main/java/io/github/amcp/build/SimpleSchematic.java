package io.github.amcp.build;

import com.player2.playerengine.automaton.utils.schematic.StaticSchematic;
import net.minecraft.world.level.block.state.BlockState;

/** In-memory schematic used by procedural templates and tests. */
public final class SimpleSchematic extends StaticSchematic {
    public SimpleSchematic(int x, int y, int z, BlockState[][][] states) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.states = states;
    }
}
