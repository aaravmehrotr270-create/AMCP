package com.player2.playerengine.automaton.pathing.movement.movements;

import com.google.common.collect.ImmutableSet;
import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.pathing.movement.MovementStatus;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.pathing.movement.CalculationContext;
import com.player2.playerengine.automaton.pathing.movement.Movement;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.pathing.movement.MovementState;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import com.player2.playerengine.automaton.utils.pathing.MutableMoveResult;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.apache.commons.lang3.ArrayUtils;

public class MovementAscend extends Movement {
   private int ticksWithoutPlacement = 0;

   public MovementAscend(IBaritone baritone, BetterBlockPos src, BetterBlockPos dest) {
      super(
         baritone,
         src,
         dest,
         buildPositionsToBreak(baritone.getEntityContext().entity(), src, dest),
         buildPositionsToPlace(baritone.getEntityContext().entity(), src, dest)
      );
   }

   private static BetterBlockPos buildPositionsToPlace(LivingEntity entity, BetterBlockPos src, BetterBlockPos dest) {
      int diffX = dest.x - src.x;
      int diffZ = dest.z - src.z;

      assert Math.abs(diffX) <= 1 && Math.abs(diffZ) <= 1;

      int requiredSideSpace = CalculationContext.getRequiredSideSpace(entity.getDimensions(Pose.STANDING));
      int placeX = dest.x + diffX * requiredSideSpace;
      int placeZ = dest.z + diffZ * requiredSideSpace;
      return new BetterBlockPos(placeX, src.y, placeZ);
   }

   private static BetterBlockPos[] buildPositionsToBreak(LivingEntity entity, BetterBlockPos src, BetterBlockPos dest) {
      BetterBlockPos[] ceiling = MovementPillar.buildPositionsToBreak(entity, src);
      BetterBlockPos[] wall = MovementTraverse.buildPositionsToBreak(entity, src.up(), dest);
      return (BetterBlockPos[])ArrayUtils.addAll(ceiling, wall);
   }

   @Override
   public void reset() {
      super.reset();
      this.ticksWithoutPlacement = 0;
   }

   @Override
   public double calculateCost(CalculationContext context) {
      MutableMoveResult result = new MutableMoveResult();
      cost(context, this.src.x, this.src.y, this.src.z, this.dest.x, this.dest.z, result);
      return result.cost;
   }

   @Override
   protected Set<BetterBlockPos> calculateValidPositions() {
      BetterBlockPos prior = new BetterBlockPos(this.src.subtract(this.getDirection()).above());
      return ImmutableSet.of(this.src, this.src.up(), this.dest, prior, prior.up());
   }

