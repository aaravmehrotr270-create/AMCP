package com.player2.playerengine.util.baritone;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.automaton.api.pathing.goals.Goal;
import com.player2.playerengine.util.Debug;
import com.player2.playerengine.util.helpers.BaritoneHelper;
import com.player2.playerengine.util.helpers.ProjectileHelper;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;

public class GoalDodgeProjectiles implements Goal {
   private static final double Y_SCALE = 0.3F;
   private static final long SNAPSHOT_TTL_NS = 150_000_000L;
   private final PlayerEngineController mod;
   private final double distanceHorizontal;
   private final double distanceVertical;
   private final List<CachedProjectile> cachedProjectiles = new ArrayList<>();
   private volatile List<CachedProjectile> cachedSnapshot;
   private volatile long snapshotNanos;

   public GoalDodgeProjectiles(PlayerEngineController mod, double distanceHorizontal, double distanceVertical) {
      this.mod = mod;
      this.distanceHorizontal = distanceHorizontal;
      this.distanceVertical = distanceVertical;
   }

   @Override
   public long maxPrimaryTimeoutMs() {
      return 300L;
   }

   @Override
   public long maxFailureTimeoutMs() {
      return 600L;
   }

   private List<CachedProjectile> snapshot() {
      long now = System.nanoTime();
      List<CachedProjectile> snap = this.cachedSnapshot;
      if (snap != null && now - this.snapshotNanos < SNAPSHOT_TTL_NS) {
         return snap;
      }
      synchronized (BaritoneHelper.MINECRAFT_LOCK) {
         List<CachedProjectile> live = this.getProjectiles();
         snap = live == null || live.isEmpty() ? List.of() : List.copyOf(live);
      }
      this.cachedSnapshot = snap;
      this.snapshotNanos = now;
      return snap;
   }

   private static boolean isInvalidProjectile(CachedProjectile projectile) {
      return projectile == null;
   }

   @Override
   public boolean isInGoal(int x, int y, int z) {
      List<CachedProjectile> projectiles = this.snapshot();
      if (!projectiles.isEmpty()) {
         Vec3 p = new Vec3((double)x, (double)y, (double)z);
         for (int i = 0; i < projectiles.size(); i++) {
            CachedProjectile projectile = projectiles.get(i);
            if (!isInvalidProjectile(projectile)) {
               try {
                  if (projectile.needsToRecache()) {
                     projectile.setCacheHit(ProjectileHelper.calculateArrowClosestApproach(projectile, p));
                  }

                  Vec3 hit = projectile.getCachedHit();
                  if (this.isHitCloseEnough(hit, p)) {
                     return false;
                  }
               } catch (Exception var111) {
                  Debug.logWarning("Weird exception caught while checking for goal: " + var111.getMessage());
               }
            }
         }
      }

      return true;
   }

   @Override
   public double heuristic(int x, int y, int z) {
      List<CachedProjectile> projectiles = this.snapshot();
      if (projectiles.isEmpty()) {
         return 0.0;
      }
      Vec3 p = new Vec3((double)x, (double)y, (double)z);
      double costFactor = 0.0;
      for (int i = 0; i < projectiles.size(); i++) {
         CachedProjectile projectile = projectiles.get(i);
         if (!isInvalidProjectile(projectile)) {
            if (projectile.needsToRecache()) {
               projectile.setCacheHit(ProjectileHelper.calculateArrowClosestApproach(projectile, p));
            }

            Vec3 hit = projectile.getCachedHit();
            double arrowPenalty = ProjectileHelper.getFlatDistanceSqr(
               projectile.position.x, projectile.position.z, projectile.velocity.x, projectile.velocity.z, p.x, p.z
            );
            if (this.isHitCloseEnough(hit, p)) {
               costFactor += arrowPenalty;
            }
         }
      }

      return -1.0 * costFactor;
   }

   private boolean isHitCloseEnough(Vec3 hit, Vec3 to) {
      Vec3 delta = to.subtract(hit);
      double horizontalSquared = delta.x * delta.x + delta.z * delta.z;
      double vertical = Math.abs(delta.y);
      return horizontalSquared < this.distanceHorizontal * this.distanceHorizontal && vertical < this.distanceVertical;
   }

   private List<CachedProjectile> getProjectiles() {
      return this.mod.getEntityTracker().getProjectiles();
   }
}
