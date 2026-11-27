package com.player2.playerengine.automaton.api.pathing.goals;

import com.player2.playerengine.automaton.api.BaritoneAPI;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.SettingsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

public class GoalXZ implements Goal {
   private static final double SQRT_2 = Math.sqrt(2.0);
   private final int x;
   private final int z;

   public GoalXZ(int x, int z) {
      this.x = x;
      this.z = z;
   }

   public GoalXZ(BetterBlockPos pos) {
      this.x = pos.x;
      this.z = pos.z;
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      return x == this.x && z == this.z;
   }

   @Override
   public double heuristic(int x, int y, int z) {
      int xDiff = x - this.x;
      int zDiff = z - this.z;
      return calculate((double)xDiff, (double)zDiff);
   }

   // AMCP fork 补丁：原移植版所有 Goal 都没有 equals/hashCode，PathingBehavior 每 tick
   // 用 Object 的 identity 比较目标，跟随/挖矿的 goal 每 tick 重建一次就判定"目标变了"，
   // 路径被重置回起点 —— 表现是撞到障碍就卡死、自动挖矿原地不动。
   // 各 Goal 的 toString 都带全部参数（坐标、半径等），用它做值比较够用。
   @Override
   public boolean equals(Object o) {
      return this == o || (o instanceof GoalXZ other && this.toString().equals(other.toString()));
   }

   @Override
   public int hashCode() {
      return this.toString().hashCode();
   }

   @Override
   public String toString() {
      return String.format("GoalXZ{x=%s,z=%s}", SettingsUtil.maybeCensor(this.x), SettingsUtil.maybeCensor(this.z));
   }

   public static double calculate(double xDiff, double zDiff) {
      double x = Math.abs(xDiff);
      double z = Math.abs(zDiff);
      double straight;
      double diagonal;
      if (x < z) {
         straight = z - x;
         diagonal = x;
      } else {
         straight = x - z;
         diagonal = z;
      }

      diagonal *= SQRT_2;
      return (diagonal + straight) * BaritoneAPI.getGlobalSettings().costHeuristic.get();
   }

   public static GoalXZ fromDirection(Vec3 origin, float yaw, double distance) {
      float theta = (float)Math.toRadians((double)yaw);
      double x = origin.x - (double)Mth.sin(theta) * distance;
      double z = origin.z + (double)Mth.cos(theta) * distance;
      return new GoalXZ(Mth.floor(x), Mth.floor(z));
   }

   public int getX() {
      return this.x;
   }

   public int getZ() {
      return this.z;
   }
}
