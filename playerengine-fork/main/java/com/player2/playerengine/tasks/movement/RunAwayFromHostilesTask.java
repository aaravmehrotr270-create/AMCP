package com.player2.playerengine.tasks.movement;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.automaton.api.pathing.goals.Goal;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.util.baritone.GoalRunAwayFromEntities;
import com.player2.playerengine.util.helpers.BaritoneHelper;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Skeleton;

public class RunAwayFromHostilesTask extends CustomBaritoneGoalTask {
   private final double distanceToRun;
   private final boolean includeSkeletons;

   public RunAwayFromHostilesTask(double distance, boolean includeSkeletons) {
      this.distanceToRun = distance;
      this.includeSkeletons = includeSkeletons;
   }

   public RunAwayFromHostilesTask(double distance) {
      this(distance, false);
   }

   @Override
   protected Goal newGoal(PlayerEngineController mod) {
      mod.getBaritone().getPathingBehavior().forceCancel();
      return new RunAwayFromHostilesTask.GoalRunAwayFromHostiles(mod, this.distanceToRun);
   }

   @Override
   protected boolean isEqual(Task other) {
      return other instanceof RunAwayFromHostilesTask task ? Math.abs(task.distanceToRun - this.distanceToRun) < 1.0 : false;
   }

   @Override
   protected String toDebugString() {
      return "NIGERUNDAYOO, SUMOOKEYY! distance=" + this.distanceToRun + ", skeletons=" + this.includeSkeletons;
   }

   private class GoalRunAwayFromHostiles extends GoalRunAwayFromEntities {
      public GoalRunAwayFromHostiles(PlayerEngineController mod, double distance) {
         super(mod, distance, false, 0.8);
      }

      @Override
      protected List<Entity> getEntities(PlayerEngineController mod) {
         synchronized (BaritoneHelper.MINECRAFT_LOCK) {
            List<LivingEntity> hostiles = mod.getEntityTracker().getHostiles();
            List<Entity> out = new ArrayList<>(hostiles.size());
            for (int i = 0; i < hostiles.size(); i++) {
               LivingEntity hostile = hostiles.get(i);
               if (RunAwayFromHostilesTask.this.includeSkeletons || !(hostile instanceof Skeleton)) {
                  out.add(hostile);
               }
            }
            return out;
         }
      }
   }
}
