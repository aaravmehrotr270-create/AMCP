package com.player2.playerengine.automaton.pathing.movement;

import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.Settings;
import com.player2.playerengine.automaton.api.pathing.movement.IMovement;
import com.player2.playerengine.automaton.api.pathing.movement.MovementStatus;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.IEntityContext;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.api.utils.VecUtils;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.behavior.PathingBehavior;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import com.player2.playerengine.automaton.utils.InputOverrideHandler;
import com.player2.playerengine.structureprotection.PlayerPlacedBlockStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

public abstract class Movement implements IMovement, MovementHelper {
   public static final Direction[] HORIZONTALS_BUT_ALSO_DOWN_____SO_EVERY_DIRECTION_EXCEPT_UP = new Direction[]{
      Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.DOWN
   };
   protected final IBaritone baritone;
   protected final IEntityContext ctx;
   private MovementState currentState = new MovementState().setStatus(MovementStatus.PREPPING);
   protected final BetterBlockPos src;
   protected final BetterBlockPos dest;
   protected final BetterBlockPos[] positionsToBreak;
   protected final BetterBlockPos positionToPlace;
   private Double cost;
   public List<BlockPos> toBreakCached = null;
   public List<BlockPos> toPlaceCached = null;
   public List<BlockPos> toWalkIntoCached = null;
   private Set<BetterBlockPos> validPositionsCached = null;
   private Boolean calculatedWhileLoaded;
   private BlockPos activeBreakTarget;

   protected Movement(IBaritone baritone, BetterBlockPos src, BetterBlockPos dest, BetterBlockPos[] toBreak, BetterBlockPos toPlace) {
      this.baritone = baritone;
      this.ctx = baritone.getEntityContext();
      this.src = src;
      this.dest = dest;
      this.positionsToBreak = toBreak;
      this.positionToPlace = toPlace;
   }

   protected Movement(IBaritone baritone, BetterBlockPos src, BetterBlockPos dest, BetterBlockPos[] toBreak) {
      this(baritone, src, dest, toBreak, null);
   }

   @Override
   public double getCost() throws NullPointerException {
      return this.cost;
   }

   public double getCost(CalculationContext context) {
      if (this.cost == null) {
         this.cost = this.calculateCost(context);
      }

      return this.cost;
   }

   public abstract double calculateCost(CalculationContext var1);

   public double recalculateCost(CalculationContext context) {
      this.cost = null;
      return this.getCost(context);
   }

   public void override(double cost) {
      this.cost = cost;
   }

   protected abstract Set<BetterBlockPos> calculateValidPositions();

   public Set<BetterBlockPos> getValidPositions() {
      if (this.validPositionsCached == null) {
         this.validPositionsCached = this.calculateValidPositions();
         Objects.requireNonNull(this.validPositionsCached);
      }

      return this.validPositionsCached;
   }

   protected boolean playerInValidPosition() {
      return this.getValidPositions().contains(this.ctx.feetPos())
         || this.getValidPositions().contains(((PathingBehavior)this.baritone.getPathingBehavior()).pathStart());
   }

