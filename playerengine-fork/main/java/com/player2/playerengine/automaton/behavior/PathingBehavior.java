package com.player2.playerengine.automaton.behavior;

import com.player2.playerengine.PlayerEngine;
import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.api.behavior.IPathingBehavior;
import com.player2.playerengine.automaton.api.event.events.PathEvent;
import com.player2.playerengine.automaton.api.pathing.calc.IPath;
import com.player2.playerengine.automaton.api.pathing.goals.Goal;
import com.player2.playerengine.automaton.api.pathing.goals.GoalXZ;
import com.player2.playerengine.automaton.api.process.PathingCommand;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.PathCalculationResult;
import com.player2.playerengine.automaton.api.utils.interfaces.IGoalRenderPos;
import com.player2.playerengine.automaton.pathing.calc.AStarPathFinder;
import com.player2.playerengine.automaton.pathing.calc.AbstractNodeCostSearch;
import com.player2.playerengine.automaton.pathing.movement.CalculationContext;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.pathing.path.PathExecutor;
import com.player2.playerengine.automaton.utils.PathingCommandContext;
import com.player2.playerengine.automaton.utils.pathing.Favoring;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;

public final class PathingBehavior extends Behavior implements IPathingBehavior {
   private PathExecutor current;
   private PathExecutor next;
   private Goal goal;
   private CalculationContext context;
   private int ticksElapsedSoFar;
   private BetterBlockPos startPosition;
   private boolean safeToCancel;
   private boolean pauseRequestedLastTick;
   private boolean unpausedLastTick;
   private boolean pausedThisTick;
   private boolean cancelRequested;
   private boolean calcFailedLastTick;
   private volatile AbstractNodeCostSearch inProgress;
   private final Object pathCalcLock = new Object();
   private final Object pathPlanLock = new Object();
   private BetterBlockPos expectedSegmentStart;
   private final LinkedBlockingQueue<PathEvent> toDispatch = new LinkedBlockingQueue<>();
   private int behaviorTick = 0;
   private int lastBackgroundReplanTick = -100;
   private int nextCalcFailCooldownUntilTick = 0;
   private Goal lastFailedPlanAheadGoal = null;
   private int calcFailCooldownUntilTick = 0;
   private Goal lastFailedCalcGoal = null;
   private BetterBlockPos lastFailedCalcStart = null;

   public PathingBehavior(Baritone baritone) {
      super(baritone);
   }

   private void queuePathEvent(PathEvent event) {
      this.toDispatch.add(event);
   }

   private void dispatchEvents() {
      ArrayList<PathEvent> curr = new ArrayList<>();
      this.toDispatch.drainTo(curr);
      this.calcFailedLastTick = curr.contains(PathEvent.CALC_FAILED);

      for (PathEvent event : curr) {
         this.baritone.getGameEventHandler().onPathEvent(event);
      }
   }

   @Override
   public void onTickServer() {
      this.dispatchEvents();
      this.expectedSegmentStart = this.pathStart();
      this.baritone.getPathingControlManager().prePathingTick();
      this.tickPath();
      this.ticksElapsedSoFar++;
      this.dispatchEvents();
   }

   public void shutdown() {
      this.secretInternalSegmentCancel();
      this.baritone.getPathingControlManager().cancelEverything();
   }