   public static void cost(CalculationContext context, int x, int y, int z, int destX, int destZ, MutableMoveResult result) {
      int diffX = destX - x;
      int diffZ = destZ - z;

      assert Math.abs(diffX) <= 1 && Math.abs(diffZ) <= 1;

      int placeX = destX + diffX * context.requiredSideSpace;
      int placeZ = destZ + diffZ * context.requiredSideSpace;
      BlockState toPlace = context.get(placeX, y, placeZ);
      double additionalPlacementCost = 0.0;
      if (!MovementHelper.canWalkOn(context.bsi, placeX, y, placeZ, toPlace, context.baritone.settings())) {
         additionalPlacementCost = context.costOfPlacingAt(placeX, y, placeZ, toPlace);
         if (additionalPlacementCost >= 1000000.0) {
            return;
         }

         if (!MovementHelper.isReplaceable(placeX, y, placeZ, toPlace, context.bsi)) {
            return;
         }

         boolean foundPlaceOption = false;

         for (int i = 0; i < 5; i++) {
            int againstX = placeX + HORIZONTALS_BUT_ALSO_DOWN_____SO_EVERY_DIRECTION_EXCEPT_UP[i].getStepX();
            int againstY = y + HORIZONTALS_BUT_ALSO_DOWN_____SO_EVERY_DIRECTION_EXCEPT_UP[i].getStepY();
            int againstZ = placeZ + HORIZONTALS_BUT_ALSO_DOWN_____SO_EVERY_DIRECTION_EXCEPT_UP[i].getStepZ();
            if ((placeX - againstX != diffX || placeZ - againstZ != diffZ) && context.canPlaceAgainst(againstX, againstY, againstZ)) {
               foundPlaceOption = true;
               break;
            }
         }

         if (!foundPlaceOption) {
            return;
         }
      }

      double miningTicks = 0.0;
      BlockState srcDown = context.get(x, y - 1, z);
      if (!srcDown.is(BlockTags.CLIMBABLE)) {
         boolean inLiquid = MovementHelper.isLiquid(srcDown);
         boolean feetInWater = MovementHelper.isWater(context.get(x, y, z));

         for (int dx = -context.requiredSideSpace; dx <= context.requiredSideSpace; dx++) {
            for (int dz = -context.requiredSideSpace; dz <= context.requiredSideSpace; dz++) {
               int x1 = x + dx;
               int y1 = y + context.height;
               int z1 = z + dz;
               BlockState aboveHead = context.get(x1, y1, z1);
               if (context.get(x1, y1 + 1, z1).getBlock() instanceof FallingBlock
                  && (
                     MovementHelper.canWalkThrough(context.bsi, x1, y1 - 1, z1, context.baritone.settings()) || !(aboveHead.getBlock() instanceof FallingBlock)
                  )) {
                  return;
               }

               double ceilingMine = MovementHelper.getMiningDurationTicks(context, x1, y1, z1, aboveHead, false);
               if ((feetInWater || inLiquid) && ceilingMine > 0.0 && ceilingMine < 1000000.0) {
                  ceilingMine *= 8.0;
               }
               miningTicks += ceilingMine;
               inLiquid |= MovementHelper.isWater(aboveHead);
               if (miningTicks >= 1000000.0 || (!context.allowSwimming && inLiquid && miningTicks > 0.0)) {
                  return;
               }
            }
         }

         boolean jumpingFromBottomSlab = !inLiquid && MovementHelper.isBottomSlab(srcDown);
         boolean jumpingToBottomSlab = !inLiquid && MovementHelper.isBottomSlab(toPlace);
         if (!jumpingFromBottomSlab || jumpingToBottomSlab) {
            double walk;
            if (jumpingToBottomSlab) {
               if (jumpingFromBottomSlab) {
                  walk = Math.max(JUMP_ONE_BLOCK_COST, 4.63284688441047);
                  walk += context.jumpPenalty;
               } else {
                  walk = 4.63284688441047;
               }
            } else if (inLiquid) {
               walk = context.waterWalkSpeed / 4.63284688441047 * Math.max(JUMP_ONE_BLOCK_COST, 4.63284688441047);
            } else {
               walk = Math.max(JUMP_ONE_BLOCK_COST, 4.63284688441047 / (double)toPlace.getBlock().getSpeedFactor());
               walk += context.jumpPenalty;
            }

            double totalCost = walk + additionalPlacementCost;
            totalCost += miningTicks;
            if (!(totalCost >= 1000000.0)) {
               for (int dxz = -context.requiredSideSpace; dxz <= context.requiredSideSpace; dxz++) {
                  for (int dy = 0; dy < context.height; dy++) {
                     miningTicks = MovementHelper.getMiningDurationTicks(
                        context, placeX + dxz * diffZ, y + dy + 1, placeZ + dxz * diffX, dy == context.height - 1
                     );
                     if (miningTicks >= 1000000.0 || (!context.allowSwimming && miningTicks > 0.0 && inLiquid)) {
                        return;
                     }
                     if ((feetInWater || inLiquid) && miningTicks > 0.0) {
                        miningTicks *= 8.0;
                     }
                     totalCost += miningTicks;
                     if (totalCost >= 1000000.0) {
                        return;
                     }
                  }
               }

               result.oxygenCost = context.oxygenCost(walk / 3.0, context.get(x, y + context.height - 1, z));
               result.oxygenCost = result.oxygenCost + context.oxygenCost(walk / 3.0, context.get(x, y + context.height, z));
               result.oxygenCost = result.oxygenCost + context.oxygenCost(walk / 3.0, context.get(destX, y + context.height - 1, destZ));
               totalCost += MovementHelper.adjacentHazardPenalty(context.bsi, destX, y + 1, destZ);
               result.cost = totalCost;
            }
         }
      }
   }

