package com.player2.playerengine.control;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.automaton.api.entity.LivingEntityHungerManager;
import com.player2.playerengine.eventbus.EventBus;
import com.player2.playerengine.eventbus.events.BlockBreakingCancelEvent;
import com.player2.playerengine.eventbus.events.BlockBreakingEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;

public class PlayerExtraController {
   private final PlayerEngineController mod;
   private BlockPos blockBreakPos;

   public PlayerExtraController(PlayerEngineController mod) {
      this.mod = mod;
      EventBus.subscribe(BlockBreakingEvent.class, evt -> this.onBlockBreak(evt.blockPos));
      EventBus.subscribe(BlockBreakingCancelEvent.class, evt -> this.onBlockStopBreaking());
   }

   private void onBlockBreak(BlockPos pos) {
      this.blockBreakPos = pos;
   }

   private void onBlockStopBreaking() {
      this.blockBreakPos = null;
   }

   public BlockPos getBreakingBlockPos() {
      return this.blockBreakPos;
   }

   public boolean isBreakingBlock() {
      return this.blockBreakPos != null;
   }

   public boolean inRange(Entity entity) {
      return this.mod.getPlayer().closerThan(entity, (double)this.mod.getModSettings().getEntityReachRange());
   }

   public void attack(Entity entity) {
      if (this.inRange(entity)) {
         // AMCP fork 补丁：原来调的是 doHurtTarget()——那是给 Mob 用的。Player 没重写它，
         // 落到 LivingEntity 的默认实现：只 setLastHurtMob 然后 return false，零伤害。
         // 表现就是"贴着僵尸一直挥手，一下都打不中"。玩家的近战要走 Player.attack()：
         // 武器伤害、攻击冷却、暴击/横扫/击退、NeoForge 的攻击事件都在那里。
         if (this.mod.getPlayer() instanceof net.minecraft.world.entity.player.Player player) {
            player.attack(entity);
         } else {
            this.mod.getPlayer().doHurtTarget(entity);
         }
         this.mod.getPlayer().swing(InteractionHand.MAIN_HAND);
         if (this.mod.getModSettings().isHungerEnabled()) {
            LivingEntityHungerManager hm = this.mod.getBaritone().getEntityContext().hungerManager();
            if (hm != null) {
               hm.addExhaustion(0.1F);
            }
         }
      }
   }
}