   @Override
   public MovementStatus update() {
      if (this.ctx.entity() instanceof Player) {
         ((Player)this.ctx.entity()).getAbilities().flying = false;
      }

      this.currentState = this.updateState(this.currentState);
      if (!this.ctx.baritone().settings().allowSwimming.get() && MovementHelper.isLiquid(this.ctx, this.ctx.feetPos())) {
         boolean preppingBreak = this.currentState.getStatus() == MovementStatus.PREPPING
            && Boolean.TRUE.equals(this.currentState.getInputStates().get(Input.CLICK_LEFT));
         boolean comfortableAir = this.ctx.entity().getAirSupply() > 100
            && !this.ctx.entity().isEyeInFluid(net.minecraft.tags.FluidTags.WATER);
         if (!(preppingBreak && comfortableAir)) {
            this.currentState.setInput(Input.JUMP, true);
         }
      }

      if (this.ctx.entity().isInWall()) {
         this.ctx.getSelectedBlock().ifPresent(pos -> MovementHelper.switchToBestToolFor(this.ctx, BlockStateInterface.get(this.ctx, pos)));
         this.currentState.setInput(Input.CLICK_LEFT, true);
      }

      boolean breakingWithTarget = Boolean.TRUE.equals(this.currentState.getInputStates().get(Input.CLICK_LEFT))
         && this.activeBreakTarget != null;
      if (this.baritone.getInputOverrideHandler() instanceof InputOverrideHandler ioh) {
         if (breakingWithTarget) {
            ioh.getBlockBreakHelper().setLockedTarget(this.activeBreakTarget);
         } else {
            ioh.getBlockBreakHelper().clearLockedTarget();
         }
      }

      this.currentState
         .getTarget()
         .getRotation()
         .ifPresent(rotation -> this.baritone.getLookBehavior().updateTarget(rotation, this.currentState.getTarget().hasToForceRotations()));
      this.baritone.getInputOverrideHandler().clearKeysKeepingSprint();
      this.currentState.getInputStates().forEach((input, forced) -> this.baritone.getInputOverrideHandler().setInputForceState(input, forced));
      this.currentState.getInputStates().clear();
      if (this.currentState.getStatus().isComplete()) {
         if (this.baritone.getInputOverrideHandler() instanceof InputOverrideHandler ioh) {
            ioh.getBlockBreakHelper().clearLockedTarget();
         }
         if (this.currentState.getStatus() == MovementStatus.SUCCESS) {
            this.baritone.getInputOverrideHandler().clearKeysKeepingSprint();
         } else {
            this.baritone.getInputOverrideHandler().clearAllKeys();
         }
      }

      return this.currentState.getStatus();
   }

   protected boolean prepared(MovementState state) {
      this.activeBreakTarget = null;
      if (state.getStatus() == MovementStatus.WAITING) {
         return true;
      } else {
         boolean somethingInTheWay = false;

         for (BetterBlockPos blockPos : this.positionsToBreak) {
            if (!this.ctx.world().getEntitiesOfClass(FallingBlockEntity.class, new AABB(0.0, 0.0, 0.0, 1.0, 1.1, 1.0).move(blockPos), e -> true).isEmpty()
               && this.baritone.settings().pauseMiningForFallingBlocks.get()) {
               return false;
            }

            if (!MovementHelper.canWalkThrough(this.ctx, blockPos)) {
               somethingInTheWay = true;
               Optional<Rotation> reachable = RotationUtils.reachable(this.ctx.entity(), blockPos, this.ctx.playerController().getBlockReachDistance());
               BetterBlockPos breakTarget = blockPos;
               var targetState = BlockStateInterface.get(this.ctx, breakTarget);
               Settings.ProtectedBlockPredicate buildProt = this.ctx.baritone().settings().activeBuildProtectedBlocks;
               PlayerPlacedBlockStore structureStore = this.ctx.baritone().settings().respectStructuresEnabled.get()
                       ? PlayerPlacedBlockStore.get() : null;
               boolean buildProtected = buildProt != null
                       && buildProt.isProtected(breakTarget.x, breakTarget.y, breakTarget.z, targetState);
               boolean structureProtected = structureStore != null
                       && this.ctx.world() != null
                       && structureStore.contains(this.ctx.world().dimension().location().toString(), breakTarget);
               if (targetState.getDestroySpeed(this.ctx.world(), breakTarget) < 0.0F
                       || this.ctx.baritone().settings().blocksToAvoidBreaking.get().contains(targetState.getBlock())
                       || buildProtected
                       || structureProtected) {
                  state.setStatus(MovementStatus.UNREACHABLE);
                  return true;
               }
               if (!reachable.isPresent()) {
                  Optional<BlockPos> occluder = RotationUtils.findOccludingBreakableBlock(
                     this.ctx.entity(),
                     blockPos,
                     this.ctx.playerController().getBlockReachDistance(),
                     this.ctx.baritone().settings().blocksToAvoidBreaking.get()
                  );
                  if (occluder.isPresent()) {
                     BlockPos occPos = occluder.get();
                     var occState = BlockStateInterface.get(this.ctx, occPos);
                     boolean occBuildProtected = buildProt != null
                             && buildProt.isProtected(occPos.getX(), occPos.getY(), occPos.getZ(), occState);
                     boolean occStructureProtected = structureStore != null
                             && this.ctx.world() != null
                             && structureStore.contains(this.ctx.world().dimension().location().toString(), occPos);
                     if (!occBuildProtected && !occStructureProtected) {
                        Optional<Rotation> blockerRot = RotationUtils.reachable(
                           this.ctx.entity(), occPos, this.ctx.playerController().getBlockReachDistance()
                        );
                        if (blockerRot.isPresent()) {
                           reachable = blockerRot;
                           breakTarget = new BetterBlockPos(occPos);
                        }
                     }
                  }
               }
               this.activeBreakTarget = breakTarget.immutable();
               MovementHelper.switchToBestToolFor(this.ctx, BlockStateInterface.get(this.ctx, breakTarget));
               if (!reachable.isPresent()) {
                  state.setTarget(
                     new MovementState.MovementTarget(
                        RotationUtils.calcRotationFromVec3d(this.ctx.headPos(), VecUtils.getBlockPosCenter(blockPos), this.ctx.entityRotations()), true
                     )
                  );
                  state.setInput(Input.CLICK_LEFT, true);
                  return false;
               }

               Rotation rotTowardsBlock = reachable.get();
               state.setTarget(new MovementState.MovementTarget(rotTowardsBlock, true));
               state.setInput(Input.CLICK_LEFT, true);

               return false;
            }
         }

         if (somethingInTheWay) {
            state.setStatus(MovementStatus.UNREACHABLE);
            return true;
         } else {
            return true;
         }
      }
   }

