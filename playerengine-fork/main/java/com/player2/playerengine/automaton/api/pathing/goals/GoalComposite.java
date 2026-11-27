package com.player2.playerengine.automaton.api.pathing.goals;

import java.util.Arrays;
import java.util.List;

public class GoalComposite implements Goal {
   private final Goal[] goals;

   public GoalComposite(Goal... goals) {
      this.goals = goals;
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      for (Goal goal : this.goals) {
         if (goal.isInGoal(x, y, z)) {
            return true;
         }
      }

      return false;
   }

   @Override
   public double heuristic(int x, int y, int z) {
      double min = Double.MAX_VALUE;

      for (Goal g : this.goals) {
         min = Math.min(min, g.heuristic(x, y, z));
      }

      return min;
   }

   @Override
   public double heuristic() {
      double min = Double.MAX_VALUE;

      for (Goal g : this.goals) {
         min = Math.min(min, g.heuristic());
      }

      return min;
   }

   @Override
   public boolean prefersCompletePathWithinLocalRange() {
      for (Goal g : this.goals) {
         if (g.prefersCompletePathWithinLocalRange()) {
            return true;
         }
      }
      return false;
   }

   @Override
   public double localSearchEstimate(int x, int y, int z) {
      double min = Double.MAX_VALUE;
      for (Goal g : this.goals) {
         if (g.prefersCompletePathWithinLocalRange()) {
            min = Math.min(min, g.localSearchEstimate(x, y, z));
         }
      }
      return min == Double.MAX_VALUE ? this.heuristic(x, y, z) : min;
   }

   // AMCP fork 补丁：见 GoalNear 里的说明。这里额外做顺序无关比较 ——
   // MineProcess 每次 rescan 会重建 goals 数组，顺序可能变；顺序一变压根不算目标变了，
   // 不该把已经算好的路径扔掉重算（日志里那种"10.7 格 → 5.8 格 → 15 格"反复重算就是这么来的）。
   @Override
   public boolean equals(Object o) {
      if (this == o) {
         return true;
      }
      if (!(o instanceof GoalComposite other) || this.goals.length != other.goals.length) {
         return false;
      }
      List<String> mine = Arrays.stream(this.goals).map(Object::toString).sorted().toList();
      List<String> theirs = Arrays.stream(other.goals).map(Object::toString).sorted().toList();
      return mine.equals(theirs);
   }

   @Override
   public int hashCode() {
      return Arrays.stream(this.goals).map(Object::toString).sorted().toList().hashCode();
   }

   @Override
   public String toString() {
      return "GoalComposite" + Arrays.toString(this.goals);
   }

   public Goal[] goals() {
      return this.goals;
   }
}
