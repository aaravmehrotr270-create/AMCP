package com.player2.playerengine.chains;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.TaskCatalogue;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.tasks.base.ITaskOverridesGrounded;
import com.player2.playerengine.tasks.base.TaskRunner;
import com.player2.playerengine.tasks.movement.MLGBucketTask;
import com.player2.playerengine.util.helpers.LookHelper;
import com.player2.playerengine.util.time.TimerGame;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext.Fluid;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

public class MLGBucketFallChain extends SingleTaskChain implements ITaskOverridesGrounded {
   private final TimerGame tryCollectWaterTimer = new TimerGame(4.0);
   private final TimerGame pickupRepeatTimer = new TimerGame(0.25);
   private MLGBucketTask lastMLG = null;
   private boolean wasPickingUp = false;
   private boolean doingChorusFruit = false;
   /** Position of the block we placed this fall, tracked independently of the
    *  task object (which can be replaced mid-fall). */
   private BlockPos pendingCushion = null;
   private long recoverDeadline = 0L;

   public MLGBucketFallChain(TaskRunner runner) {
      super(runner);
   }

   @Override
   protected void onTaskFinish(PlayerEngineController mod) {
   }

   private static boolean isPlannedBaritoneClutchFall(PlayerEngineController mod) {
      if (mod == null || mod.getBaritone() == null) {
         return false;
      }
      var exec = mod.getBaritone().getPathingBehavior().getCurrent();
      if (exec == null) {
         return false;
      }
      var path = exec.getPath();
      int idx = exec.getPosition();
      if (path == null || idx < 0 || idx >= path.movements().size()) {
         return false;
      }
      return path.movements().get(idx) instanceof com.player2.playerengine.automaton.pathing.movement.movements.MovementFall mf
         && mf.isPlannedClutchFall();
   }

   @Override
   public float getPriority() {
      if (!PlayerEngineController.inGame()) {
         return Float.NEGATIVE_INFINITY;
      }
      PlayerEngineController mod = this.controller;
      if (this.pendingCushion == null && isPlannedBaritoneClutchFall(mod)) {
         return Float.NEGATIVE_INFINITY;
      }
      if (this.isFalling(mod)) {
         // The task itself places at most once per fall (placedOnce) and refuses
         // to place where a water/slime/honey cushion already exists, so
         // bouncing on our own cushion never stacks blocks.
         this.setTask(new MLGBucketTask());
         this.lastMLG = (MLGBucketTask)this.mainTask;
         if (this.pendingCushion == null && this.lastMLG.getWaterPlacedPos() != null) {
            this.pendingCushion = this.lastMLG.getWaterPlacedPos();
            this.recoverDeadline = mod.getWorld().getGameTime() + 120L;
         }
         return 100.0F;
      }

      // Catch a placement made on the tick just before landing (the task ticks
      // after this method, so the falling branch above may not have seen it).
      if (this.pendingCushion == null && this.lastMLG != null
            && this.lastMLG.getWaterPlacedPos() != null) {
         this.pendingCushion = this.lastMLG.getWaterPlacedPos();
         this.recoverDeadline = mod.getWorld().getGameTime() + 120L;
      }

      // Post-landing recovery: only the water bucket comes back. A slime/hay/
      // cobweb cushion is left in place — breaking it while the body is still
      // bouncing re-triggers the rescue and loops (observed on a real client).
      if (this.pendingCushion != null) {
         if (mod.getWorld().getGameTime() > this.recoverDeadline) {
            this.pendingCushion = null;
         } else {
            BlockPos placed = this.pendingCushion;
            if (isWaterOrWaterlogged(mod, placed) && mod.getItemStorage().hasItem(Items.BUCKET)
                  && placed.closerToCenterThan(mod.getPlayer().position(), 5.5)) {
               return this.pickUpWater(mod, placed);
            }
            if (!isWaterOrWaterlogged(mod, placed)) {
               // Already scooped up (or the water drained): done.
               this.pendingCushion = null;
            }
         }
      }

      if (this.wasPickingUp) {
         this.wasPickingUp = false;
      }

      if (mod.getPlayer().hasEffect(MobEffects.LEVITATION)
         && ((MobEffectInstance)mod.getPlayer().getActiveEffectsMap().get(MobEffects.LEVITATION)).getDuration() <= 70
         && mod.getItemStorage().hasItemInventoryOnly(Items.CHORUS_FRUIT)
         && !mod.getItemStorage().hasItemInventoryOnly(Items.WATER_BUCKET)) {
         this.doingChorusFruit = true;
         mod.getSlotHandler().forceEquipItem(Items.CHORUS_FRUIT);
         mod.getInputControls().hold(Input.CLICK_RIGHT);
         mod.getExtraBaritoneSettings().setInteractionPaused(true);
      } else if (this.doingChorusFruit) {
         this.doingChorusFruit = false;
         mod.getInputControls().release(Input.CLICK_RIGHT);
         mod.getExtraBaritoneSettings().setInteractionPaused(false);
      }

      return Float.NEGATIVE_INFINITY;
   }

