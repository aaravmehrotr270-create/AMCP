package com.player2.playerengine.automaton.api.process;

import com.player2.playerengine.automaton.api.schematic.ISchematic;
import com.player2.playerengine.automaton.utils.DirUtil;
import java.io.File;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.block.state.BlockState;

public interface IBuilderProcess extends IBaritoneProcess {
   void build(String var1, ISchematic var2, Vec3i var3);

   boolean build(String var1, File var2, Vec3i var3);

   default boolean build(String schematicFile, BlockPos origin) {
      File file = DirUtil.getGameDir().resolve("schematics").resolve(schematicFile).toFile();
      return this.build(schematicFile, file, origin);
   }

   void buildOpenSchematic();

   void pause();

   boolean isPaused();

   void resume();

   void clearArea(BlockPos var1, BlockPos var2);

   List<BlockState> getApproxPlaceable();

   default String lastPauseDetail() {
      return "";
   }

   default void setAuthoritativeSchematic(ISchematic schematic) {
   }

   default BlockPos unreachableTargetPos() {
      return null;
   }

   default boolean isPausedForMissingMaterials() {
      return false;
   }

   default Map<String, Integer> missingMaterials() {
      return Map.of();
   }
}
