package com.player2.playerengine.automaton.pathing.path;

import com.player2.playerengine.PlayerEngine;
import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.api.Settings;
import com.player2.playerengine.automaton.api.entity.LivingEntityHungerManager;
import com.player2.playerengine.automaton.api.pathing.calc.IPath;
import com.player2.playerengine.automaton.api.pathing.movement.IMovement;
import com.player2.playerengine.automaton.api.pathing.movement.MovementStatus;
import com.player2.playerengine.automaton.api.pathing.path.IPathExecutor;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.IEntityContext;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.api.utils.VecUtils;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.behavior.PathingBehavior;
import com.player2.playerengine.automaton.pathing.calc.AbstractNodeCostSearch;
import com.player2.playerengine.automaton.pathing.movement.CalculationContext;
import com.player2.playerengine.automaton.pathing.movement.Movement;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementAscend;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementDescend;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementDiagonal;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementDownward;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementFall;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementPillar;
import com.player2.playerengine.automaton.pathing.movement.movements.MovementTraverse;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Tuple;
import net.minecraft.world.phys.Vec3;

public class PathExecutor implements IPathExecutor {
   private static final double MAX_MAX_DIST_FROM_PATH = 3.0;
   private static final double MAX_DIST_FROM_PATH = 2.0;
   private static final double MAX_TICKS_AWAY = 200.0;
   private final IPath path;
   private int pathPosition;
   private int ticksAway;
   private int ticksOnCurrent;
   private Double currentMovementOriginalCostEstimate;
   private Integer costEstimateIndex;
   private boolean failed;
   private boolean recalcBP = true;
   private HashSet<BlockPos> toBreak = new HashSet<>();
   private HashSet<BlockPos> toPlace = new HashSet<>();
   private HashSet<BlockPos> toWalkInto = new HashSet<>();
   private final PathingBehavior behavior;
   private final IEntityContext ctx;
   private boolean sprintNextTick;
   private boolean externalSteeringActive;
   private int validationTickCounter;

   public PathExecutor(PathingBehavior behavior, IPath path) {
      this.behavior = behavior;
      this.ctx = behavior.ctx;
      this.path = path;
      this.pathPosition = 0;
   }

   public void setExternalSteeringActive(boolean active) {
      this.externalSteeringActive = active;
   }

   public boolean isExternalSteeringActive() {
      return this.externalSteeringActive;
   }

   public void advancePositionTo(int newPos) {
      if (newPos > this.pathPosition && newPos <= this.path.length()) {
         this.pathPosition = newPos;
         this.ticksOnCurrent = 0;
         this.ticksAway = 0;
         this.recalcBP = true;
      }
   }

   public boolean containsUpcomingPos(BlockPos pos) {
      if (pos == null) {
         return false;
      }
      List<BetterBlockPos> positions = this.path.positions();
      int start = Math.max(0, this.pathPosition);
      int end = Math.min(positions.size() - 1, this.pathPosition + 16);
      for (int i = start; i <= end; i++) {
         if (positions.get(i).equals(pos)) {
            return true;
         }
      }
      return false;
   }

   private static boolean isCleanExternalMovementType(IMovement movement, BlockStateInterface bsi) {
      if (movement instanceof MovementTraverse
         || movement instanceof MovementDiagonal
         || movement instanceof MovementAscend
         || movement instanceof MovementDescend) {
         return true;
      }
      if ((movement instanceof MovementPillar || movement instanceof MovementDownward) && bsi != null) {
         BetterBlockPos src = movement.getSrc();
         BetterBlockPos dest = movement.getDest();
         return MovementHelper.isWater(bsi.get0(src)) || MovementHelper.isWater(bsi.get0(dest));
      }
      return false;
   }

   public void logDebug(String message) {
      this.ctx.logDebug(message);
   }