   private void tickPath() {
      this.behaviorTick++;
      this.pausedThisTick = false;
      if (this.pauseRequestedLastTick && this.safeToCancel) {
         this.pauseRequestedLastTick = false;
         if (this.unpausedLastTick) {
            this.baritone.getInputOverrideHandler().clearAllKeys();
            this.baritone.getInputOverrideHandler().getBlockBreakHelper().stopBreakingBlock();
         }

         this.unpausedLastTick = false;
         this.pausedThisTick = true;
      } else {
         this.unpausedLastTick = true;
         if (this.cancelRequested) {
            this.cancelRequested = false;
            this.baritone.getInputOverrideHandler().clearAllKeys();
         }

         synchronized (this.pathPlanLock) {
            synchronized (this.pathCalcLock) {
               if (this.inProgress != null) {
                  BetterBlockPos calcFrom = this.inProgress.getStart();
                  Optional<IPath> currentBest = this.inProgress.bestPathSoFar();
                  if ((this.current == null || (!this.current.getPath().getDest().equals(calcFrom) && !this.current.containsUpcomingPos(calcFrom)))
                     && !calcFrom.equals(this.ctx.feetPos())
                     && !calcFrom.equals(this.expectedSegmentStart)
                     && (
                        !currentBest.isPresent()
                           || !currentBest.get().positions().contains(this.ctx.feetPos()) && !currentBest.get().positions().contains(this.expectedSegmentStart)
                     )) {
                     this.inProgress.cancel();
                  }
               }
            }

            if (this.current == null) {
               return;
            }

            this.safeToCancel = this.current.onTick();
            if (!this.current.failed() && !this.current.finished()) {
               if (this.safeToCancel && this.next != null && this.next.snipsnapifpossible()) {
                  this.logDebug("Splicing into planned next path early...");
                  this.queuePathEvent(PathEvent.SPLICING_ONTO_NEXT_EARLY);
                  boolean prevExternal = this.current != null && this.current.isExternalSteeringActive();
                  this.next.setExternalSteeringActive(prevExternal);
                  this.current = this.next;
                  this.next = null;
                  if (!prevExternal) {
                     this.current.onTick();
                  }
               } else {
                  if (this.baritone.settings().splicePath.get()) {
                     this.current = this.current.trySplice(this.next);
                  }

                  if (this.next != null && this.current.getPath().getDest().equals(this.next.getPath().getDest())) {
                     this.next = null;
                  }

                  synchronized (this.pathCalcLock) {
                     if (this.inProgress != null) {
                        return;
                     }

                     if (this.next != null) {
                        return;
                     }

                     if (this.goal == null || this.goal.isInGoal(this.current.getPath().getDest())) {
                        return;
                     }

                     if (this.ticksRemainingInSegment(false).orElseThrow(IllegalStateException::new)
                        < (double)this.baritone.settings().planningTickLookahead.get().intValue()) {
                        if (Objects.equals(this.goal, this.lastFailedPlanAheadGoal)
                           && this.behaviorTick < this.nextCalcFailCooldownUntilTick) {
                           return;
                        }
                        this.logDebug("Path almost over. Planning ahead...");
                        this.queuePathEvent(PathEvent.NEXT_SEGMENT_CALC_STARTED);
                        this.findPathInNewThread(this.current.getPath().getDest(), false, this.context);
                     }
                  }
               }
            } else {
               boolean prevExternal = this.current != null && this.current.isExternalSteeringActive();
               this.current = null;
               if (this.goal != null && !this.goal.isInGoal(this.ctx.feetPos())) {
                  if (this.next != null
                     && !this.next.getPath().positions().contains(this.ctx.feetPos())
                     && !this.next.getPath().positions().contains(this.expectedSegmentStart)) {
                     this.logDebug("Discarding next path as it does not contain current position");
                     this.queuePathEvent(PathEvent.DISCARD_NEXT);
                     this.next = null;
                  }

                  if (this.next != null) {
                     this.logDebug("Continuing on to planned next path");
                     this.queuePathEvent(PathEvent.CONTINUING_ONTO_PLANNED_NEXT);
                     this.next.setExternalSteeringActive(prevExternal);
                     this.current = this.next;
                     this.next = null;
                     if (!prevExternal) {
                        this.current.onTick();
                     }
                  } else {
                     synchronized (this.pathCalcLock) {
                        if (this.inProgress != null) {
                           this.queuePathEvent(PathEvent.PATH_FINISHED_NEXT_STILL_CALCULATING);
                           return;
                        }

                        this.queuePathEvent(PathEvent.CALC_STARTED);
                        this.findPathInNewThread(this.expectedSegmentStart, true, this.context);
                     }
                  }
               } else {
                  this.logDebug("All done. At " + this.goal);
                  this.queuePathEvent(PathEvent.AT_GOAL);
                  this.next = null;
                  if (this.baritone.settings().disconnectOnArrival.get()) {
                     this.ctx.world().disconnect();
                  }
               }
            }
         }
      }
   }

   public void secretInternalSetGoal(Goal goal) {
      if (!Objects.equals(this.goal, goal)) {
         this.nextCalcFailCooldownUntilTick = 0;
         this.lastFailedPlanAheadGoal = null;
         this.calcFailCooldownUntilTick = 0;
         this.lastFailedCalcGoal = null;
         this.lastFailedCalcStart = null;
      }
      this.goal = goal;
   }

