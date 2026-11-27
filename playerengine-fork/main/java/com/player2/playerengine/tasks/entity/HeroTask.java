package com.player2.playerengine.tasks.entity;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.movement.GetToEntityTask;
import com.player2.playerengine.tasks.movement.PickupDroppedItemTask;
import com.player2.playerengine.tasks.movement.TimeoutWanderTask;
import com.player2.playerengine.tasks.resources.KillAndLootTask;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.helpers.EntityHelper;
import com.player2.playerengine.util.helpers.ItemHelper;
import java.util.Optional;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.phys.Vec3;

public class HeroTask extends Task {
   private static final double HERO_DEFENSE_RADIUS = 16.0;
   private boolean savedAllowBreak;

   @Override
   protected void onStart() {
      this.savedAllowBreak = this.controller.getBaritoneSettings().allowBreak.get();
      this.controller.getBaritoneSettings().allowBreak.set(false);
   }

   @Override
   protected Task onTick() {
      PlayerEngineController mod = this.controller;
      if (mod.getFoodChain().needsToEat()) {
         this.setDebugState("Eat first.");
         return null;
      } else {
         Optional<Entity> experienceOrb = mod.getEntityTracker().getClosestEntity(ExperienceOrb.class);
         if (experienceOrb.isPresent()) {
            this.setDebugState("Getting experience.");
            return new GetToEntityTask(experienceOrb.get());
         } else {
            Vec3 anchor = mod.getPlayer().position();
            Optional<Entity> localHostile = mod.getEntityTracker()
               .getClosestEntity(
                  anchor,
                  e -> (e instanceof Monster || e instanceof Slime) && !EntityHelper.isZombifiedPiglinFamily(e) && e.closerThan(mod.getPlayer(), 16.0),
                  Monster.class,
                  Slime.class
               );
            if (localHostile.isPresent()) {
               this.setDebugState("Killing nearby hostiles or picking hostile drops.");
               return new KillAndLootTask(localHostile.get().getClass(), new ItemTarget(ItemHelper.HOSTILE_MOB_DROPS));
            } else if (mod.getEntityTracker().itemDropped(ItemHelper.HOSTILE_MOB_DROPS)) {
               this.setDebugState("Picking hostile drops.");
               return new PickupDroppedItemTask(new ItemTarget(ItemHelper.HOSTILE_MOB_DROPS), true);
            } else {
               this.setDebugState("Searching for hostile mobs.");
               return TimeoutWanderTask.bounded((long)mod.getModSettings().getWanderBoundDefaultSeconds() * 1000L);
            }
         }
      }
   }

   @Override
   protected void onStop(Task interruptTask) {
      this.controller.getBaritoneSettings().allowBreak.set(this.savedAllowBreak);
   }

   @Override
   protected boolean isEqual(Task other) {
      return other instanceof HeroTask;
   }

   @Override
   protected String toDebugString() {
      return "Killing all hostile mobs.";
   }
}