   public boolean onTick() {
      this.validationTickCounter++;
      if (this.pathPosition == this.path.length() - 1) {
         this.pathPosition++;
      }

      if (this.pathPosition >= this.path.length()) {
         if (!this.externalSteeringActive) {
            this.clearKeys();
         } else {
            this.externalSteeringActive = false;
            this.behavior.baritone.getInputOverrideHandler().clearKeysKeepingSprint();
         }
         return true;
      } else {
         Movement movement = (Movement)this.path.movements().get(this.pathPosition);
         BetterBlockPos whereAmI = this.ctx.feetPos();
         if (!movement.getValidPositions().contains(whereAmI)) {
            int maxSkip = Math.min(this.path.length() - 1, this.pathPosition + 18);
            for (int i = this.pathPosition + 3; i < maxSkip; i++) {
               if (((Movement)this.path.movements().get(i)).getValidPositions().contains(whereAmI)) {
                  if (i - this.pathPosition > 2) {
                     this.logDebug("Skipping forward " + (i - this.pathPosition) + " steps, to " + i);
                  }

                  this.pathPosition = i - 1;
                  this.onChangeInPathPosition();
                  this.onTick();
                  return false;
               }
            }
         }

         Tuple<Double, BlockPos> status = this.closestPathPos(this.path);
         double warnDist = this.externalSteeringActive ? 2.5 : 2.0;
         double cancelDist = this.externalSteeringActive ? 3.5 : 3.0;
         if (this.possiblyOffPath(status, warnDist)) {
            this.ticksAway++;
            PlayerEngine.LOGGER.warn("FAR AWAY FROM PATH FOR " + this.ticksAway + " TICKS. Current distance: " + status.getA() + ". Threshold: " + warnDist);
            if ((double)this.ticksAway > 200.0) {
               this.logDebug("Too far away from path for too long, cancelling path");
               this.cancel();
               return false;
            }
         } else {
            this.ticksAway = 0;
         }

         if (this.possiblyOffPath(status, cancelDist)) {
            this.logDebug("too far from path");
            this.cancel();
            return false;
         } else {
            Baritone baritone = this.behavior.baritone;
            BlockStateInterface bsi = baritone.bsi != null ? baritone.bsi : new BlockStateInterface(this.ctx);

            boolean checkCaches = !this.externalSteeringActive || this.recalcBP || (this.validationTickCounter % 5 == 0);
            if (checkCaches) {
               int checkFrom = Math.max(0, this.pathPosition - 2);
               int checkTo = Math.min(this.path.movements().size(), this.pathPosition + 6);
               for (int ix = checkFrom; ix < checkTo; ix++) {
                  Movement m = (Movement)this.path.movements().get(ix);
                  List<BlockPos> prevBreak = m.toBreak(bsi);
                  List<BlockPos> prevPlace = m.toPlace(bsi);
                  List<BlockPos> prevWalkInto = m.toWalkInto(bsi);
                  m.resetBlockCache();
                  if (!prevBreak.equals(m.toBreak(bsi))) {
                     this.recalcBP = true;
                  }

                  if (!prevPlace.equals(m.toPlace(bsi))) {
                     this.recalcBP = true;
                  }

                  if (!prevWalkInto.equals(m.toWalkInto(bsi))) {
                     this.recalcBP = true;
                  }
               }
            }

            if (this.recalcBP) {
               HashSet<BlockPos> newBreak = new HashSet<>();
               HashSet<BlockPos> newPlace = new HashSet<>();
               HashSet<BlockPos> newWalkInto = new HashSet<>();

               for (int ixx = this.pathPosition; ixx < this.path.movements().size(); ixx++) {
                  Movement mx = (Movement)this.path.movements().get(ixx);
                  newBreak.addAll(mx.toBreak(bsi));
                  newPlace.addAll(mx.toPlace(bsi));
                  newWalkInto.addAll(mx.toWalkInto(bsi));
               }

               this.toBreak = newBreak;
               this.toPlace = newPlace;
               this.toWalkInto = newWalkInto;
               this.recalcBP = false;
            }

            if (this.pathPosition < this.path.movements().size() - 1) {
               IMovement next = this.path.movements().get(this.pathPosition + 1);
               if (!bsi.worldContainsLoadedChunk(next.getDest().x, next.getDest().z)) {
                  this.logDebug("Pausing since destination is at edge of loaded chunks");
                  this.clearKeys();
                  return true;
               }
            }

            boolean canCancel = movement.safeToCancel();
            boolean newPosition = this.costEstimateIndex == null || this.costEstimateIndex != this.pathPosition;
            if (newPosition) {
               this.costEstimateIndex = this.pathPosition;
               this.currentMovementOriginalCostEstimate = movement.getCost();

               for (int ixx = 1; ixx < baritone.settings().costVerificationLookahead.get() && this.pathPosition + ixx < this.path.length() - 1; ixx++) {
                  if (((Movement)this.path.movements().get(this.pathPosition + ixx)).calculateCost(this.behavior.secretInternalGetCalculationContext())
                        >= 1000000.0
                     && canCancel) {
                     this.logDebug("Something has changed in the world and a future movement has become impossible. Cancelling.");
                     this.cancel();
                     return true;
                  }
               }
            }

            if (!this.externalSteeringActive || newPosition || (this.validationTickCounter % 4 == 0)) {
               double currentCost = movement.recalculateCost(this.behavior.secretInternalGetCalculationContext());
               if (currentCost >= 1000000.0 && canCancel) {
                  this.logDebug("Something has changed in the world and this movement has become impossible. Cancelling.");
                  this.cancel();
                  return true;
               } else if (!movement.calculatedWhileLoaded()
                  && currentCost - this.currentMovementOriginalCostEstimate > baritone.settings().maxCostIncrease.get()
                  && canCancel) {
                  this.logDebug("Original cost " + this.currentMovementOriginalCostEstimate + " current cost " + currentCost + ". Cancelling.");
                  this.cancel();
                  return true;
               }
            }

            if (this.externalSteeringActive) {
               boolean cleanNow = isCleanExternalMovementType(movement, bsi)
                  && movement.toBreak(bsi).isEmpty()
                  && movement.toPlace(bsi).isEmpty();
               if (cleanNow) {
                  this.ticksOnCurrent++;
                  if ((double)this.ticksOnCurrent
                     > this.currentMovementOriginalCostEstimate + (double)baritone.settings().movementTimeoutTicks.get().intValue()) {
                     this.logDebug(
                        "This movement has taken too long ("
                           + this.ticksOnCurrent
                           + " ticks, expected "
                           + this.currentMovementOriginalCostEstimate
                           + "). Cancelling."
                     );
                     this.cancel();
                     return true;
                  }
                  return canCancel;
               }
               this.externalSteeringActive = false;
            }

            if (this.shouldPause()) {
               this.logDebug("Pausing since current best path is a backtrack");
               this.clearKeys();
               return true;
            } else {
               MovementStatus movementStatus = movement.update();
               if (movementStatus == MovementStatus.UNREACHABLE || movementStatus == MovementStatus.FAILED) {
                  this.logDebug("Movement returns status " + movementStatus);
                  this.cancel();
                  return true;
               } else if (movementStatus == MovementStatus.SUCCESS) {
                  this.pathPosition++;
                  this.onChangeInPathPosition();
                  this.onTick();
                  return true;
               } else {
                  boolean willSprint = this.shouldSprintNextTick();
                  this.sprintNextTick = willSprint;
                  if (this.ctx.entity().isSprinting() != willSprint) {
                     this.ctx.entity().setSprinting(willSprint);
                  }
                  if (willSprint && !(this.ctx.entity() instanceof net.minecraft.server.level.ServerPlayer)) {
                     LivingEntityHungerManager hm = this.ctx.hungerManager();
                     if (hm != null) {
                        hm.addExhaustion(0.1F);
                     }
                  }

                  this.ticksOnCurrent++;
                  if ((double)this.ticksOnCurrent
                     > this.currentMovementOriginalCostEstimate + (double)baritone.settings().movementTimeoutTicks.get().intValue()) {
                     this.logDebug(
                        "This movement has taken too long ("
                           + this.ticksOnCurrent
                           + " ticks, expected "
                           + this.currentMovementOriginalCostEstimate
                           + "). Cancelling."
                     );
                     this.cancel();
                     return true;
                  } else {
                     return canCancel;
                  }
               }
            }
         }
      }
   }

