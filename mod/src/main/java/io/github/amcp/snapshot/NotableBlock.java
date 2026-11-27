package io.github.amcp.snapshot;

import net.minecraft.core.BlockPos;

/** A nearby block worth naming; the position lets a tool target it (§11.9). */
public record NotableBlock(String block, BlockPos pos, double distance, String bearing) {
    public NotableBlock {
        if (block == null) block = "";
        if (bearing == null) bearing = "";
        if (pos == null) pos = BlockPos.ZERO;
    }
}
