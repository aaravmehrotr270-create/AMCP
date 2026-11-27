package com.player2.playerengine.containeraccess;

import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;

public record ResolvedContainer(Container container, ContainerKind kind, BlockPos canonicalPos, BlockPos secondaryPos, int totalSlots) {
}