   private Tuple<Double, BlockPos> closestPathPos(IPath path) {
      double best = -1.0;
      BlockPos bestPos = null;
      List<IMovement> movements = path.movements();
      int from = Math.max(0, this.pathPosition - 6);
      int to = Math.min(movements.size() - 1, this.pathPosition + 18);

      for (int i = from; i <= to; i++) {
         for (BlockPos pos : ((Movement)movements.get(i)).getValidPositions()) {
            double dist = VecUtils.entityDistanceToCenter(this.ctx.entity(), pos);
            if (dist < best || best == -1.0) {
               best = dist;
               bestPos = pos;
            }
         }
      }

      if (bestPos == null) {
         for (IMovement movement : movements) {
            for (BlockPos pos : ((Movement)movement).getValidPositions()) {
               double dist = VecUtils.entityDistanceToCenter(this.ctx.entity(), pos);
               if (dist < best || best == -1.0) {
                  best = dist;
                  bestPos = pos;
               }
            }
         }
      }

      return new Tuple(best, bestPos);
   }

   private boolean shouldPause() {
      Optional<AbstractNodeCostSearch> current = this.behavior.getInProgress();
      if (!current.isPresent()) {
         return false;
      } else if (!this.ctx.entity().onGround()) {
         return false;
      } else if (!MovementHelper.canWalkOn(this.ctx, this.ctx.feetPos().down())) {
         return false;
      } else if (!MovementHelper.canWalkThrough(this.ctx, this.ctx.feetPos()) || !MovementHelper.canWalkThrough(this.ctx, this.ctx.feetPos().up())) {
         return false;
      } else if (!this.path.movements().get(this.pathPosition).safeToCancel()) {
         return false;
      } else {
         Optional<IPath> currentBest = current.get().bestPathSoFar();
         if (!currentBest.isPresent()) {
            return false;
         } else {
            List<BetterBlockPos> positions = currentBest.get().positions();
            if (positions.size() < 3) {
               return false;
            } else {
               positions = positions.subList(1, positions.size());
               return positions.contains(this.ctx.feetPos());
            }
         }
      }
   }

