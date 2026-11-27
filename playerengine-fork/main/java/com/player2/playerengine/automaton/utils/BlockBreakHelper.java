package com.player2.playerengine.automaton.utils;

import com.player2.playerengine.automaton.api.entity.LivingEntityHungerManager;
import com.player2.playerengine.automaton.api.utils.IEntityContext;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.behavior.LookBehavior;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.HitResult.Type;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public final class BlockBreakHelper {
   private static final int MISSED_TRACE_GRACE_TICKS = 8;
   private final IEntityContext ctx;
   @Nullable
   private BlockPos lastPos;
   @Nullable
   private BlockPos lockedTarget;
   private int missedTraceTicks;

   BlockBreakHelper(IEntityContext ctx) {
      this.ctx = ctx;
   }

   public void setLockedTarget(@Nullable BlockPos target) {
      this.lockedTarget = target == null ? null : target.immutable();
   }

   public void clearLockedTarget() {
      this.lockedTarget = null;
   }

   public void stopBreakingBlock() {
      if (this.ctx.entity() != null && this.lastPos != null) {
         if (!this.ctx.playerController().hasBrokenBlock()) {
            this.ctx.playerController().setHittingBlock(true);
         }

         this.ctx.playerController().resetBlockRemoving();
         this.lastPos = null;
      }
      this.lockedTarget = null;
      this.missedTraceTicks = 0;
   }

   public void tick(boolean isLeftClick) {
      HitResult trace = this.ctx.objectMouseOver();
      boolean isBlockTrace = trace != null && trace.getType() == Type.BLOCK;
      if (isLeftClick && this.lockedTarget != null) {
         if (this.ctx.entity() == null
            || this.ctx.world() == null
            || this.ctx.world().isEmptyBlock(this.lockedTarget)
            || this.ctx.entity().getEyePosition().distanceToSqr(Vec3.atCenterOf(this.lockedTarget)) > 25.0) {
            this.stopBreakingBlock();
            return;
         }
         if (isBlockTrace && ((BlockHitResult)trace).getBlockPos().equals(this.lockedTarget)) {
            this.damageBlock(this.lockedTarget, ((BlockHitResult)trace).getDirection());
            return;
         }
         Optional<Rotation> reaim = RotationUtils.reachable(
            this.ctx.entity(), this.lockedTarget, this.ctx.playerController().getBlockReachDistance()
         );
         if (reaim.isPresent()) {
            LookBehavior.applyEntityRotation(this.ctx.entity(), reaim.get().getYaw(), reaim.get().getPitch(), 0.0F, 0.0F);
            trace = this.ctx.objectMouseOver();
            isBlockTrace = trace != null && trace.getType() == Type.BLOCK;
            if (isBlockTrace && ((BlockHitResult)trace).getBlockPos().equals(this.lockedTarget)) {
               this.damageBlock(this.lockedTarget, ((BlockHitResult)trace).getDirection());
               return;
            }
            Vec3 eye = this.ctx.entity().getEyePosition();
            Direction face = Direction.getNearest(
               eye.x - ((double)this.lockedTarget.getX() + 0.5),
               eye.y - ((double)this.lockedTarget.getY() + 0.5),
               eye.z - ((double)this.lockedTarget.getZ() + 0.5)
            );
            this.damageBlock(this.lockedTarget, face);
            return;
         }
         Rotation aim = RotationUtils.calcRotationFromVec3d(
            this.ctx.entity().getEyePosition(),
            Vec3.atCenterOf(this.lockedTarget),
            new Rotation(this.ctx.entity().getYRot(), this.ctx.entity().getXRot())
         );
         LookBehavior.applyEntityRotation(this.ctx.entity(), aim.getYaw(), aim.getPitch(), 0.0F, 0.0F);
         if (this.lockedTarget.equals(this.lastPos) && ++this.missedTraceTicks <= MISSED_TRACE_GRACE_TICKS) {
            return;
         }
         if (this.lastPos != null) {
            this.stopBreakingBlock();
         }
         return;
      }
      if (isLeftClick && isBlockTrace) {
         this.damageBlock(((BlockHitResult)trace).getBlockPos(), ((BlockHitResult)trace).getDirection());
      } else if (this.lastPos != null) {
         boolean holdGrace = isLeftClick
            && this.ctx.entity() != null
            && this.ctx.world() != null
            && !this.ctx.world().isEmptyBlock(this.lastPos)
            && this.ctx.entity().getEyePosition().distanceToSqr(Vec3.atCenterOf(this.lastPos)) <= 25.0
            && ++this.missedTraceTicks <= MISSED_TRACE_GRACE_TICKS;
         if (!holdGrace) {
            this.stopBreakingBlock();
            this.lastPos = null;
            this.missedTraceTicks = 0;
         }
      }
   }

   private void damageBlock(BlockPos pos, Direction direction) {
      this.missedTraceTicks = 0;
      if (!Objects.equals(this.lastPos, pos)) {
         this.ctx.playerController().clickBlock(pos, direction);
         this.ctx.entity().swing(InteractionHand.MAIN_HAND);
      }

      if (this.ctx.playerController().onPlayerDamageBlock(pos, direction)) {
         this.ctx.entity().swing(InteractionHand.MAIN_HAND);
         if (this.ctx.world().isEmptyBlock(pos)) {
            LivingEntityHungerManager hm = this.ctx.hungerManager();
            if (hm != null) {
               hm.addExhaustion(0.005F);
            }
         }
      }

      this.ctx.playerController().setHittingBlock(false);
      this.lastPos = pos.immutable();
   }
}
