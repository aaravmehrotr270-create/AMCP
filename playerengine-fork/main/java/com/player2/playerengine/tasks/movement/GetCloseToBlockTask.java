package com.player2.playerengine.tasks.movement;

import com.player2.playerengine.tasks.base.Task;
import net.minecraft.core.BlockPos;

import java.util.Objects;

public class GetCloseToBlockTask extends Task {
   private final BlockPos toApproach;
   private int currentRange;

   public GetCloseToBlockTask(BlockPos toApproach) {
      this.toApproach = toApproach;
   }

   @Override
   protected void onStart() {
      if (this.toApproach == null) {
         this.currentRange = 1;
         return;
      }
      this.currentRange = Math.max(1, this.getCurrentDistance());
   }

   @Override
   protected Task onTick() {
      if (this.toApproach == null) {
         this.stop();
         return null;
      }
      if (this.inRange()) {
         this.currentRange = Math.max(1, this.getCurrentDistance() - 1);
      }

      return new GetWithinRangeOfBlockTask(this.toApproach, this.currentRange);
   }

   @Override
   protected void onStop(Task interruptTask) {
   }

   private int getCurrentDistance() {
      return (int)Math.sqrt(this.controller.getPlayer().blockPosition().distSqr(this.toApproach));
   }

   private boolean inRange() {
      long rangeSq = (long)this.currentRange * (long)this.currentRange;
      return this.controller.getPlayer().blockPosition().distSqr(this.toApproach) <= (double)rangeSq;
   }

   @Override
   protected boolean isEqual(Task other) {
      return other instanceof GetCloseToBlockTask task && Objects.equals(task.toApproach, this.toApproach);
   }

   @Override
   protected String toDebugString() {
      return "Approaching " + (this.toApproach == null ? "null" : this.toApproach.toShortString());
   }
}
