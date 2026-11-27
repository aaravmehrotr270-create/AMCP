package com.player2.playerengine.tasks.construction;

import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.pathing.goals.GoalNear;
import com.player2.playerengine.automaton.api.process.ICustomGoalProcess;
import com.player2.playerengine.automaton.api.utils.IEntityContext;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.tasks.base.ITaskRequiresGrounded;
import com.player2.playerengine.tasks.base.Task;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.BlockPos;

public class DestroyBlockTask extends Task implements ITaskRequiresGrounded {
   private final BlockPos pos;
   private BlockPos activeClearTarget;
   private BlockPos goalTarget;
   private boolean isClear;
   private boolean goalStarted;
   private int clearRestarts;
   private int directBreakTicks;

   public DestroyBlockTask(BlockPos pos) {
      this.pos = pos;
   }

   public boolean hasExceededRestarts() {
      return this.clearRestarts >= 4;
   }

   @Override
   protected void onStart() {
      this.isClear = false;
      this.goalStarted = false;
      this.goalTarget = null;
      this.clearRestarts = 0;
      this.directBreakTicks = 0;
      this.activeClearTarget = this.selectClearTarget();
   }

   private BlockPos selectClearTarget() {
      var baritone = this.controller.getBaritone();
      var entity = baritone.getEntityContext().entity();
      double reach = baritone.getEntityContext().playerController().getBlockReachDistance();
      Optional<BlockPos> occluder = RotationUtils.findOccludingBreakableBlock(
         entity, this.pos, reach, baritone.settings().blocksToAvoidBreaking.get()
      );
      return occluder.orElse(this.pos);
   }

   private void stopCustomGoal(IBaritone baritone) {
      ICustomGoalProcess customGoal = baritone.getCustomGoalProcess();
      if (this.goalStarted && customGoal.isActive()) {
         customGoal.onLostControl();
      }
      this.goalStarted = false;
      this.goalTarget = null;
   }

   @Override
   protected Task onTick() {
      IBaritone baritone = this.controller.getBaritone();
      if (this.controller.getWorld().isEmptyBlock(this.pos)) {
         baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_LEFT, false);
         this.stopCustomGoal(baritone);
         this.isClear = true;
         return null;
      }

      if (this.hasExceededRestarts()) {
         baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_LEFT, false);
         this.stopCustomGoal(baritone);
         this.setDebugState("Too many clear restarts on block.");
         return null;
      }

      BlockPos nextTarget = this.selectClearTarget();
      if (!Objects.equals(nextTarget, this.activeClearTarget)) {
         this.activeClearTarget = nextTarget;
         this.directBreakTicks = 0;
      }

      IEntityContext entityCtx = baritone.getEntityContext();
      Optional<Rotation> rot = RotationUtils.reachable(entityCtx, this.activeClearTarget);
      if (rot.isPresent()) {
         this.stopCustomGoal(baritone);
         baritone.getLookBehavior().updateTarget(rot.get(), true);
         if (!entityCtx.entity().isInWater() && !entityCtx.entity().isInLava()) {
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
         }
         MovementHelper.switchToBestToolFor(entityCtx, this.controller.getWorld().getBlockState(this.activeClearTarget));
         if (entityCtx.isLookingAt(this.activeClearTarget) || entityCtx.entityRotations().isReallyCloseTo(rot.get())) {
            baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_LEFT, true);
         } else {
            baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_LEFT, false);
         }
         this.directBreakTicks++;
         if (this.directBreakTicks > 100) {
            this.directBreakTicks = 0;
            this.clearRestarts++;
            baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_LEFT, false);
            this.goalStarted = true;
            this.goalTarget = this.activeClearTarget;
            baritone.getCustomGoalProcess().setGoalAndPath(new GoalNear(this.activeClearTarget, 1));
         }
         this.setDebugState("Breaking block directly without builder process.");
         return null;
      }

      baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_LEFT, false);
      this.directBreakTicks = 0;
      ICustomGoalProcess customGoal = baritone.getCustomGoalProcess();
      if (!customGoal.isActive() || !Objects.equals(this.goalTarget, this.activeClearTarget)) {
         if (this.goalStarted && !customGoal.isActive()) {
            this.clearRestarts++;
            if (this.hasExceededRestarts()) {
               this.setDebugState("Too many clear restarts on block.");
               return null;
            }
         }
         int radius = this.clearRestarts % 2 == 1 ? 1 : 3;
         this.goalStarted = true;
         this.goalTarget = this.activeClearTarget;
         customGoal.setGoalAndPath(new GoalNear(this.activeClearTarget, radius));
      }
      this.setDebugState("Approaching block to break.");
      return null;
   }

   @Override
   protected void onStop(Task interruptTask) {
      IBaritone baritone = this.controller.getBaritone();
      baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_LEFT, false);
      this.stopCustomGoal(baritone);
   }

   @Override
   public boolean isFinished() {
      return this.controller.getWorld().isEmptyBlock(this.pos);
   }

   @Override
   protected boolean isEqual(Task other) {
      return other instanceof DestroyBlockTask task ? Objects.equals(task.pos, this.pos) : false;
   }

   @Override
   protected String toDebugString() {
      return "Destroying block at " + this.pos.toShortString();
   }
}