   private boolean possiblyOffPath(Tuple<Double, BlockPos> status, double leniency) {
      double distanceFromPath = (Double)status.getA();
      if (distanceFromPath > leniency) {
         if (this.path.movements().get(this.pathPosition) instanceof MovementFall) {
            BlockPos fallDest = this.path.positions().get(this.pathPosition + 1);
            return VecUtils.entityFlatDistanceToCenter(this.ctx.entity(), fallDest) >= leniency;
         } else {
            return true;
         }
      } else {
         return false;
      }
   }

   public boolean snipsnapifpossible() {
      if (!this.ctx.entity().onGround() && this.ctx.world().getFluidState(this.ctx.feetPos()).isEmpty()) {
         return false;
      } else if (this.ctx.entity().getDeltaMovement().y < -0.1) {
         return false;
      } else {
         BetterBlockPos feet = this.ctx.feetPos();
         List<BetterBlockPos> positions = this.path.positions();
         int index = positions.indexOf(feet);
         if (index == -1) {
            double px = this.ctx.entity().getX();
            double pz = this.ctx.entity().getZ();
            double bestDistSq = 2.25; // <= 1.5 blocks horizontally
            for (int i = 0; i < positions.size(); i++) {
               BetterBlockPos p = positions.get(i);
               if (Math.abs(p.y - feet.y) <= 1) {
                  double dx = p.x + 0.5 - px;
                  double dz = p.z + 0.5 - pz;
                  double dSq = dx * dx + dz * dz;
                  if (dSq <= bestDistSq) {
                     bestDistSq = dSq;
                     index = i;
                  }
               }
            }
         }
         if (index == -1) {
            return false;
         } else {
            this.pathPosition = index;
            if (!this.externalSteeringActive) {
               this.behavior.baritone.getInputOverrideHandler().clearKeysKeepingSprint();
            }
            return true;
         }
      }
   }