   /**
    * Pick the source back up. BucketItem.use raycasts with SOURCE_ONLY, so this
    * works even though the tab-target OUTLINE ray path (BlockPlaceHelper) is
    * fragile around fluids and never fires on a water block.
    */
   private float pickUpWater(PlayerEngineController mod, BlockPos placed) {
      var ctx = mod.getBaritone().getEntityContext();
      Vec3 eyes = ctx.entity().getEyePosition(1.0F);
      BlockState placedState = mod.getWorld().getBlockState(placed);
      double aimY = placedState.getBlock() == Blocks.WATER ? placed.getY() + 0.5 : placed.getY() + 0.25;
      Vec3 center = new Vec3(placed.getX() + 0.5, aimY, placed.getZ() + 0.5);
      if (eyes.distanceTo(center) > ctx.playerController().getBlockReachDistance()) {
         this.setTask(TaskCatalogue.getItemTask(Items.WATER_BUCKET, 1));
         return 60.0F;
      }
      mod.getBehaviour().push();
      try {
         mod.getBehaviour().setRayTracingFluidHandling(Fluid.SOURCE_ONLY);
         // Aim straight at the source (no OUTLINE raycast): a water block never
         // shows up in the tab-target ray, and on snow the body stands inside
         // the source, so the old "look at the up face" reach found nothing.
         mod.getBaritone().getLookBehavior().updateTarget(
               RotationUtils.calcRotationFromVec3d(eyes, center), true);
         if (mod.getSlotHandler().forceEquipItem(Items.BUCKET) && this.pickupRepeatTimer.elapsed()) {
            this.pickupRepeatTimer.reset();
            ctx.playerController().processRightClick(ctx.entity(), ctx.world(), InteractionHand.MAIN_HAND);
            this.wasPickingUp = true;
         }
      } finally {
         mod.getBehaviour().pop();
      }
      return 60.0F;
   }

   @Override
   public String getName() {
      return "MLG Water Bucket Fall Chain";
   }

   @Override
   public boolean isActive() {
      return true;
   }

   public boolean doneMLG() {
      return this.pendingCushion == null;
   }

   public boolean isChorusFruiting() {
      return this.doingChorusFruit;
   }

   private static boolean isWaterOrWaterlogged(PlayerEngineController mod, BlockPos pos) {
      BlockState state = mod.getWorld().getBlockState(pos);
      if (state.getBlock() == Blocks.WATER) {
         return true;
      }
      return state.hasProperty(BlockStateProperties.WATERLOGGED)
            && state.getValue(BlockStateProperties.WATERLOGGED);
   }

   public boolean isFalling(PlayerEngineController mod) {
      if (!mod.getModSettings().shouldAutoMLGBucket()) {
         return false;
      } else if (!mod.getPlayer().isSwimming() && !mod.getPlayer().isInWater() && !mod.getPlayer().onGround() && !mod.getPlayer().onClimbable()) {
         double ySpeed = mod.getPlayer().getDeltaMovement().y;
         return ySpeed < -0.7 || (mod.getPlayer().fallDistance > 3.0F && ySpeed < -0.35);
      } else {
         return false;
      }
   }
}
