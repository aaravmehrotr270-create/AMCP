package com.player2.playerengine.util.baritone;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.automaton.api.pathing.goals.Goal;
import com.player2.playerengine.automaton.api.pathing.goals.GoalXZ;
import com.player2.playerengine.automaton.api.pathing.goals.GoalYLevel;
import com.player2.playerengine.util.helpers.BaritoneHelper;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;

public abstract class GoalRunAwayFromEntities implements Goal {
   private static final long SNAPSHOT_TTL_NS = 200_000_000L;
   private static final int MAX_SNAPSHOT_ENTITIES = 16;

   private static final class EntitySnapshot {
      final Entity[] entities;
      final double[] xs;
      final double[] ys;
      final double[] zs;
      final int[] bx;
      final int[] by;
      final int[] bz;
      final int count;

      EntitySnapshot(Entity[] entities, double[] xs, double[] ys, double[] zs, int[] bx, int[] by, int[] bz, int count) {
         this.entities = entities;
         this.xs = xs;
         this.ys = ys;
         this.zs = zs;
         this.bx = bx;
         this.by = by;
         this.bz = bz;
         this.count = count;
      }
   }

   private final PlayerEngineController mod;
   private final double distance;
   private final boolean xzOnly;
   private final double penaltyFactor;
   private volatile EntitySnapshot cachedSnapshot;
   private volatile long snapshotNanos;

   public GoalRunAwayFromEntities(PlayerEngineController mod, double distance, boolean xzOnly, double penaltyFactor) {
      this.mod = mod;
      this.distance = distance;
      this.xzOnly = xzOnly;
      this.penaltyFactor = penaltyFactor;
   }

   @Override
   public long maxPrimaryTimeoutMs() {
      return 350L;
   }

   @Override
   public long maxFailureTimeoutMs() {
      return 700L;
   }

   private EntitySnapshot snapshot() {
      long now = System.nanoTime();
      EntitySnapshot snap = this.cachedSnapshot;
      if (snap != null && now - this.snapshotNanos < SNAPSHOT_TTL_NS) {
         return snap;
      }
      Entity[] arr = new Entity[MAX_SNAPSHOT_ENTITIES];
      double[] xs = new double[MAX_SNAPSHOT_ENTITIES];
      double[] ys = new double[MAX_SNAPSHOT_ENTITIES];
      double[] zs = new double[MAX_SNAPSHOT_ENTITIES];
      int[] bx = new int[MAX_SNAPSHOT_ENTITIES];
      int[] by = new int[MAX_SNAPSHOT_ENTITIES];
      int[] bz = new int[MAX_SNAPSHOT_ENTITIES];
      int count = 0;
      synchronized (BaritoneHelper.MINECRAFT_LOCK) {
         List<Entity> entities = this.getEntities(this.mod);
         if (entities != null) {
            for (int i = 0; i < entities.size() && count < MAX_SNAPSHOT_ENTITIES; i++) {
               Entity entity = entities.get(i);
               if (entity != null && entity.isAlive()) {
                  arr[count] = entity;
                  xs[count] = entity.getX();
                  ys[count] = entity.getY();
                  zs[count] = entity.getZ();
                  BlockPos bp = entity.blockPosition();
                  bx[count] = bp.getX();
                  by[count] = bp.getY();
                  bz[count] = bp.getZ();
                  count++;
               }
            }
         }
      }
      EntitySnapshot built = new EntitySnapshot(arr, xs, ys, zs, bx, by, bz, count);
      this.cachedSnapshot = built;
      this.snapshotNanos = now;
      return built;
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      EntitySnapshot snap = this.snapshot();
      double limitSq = this.distance * this.distance;
      for (int i = 0; i < snap.count; i++) {
         double dx = snap.xs[i] - (double)x;
         double dz = snap.zs[i] - (double)z;
         double sqDistance = dx * dx + dz * dz;
         if (!this.xzOnly) {
            double dy = snap.ys[i] - (double)y;
            sqDistance += dy * dy;
         }
         if (sqDistance < limitSq) {
            return false;
         }
      }
      return true;
   }

   @Override
   public double heuristic(int x, int y, int z) {
      EntitySnapshot snap = this.snapshot();
      double costSum = 0.0;
      int limit = Math.min(snap.count, 10);
      for (int i = 0; i < limit; i++) {
         double cost = this.getCostOfSnapshotEntity(
            snap.entities[i],
            snap.xs[i],
            snap.ys[i],
            snap.zs[i],
            snap.bx[i],
            snap.by[i],
            snap.bz[i],
            x,
            y,
            z
         );
         if (cost != 0.0) {
            costSum += 1.0 / cost;
         } else {
            costSum += 1000.0;
         }
      }
      if (limit > 0) {
         costSum /= (double)limit;
      }
      return costSum * this.penaltyFactor;
   }

   protected abstract List<Entity> getEntities(PlayerEngineController var1);

   protected double getCostOfSnapshotEntity(Entity entity, double ex, double ey, double ez, int bx, int by, int bz, int x, int y, int z) {
      double heuristic = 0.0;
      if (!this.xzOnly) {
         heuristic += GoalYLevel.calculate(by, y);
      }

      return heuristic + GoalXZ.calculate((double)(bx - x), (double)(bz - z));
   }

   protected double getCostOfEntity(Entity entity, int x, int y, int z) {
      double heuristic = 0.0;
      if (!this.xzOnly) {
         heuristic += GoalYLevel.calculate(entity.blockPosition().getY(), y);
      }

      return heuristic + GoalXZ.calculate((double)(entity.blockPosition().getX() - x), (double)(entity.blockPosition().getZ() - z));
   }
}