   public boolean secretInternalSetGoalAndPath(PathingCommand command) {
      this.secretInternalSetGoal(command.goal);
      if (command instanceof PathingCommandContext) {
         this.context = ((PathingCommandContext)command).desiredCalcContext;
      } else {
         this.context = new CalculationContext(this.baritone, true);
      }

      if (this.goal == null) {
         return false;
      } else if (!this.goal.isInGoal(this.ctx.feetPos()) && !this.goal.isInGoal(this.expectedSegmentStart)) {
         synchronized (this.pathPlanLock) {
            if (this.current != null) {
               return false;
            } else {
               boolean var10000;
               synchronized (this.pathCalcLock) {
                  if (this.inProgress != null) {
                     return false;
                  }
                  if (Objects.equals(this.goal, this.lastFailedCalcGoal)
                     && Objects.equals(this.expectedSegmentStart, this.lastFailedCalcStart)
                     && this.behaviorTick < this.calcFailCooldownUntilTick) {
                     return false;
                  }

                  this.queuePathEvent(PathEvent.CALC_STARTED);
                  this.findPathInNewThread(this.expectedSegmentStart, true, this.context);
                  var10000 = true;
               }

               return var10000;
            }
         }
      } else {
         return false;
      }
   }

   public boolean replanInBackground(PathingCommand command) {
      this.secretInternalSetGoal(command.goal);
      if (command instanceof PathingCommandContext) {
         this.context = ((PathingCommandContext)command).desiredCalcContext;
      } else {
         this.context = new CalculationContext(this.baritone, true);
      }

      if (this.goal == null) {
         this.softCancelIfSafe();
         return false;
      } else if (this.current == null) {
         return this.secretInternalSetGoalAndPath(command);
      } else {
         synchronized (this.pathPlanLock) {
            synchronized (this.pathCalcLock) {
               if (this.current == null) {
                  return this.secretInternalSetGoalAndPath(command);
               }
               if (this.inProgress != null) {
                  return false;
               }
               int remaining = this.current.getPath().length() - this.current.getPosition();
               if (this.behaviorTick - this.lastBackgroundReplanTick < 10 && remaining > 3) {
                  return false;
               }
               int lookIdx = Math.min(this.current.getPosition() + 3, this.current.getPath().length() - 1);
               BlockPos replanStart = this.current.getPath().positions().get(lookIdx);
               this.next = null;
               this.lastBackgroundReplanTick = this.behaviorTick;
               this.queuePathEvent(PathEvent.NEXT_SEGMENT_CALC_STARTED);
               this.findPathInNewThread(replanStart, false, this.context);
               return true;
            }
         }
      }
   }

   @Override
   public Goal getGoal() {
      return this.goal;
   }

   @Override
   public boolean isPathing() {
      return this.hasPath() && !this.pausedThisTick;
   }

   public PathExecutor getCurrent() {
      return this.current;
   }

   public PathExecutor getNext() {
      return this.next;
   }

   @Override
   public Optional<AbstractNodeCostSearch> getInProgress() {
      return Optional.ofNullable(this.inProgress);
   }

   @Override
   public boolean isSafeToCancel() {
      return this.current == null || this.safeToCancel;
   }

   public void requestPause() {
      this.pauseRequestedLastTick = true;
   }

   public boolean cancelSegmentIfSafe() {
      if (this.isSafeToCancel()) {
         this.secretInternalSegmentCancel();
         return true;
      } else {
         return false;
      }
   }

   @Override
   public boolean cancelEverything() {
      boolean doIt = this.isSafeToCancel();
      if (doIt) {
         this.secretInternalSegmentCancel();
      }

      this.baritone.getPathingControlManager().cancelEverything();
      return doIt;
   }

   public boolean calcFailedLastTick() {
      return this.calcFailedLastTick;
   }

   public void softCancelIfSafe() {
      synchronized (this.pathPlanLock) {
         this.getInProgress().ifPresent(AbstractNodeCostSearch::cancel);
         if (!this.isSafeToCancel()) {
            return;
         }

         this.current = null;
         this.next = null;
      }

      this.cancelRequested = true;
   }

   private void secretInternalSegmentCancel() {
      this.queuePathEvent(PathEvent.CANCELED);
      synchronized (this.pathPlanLock) {
         this.getInProgress().ifPresent(AbstractNodeCostSearch::cancel);
         if (this.current != null) {
            this.current = null;
            this.next = null;
            this.baritone.getInputOverrideHandler().clearAllKeys();
            this.baritone.getInputOverrideHandler().getBlockBreakHelper().stopBreakingBlock();
         }
      }
   }

   @Override
   public void forceCancel() {
      this.cancelEverything();
      this.secretInternalSegmentCancel();
      synchronized (this.pathCalcLock) {
         this.inProgress = null;
      }
   }

   public CalculationContext secretInternalGetCalculationContext() {
      return this.context;
   }