   private boolean shouldSprintNextTick() {
      boolean requested = this.behavior.baritone.getInputOverrideHandler().isInputForcedDown(Input.SPRINT);
      this.behavior.baritone.getInputOverrideHandler().setInputForceState(Input.SPRINT, false);
      boolean canSprint = (this.ctx.entity() instanceof com.player2.playerengine.automaton.api.entity.IInventoryProvider)
         && this.behavior.baritone.settings().allowSprint.get();
      if (!canSprint) {
         return false;
      } else {
         IMovement current = this.path.movements().get(this.pathPosition);
         if (current instanceof MovementTraverse && this.pathPosition < this.path.length() - 3) {
            IMovement next = this.path.movements().get(this.pathPosition + 1);
            if (next instanceof MovementAscend
               && this.behavior.baritone.settings().sprintAscends.get()
               && sprintableAscend(this.ctx, (MovementTraverse)current, (MovementAscend)next, this.path.movements().get(this.pathPosition + 2))) {
               if (skipNow(this.ctx, current)) {
                  this.logDebug("Skipping traverse to straight ascend");
                  this.pathPosition++;
                  this.onChangeInPathPosition();
                  this.onTick();
                  this.behavior.baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, true);
                  return true;
               }

               this.logDebug("Too far to the side to safely sprint ascend");
            }
         }

         if (current instanceof MovementDiagonal
            && this.ctx.entity().isUnderWater()
            && this.ctx.world().getBlockState(this.ctx.feetPos().up()).getFluidState().isEmpty()) {
            return false;
         } else if (requested) {
            return true;
         } else {
            if (current instanceof MovementDescend) {
               if (((MovementDescend)current).safeMode() && !((MovementDescend)current).skipToAscend()) {
                  this.logDebug("Sprinting would be unsafe");
                  return false;
               }

               if (this.pathPosition < this.path.length() - 2) {
                  IMovement next = this.path.movements().get(this.pathPosition + 1);
                  if (next instanceof MovementAscend && current.getDirection().above().equals(next.getDirection().below())) {
                     this.pathPosition++;
                     this.onChangeInPathPosition();
                     this.onTick();
                     this.logDebug("Skipping descend to straight ascend");
                     return true;
                  }

                  if (canSprintFromDescendInto(this.ctx, current, next, this.behavior.baritone.settings())) {
                     if (this.ctx.feetPos().equals(current.getDest())) {
                        this.pathPosition++;
                        this.onChangeInPathPosition();
                        this.onTick();
                     }

                     return true;
                  }

                  if (this.pathPosition + 1 < this.path.movements().size()
                     && MovementHelper.canWalkOn(this.ctx, current.getDest().offset(current.getDirection()))) {
                     if (next instanceof MovementTraverse nt) {
                        boolean clean = (nt.toBreakCached != null
                           ? nt.toBreakCached.isEmpty()
                           : nt.toBreak(new BlockStateInterface(this.ctx)).isEmpty())
                           && MovementHelper.canWalkOn(this.ctx, nt.getDest().down());
                        if (clean) {
                           return true;
                        }
                     } else if (next instanceof MovementDiagonal
                        || next instanceof MovementDescend
                        || (next instanceof MovementAscend na && na.canSprintCleanAscend())) {
                        return true;
                     }
                  }
               }
            }

            if (current instanceof MovementAscend ascend) {
               if (this.pathPosition != 0) {
                  IMovement prev = this.path.movements().get(this.pathPosition - 1);
                  if (prev instanceof MovementDescend && prev.getDirection().above().equals(current.getDirection().below())) {
                     BlockPos center = current.getSrc().up();
                     if (this.ctx.entity().getY() >= (double)center.getY() - 0.07) {
                        this.behavior.baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, false);
                        return true;
                     }
                  }

                  if (this.pathPosition < this.path.length() - 2
                     && prev instanceof MovementTraverse
                     && sprintableAscend(this.ctx, (MovementTraverse)prev, ascend, this.path.movements().get(this.pathPosition + 1))) {
                     return true;
                  }

                  if (this.pathPosition < this.path.length() - 1
                     && (prev.getDirection().getX() != 0 || prev.getDirection().getZ() != 0)
                     && this.ctx.entity().isUnderWater()) {
                     return true;
                  }
               }

               if ((requested || this.ctx.entity().isSprinting() || this.sprintNextTick)
                  && ascend.canSprintCleanAscend()) {
                  return true;
               }
            }

            if (current instanceof MovementTraverse && this.ctx.entity().isUnderWater() && this.pathPosition != 0) {
               IMovement prevx = this.path.movements().get(this.pathPosition - 1);
               return (prevx.getDirection().getX() != 0 || prevx.getDirection().getZ() != 0)
                  && !this.ctx.world().getBlockState(this.ctx.feetPos().up()).getFluidState().isEmpty();
            } else {
               if (current instanceof MovementFall) {
                  Tuple<Vec3, BlockPos> data = this.overrideFall((MovementFall)current);
                  if (data != null) {
                     BetterBlockPos fallDest = new BetterBlockPos((BlockPos)data.getB());
                     if (!this.path.positions().contains(fallDest)) {
                        throw new IllegalStateException();
                     }

                     if (this.ctx.feetPos().equals(fallDest)) {
                        this.pathPosition = this.path.positions().indexOf(fallDest);
                        this.onChangeInPathPosition();
                        this.onTick();
                        return true;
                     }

                     this.clearKeys();
                     this.behavior
                        .baritone
                        .getLookBehavior()
                        .updateTarget(RotationUtils.calcRotationFromVec3d(this.ctx.headPos(), (Vec3)data.getA(), this.ctx.entityRotations()), false);
                     this.behavior.baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD, true);
                     return true;
                  }
               }

               return false;
            }
         }
      }
   }

   private Tuple<Vec3, BlockPos> overrideFall(MovementFall movement) {
      Vec3i dir = movement.getDirection();
      if (dir.getY() < -3) {
         return null;
      } else if (!movement.toBreakCached.isEmpty()) {
         return null;
      } else {
         Vec3i flatDir = new Vec3i(dir.getX(), 0, dir.getZ());

         int i;
         label48:
         for (i = this.pathPosition + 1; i < this.path.length() - 1 && i < this.pathPosition + 3; i++) {
            IMovement next = this.path.movements().get(i);
            if (!(next instanceof MovementTraverse) || !flatDir.equals(next.getDirection())) {
               break;
            }

            for (int y = next.getDest().y; y <= movement.getSrc().y + 1; y++) {
               BlockPos chk = new BlockPos(next.getDest().x, y, next.getDest().z);
               if (!MovementHelper.fullyPassable(this.ctx, chk)) {
                  break label48;
               }
            }

            if (!MovementHelper.canWalkOn(this.ctx, next.getDest().down())) {
               break;
            }
         }

         if (--i == this.pathPosition) {
            return null;
         } else {
            double len = (double)(i - this.pathPosition) - 0.4;
            return new Tuple(
               new Vec3(
                  (double)flatDir.getX() * len + (double)movement.getDest().x + 0.5,
                  (double)movement.getDest().y,
                  (double)flatDir.getZ() * len + (double)movement.getDest().z + 0.5
               ),
               movement.getDest().offset(flatDir.getX() * (i - this.pathPosition), 0, flatDir.getZ() * (i - this.pathPosition))
            );
         }
      }
   }

   private static boolean skipNow(IEntityContext ctx, IMovement current) {
      double offTarget = Math.abs((double)current.getDirection().getX() * ((double)current.getSrc().z + 0.5 - ctx.entity().getZ()))
         + Math.abs((double)current.getDirection().getZ() * ((double)current.getSrc().x + 0.5 - ctx.entity().getX()));
      if (offTarget > 0.1) {
         return false;
      } else {
         BlockPos headBonk = current.getSrc().subtract(current.getDirection()).above(2);
         if (MovementHelper.fullyPassable(ctx, headBonk)) {
            return true;
         } else {
            double flatDist = Math.abs((double)current.getDirection().getX() * ((double)headBonk.getX() + 0.5 - ctx.entity().getX()))
               + Math.abs((double)current.getDirection().getZ() * ((double)headBonk.getZ() + 0.5 - ctx.entity().getZ()));
            return flatDist > 0.8;
         }
      }
   }

   private static boolean sprintableAscend(IEntityContext ctx, MovementTraverse current, MovementAscend next, IMovement nextnext) {
      if (!current.getDirection().equals(next.getDirection().below())) {
         return false;
      } else if (nextnext.getDirection().getX() == next.getDirection().getX() && nextnext.getDirection().getZ() == next.getDirection().getZ()) {
         if (!MovementHelper.canWalkOn(ctx, current.getDest().down())) {
            return false;
         } else if (!MovementHelper.canWalkOn(ctx, next.getDest().down())) {
            return false;
         } else if (!next.toBreakCached.isEmpty()) {
            return false;
         } else {
            for (int x = 0; x < 2; x++) {
               for (int y = 0; y < 3; y++) {
                  BlockPos chk = current.getSrc().up(y);
                  if (x == 1) {
                     chk = chk.offset(current.getDirection());
                  }

                  if (!MovementHelper.fullyPassable(ctx, chk)) {
                     return false;
                  }
               }
            }

            return MovementHelper.avoidWalkingInto(ctx.world().getBlockState(current.getSrc().up(3)))
               ? false
               : !MovementHelper.avoidWalkingInto(ctx.world().getBlockState(next.getDest().up(2)));
         }
      } else {
         return false;
      }
   }

   private static boolean canSprintFromDescendInto(IEntityContext ctx, IMovement current, IMovement next, Settings settings) {
      if (next instanceof MovementDescend && next.getDirection().equals(current.getDirection())) {
         return true;
      } else if (!MovementHelper.canWalkOn(ctx, current.getDest().offset(current.getDirection()))) {
         return false;
      } else {
         return next instanceof MovementTraverse && next.getDirection().below().equals(current.getDirection())
            ? true
            : next instanceof MovementDiagonal && settings.allowOvershootDiagonalDescend.get();
      }
   }

   private void onChangeInPathPosition() {
      if (this.pathPosition >= this.path.length()) {
         this.clearKeys();
      } else {
         this.behavior.baritone.getInputOverrideHandler().clearKeysKeepingSprint();
      }
      this.ticksOnCurrent = 0;
   }

   private void clearKeys() {
      this.sprintNextTick = false;
      this.behavior.baritone.getInputOverrideHandler().clearAllKeys();
   }

   private void cancel() {
      this.externalSteeringActive = false;
      this.clearKeys();
      this.behavior.baritone.getInputOverrideHandler().getBlockBreakHelper().stopBreakingBlock();
      this.pathPosition = this.path.length() + 3;
      this.failed = true;
   }

   @Override
   public int getPosition() {
      return this.pathPosition;
   }

   public PathExecutor trySplice(PathExecutor next) {
      return next == null ? this.cutIfTooLong() : SplicedPath.trySplice(this.path, next.path, false).map(path -> {
         if (!path.getDest().equals(next.getPath().getDest())) {
            throw new IllegalStateException();
         } else {
            PathExecutor ret = new PathExecutor(this.behavior, path);
            ret.pathPosition = this.pathPosition;
            ret.currentMovementOriginalCostEstimate = this.currentMovementOriginalCostEstimate;
            ret.costEstimateIndex = this.costEstimateIndex;
            ret.ticksOnCurrent = this.ticksOnCurrent;
            ret.externalSteeringActive = this.externalSteeringActive;
            return ret;
         }
      }).orElseGet(this::cutIfTooLong);
   }

   private PathExecutor cutIfTooLong() {
      if (this.pathPosition > this.behavior.baritone.settings().maxPathHistoryLength.get()) {
         int cutoffAmt = this.behavior.baritone.settings().pathHistoryCutoffAmount.get();
         CutoffPath newPath = new CutoffPath(this.path, cutoffAmt, this.path.length() - 1);
         if (!newPath.getDest().equals(this.path.getDest())) {
            throw new IllegalStateException();
         } else {
            this.logDebug("Discarding earliest segment movements, length cut from " + this.path.length() + " to " + newPath.length());
            PathExecutor ret = new PathExecutor(this.behavior, newPath);
            ret.pathPosition = this.pathPosition - cutoffAmt;
            ret.currentMovementOriginalCostEstimate = this.currentMovementOriginalCostEstimate;
            if (this.costEstimateIndex != null) {
               ret.costEstimateIndex = this.costEstimateIndex - cutoffAmt;
            }

            ret.ticksOnCurrent = this.ticksOnCurrent;
            ret.externalSteeringActive = this.externalSteeringActive;
            return ret;
         }
      } else {
         return this;
      }
   }

   @Override
   public IPath getPath() {
      return this.path;
   }

   public boolean failed() {
      return this.failed;
   }

   public boolean finished() {
      return this.pathPosition >= this.path.length();
   }

   public Set<BlockPos> toBreak() {
      return Collections.unmodifiableSet(this.toBreak);
   }

   public Set<BlockPos> toPlace() {
      return Collections.unmodifiableSet(this.toPlace);
   }

   public Set<BlockPos> toWalkInto() {
      return Collections.unmodifiableSet(this.toWalkInto);
   }

   public boolean isSprinting() {
      return this.sprintNextTick;
   }

   public static void writeToPacket(PathExecutor p, FriendlyByteBuf buf) {
      if (p == null) {
         buf.writeInt(-1);
      } else {
         buf.writeInt(p.pathPosition);
         writePositions(p.getPath().positions(), buf);
         writePositions(p.toBreak(), buf);
         writePositions(p.toPlace(), buf);
         writePositions(p.toWalkInto(), buf);
      }
   }

   private static void writePositions(Collection<? extends BlockPos> positions, FriendlyByteBuf buf) {
      buf.writeVarInt(positions.size());

      for (BlockPos position : positions) {
         buf.writeBlockPos(position);
      }
   }
}
