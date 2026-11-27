package com.player2.playerengine.automaton.pathing.movement.movements;

import com.player2.playerengine.PlayerEngine;
import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.automaton.api.pathing.movement.MovementStatus;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.api.utils.VecUtils;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.behavior.InventoryBehavior;
import com.player2.playerengine.automaton.pathing.movement.CalculationContext;
import com.player2.playerengine.automaton.pathing.movement.Movement;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.pathing.movement.MovementState;
import com.player2.playerengine.automaton.utils.pathing.MutableMoveResult;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.WaterFluid;
import net.minecraft.world.phys.Vec3;

public class MovementFall extends Movement {
   private CalculationContext.FallClutchType activeClutch = CalculationContext.FallClutchType.NONE;
   private boolean clutchResolved = false;
   private boolean clutchPlaced = false;
   private boolean landedOnCushion = false;

   public MovementFall(IBaritone baritone, BetterBlockPos src, BetterBlockPos dest) {
      super(baritone, src, dest, buildPositionsToBreak(src, dest));
   }

   @Override
   public void reset() {
      super.reset();
      this.activeClutch = CalculationContext.FallClutchType.NONE;
      this.clutchResolved = false;
      this.clutchPlaced = false;
      this.landedOnCushion = false;
   }

   public boolean isPlannedClutchFall() {
      if (!this.clutchResolved && this.ctx != null && this.ctx.world() != null) {
         BlockState destState = this.ctx.world().getBlockState(this.dest);
         boolean destHasCushion = destState.getFluidState().getType() instanceof WaterFluid
            || isSolidCushionBlock(destState)
            || destState.is(Blocks.COBWEB);
         this.clutchResolved = true;
         this.activeClutch = destHasCushion ? CalculationContext.FallClutchType.NONE : this.resolveRequiredClutch();
      }
      return this.activeClutch != CalculationContext.FallClutchType.NONE;
   }

   @Override
   public double calculateCost(CalculationContext context) {
      MutableMoveResult result = new MutableMoveResult();
      MovementDescend.cost(context, this.src.x, this.src.y, this.src.z, this.dest.x, this.dest.z, result);
      return result.y != this.dest.y ? 1000000.0 : result.cost;
   }

   @Override
   protected Set<BetterBlockPos> calculateValidPositions() {
      Set<BetterBlockPos> set = new HashSet<>();
      set.add(this.src);

      for (int y = this.src.y - this.dest.y; y >= 0; y--) {
         set.add(this.dest.up(y));
      }

      return set;
   }

   private CalculationContext.FallClutchType resolveRequiredClutch() {
      CalculationContext context = new CalculationContext(this.baritone);
      MutableMoveResult result = new MutableMoveResult();
      boolean needsClutch = MovementDescend.dynamicFallCost(
         context, this.src.x, this.src.y, this.src.z, this.dest.x, this.dest.z, 0.0, context.get(this.dest.x, this.src.y - 2, this.dest.z), result
      );
      return needsClutch ? context.fallClutch : CalculationContext.FallClutchType.NONE;
   }

   private static boolean isSolidCushionBlock(BlockState state) {
      return state.is(Blocks.SLIME_BLOCK) || state.is(Blocks.HONEY_BLOCK) || state.is(Blocks.HAY_BLOCK);
   }

   private static boolean equipEmptyBucket(LivingEntityInventory inv, boolean allowInventory) {
      if (inv == null) {
         return false;
      }
      int hotbarSlot = InventoryBehavior.getSlotWithStack(inv, PlayerEngine.EMPTY_BUCKETS);
      if (LivingEntityInventory.isValidHotbarIndex(hotbarSlot)) {
         inv.selectedSlot = hotbarSlot;
         return true;
      }
      if (!allowInventory) {
         return false;
      }
      for (int i = 9; i < inv.main.size(); i++) {
         ItemStack stack = inv.getItem(i);
         if (!stack.isEmpty() && stack.is(PlayerEngine.EMPTY_BUCKETS)) {
            int targetSlot = MovementHelper.findHotbarSwapTarget(inv);
            ItemStack displaced = inv.getItem(targetSlot);
            inv.setItem(targetSlot, stack);
            inv.setItem(i, displaced);
            inv.selectedSlot = targetSlot;
            return true;
         }
      }
      return false;
   }

