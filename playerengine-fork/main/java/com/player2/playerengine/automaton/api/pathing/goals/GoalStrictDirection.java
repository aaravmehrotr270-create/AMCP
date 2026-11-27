package com.player2.playerengine.automaton.api.pathing.goals;

import com.player2.playerengine.automaton.api.utils.SettingsUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

public class GoalStrictDirection implements Goal {
   public final int x;
   public final int y;
   public final int z;
   public final int dx;
   public final int dz;

   public GoalStrictDirection(BlockPos origin, Direction direction) {
      this.x = origin.getX();
      this.y = origin.getY();
      this.z = origin.getZ();
      this.dx = direction.getStepX();
      this.dz = direction.getStepZ();
      if (this.dx == 0 && this.dz == 0) {
         throw new IllegalArgumentException(direction + "");
      }
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      return false;
   }

   @Override
   public double heuristic(int x, int y, int z) {
      int distanceFromStartInDesiredDirection = (x - this.x) * this.dx + (z - this.z) * this.dz;
      int distanceFromStartInIncorrectDirection = Math.abs((x - this.x) * this.dz) + Math.abs((z - this.z) * this.dx);
      int verticalDistanceFromStart = Math.abs(y - this.y);
      double heuristic = (double)(-distanceFromStartInDesiredDirection * 100);
      heuristic += (double)(distanceFromStartInIncorrectDirection * 1000);
      return heuristic + (double)(verticalDistanceFromStart * 1000);
   }

   @Override
   public double heuristic() {
      return Double.NEGATIVE_INFINITY;
   }

   // AMCP fork 补丁：原移植版所有 Goal 都没有 equals/hashCode，PathingBehavior 每 tick
   // 用 Object 的 identity 比较目标，跟随/挖矿的 goal 每 tick 重建一次就判定"目标变了"，
   // 路径被重置回起点 —— 表现是撞到障碍就卡死、自动挖矿原地不动。
   // 各 Goal 的 toString 都带全部参数（坐标、半径等），用它做值比较够用。
   @Override
   public boolean equals(Object o) {
      return this == o || (o instanceof GoalStrictDirection other && this.toString().equals(other.toString()));
   }

   @Override
   public int hashCode() {
      return this.toString().hashCode();
   }

   @Override
   public String toString() {
      return String.format(
         "GoalStrictDirection{x=%s, y=%s, z=%s, dx=%s, dz=%s}",
         SettingsUtil.maybeCensor(this.x),
         SettingsUtil.maybeCensor(this.y),
         SettingsUtil.maybeCensor(this.z),
         SettingsUtil.maybeCensor(this.dx),
         SettingsUtil.maybeCensor(this.dz)
      );
   }
}
