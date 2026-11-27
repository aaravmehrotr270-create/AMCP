package com.player2.playerengine.tasks.entity;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.chains.MobDefenseChain;
import com.player2.playerengine.mixins.LivingEntityMixin;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.util.helpers.LookHelper;
import com.player2.playerengine.util.helpers.StorageHelper;
import com.player2.playerengine.util.slots.PlayerSlot;
import java.util.List;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TieredItem;

public abstract class AbstractKillEntityTask extends AbstractDoToEntityTask {
   private static final double OTHER_FORCE_FIELD_RANGE = 2.0;
   private static final double CONSIDER_COMBAT_RANGE = 10.0;

   protected AbstractKillEntityTask() {
      this(10.0, 2.0);
   }

   protected AbstractKillEntityTask(double combatGuardLowerRange, double combatGuardLowerFieldRadius) {
      super(combatGuardLowerRange, combatGuardLowerFieldRadius);
   }

   protected AbstractKillEntityTask(double maintainDistance, double combatGuardLowerRange, double combatGuardLowerFieldRadius) {
      super(maintainDistance, combatGuardLowerRange, combatGuardLowerFieldRadius);
   }

   public static Item bestWeapon(PlayerEngineController mod) {
      TieredItem toolItem1 = null;
      List<ItemStack> invStacks = mod.getItemStorage().getItemStacksPlayerInventory(true);
      TieredItem toolItem2 = MobDefenseChain.getBestWeapon(mod);
      if (toolItem2 != null) {
         return toolItem2;
      } else {
         Item item = StorageHelper.getItemStackInSlot(PlayerSlot.getEquipSlot(mod.getInventory())).getItem();
         float bestDamage = Float.NEGATIVE_INFINITY;
         if (item instanceof TieredItem handToolItem) {
            bestDamage = handToolItem.getTier().getAttackDamageBonus();
         }

         for (ItemStack invStack : invStacks) {
            Item itemDamage = invStack.getItem();
            if (itemDamage instanceof TieredItem) {
               TieredItem toolItem = (TieredItem)itemDamage;
               float itemDamagex = toolItem.getTier().getAttackDamageBonus();
               if (itemDamagex > bestDamage) {
                  toolItem1 = toolItem;
                  bestDamage = itemDamagex;
               }
            }
         }

         return toolItem1;
      }
   }

   public static boolean equipWeapon(PlayerEngineController mod) {
      Item bestWeapon = bestWeapon(mod);
      Item equipedWeapon = StorageHelper.getItemStackInSlot(PlayerSlot.getEquipSlot(mod.getInventory())).getItem();
      if (bestWeapon != null && bestWeapon != equipedWeapon) {
         mod.getSlotHandler().forceEquipItem(bestWeapon);
         return true;
      } else {
         return false;
      }
   }

   @Override
   protected Task onEntityInteract(PlayerEngineController mod, Entity entity) {
      if (!equipWeapon(mod)) {
         float hitProg = this.getAttackCooldownProgress(mod.getPlayer(), 0.0F);
         if (hitProg >= 1.0F && (mod.getPlayer().onGround() || mod.getPlayer().getDeltaMovement().y() < 0.0 || mod.getPlayer().isInWater())) {
            LookHelper.lookAt(mod, entity.getEyePosition());
            mod.getControllerExtras().attack(entity);
         }
      }

      return null;
   }

   public float getAttackCooldownProgressPerTick(LivingEntity entity) {
      return 5.0F;
   }

   public float getAttackCooldownProgress(LivingEntity entity, float baseTime) {
      // AMCP fork 补丁：原来这里强转 (LivingEntityMixin) 读 attackStrengthTicker，
      // 但那是 mixin @Accessor，本 fork 没挂 mixin 注解处理器 → 运行时强转失败/读到 0，
      // getAttackCooldownProgress 永远 < 1.0，于是"一直挥手但从不真打"（僵尸打它不还手）。
      // 直接调原版公开 API：getAttackStrengthScale(0..1) 才是玩家真实的攻击冷却。
      if (entity instanceof net.minecraft.world.entity.player.Player pl) {
         return pl.getAttackStrengthScale(baseTime);
      }
      return 1.0F;   // 不是玩家就当作冷却已满
   }
}