   @Override
   public MovementState updateState(MovementState state) {
      super.updateState(state);
      if (state.getStatus() != MovementStatus.RUNNING) {
         return state;
      } else {
         BlockPos playerFeet = this.ctx.feetPos();
         Rotation toDest = RotationUtils.calcRotationFromVec3d(this.ctx.headPos(), VecUtils.getBlockPosCenter(this.dest), this.ctx.entityRotations());
         Rotation targetRotation = null;
         BlockState destState = this.ctx.world().getBlockState(this.dest);
         boolean isWater = destState.getFluidState().getType() instanceof WaterFluid;
         boolean isWaterSource = isWater && destState.getFluidState().isSource();
         boolean isSolidCushion = isSolidCushionBlock(destState);
         boolean isCobweb = destState.is(Blocks.COBWEB);
         boolean destHasCushion = isWater || isSolidCushion || isCobweb;
         if (!this.clutchResolved) {
            this.clutchResolved = true;
            this.activeClutch = destHasCushion ? CalculationContext.FallClutchType.NONE : this.resolveRequiredClutch();
         }
         if (this.activeClutch != CalculationContext.FallClutchType.NONE && destHasCushion) {
            this.clutchPlaced = true;
         }

         boolean canStillPlace = !this.activeClutch.solidLandingBlock || this.ctx.entity().getY() >= (double)this.dest.getY() + 1.0;
         if (!destHasCushion && this.activeClutch != CalculationContext.FallClutchType.NONE && !this.clutchPlaced && canStillPlace) {
            LivingEntityInventory inventory = this.ctx.inventory();
            boolean allowInv = this.baritone.settings().allowInventory.get();
            if (inventory == null || !CalculationContext.equipFallClutchItem(inventory, this.activeClutch, allowInv)) {
               return state.setStatus(MovementStatus.UNREACHABLE);
            }

            double reach = this.ctx.playerController().getBlockReachDistance();
            Vec3 aimPoint = new Vec3((double)this.dest.getX() + 0.5, (double)this.dest.getY(), (double)this.dest.getZ() + 0.5);
            double heightAboveDest = this.ctx.entity().getY() - (double)this.dest.getY();
            double eyeDistToFloor = this.ctx.headPos().distanceTo(aimPoint);
            double horizDistSq = Math.pow(this.ctx.entity().getX() - aimPoint.x, 2) + Math.pow(this.ctx.entity().getZ() - aimPoint.z, 2);
            if (!this.ctx.entity().onGround() && heightAboveDest < reach + 2.5) {
               targetRotation = RotationUtils.calcRotationFromVec3d(this.ctx.headPos(), aimPoint, this.ctx.entityRotations());
               if (eyeDistToFloor <= reach && horizDistSq <= 0.64) {
                  state.setInput(Input.CLICK_RIGHT, true);
               }
            }
         }

         if (targetRotation != null) {
            state.setTarget(new MovementState.MovementTarget(targetRotation, true));
         } else {
            state.setTarget(new MovementState.MovementTarget(toDest, false));
         }

         if (isSolidCushion && this.clutchPlaced) {
            if (!this.landedOnCushion
               && (this.ctx.entity().onGround() || this.ctx.entity().getDeltaMovement().y > 0.02)
               && this.ctx.entity().fallDistance < 0.5F
               && this.ctx.entity().getY() <= (double)this.dest.getY() + 2.5) {
               this.landedOnCushion = true;
            }
            boolean settledOnCushion = this.landedOnCushion
               && this.ctx.entity().getY() <= (double)this.dest.getY() + 1.35
               && this.ctx.entity().getDeltaMovement().y <= 0.08
               && this.ctx.entity().fallDistance < 1.5F;
            if (settledOnCushion) {
               if (this.baritone.settings().allowBreak.get()) {
                  Rotation breakRot = RotationUtils.calcRotationFromVec3d(
                     this.ctx.headPos(), VecUtils.getBlockPosCenter(this.dest), this.ctx.entityRotations()
                  );
                  state.setTarget(new MovementState.MovementTarget(breakRot, true));
                  MovementHelper.switchToBestToolFor(this.ctx, destState);
                  state.setInput(Input.CLICK_LEFT, true);
                  return state;
               }
               if (playerFeet.equals(this.dest.up()) && (this.ctx.entity().onGround() || Math.abs(this.ctx.entity().getDeltaMovement().y) < 0.08)) {
                  this.baritone.settings().markPlacedThrowaway(this.dest.x, this.dest.y, this.dest.z);
                  return state.setStatus(MovementStatus.SUCCESS);
               }
            }
         } else if (isCobweb && this.clutchPlaced && this.activeClutch == CalculationContext.FallClutchType.COBWEB) {
            if (playerFeet.equals(this.dest)
               || (this.ctx.entity().getY() <= (double)this.dest.getY() + 1.2 && this.ctx.entity().fallDistance < 1.0F)) {
               if (this.baritone.settings().allowBreak.get()) {
                  Rotation breakRot = RotationUtils.calcRotationFromVec3d(
                     this.ctx.headPos(), VecUtils.getBlockPosCenter(this.dest), this.ctx.entityRotations()
                  );
                  state.setTarget(new MovementState.MovementTarget(breakRot, true));
                  MovementHelper.switchToBestToolFor(this.ctx, destState);
                  state.setInput(Input.CLICK_LEFT, true);
                  return state;
               }
               return state.setStatus(MovementStatus.SUCCESS);
            }
         }

         boolean nearPlacedWater = playerFeet.equals(this.dest)
            || playerFeet.equals(this.dest.up())
            || this.ctx.headPos().distanceTo(VecUtils.getBlockPosCenter(this.dest)) <= this.ctx.playerController().getBlockReachDistance();
         boolean safeInWater = this.ctx.entity().isInWater()
            || this.ctx.entity().onGround()
            || (playerFeet.equals(this.dest) && this.ctx.entity().getDeltaMovement().y >= -0.2);
         if (isWaterSource
            && this.clutchPlaced
            && this.activeClutch == CalculationContext.FallClutchType.WATER_BUCKET
            && nearPlacedWater
            && safeInWater) {
            if (equipEmptyBucket(this.ctx.inventory(), this.baritone.settings().allowInventory.get())) {
               Rotation pickupRot = RotationUtils.calcRotationFromVec3d(
                  this.ctx.headPos(), VecUtils.getBlockPosCenter(this.dest), this.ctx.entityRotations()
               );
               state.setTarget(new MovementState.MovementTarget(pickupRot, true));
               if (this.ctx.entity().isUnderWater()) {
                  state.setInput(Input.JUMP, true);
               }
               if (this.ctx.entity().fallDistance < 0.5F) {
                  state.setInput(Input.CLICK_RIGHT, true);
               }
               return state;
            }
         }

         if (playerFeet.equals(this.dest) && !isSolidCushion && (this.ctx.entity().getY() - (double)playerFeet.getY() < 0.094 || isWater)) {
            if (!isWater) {
               return state.setStatus(MovementStatus.SUCCESS);
            }

            state.setInput(Input.JUMP, true);
            if (this.ctx.entity().getDeltaMovement().y >= 0.0) {
               return state.setStatus(MovementStatus.SUCCESS);
            }
         }

         boolean isSlimeLanding = (this.activeClutch == CalculationContext.FallClutchType.SLIME_BLOCK
               || destState.is(Blocks.SLIME_BLOCK)
               || this.ctx.world().getBlockState(this.dest.down()).is(Blocks.SLIME_BLOCK))
            && (!this.landedOnCushion || this.ctx.entity().fallDistance >= 2.0F || this.ctx.entity().getY() > (double)this.dest.getY() + 3.0);
         Vec3 destCenter = VecUtils.getBlockPosCenter(this.dest);
         if (Math.abs(this.ctx.entity().getX() + this.ctx.entity().getDeltaMovement().x - destCenter.x) > 0.1
            || Math.abs(this.ctx.entity().getZ() + this.ctx.entity().getDeltaMovement().z - destCenter.z) > 0.1) {
            if (!isSlimeLanding && !this.ctx.entity().onGround() && Math.abs(this.ctx.entity().getDeltaMovement().y) > 0.4) {
               state.setInput(Input.SNEAK, true);
            }

            state.setInput(Input.MOVE_FORWARD, true);
         }

         Vec3i avoid = Optional.ofNullable(this.avoid()).<Vec3i>map(Direction::getNormal).orElse(null);
         if (avoid == null) {
            avoid = this.src.subtract(this.dest);
         } else {
            double dist = Math.abs((double)avoid.getX() * (destCenter.x - (double)avoid.getX() / 2.0 - this.ctx.entity().getX()))
               + Math.abs((double)avoid.getZ() * (destCenter.z - (double)avoid.getZ() / 2.0 - this.ctx.entity().getZ()));
            if (dist < 0.6) {
               state.setInput(Input.MOVE_FORWARD, true);
            } else if (!this.ctx.entity().onGround()) {
               state.setInput(Input.SNEAK, false);
            }
         }

         if (this.landedOnCushion
            && destState.is(Blocks.SLIME_BLOCK)
            && this.ctx.entity().getY() <= (double)this.dest.getY() + 3.0
            && this.ctx.entity().fallDistance < 2.0F
            && this.ctx.entity().getDeltaMovement().y <= 0.05) {
            state.setInput(Input.SNEAK, true);
         }

         if (targetRotation == null && !isSolidCushion && !isCobweb) {
            Vec3 destCenterOffset = new Vec3(destCenter.x + 0.125 * (double)avoid.getX(), destCenter.y, destCenter.z + 0.125 * (double)avoid.getZ());
            state.setTarget(
               new MovementState.MovementTarget(RotationUtils.calcRotationFromVec3d(this.ctx.headPos(), destCenterOffset, this.ctx.entityRotations()), false)
            );
         }

         if (this.ctx.world().getBlockState(playerFeet).is(Blocks.SCAFFOLDING) || this.ctx.world().getBlockState(playerFeet.below()).is(Blocks.SCAFFOLDING)) {
            state.setInput(Input.SNEAK, true);
         }

         return state;
      }
   }

