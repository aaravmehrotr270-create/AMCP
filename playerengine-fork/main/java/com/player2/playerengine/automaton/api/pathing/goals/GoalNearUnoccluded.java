package com.player2.playerengine.automaton.api.pathing.goals;

import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.SettingsUtil;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.process.BuilderProcess;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/**
 * A {@link GoalNear} specialization that rejects stand positions separated from
 * the target by solid walls/roofs on the server thread before pathfinding begins.
 */
public class GoalNearUnoccluded extends GoalNear {
   private final Set<BetterBlockPos> validStands;
   private final int minX;
   private final int maxX;
   private final int minY;
   private final int maxY;
   private final int minZ;
   private final int maxZ;

   public GoalNearUnoccluded(BlockPos pos, int range, Set<BetterBlockPos> validStands) {
      super(pos, range);
      this.validStands = validStands == null || validStands.isEmpty()
         ? Collections.emptySet()
         : Collections.unmodifiableSet(new HashSet<>(validStands));
      int loX = Integer.MAX_VALUE;
      int hiX = Integer.MIN_VALUE;
      int loY = Integer.MAX_VALUE;
      int hiY = Integer.MIN_VALUE;
      int loZ = Integer.MAX_VALUE;
      int hiZ = Integer.MIN_VALUE;
      for (BetterBlockPos stand : this.validStands) {
         if (stand.x < loX) loX = stand.x;
         if (stand.x > hiX) hiX = stand.x;
         if (stand.y < loY) loY = stand.y;
         if (stand.y > hiY) hiY = stand.y;
         if (stand.z < loZ) loZ = stand.z;
         if (stand.z > hiZ) hiZ = stand.z;
      }
      this.minX = loX;
      this.maxX = hiX;
      this.minY = loY;
      this.maxY = hiY;
      this.minZ = loZ;
      this.maxZ = hiZ;
   }

   /**
    * Precomputes unobstructed standing tiles within {@code range} on the server thread
    * so A* never calls world clip logic from a worker thread.
    */
   public static Goal forTarget(BlockPos pos, int range, Level world) {
      if (pos == null) {
         return new GoalNear(BlockPos.ZERO, Math.max(0, range));
      }
      if (range <= 0 || world == null) {
         return new GoalNear(pos, Math.max(0, range));
      }
      BlockStateInterface bsi = new BlockStateInterface(world);
      if (!bsi.worldContainsLoadedChunk(pos.getX(), pos.getZ())) {
         return new GoalNear(pos, range);
      }
      BlockState targetState = bsi.get0(pos);
      boolean solidTarget = targetState.blocksMotion();
      double maxReach = Math.max(4.5, (double)range + 1.5);
      Vec3 targetCenter = Vec3.atCenterOf(pos);
      int rangeSq = range * range;
      Set<BetterBlockPos> stands = new HashSet<>();
      for (int dx = -range; dx <= range; dx++) {
         for (int dy = -range; dy <= range; dy++) {
            for (int dz = -range; dz <= range; dz++) {
               if (dx * dx + dy * dy + dz * dz > rangeSq) {
                  continue;
               }
               BetterBlockPos stand = new BetterBlockPos(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
               boolean waterStand = MovementHelper.isWater(bsi.get0(stand));
               if (bsi.get0(stand).blocksMotion() || (!waterStand && bsi.get0(stand.above()).blocksMotion())) {
                  continue;
               }
               if (stand.equals(pos)) {
                  stands.add(stand);
                  continue;
               }
               if (solidTarget) {
                  if (BuilderProcess.hasUnobstructedBreakSightline(stand, pos, bsi, maxReach)) {
                     stands.add(stand);
                  }
               } else {
                  double eyeY = (double)stand.y + (MovementHelper.isBottomSlab(bsi.get0(stand.below())) ? 1.12 : 1.62);
                  Vec3 eye = new Vec3((double)stand.x + 0.5, eyeY, (double)stand.z + 0.5);
                  BlockHitResult eyeHit = bsi.access.clip(new ClipContext(
                     eye, targetCenter, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()));
                  if (eyeHit.getType() == HitResult.Type.MISS) {
                     stands.add(stand);
                  }
               }
            }
         }
      }
      if (stands.isEmpty() || (range >= 2 && stands.size() <= 1 && !solidTarget)) {
         return new GoalNear(pos, range);
      }
      return new GoalNearUnoccluded(pos, range, stands);
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      if (this.validStands.isEmpty()) {
         return super.isInGoal(x, y, z);
      }
      return this.validStands.contains(new BetterBlockPos(x, y, z));
   }

   @Override
   public double heuristic(int x, int y, int z) {
      if (this.validStands.isEmpty()) {
         return super.heuristic(x, y, z);
      }
      return BuilderProcess.boxHeuristic(x, y, z, this.minX, this.maxX, this.minY, this.maxY, this.minZ, this.maxZ);
   }

   @Override
   public double heuristic() {
      return this.validStands.isEmpty() ? super.heuristic() : 0.0;
   }

   @Override
   public boolean prefersCompletePathWithinLocalRange() {
      return !this.validStands.isEmpty();
   }

   @Override
   public boolean equals(Object o) {
      if (this == o) return true;
      if (!(o instanceof GoalNearUnoccluded other)) return false;
      return this.x == other.x && this.y == other.y && this.z == other.z
         && this.rangeSq == other.rangeSq
         && Objects.equals(this.validStands, other.validStands);
   }

   @Override
   public int hashCode() {
      return Objects.hash(this.x, this.y, this.z, this.rangeSq, this.validStands);
   }

   @Override
   public String toString() {
      return String.format(
         "GoalNearUnoccluded{x=%s, y=%s, z=%s, rangeSq=%d, stands=%d}",
         SettingsUtil.maybeCensor(this.x),
         SettingsUtil.maybeCensor(this.y),
         SettingsUtil.maybeCensor(this.z),
         this.rangeSq,
         this.validStands.size()
      );
   }
}