   @Override
   public Optional<Double> estimatedTicksToGoal() {
      BetterBlockPos currentPos = this.ctx.feetPos();
      if (this.goal != null && currentPos != null && this.startPosition != null) {
         if (this.goal.isInGoal(this.ctx.feetPos())) {
            this.resetEstimatedTicksToGoal();
            return Optional.of(0.0);
         } else if (this.ticksElapsedSoFar == 0) {
            return Optional.empty();
         } else {
            double current = this.goal.heuristic(currentPos.x, currentPos.y, currentPos.z);
            double start = this.goal.heuristic(this.startPosition.x, this.startPosition.y, this.startPosition.z);
            if (current == start) {
               return Optional.empty();
            } else {
               double eta = Math.abs(current - this.goal.heuristic()) * (double)this.ticksElapsedSoFar / Math.abs(start - current);
               return Optional.of(eta);
            }
         }
      } else {
         return Optional.empty();
      }
   }

   private void resetEstimatedTicksToGoal() {
      this.resetEstimatedTicksToGoal(this.expectedSegmentStart);
   }

   private void resetEstimatedTicksToGoal(BlockPos start) {
      this.resetEstimatedTicksToGoal(new BetterBlockPos(start));
   }

   private void resetEstimatedTicksToGoal(BetterBlockPos start) {
      this.ticksElapsedSoFar = 0;
      this.startPosition = start;
   }

   @Override
   public BetterBlockPos pathStart() {
      BetterBlockPos feet = this.ctx.feetPos();
      if (!MovementHelper.canWalkOn(this.ctx, feet.down())) {
         if (this.ctx.entity().onGround()) {
            double playerX = this.ctx.entity().getX();
            double playerZ = this.ctx.entity().getZ();
            ArrayList<BetterBlockPos> closest = new ArrayList<>();

            for (int dx = -1; dx <= 1; dx++) {
               for (int dz = -1; dz <= 1; dz++) {
                  closest.add(new BetterBlockPos(feet.x + dx, feet.y, feet.z + dz));
               }
            }

            closest.sort(
               Comparator.comparingDouble(
                  pos -> ((double)pos.x + 0.5 - playerX) * ((double)pos.x + 0.5 - playerX) + ((double)pos.z + 0.5 - playerZ) * ((double)pos.z + 0.5 - playerZ)
               )
            );

            for (int i = 0; i < 4; i++) {
               BetterBlockPos possibleSupport = closest.get(i);
               double xDist = Math.abs((double)possibleSupport.x + 0.5 - playerX);
               double zDist = Math.abs((double)possibleSupport.z + 0.5 - playerZ);
               if ((!(xDist > 0.8) || !(zDist > 0.8))
                  && MovementHelper.canWalkOn(this.ctx, possibleSupport.down())
                  && MovementHelper.canWalkThrough(this.ctx, possibleSupport)
                  && MovementHelper.canWalkThrough(this.ctx, possibleSupport.up())) {
                  return possibleSupport;
               }
            }
         } else if (MovementHelper.isWater(this.ctx, feet.down())) {
            return feet.down();
         } else if (MovementHelper.canWalkOn(this.ctx, feet.down().down())) {
            return feet.down();
         }
      }

      return feet;
   }

