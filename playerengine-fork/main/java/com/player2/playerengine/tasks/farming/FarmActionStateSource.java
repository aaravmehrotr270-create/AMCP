package com.player2.playerengine.tasks.farming;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;

@FunctionalInterface
public interface FarmActionStateSource {
   FarmActionStateSource LIVE = BlockGetter::getBlockState;

   BlockState read(LevelReader var1, BlockPos var2);
}
