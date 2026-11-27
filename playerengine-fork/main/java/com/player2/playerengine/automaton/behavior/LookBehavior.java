package com.player2.playerengine.automaton.behavior;

import com.google.common.base.Preconditions;
import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.api.behavior.ILookBehavior;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.utils.InputOverrideHandler;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nullable;

public final class LookBehavior extends Behavior implements ILookBehavior {
   public static final float MAX_BODY_HEAD_OFFSET_DEGREES = 50.0F;
   private static final float MAX_SMOOTH_YAW_STEP_DEGREES = 45.0F;
   private static final float MAX_SPRINT_PATHING_YAW_STEP_DEGREES = 90.0F;
   private static final float MAX_SMOOTH_PITCH_STEP_DEGREES = 30.0F;
   private Rotation target;
   private Rotation secondaryTarget;
   private boolean force;

   public LookBehavior(Baritone baritone) {
      super(baritone);
   }

   @Override
   public void updateSecondaryTarget(Rotation target) {
      this.secondaryTarget = target;
   }

   @Override
   public void updateTarget(Rotation target, boolean force) {
      this.target = target;
      if (!force) {
         double rand = Math.random() - 0.5;
         if (Math.abs(rand) < 0.1) {
            rand *= 4.0;
         }

         this.target = new Rotation(this.target.getYaw() + (float)(rand * this.baritone.settings().randomLooking113.get()), this.target.getPitch());
      }

      this.force = force;
   }

   @Override
   public void onTickServer() {
      if (this.target != null || this.secondaryTarget != null) {
         this.updateLook(this.target, this.force, this.secondaryTarget);
      }

      this.target = null;
      this.secondaryTarget = null;
      this.force = false;
   }

   @Contract("null, true,  -> fail; null, , null -> fail")
   private void updateLook(@Nullable Rotation primaryTarget, boolean forcePrimary, @Nullable Rotation secondaryTarget) {
      Preconditions.checkArgument(primaryTarget != null || !forcePrimary);
      Preconditions.checkArgument(primaryTarget != null || secondaryTarget != null);
      Rotation actualTarget;
      if (!forcePrimary && !this.baritone.getInputOverrideHandler().isInputForcedDown(Input.SPRINT)) {
         actualTarget = this.getActualTarget(primaryTarget, secondaryTarget);
         if (actualTarget == null) {
            return;
         }
      } else {
         actualTarget = primaryTarget;
      }

      assert actualTarget != null;

      LivingEntity entity = this.ctx.entity();
      boolean freeLook = this.baritone.settings().freeLook.get();
      boolean sprintPathing = !forcePrimary
         && this.baritone.getPathingBehavior().isPathing()
         && (this.baritone.getInputOverrideHandler().isInputForcedDown(Input.SPRINT) || entity.isSprinting());
      double lookScrambleFactor = effectiveLookScramble(this.baritone.settings().randomLooking.get(), forcePrimary);
      updateLook(entity, actualTarget, lookScrambleFactor, shouldNudgePitch(forcePrimary, freeLook), forcePrimary, sprintPathing);
   }

   static double effectiveLookScramble(double configured, boolean forcePrimary) {
      return forcePrimary ? 0.0 : configured;
   }

   static boolean shouldNudgePitch(boolean forcePrimary, boolean freeLook) {
      return !forcePrimary && !freeLook;
   }

   private static void updateLook(LivingEntity entity, Rotation target, double lookScrambleFactor,
                                  boolean nudgePitch, boolean forcePrimary, boolean sprintPathing) {
      float oldPitch = entity.getXRot();
      float desiredPitch = target.getPitch();
      float scrambleYaw = (float)((Math.random() - 0.5) * lookScrambleFactor);
      float scramblePitch = (float)((Math.random() - 0.5) * lookScrambleFactor);
      float targetYaw = Mth.wrapDegrees(target.getYaw() + scrambleYaw);
      float targetPitch = Mth.clamp(desiredPitch + scramblePitch, -90.0F, 90.0F);
      float maxYawStep = forcePrimary ? 0.0F : (sprintPathing ? MAX_SPRINT_PATHING_YAW_STEP_DEGREES : MAX_SMOOTH_YAW_STEP_DEGREES);
      float maxPitchStep = forcePrimary ? 0.0F : MAX_SMOOTH_PITCH_STEP_DEGREES;
      applyEntityRotation(entity, targetYaw, targetPitch, maxYawStep, maxPitchStep);
      float finalPitch = levelAdjustedPitch(oldPitch, desiredPitch, entity.getXRot(), nudgePitch);
      entity.setXRot(Mth.clamp(finalPitch, -90.0F, 90.0F));
   }