   private Direction avoid() {
      for (int i = 0; i < 15; i++) {
         BlockState state = this.ctx.world().getBlockState(this.ctx.feetPos().down(i));
         if (state.getBlock() == Blocks.LADDER) {
            return (Direction)state.getValue(LadderBlock.FACING);
         }
      }

      return null;
   }

   @Override
   public boolean safeToCancel(MovementState state) {
      return this.ctx.feetPos().equals(this.src) || state.getStatus() != MovementStatus.RUNNING;
   }

   private static BetterBlockPos[] buildPositionsToBreak(BetterBlockPos src, BetterBlockPos dest) {
      int diffX = src.getX() - dest.getX();
      int diffZ = src.getZ() - dest.getZ();
      int diffY = src.getY() - dest.getY();
      BetterBlockPos[] toBreak = new BetterBlockPos[diffY + 2];

      for (int i = 0; i < toBreak.length; i++) {
         toBreak[i] = new BetterBlockPos(src.getX() - diffX, src.getY() + 1 - i, src.getZ() - diffZ);
      }

      return toBreak;
   }

   @Override
   protected boolean prepared(MovementState state) {
      if (state.getStatus() == MovementStatus.WAITING) {
         return true;
      } else {
         for (int i = 0; i < 4 && i < this.positionsToBreak.length; i++) {
            if (!MovementHelper.canWalkThrough(this.ctx, this.positionsToBreak[i])) {
               return super.prepared(state);
            }
         }

         return true;
      }
   }
}