   @Override
   public MovementState updateState(MovementState state) {
      if (this.ctx.feetPos().y < this.src.y) {
         return state.setStatus(MovementStatus.UNREACHABLE);
      } else {
         super.updateState(state);
         if (state.getStatus() != MovementStatus.RUNNING) {
            return state;
         } else if (!this.ctx.feetPos().equals(this.dest) && !this.ctx.feetPos().equals(this.dest.offset(this.getDirection().below()))) {
            BlockState jumpingOnto = BlockStateInterface.get(this.ctx, this.positionToPlace);
            if (!MovementHelper.canWalkOn(this.ctx, this.positionToPlace, jumpingOnto)) {
               if (!((Baritone)this.baritone)
                  .getInventoryBehavior()
                  .selectThrowawayForLocation(false, this.positionToPlace.x, this.positionToPlace.y, this.positionToPlace.z)) {
                  return state.setStatus(MovementStatus.UNREACHABLE);
               }

               this.ticksWithoutPlacement++;
               if (this.ticksWithoutPlacement > 40) {
                  return state.setStatus(MovementStatus.UNREACHABLE);
               }

               boolean inWaterNow = this.ctx.entity().isInWater();
               if (MovementHelper.attemptToPlaceABlock(state, this.baritone, this.positionToPlace, false, !inWaterNow) == MovementHelper.PlaceResult.READY_TO_PLACE) {
                  if (!inWaterNow) {
                     state.setInput(Input.SNEAK, true);
                  }
                  if (inWaterNow || this.ctx.entity().isShiftKeyDown() || this.baritone.getInputOverrideHandler().isInputForcedDown(Input.SNEAK)) {
                     state.setInput(Input.CLICK_RIGHT, true);
                  }
               }

               if (!inWaterNow && this.ticksWithoutPlacement > 22 && this.ticksWithoutPlacement <= 30) {
                  state.setInput(Input.MOVE_BACK, true);
               } else if (inWaterNow && this.ctx.entity().getY() < (double)this.src.y + 0.1) {
                  state.setInput(Input.JUMP, true);
               }

               return state;
            } else {
               MovementHelper.moveTowards(this.ctx, state, this.dest);
               if (this.ctx.entity().isInWater()) {
                  state.setInput(Input.MOVE_FORWARD, true);
                  state.setInput(Input.JUMP, true);
                  return state;
               }
               if (MovementHelper.isBottomSlab(jumpingOnto)
                     && !MovementHelper.isBottomSlab(BlockStateInterface.get(this.ctx, this.src.down()))
                     && this.ctx.entity().getY() >= (double)this.src.y - 0.05) {
                  return state;
               } else if (!this.baritone.settings().assumeStep.get() && !this.canStopJumping()) {
                  int xAxis = Math.abs(this.src.getX() - this.dest.getX());
                  int zAxis = Math.abs(this.src.getZ() - this.dest.getZ());
                  double flatDistToNext = (double)xAxis * Math.abs((double)this.dest.getX() + 0.5 - this.ctx.entity().getX())
                     + (double)zAxis * Math.abs((double)this.dest.getZ() + 0.5 - this.ctx.entity().getZ());
                  double sideDist = (double)zAxis * Math.abs((double)this.dest.getX() + 0.5 - this.ctx.entity().getX())
                     + (double)xAxis * Math.abs((double)this.dest.getZ() + 0.5 - this.ctx.entity().getZ());
                  double lateralMotion = (double)xAxis * this.ctx.entity().getDeltaMovement().z + (double)zAxis * this.ctx.entity().getDeltaMovement().x;
                  boolean againstStep = this.ctx.entity().horizontalCollision && flatDistToNext <= 1.15;
                  if (!againstStep && Math.abs(lateralMotion) > 0.16) {
                     return state;
                  } else if (this.headBonkClear()
                     || (this.jumpClearanceOk() && (againstStep || (flatDistToNext <= 1.25 && sideDist <= 0.35)))) {
                     return state.setInput(Input.JUMP, true);
                  } else {
                     return !(flatDistToNext > 1.2) && !(sideDist > 0.2) ? state.setInput(Input.JUMP, true) : state;
                  }
               } else {
                  return state;
               }
            }
         } else {
            return state.setStatus(MovementStatus.SUCCESS);
         }
      }
   }

   private boolean canStopJumping() {
      BetterBlockPos srcUp = this.src.up();
      double entityY = this.ctx.entity().getY();
      BlockState jumpingOnto = BlockStateInterface.get(this.ctx, this.positionToPlace);
      double targetY = MovementHelper.isBottomSlab(jumpingOnto) ? (double)srcUp.y - 0.5 : (double)srcUp.y;
      if (entityY < targetY) {
         return false;
      } else {
         return entityY <= targetY + 0.1 ? !MovementHelper.isWater(this.ctx.world().getBlockState(srcUp)) : true;
      }
   }

   public boolean headBonkClear() {
      BetterBlockPos startUp = this.src.up(Mth.ceil(this.ctx.entity().getBbHeight()));

      for (int i = 0; i < 4; i++) {
         BetterBlockPos check = startUp.offset(Direction.from2DDataValue(i));
         if (!MovementHelper.canWalkThrough(this.ctx, check)) {
            return false;
         }
      }

      return true;
   }

   public boolean jumpClearanceOk() {
      int headH = Mth.ceil(this.ctx.entity().getBbHeight());
      return MovementHelper.canWalkThrough(this.ctx, this.src.up(headH))
         && MovementHelper.canWalkThrough(this.ctx, this.dest.up(Math.max(1, headH - 1)));
   }

   public boolean canSprintCleanAscend() {
      boolean noBreakNeeded = this.toBreakCached != null
         ? this.toBreakCached.isEmpty()
         : this.toBreak(new BlockStateInterface(this.ctx)).isEmpty();
      return noBreakNeeded
         && this.jumpClearanceOk()
         && !MovementHelper.isLiquid(this.ctx, this.src)
         && !MovementHelper.isLiquid(this.ctx, this.src.down())
         && MovementHelper.canWalkOn(this.ctx, this.positionToPlace);
   }

   @Override
   public boolean safeToCancel(MovementState state) {
      return state.getStatus() != MovementStatus.RUNNING || this.ticksWithoutPlacement == 0;
   }
}
