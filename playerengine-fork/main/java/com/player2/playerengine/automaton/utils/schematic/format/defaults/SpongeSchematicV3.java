package com.player2.playerengine.automaton.utils.schematic.format.defaults;

import com.player2.playerengine.automaton.utils.schematic.StaticSchematic;
import com.player2.playerengine.automaton.utils.type.VarInt;
import it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Sponge schematic v3 reader. Unlike v1/v2, blocks live under
 * Schematic.Blocks and Data is a VarInt stream; a negative palette index
 * inherits the block directly below.
 */
public final class SpongeSchematicV3 extends StaticSchematic {
    public SpongeSchematicV3(CompoundTag root) {
        CompoundTag schematic = root.getCompound("Schematic");
        this.x = schematic.getInt("Width");
        this.y = schematic.getInt("Height");
        this.z = schematic.getInt("Length");
        if (this.x <= 0 || this.y <= 0 || this.z <= 0) {
            throw new IllegalArgumentException("Invalid Sponge v3 dimensions");
        }
        this.states = new BlockState[this.x][this.z][this.y];

        CompoundTag blocks = schematic.getCompound("Blocks");
        CompoundTag paletteTag = blocks.getCompound("Palette");
        Int2ObjectArrayMap<BlockState> palette = new Int2ObjectArrayMap<>();
        for (String tag : paletteTag.getAllKeys()) {
            palette.put(paletteTag.getInt(tag), SchematicPalette.fromString(tag));
        }

        byte[] raw = blocks.getByteArray("Data");
        int volume = this.x * this.y * this.z;
        int offset = 0;
        for (int index = 0; index < volume; index++) {
            if (offset >= raw.length) {
                throw new IllegalArgumentException("Sponge v3 Data is short at " + index);
            }
            VarInt varInt = VarInt.read(raw, offset);
            offset += varInt.getSize();
            int paletteIndex = varInt.getValue();
            int x = index % this.x;
            int z = (index / this.x) % this.z;
            int y = index / (this.x * this.z);
            BlockState state;
            if (paletteIndex < 0) {
                state = y > 0 ? this.states[x][z][y - 1] : Blocks.AIR.defaultBlockState();
            } else {
                state = palette.get(paletteIndex);
                if (state == null) {
                    throw new IllegalArgumentException("Invalid Sponge v3 palette index " + paletteIndex);
                }
            }
            this.states[x][z][y] = state;
        }
    }
}
