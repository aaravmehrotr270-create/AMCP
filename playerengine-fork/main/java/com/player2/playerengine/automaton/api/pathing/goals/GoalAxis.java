package com.player2.playerengine.automaton.api.pathing.goals;

import com.player2.playerengine.automaton.api.BaritoneAPI;

public class GoalAxis implements Goal {
   private static final double SQRT_2_OVER_2 = Math.sqrt(2.0) / 2.0;
   private final int targetHeight;

   public GoalAxis(int targetHeight) {
      this.targetHeight = targetHeight;
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      return y == this.targetHeight && (x == 0 || z == 0 || Math.abs(x) == Math.abs(z));
   }

   @Override
   public double heuristic(int x0, int y, int z0) {
      int x = Math.abs(x0);
      int z = Math.abs(z0);
      int shrt = Math.min(x, z);
      int lng = Math.max(x, z);
      int diff = lng - shrt;
      double flatAxisDistance = Math.min((double)x, Math.min((double)z, (double)diff * SQRT_2_OVER_2));
      return flatAxisDistance * BaritoneAPI.getGlobalSettings().costHeuristic.get() + GoalYLevel.calculate(BaritoneAPI.getGlobalSettings().axisHeight.get(), y);
   }

   // AMCP fork 补丁：原移植版所有 Goal 都没有 equals/hashCode，PathingBehavior 每 tick
   // 用 Object 的 identity 比较目标，跟随/挖矿的 goal 每 tick 重建一次就判定"目标变了"，
   // 路径被重置回起点 —— 表现是撞到障碍就卡死、自动挖矿原地不动。
   // 各 Goal 的 toString 都带全部参数（坐标、半径等），用它做值比较够用。
   @Override
   public boolean equals(Object o) {
      return this == o || (o instanceof GoalAxis other && this.toString().equals(other.toString()));
   }

   @Override
   public int hashCode() {
      return this.toString().hashCode();
   }

   @Override
   public String toString() {
      return "GoalAxis";
   }
}
