package io.github.amcp.build;

import net.minecraft.core.BlockPos;

public record ScaffoldCell(BlockPos pos, long placedTick) {
}
