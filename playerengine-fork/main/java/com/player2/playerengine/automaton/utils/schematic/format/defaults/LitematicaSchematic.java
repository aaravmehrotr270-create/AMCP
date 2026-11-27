/*
 * Ported from Baritone's LitematicaSchematic (LGPL-3.0-or-later).
 * Original: cabaletta/baritone utils/schematic/format/defaults/LitematicaSchematic.java
 * Litematica bit-array behavior follows maruohon/litematica (LGPLv3).
 * Adapted to Minecraft 1.21.1 / PlayerEngine types.
 */
package com.player2.playerengine.automaton.utils.schematic.format.defaults;

import com.player2.playerengine.automaton.utils.schematic.StaticSchematic;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Optional;

public final class LitematicaSchematic extends StaticSchematic {
    private final Vec3i offsetMinCorner;
    private final CompoundTag nbt;

    public LitematicaSchematic(CompoundTag nbt) {
        this(nbt, false);
    }

    public LitematicaSchematic(CompoundTag nbt, boolean rotated) {
        this.nbt = nbt;
        this.offsetMinCorner = new Vec3i(getMinOfSchematic("x"), getMinOfSchematic("y"), getMinOfSchematic("z"));
        CompoundTag enclosing = nbt.getCompound("Metadata").getCompound("EnclosingSize");
        this.y = Math.abs(enclosing.getInt("y"));
        if (rotated) {
            this.x = Math.abs(enclosing.getInt("z"));
            this.z = Math.abs(enclosing.getInt("x"));
        } else {
            this.x = Math.abs(enclosing.getInt("x"));
            this.z = Math.abs(enclosing.getInt("z"));
        }
        if (x <= 0 || y <= 0 || z <= 0) {
            throw new IllegalArgumentException("Invalid litematic dimensions");
        }
        this.states = new BlockState[this.x][this.z][this.y];
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int xx = 0; xx < this.x; xx++) {
            for (int zz = 0; zz < this.z; zz++) {
                for (int yy = 0; yy < this.y; yy++) {
                    this.states[xx][zz][yy] = air;
                }
            }
        }
        fillInSchematic();
    }

    private static String[] getRegions(CompoundTag nbt) {
        return nbt.getCompound("Regions").getAllKeys().toArray(new String[0]);
    }

    private static int getMinOfSubregion(CompoundTag nbt, String region, String axis) {
        CompoundTag tag = nbt.getCompound("Regions").getCompound(region);
        int a = tag.getCompound("Position").getInt(axis);
        int b = tag.getCompound("Size").getInt(axis);
        if (b < 0) b++;
        return Math.min(a, a + b);
    }

    private static int bitsPerBlock(int paletteSize) {
        return (int) Math.max(2, Math.ceil(Math.log(Math.max(2, paletteSize)) / Math.log(2)));
    }

    private static long volume(CompoundTag nbt, String region) {
        CompoundTag size = nbt.getCompound("Regions").getCompound(region).getCompound("Size");
        return Math.abs((long) size.getInt("x") * size.getInt("y") * size.getInt("z"));
    }

    private int getMinOfSchematic(String axis) {
        int min = Integer.MAX_VALUE;
        for (String region : getRegions(nbt)) {
            min = Math.min(min, getMinOfSubregion(nbt, region, axis));
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private void fillInSchematic() {
        for (String region : getRegions(nbt)) {
            CompoundTag tag = nbt.getCompound("Regions").getCompound(region);
            ListTag paletteTag = tag.getList("BlockStatePalette", 10);
            BlockState[] palette = new BlockState[paletteTag.size()];
            for (int i = 0; i < palette.length; i++) {
                palette[i] = SchematicPalette.fromNbt(paletteTag.getCompound(i));
            }
            long[] blockStates = tag.getLongArray("BlockStates");
            LitematicaBitArray bits = new LitematicaBitArray(
                    bitsPerBlock(palette.length), volume(nbt, region), blockStates);
            writeSubregion(region, palette, bits);
        }
    }

    private void writeSubregion(String region, BlockState[] palette, LitematicaBitArray bits) {
        CompoundTag size = nbt.getCompound("Regions").getCompound(region).getCompound("Size");
        int rx = Math.abs(size.getInt("x"));
        int ry = Math.abs(size.getInt("y"));
        int rz = Math.abs(size.getInt("z"));
        Vec3i offset = new Vec3i(getMinOfSubregion(nbt, region, "x"),
                getMinOfSubregion(nbt, region, "y"),
                getMinOfSubregion(nbt, region, "z"));
        int index = 0;
        for (int y = 0; y < ry; y++) {
            for (int z = 0; z < rz; z++) {
                for (int x = 0; x < rx; x++) {
                    int px = x + (offset.getX() - offsetMinCorner.getX());
                    int pz = z + (offset.getZ() - offsetMinCorner.getZ());
                    int py = y + (offset.getY() - offsetMinCorner.getY());
                    int paletteIndex = bits.getAt(index++);
                    if (px < 0 || py < 0 || pz < 0 || px >= this.x || py >= this.y || pz >= this.z) {
                        continue;
                    }
                    this.states[px][pz][py] = paletteIndex >= 0 && paletteIndex < palette.length
                            ? palette[paletteIndex] : Blocks.AIR.defaultBlockState();
                }
            }
        }
    }

    public Vec3i getOffsetMinCorner() {
        return offsetMinCorner;
    }

    /** Litematica's bit array; values can straddle two longs. */
    private static final class LitematicaBitArray {
        private final long[] longArray;
        private final int bitsPerEntry;
        private final long maxEntryValue;
        private final long arraySize;

        LitematicaBitArray(int bitsPerEntry, long arraySize, long[] longArray) {
            this.bitsPerEntry = bitsPerEntry;
            this.arraySize = arraySize;
            this.maxEntryValue = (1L << bitsPerEntry) - 1L;
            this.longArray = longArray;
        }

        int getAt(long index) {
            if (index < 0 || index >= arraySize) {
                throw new IllegalArgumentException("Litematic bit index out of range: " + index);
            }
            long startOffset = index * bitsPerEntry;
            int startArrIndex = (int) (startOffset >> 6);
            if (startArrIndex < 0 || startArrIndex >= longArray.length) {
                return 0;
            }
            int endArrIndex = (int) (((index + 1L) * bitsPerEntry - 1L) >> 6);
            int startBitOffset = (int) (startOffset & 0x3F);
            if (startArrIndex == endArrIndex || endArrIndex >= longArray.length) {
                return (int) (longArray[startArrIndex] >>> startBitOffset & maxEntryValue);
            }
            int endOffset = 64 - startBitOffset;
            return (int) ((longArray[startArrIndex] >>> startBitOffset
                    | longArray[endArrIndex] << endOffset) & maxEntryValue);
        }
    }
}