   @Override
   public boolean safeToCancel() {
      return this.safeToCancel(this.currentState);
   }

   protected boolean safeToCancel(MovementState currentState) {
      return true;
   }

   @Override
   public BetterBlockPos getSrc() {
      return this.src;
   }

   @Override
   public BetterBlockPos getDest() {
      return this.dest;
   }

   @Override
   public void reset() {
      this.activeBreakTarget = null;
      this.currentState = new MovementState().setStatus(MovementStatus.PREPPING);
   }

   public MovementState updateState(MovementState state) {
      if (!this.prepared(state)) {
         return state.setStatus(MovementStatus.PREPPING);
      } else {
         if (state.getStatus() == MovementStatus.PREPPING) {
            state.setStatus(MovementStatus.WAITING);
         }

         if (state.getStatus() == MovementStatus.WAITING) {
            state.setStatus(MovementStatus.RUNNING);
         }

         return state;
      }
   }

   @Override
   public BlockPos getDirection() {
      return this.getDest().subtract(this.getSrc());
   }

   public void checkLoadedChunk(CalculationContext context) {
      this.calculatedWhileLoaded = context.bsi.worldContainsLoadedChunk(this.dest.x, this.dest.z);
   }

   @Override
   public boolean calculatedWhileLoaded() {
      return this.calculatedWhileLoaded;
   }

   @Override
   public void resetBlockCache() {
      this.toBreakCached = null;
      this.toPlaceCached = null;
      this.toWalkIntoCached = null;
   }

   public List<BlockPos> toBreak(BlockStateInterface bsi) {
      if (this.toBreakCached != null) {
         return this.toBreakCached;
      } else {
         List<BlockPos> result = new ArrayList<>();

         for (BetterBlockPos positionToBreak : this.positionsToBreak) {
            if (!MovementHelper.canWalkThrough(bsi, positionToBreak.x, positionToBreak.y, positionToBreak.z, this.ctx.baritone().settings())) {
               result.add(positionToBreak);
            }
         }

         this.toBreakCached = result;
         return result;
      }
   }

   public List<BlockPos> toPlace(BlockStateInterface bsi) {
      if (this.toPlaceCached != null) {
         return this.toPlaceCached;
      } else {
         List<BlockPos> result = new ArrayList<>();
         if (this.positionToPlace != null
            && !MovementHelper.canWalkOn(bsi, this.positionToPlace.x, this.positionToPlace.y, this.positionToPlace.z, this.baritone.settings())) {
            result.add(this.positionToPlace);
         }

         this.toPlaceCached = result;
         return result;
      }
   }

   public List<BlockPos> toWalkInto(BlockStateInterface bsi) {
      if (this.toWalkIntoCached == null) {
         this.toWalkIntoCached = new ArrayList<>();
      }

      return this.toWalkIntoCached;
   }

   public BlockPos[] toBreakAll() {
      return this.positionsToBreak;
   }
}
