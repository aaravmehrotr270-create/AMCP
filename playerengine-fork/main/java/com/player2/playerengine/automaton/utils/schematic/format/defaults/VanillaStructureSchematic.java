package com.player2.playerengine.automaton.utils.schematic.format.defaults;

import com.player2.playerengine.automaton.utils.schematic.StaticSchematic;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Vanilla structure .nbt reader (data/minecraft/structure/**). This is the
 * offline format used by villages/igloos/shipwrecks. DataVersion is retained
 * by the source NBT but not yet applied here; unknown entries are explicit.
 */
public final class VanillaStructureSchematic extends StaticSchematic {
    public VanillaStructureSchematic(CompoundTag root) {
        ListTag size = root.getList("size", 3);
        if (size.size() < 3) {
            throw new IllegalArgumentException("Vanilla structure has no size");
        }
        this.x = size.getInt(0);
        this.y = size.getInt(1);
        this.z = size.getInt(2);
        if (x <= 0 || y <= 0 || z <= 0) {
            throw new IllegalArgumentException("Invalid vanilla structure dimensions");
        }
        this.states = new BlockState[this.x][this.z][this.y];

        ListTag paletteTag = root.getList("palette", 10);
        BlockState[] palette = new BlockState[paletteTag.size()];
        for (int i = 0; i < palette.length; i++) {
            palette[i] = SchematicPalette.fromNbt(paletteTag.getCompound(i));
        }
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int y = 0; y < this.y; y++) {
            for (int z = 0; z < this.z; z++) {
                for (int x = 0; x < this.x; x++) {
                    this.states[x][z][y] = air;
                }
            }
        }

        ListTag blocks = root.getList("blocks", 10);
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag block = blocks.getCompound(i);
            ListTag pos = block.getList("pos", 3);
            if (pos.size() < 3) continue;
            int x = pos.getInt(0);
            int y = pos.getInt(1);
            int z = pos.getInt(2);
            int stateIndex = block.getInt("state");
            if (x < 0 || y < 0 || z < 0 || x >= this.x || y >= this.y || z >= this.z) continue;
            if (stateIndex >= 0 && stateIndex < palette.length) {
                this.states[x][z][y] = palette[stateIndex];
            }
        }
    }
}
