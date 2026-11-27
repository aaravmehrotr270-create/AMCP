package com.player2.playerengine.util.helpers;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.multiversion.DamageSourceWrapper;
import com.player2.playerengine.multiversion.MethodWrapper;
import java.util.Locale;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.CombatRules;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.monster.ZombifiedPiglin;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

public class EntityHelper {
   public static final double ENTITY_GRAVITY = 0.08;

   public static boolean isAngryAtPlayer(PlayerEngineController mod, Entity mob) {
      if (isZombifiedPiglinFamily(mob)) {
         if (mob instanceof Mob entity && entity.isAggressive() && entity.getTarget() == mod.getPlayer()) {
            return true;
         }

         return false;
      } else {
         boolean hostile = isProbablyHostileToPlayer(mod, mob);
         return mob instanceof Mob entity ? hostile && entity.getTarget() == mod.getPlayer() : hostile;
      }
   }

   public static boolean isZombifiedPiglinFamily(Entity entity) {
      if (entity == null) {
         return false;
      } else if (entity instanceof ZombifiedPiglin) {
         return true;
      } else {
         for (Class<?> type = entity.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            if (ZombifiedPiglin.class.isAssignableFrom(type)) {
               return true;
            }
         }

         ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
         if (key == null) {
            return false;
         } else {
            String path = key.getPath().toLowerCase(Locale.ROOT);
            return path.contains("zombified_piglin") || path.contains("zombie_piglin") || path.contains("zombifiedpiglin") || path.contains("zombiepiglin");
         }
      }
   }

   public static boolean isUntargetableSpiritId(String registryId) {
      if (registryId == null || registryId.isBlank()) {
         return false;
      }
      String lower = registryId.toLowerCase(Locale.ROOT);
      return "evilcraft:vengeance_spirit".equals(lower) || lower.contains("vengeance_spirit");
   }

   public static boolean isUntargetableSpirit(Entity entity) {
      if (entity == null || !entity.isAlive() || entity.isRemoved() || entity.isInvulnerable()) {
         return true;
      }
      if (entity instanceof LivingEntity le && (le.deathTime > 0 || le.getHealth() <= 0.0F)) {
         return true;
      }
      ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
      return key != null && isUntargetableSpiritId(key.toString());
   }

   public static boolean isProbablyHostileToPlayer(PlayerEngineController mod, Entity entity) {
      if (isUntargetableSpirit(entity)) {
         return false;
      }
      if (entity.isInvisible() && entity instanceof Mob invisibleMob
         && (mod == null || (invisibleMob.getTarget() != mod.getPlayer() && invisibleMob.getLastHurtByMob() != mod.getPlayer()))) {
         return false;
      }
      if (isZombifiedPiglinFamily(entity)) {
         return false;
      } else if (entity instanceof Mob mob) {
         if (mob instanceof Slime slime) {
            return slime.getAttributeValue(Attributes.ATTACK_DAMAGE) > 0.0;
         } else if (mob instanceof Piglin piglin) {
            return piglin.isAggressive() && !isTradingPiglin(mob) && piglin.isAdult();
         } else if (mob instanceof net.minecraft.world.entity.monster.Spider) {
            boolean targetingMe = mod != null && (mob.getTarget() == mod.getPlayer() || mob.getLastHurtByMob() == mod.getPlayer());
            if (!mob.isAggressive() && !targetingMe && mob.getLightLevelDependentMagicValue() >= 0.5F) {
               return false;
            }
            return true;
         } else {
            return mob instanceof EnderMan enderman
               ? enderman.isCreepy()
               : mob.isAggressive()
                  || mob instanceof Monster
                  || mob instanceof net.minecraft.world.entity.monster.Enemy
                  || mob.getType().getCategory() == net.minecraft.world.entity.MobCategory.MONSTER
                  || (mod != null && mob.getTarget() == mod.getPlayer());
         }
      } else {
         return false;
      }
   }

   public static boolean isTradingPiglin(Entity entity) {
      if (entity instanceof Piglin pig && pig.getHandSlots() != null) {
         for (ItemStack stack : pig.getHandSlots()) {
            if (stack.getItem().equals(Items.GOLD_INGOT)) {
               return true;
            }
         }
      }

      return false;
   }

   public static double calculateResultingPlayerDamage(LivingEntity player, DamageSource src, double damageAmount) {
      DamageSourceWrapper source = DamageSourceWrapper.of(src);
      if (player.isInvulnerableTo(src)) {
         return 0.0;
      } else {
         if (!source.bypassesArmor()) {
            damageAmount = (double)MethodWrapper.getDamageLeft(
               player, damageAmount, src, (double)player.getArmorValue(), player.getAttributeValue(Attributes.ARMOR_TOUGHNESS)
            );
         }

         if (!source.bypassesShield()) {
            if (player.hasEffect(MobEffects.DAMAGE_RESISTANCE) && source.isOutOfWorld()) {
               float k = (float)((player.getEffect(MobEffects.DAMAGE_RESISTANCE).getAmplifier() + 1) * 5);
               float j = 25.0F - k;
               double f = damageAmount * (double)j;
               damageAmount = Math.max(f / 25.0, 0.0);
            }

            if (damageAmount <= 0.0) {
               damageAmount = 0.0;
            } else {
               float k = EnchantmentHelper.getDamageProtection((ServerLevel)player.level(), player, src);
               if (k > 0.0F) {
                  damageAmount = (double)CombatRules.getDamageAfterMagicAbsorb((float)damageAmount, k);
               }
            }
         }

         return Math.max(damageAmount - (double)player.getAbsorptionAmount(), 0.0);
      }
   }
}