   /**
    * Applies yaw/pitch while keeping head rotation synchronized and clamping torso
    * lag within {@link #MAX_BODY_HEAD_OFFSET_DEGREES} so the head never twists
    * 180 degrees relative to the body.
    */
   public static void applyEntityRotation(LivingEntity entity, float yaw, float pitch,
                                          float maxYawStep, float maxPitchStep) {
      if (entity == null) return;
      float targetYaw = Mth.wrapDegrees(yaw);
      float currentYaw = Mth.wrapDegrees(entity.getYRot());
      float nextYaw;
      if (maxYawStep > 0.0F) {
         float delta = Mth.wrapDegrees(targetYaw - currentYaw);
         nextYaw = Mth.wrapDegrees(currentYaw + Mth.clamp(delta, -maxYawStep, maxYawStep));
      } else {
         nextYaw = targetYaw;
      }

      float targetPitch = Mth.clamp(pitch, -90.0F, 90.0F);
      float currentPitch = entity.getXRot();
      float nextPitch;
      if (maxPitchStep > 0.0F) {
         float pitchDelta = targetPitch - currentPitch;
         nextPitch = Mth.clamp(currentPitch + Mth.clamp(pitchDelta, -maxPitchStep, maxPitchStep), -90.0F, 90.0F);
      } else {
         nextPitch = targetPitch;
      }

      entity.setYRot(nextYaw);
      entity.setXRot(nextPitch);
      entity.setYHeadRot(nextYaw);
      alignBodyRot(entity, nextYaw);
   }

   /** Pulls body yaw toward head yaw and enforces the anatomical neck twist limit. */
   public static void alignBodyRot(LivingEntity entity, float yaw) {
      if (entity == null) return;
      float wrappedYaw = Mth.wrapDegrees(yaw);
      float bodyDelta = Mth.wrapDegrees(wrappedYaw - entity.yBodyRot);
      float nextBody = Mth.wrapDegrees(entity.yBodyRot + bodyDelta * 0.4F);
      float remaining = Mth.wrapDegrees(wrappedYaw - nextBody);
      if (Math.abs(remaining) > MAX_BODY_HEAD_OFFSET_DEGREES) {
         nextBody = Mth.wrapDegrees(wrappedYaw - Math.signum(remaining) * MAX_BODY_HEAD_OFFSET_DEGREES);
      }
      entity.setYBodyRot(nextBody);
   }

   static float levelAdjustedPitch(float oldPitch, float desiredPitch, float resultingPitch, boolean nudgePitch) {
      if (desiredPitch == oldPitch && nudgePitch) {
         if (resultingPitch < -20.0F) {
            return resultingPitch + 1.0F;
         }

         if (resultingPitch > 10.0F) {
            return resultingPitch - 1.0F;
         }
      }

      return resultingPitch;
   }

   @Nullable
   private Rotation getActualTarget(@Nullable Rotation primaryTarget, @Nullable Rotation secondaryTarget) {
      if (this.baritone.settings().freeLook.get()) {
         updateControlsToMatch(this.baritone.getInputOverrideHandler(), primaryTarget, this.ctx.entity().getYRot());
         return null;
      } else if (secondaryTarget != null) {
         updateControlsToMatch(this.baritone.getInputOverrideHandler(), primaryTarget, secondaryTarget.getYaw());
         return secondaryTarget;
      } else {
         return primaryTarget;
      }
   }

   public void pig() {
      if (this.target != null) {
         applyEntityRotation(this.ctx.entity(), this.target.getYaw(), this.ctx.entity().getXRot(), 0.0F, 0.0F);
      }
   }

   private static void updateControlsToMatch(InputOverrideHandler inputs, Rotation target, float actualYaw) {
      if (target != null && inputs.isInputForcedDown(Input.MOVE_FORWARD)) {
         float desiredYaw = Mth.wrapDegrees(target.getYaw());
         float yawDifference = Mth.degreesDifference(actualYaw, desiredYaw);
         float absoluteDifference = Math.abs(yawDifference);
         if (absoluteDifference >= 89.0F) {
            inputs.setInputForceState(Input.MOVE_FORWARD, false);
            if (absoluteDifference >= 91.0F) {
               inputs.setInputForceState(Input.MOVE_BACK, true);
            }
         }

         if (absoluteDifference >= 1.0F && absoluteDifference <= 179.0F) {
            if (yawDifference > 0.0F) {
               inputs.setInputForceState(Input.MOVE_RIGHT, true);
            } else {
               inputs.setInputForceState(Input.MOVE_LEFT, true);
            }
         }
      }
   }
}
