package com.player2.playerengine.automaton.api.pathing.goals;

import com.player2.playerengine.automaton.api.utils.SettingsUtil;
import com.player2.playerengine.automaton.api.utils.interfaces.IGoalRenderPos;
import it.unimi.dsi.fastutil.doubles.DoubleIterator;
import it.unimi.dsi.fastutil.doubles.DoubleOpenHashSet;
import net.minecraft.core.BlockPos;

public class GoalNear implements Goal, IGoalRenderPos {
   protected final int x;
   protected final int y;
   protected final int z;
   protected final int rangeSq;

   public GoalNear(BlockPos pos, int range) {
      this.x = pos.getX();
      this.y = pos.getY();
      this.z = pos.getZ();
      this.rangeSq = range * range;
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      int xDiff = x - this.x;
      int yDiff = y - this.y;
      int zDiff = z - this.z;
      return xDiff * xDiff + yDiff * yDiff + zDiff * zDiff <= this.rangeSq;
   }

   @Override
   public double heuristic(int x, int y, int z) {
      int xDiff = x - this.x;
      int yDiff = y - this.y;
      int zDiff = z - this.z;
      return GoalBlock.calculate((double)xDiff, yDiff, (double)zDiff);
   }

   @Override
   public double heuristic() {
      int range = (int)Math.ceil(Math.sqrt((double)this.rangeSq));
      DoubleOpenHashSet maybeAlwaysInside = new DoubleOpenHashSet();
      double minOutside = Double.POSITIVE_INFINITY;

      for (int dx = -range; dx <= range; dx++) {
         for (int dy = -range; dy <= range; dy++) {
            for (int dz = -range; dz <= range; dz++) {
               double h = this.heuristic(this.x + dx, this.y + dy, this.z + dz);
               if (h < minOutside && this.isInGoal(this.x + dx, this.y + dy, this.z + dz)) {
                  maybeAlwaysInside.add(h);
               } else {
                  minOutside = Math.min(minOutside, h);
               }
            }
         }
      }

      double maxInside = Double.NEGATIVE_INFINITY;
      DoubleIterator it = maybeAlwaysInside.iterator();

      while (it.hasNext()) {
         double inside = it.nextDouble();
         if (inside < minOutside) {
            maxInside = Math.max(maxInside, inside);
         }
      }

      return maxInside;
   }

   @Override
   public BlockPos getGoalPos() {
      return new BlockPos(this.x, this.y, this.z);
   }

   // AMCP fork 补丁：原移植版所有 Goal 都没有 equals/hashCode，PathingBehavior 每 tick
   // 用 Object 的 identity 比较目标，跟随/挖矿的 goal 每 tick 重建一次就判定"目标变了"，
   // 路径被重置回起点 —— 表现是撞到障碍就卡死、自动挖矿原地不动。
   // 各 Goal 的 toString 都带全部参数（坐标、半径等），用它做值比较够用。
   @Override
   public boolean equals(Object o) {
      return this == o || (o instanceof GoalNear other && this.toString().equals(other.toString()));
   }

   @Override
   public int hashCode() {
      return this.toString().hashCode();
   }

   @Override
   public String toString() {
      return String.format(
         "GoalNear{x=%s, y=%s, z=%s, rangeSq=%d}",
         SettingsUtil.maybeCensor(this.x),
         SettingsUtil.maybeCensor(this.y),
         SettingsUtil.maybeCensor(this.z),
         this.rangeSq
      );
   }
}
