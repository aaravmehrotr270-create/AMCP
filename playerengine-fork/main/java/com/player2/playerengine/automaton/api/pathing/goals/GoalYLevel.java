package com.player2.playerengine.automaton.api.pathing.goals;

import com.player2.playerengine.automaton.api.pathing.movement.ActionCosts;
import com.player2.playerengine.automaton.api.utils.SettingsUtil;

public class GoalYLevel implements Goal, ActionCosts {
   public final int level;

   public GoalYLevel(int level) {
      this.level = level;
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      return y == this.level;
   }

   @Override
   public double heuristic(int x, int y, int z) {
      return calculate(this.level, y);
   }

   public static double calculate(int goalY, int currentY) {
      if (currentY > goalY) {
         return FALL_N_BLOCKS_COST[2] / 2.0 * (double)(currentY - goalY);
      } else {
         return currentY < goalY ? (double)(goalY - currentY) * JUMP_ONE_BLOCK_COST : 0.0;
      }
   }

   // AMCP fork 补丁：原移植版所有 Goal 都没有 equals/hashCode，PathingBehavior 每 tick
   // 用 Object 的 identity 比较目标，跟随/挖矿的 goal 每 tick 重建一次就判定"目标变了"，
   // 路径被重置回起点 —— 表现是撞到障碍就卡死、自动挖矿原地不动。
   // 各 Goal 的 toString 都带全部参数（坐标、半径等），用它做值比较够用。
   @Override
   public boolean equals(Object o) {
      return this == o || (o instanceof GoalYLevel other && this.toString().equals(other.toString()));
   }

   @Override
   public int hashCode() {
      return this.toString().hashCode();
   }

   @Override
   public String toString() {
      return String.format("GoalYLevel{y=%s}", SettingsUtil.maybeCensor(this.level));
   }
}
