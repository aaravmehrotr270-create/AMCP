package io.github.amcp.build;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Immutable blueprint for the projection (vx1 §9.5a). It says what should be
 * there; the remaining set comes from the verifier's bitset, so the ghost and
 * the truth cannot drift. Projection never decides placement and never writes
 * a block.
 *
 * Cell order is layer-major, matching {@link BuildVerifier}: index =
 * x + width * (z + length * y).
 */
public record BuildProjection(
        String planId,
        String schematicId,
        int originX, int originY, int originZ,
        int width, int height, int length,
        List<String> paletteIds,
        int[] paletteColors,
        int[] cellPalette,
        long[] remainingBits
) {
    public BuildProjection {
        paletteIds = List.copyOf(paletteIds);
        paletteColors = paletteColors.clone();
        cellPalette = cellPalette.clone();
        remainingBits = remainingBits.clone();
    }

    public int index(int x, int y, int z) {
        return x + width * (z + length * y);
    }

    public int xOf(int i) {
        return i % width;
    }

    public int zOf(int i) {
        return (i / width) % length;
    }

    public int yOf(int i) {
        return i / (width * length);
    }

    public int volume() {
        return width * height * length;
    }

    public int cellCount() {
        int count = 0;
        for (int p : cellPalette) if (p >= 0) count++;
        return count;
    }

    public int remainingCount() {
        int count = 0;
        for (int i = 0; i < cellPalette.length; i++) {
            if (bit(i)) count++;
        }
        return count;
    }

    /** Bottom-most layer that still has a remaining cell, or -1. */
    public int currentLayer() {
        for (int y = 0; y < height; y++) {
            int start = y * width * length;
            for (int i = start; i < start + width * length; i++) {
                if (bit(i)) return y;
            }
        }
        return -1;
    }

    /** Next remaining cell in build order, or -1. */
    public int nextIndex() {
        for (int i = 0; i < cellPalette.length; i++) {
            if (bit(i)) return i;
        }
        return -1;
    }

    public boolean bit(int i) {
        return (remainingBits[i >>> 6] & (1L << (i & 63))) != 0;
    }

    public String blockIdAt(int i) {
        int p = cellPalette[i];
        return p >= 0 && p < paletteIds.size() ? paletteIds.get(p) : "";
    }

    public int colorAt(int i) {
        int p = cellPalette[i];
        return p >= 0 && p < paletteColors.length ? paletteColors[p] : 0xFF888888;
    }

    /** Snapshot the blueprint and the verifier's remaining set at Stage 4. */
    public static BuildProjection capture(String planId, BuildPlan plan, BuildVerifier verifier,
                                          ServerLevel level) {
        if (plan == null || plan.schematic() == null || verifier == null || level == null) {
            return null;
        }
        int width = plan.schematic().widthX();
        int height = plan.schematic().heightY();
        int length = plan.schematic().lengthZ();
        int volume = width * height * length;
        int[] cellPalette = new int[volume];
        java.util.Arrays.fill(cellPalette, -1);
        LinkedHashMap<String, Integer> palette = new LinkedHashMap<>();
        List<Integer> colors = new ArrayList<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    BlockState desired = plan.schematic().getDirect(x, y, z);
                    if (desired == null || desired.isAir()) continue;
                    String id = BuiltInRegistries.BLOCK.getKey(desired.getBlock()).toString();
                    Integer paletteIndex = palette.get(id);
                    if (paletteIndex == null) {
                        pos.set(plan.origin().getX() + x, plan.origin().getY() + y,
                                plan.origin().getZ() + z);
                        int color = desired.getMapColor(level, pos).col;
                        paletteIndex = palette.size();
                        palette.put(id, paletteIndex);
                        colors.add(0xFF000000 | (color == 0 ? 0x888888 : color));
                    }
                    cellPalette[x + width * (z + length * y)] = paletteIndex;
                }
            }
        }
        int[] paletteColors = new int[colors.size()];
        for (int i = 0; i < paletteColors.length; i++) paletteColors[i] = colors.get(i);
        return new BuildProjection(planId == null ? plan.schematicId() : planId,
                plan.schematicId(),
                plan.origin().getX(), plan.origin().getY(), plan.origin().getZ(),
                width, height, length, List.copyOf(palette.keySet()),
                paletteColors, cellPalette, verifier.copyMismatchBits());
    }

    /** The same blueprint with a fresh remaining set from the verifier. */
    public BuildProjection withRemaining(long[] bits) {
        return new BuildProjection(planId, schematicId, originX, originY, originZ,
                width, height, length, paletteIds, paletteColors, cellPalette, bits);
    }
}