   private void findPathInNewThread(BlockPos start, boolean talkAboutIt, CalculationContext context) {
      if (!Thread.holdsLock(this.pathCalcLock)) {
         throw new IllegalStateException("Must be called with synchronization on pathCalcLock");
      } else if (this.inProgress != null) {
         throw new IllegalStateException("Already doing it");
      } else if (!context.safeForThreadedUse) {
         throw new IllegalStateException("Improper context thread safety level");
      } else {
         Goal goal = this.goal;
         if (goal == null) {
            this.logDebug("no goal");
         } else {
            long primaryTimeout;
            long failureTimeout;
            if (this.current == null) {
               long basePrimary = this.baritone.settings().primaryTimeoutMS.get();
               long baseFailure = this.baritone.settings().failureTimeoutMS.get();
               if (goal.prefersCompletePathWithinLocalRange()
                       && goal.localSearchEstimate(start.getX(), start.getY(), start.getZ()) <= 64.0) {
                  basePrimary = Math.max(basePrimary, 650L);
                  baseFailure = Math.max(baseFailure, 1500L);
               }
               primaryTimeout = basePrimary;
               failureTimeout = baseFailure;
            } else {
               primaryTimeout = this.baritone.settings().planAheadPrimaryTimeoutMS.get();
               failureTimeout = this.baritone.settings().planAheadFailureTimeoutMS.get();
            }
            final long effectivePrimary = Math.min(primaryTimeout, goal.maxPrimaryTimeoutMs());
            final long effectiveFailure = Math.max(effectivePrimary, Math.min(failureTimeout, goal.maxFailureTimeoutMs()));

            AbstractNodeCostSearch pathfinder = createPathfinder(start, goal, this.current == null ? null : this.current.getPath(), context);
            if (!Objects.equals(pathfinder.getGoal(), goal)) {
               this.logDebug("Simplifying " + goal.getClass() + " to GoalXZ due to distance");
            }

            this.inProgress = pathfinder;
            PlayerEngine.getExecutor()
               .execute(
                  () -> {
                     if (talkAboutIt) {
                        this.logDebug("Starting to search for path from " + start + " to " + goal);
                     }

                     PathCalculationResult calcResult = pathfinder.calculate(effectivePrimary, effectiveFailure);
                     synchronized (this.pathPlanLock) {
                        Optional<PathExecutor> executor = calcResult.getPath().map(p -> new PathExecutor(this, p));
                        if (this.current == null) {
                           if (executor.isPresent()) {
                              if (executor.get().getPath().positions().contains(this.expectedSegmentStart)) {
                                 this.queuePathEvent(PathEvent.CALC_FINISHED_NOW_EXECUTING);
                                 this.current = executor.get();
                                 this.resetEstimatedTicksToGoal(start);
                              } else {
                                 this.logDebug("Warning: discarding orphan path segment with incorrect start");
                              }
                           } else if (calcResult.getType() != PathCalculationResult.Type.CANCELLATION
                              && calcResult.getType() != PathCalculationResult.Type.EXCEPTION) {
                              this.calcFailCooldownUntilTick = this.behaviorTick + 20;
                              this.lastFailedCalcGoal = goal;
                              this.lastFailedCalcStart = new BetterBlockPos(start);
                              this.queuePathEvent(PathEvent.CALC_FAILED);
                           }
                        } else if (this.next == null) {
                           if (executor.isPresent()) {
                              BlockPos newSrc = executor.get().getPath().getSrc();
                              if (newSrc.equals(this.current.getPath().getDest()) || this.current.containsUpcomingPos(newSrc)) {
                                 this.queuePathEvent(PathEvent.NEXT_SEGMENT_CALC_FINISHED);
                                 this.next = executor.get();
                              } else {
                                 this.logDebug("Warning: discarding orphan next segment with incorrect start");
                              }
                           } else {
                              this.nextCalcFailCooldownUntilTick = this.behaviorTick + 25;
                              this.lastFailedPlanAheadGoal = goal;
                              this.queuePathEvent(PathEvent.NEXT_CALC_FAILED);
                           }
                        } else {
                           this.baritone.logDirect("Warning: PathingBehavior illegal state! Discarding invalid path!");
                        }

                        if (talkAboutIt && this.current != null && this.current.getPath() != null) {
                           if (goal.isInGoal(this.current.getPath().getDest())) {
                              this.logDebug(
                                 "Finished finding a path from "
                                    + start
                                    + " to "
                                    + goal
                                    + ". "
                                    + this.current.getPath().getNumNodesConsidered()
                                    + " nodes considered"
                              );
                           } else {
                              this.logDebug(
                                 "Found path segment from "
                                    + start
                                    + " towards "
                                    + goal
                                    + ". "
                                    + this.current.getPath().getNumNodesConsidered()
                                    + " nodes considered"
                              );
                           }
                        }

                        synchronized (this.pathCalcLock) {
                           this.inProgress = null;
                        }
                     }
                  }
               );
         }
      }
   }

   private static AbstractNodeCostSearch createPathfinder(BlockPos start, Goal goal, IPath previous, CalculationContext context) {
      Goal transformed = goal;
      if (context.baritone.settings().simplifyUnloadedYCoord.get() && goal instanceof IGoalRenderPos) {
         BlockPos pos = ((IGoalRenderPos)goal).getGoalPos();
         if (!context.bsi.worldContainsLoadedChunk(pos.getX(), pos.getZ())) {
            transformed = new GoalXZ(pos.getX(), pos.getZ());
         }
      }

      Favoring favoring = new Favoring(context.getBaritone().getEntityContext(), previous, context);
      return new AStarPathFinder(start.getX(), start.getY(), start.getZ(), transformed, favoring, context);
   }

   private void logDebug(String message) {
      this.baritone.logDebug(message);
   }

   public void writeToPacket(FriendlyByteBuf buf) {
      PathExecutor.writeToPacket(this.current, buf);
      PathExecutor.writeToPacket(this.next, buf);
   }
}
