package com.player2.playerengine.automaton.api.pathing.goals;

public class GoalInverted implements Goal {
   public final Goal origin;

   public GoalInverted(Goal origin) {
      this.origin = origin;
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      return false;
   }

   @Override
   public double heuristic(int x, int y, int z) {
      return -this.origin.heuristic(x, y, z);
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
      return this == o || (o instanceof GoalInverted other && this.toString().equals(other.toString()));
   }

   @Override
   public int hashCode() {
      return this.toString().hashCode();
   }

   @Override
   public String toString() {
      return String.format("GoalInverted{%s}", this.origin.toString());
   }
}
