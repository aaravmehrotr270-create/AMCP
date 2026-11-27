package com.player2.playerengine.automaton.utils;

import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.util.EnchantmentUtils;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

public class ToolSet {
   private final Map<Block, Double> breakStrengthCache = new HashMap<>();
   private final Function<Block, Double> backendCalculation;
   private final LivingEntity player;
   private final IBaritone baritone;

   public ToolSet(LivingEntity player) {
      this.player = player;
      this.baritone = IBaritone.KEY.get(player);
      if (this.baritone.settings().considerPotionEffects.get()) {
         double amplifier = this.potionAmplifier();
         Function<Double, Double> amplify = x -> amplifier * x;
         this.backendCalculation = amplify.compose(this::getBestDestructionTime);
      } else {
         this.backendCalculation = this::getBestDestructionTime;
      }
   }

   public double getStrVsBlock(BlockState state) {
      return this.breakStrengthCache.computeIfAbsent(state.getBlock(), this.backendCalculation);
   }

   private int getMaterialCost(ItemStack itemStack) {
      return itemStack.getItem() instanceof TieredItem ? 1 : -1;
   }

   public boolean hasSilkTouch(ItemStack stack) {
      return EnchantmentUtils.getEnchantmentLevel(stack, Enchantments.SILK_TOUCH) != 0;
   }

   public int getBestSlot(Block b, boolean preferSilkTouch) {
      return this.getBestSlot(b, preferSilkTouch, false);
   }

   public int getBestSlot(Block b, boolean preferSilkTouch, boolean pathingCalculation) {
      LivingEntityInventory inv = ((IInventoryProvider)this.player).getLivingInventory();
      if (this.baritone.settings().disableAutoTool.get() && pathingCalculation) {
         return inv.selectedSlot;
      } else {
         int limit = (!pathingCalculation || this.baritone.settings().allowInventory.get()) ? inv.main.size() : 9;
         if (b.defaultBlockState().getBlock().defaultDestroyTime() == 0.0F && pathingCalculation) {
            return inv.selectedSlot;
         }
         int best = inv.selectedSlot;
         if (best < 0 || best >= 9) {
            best = 0;
         }
         ItemStack currentStack = inv.getItem(best);
         double currentSpeed = isEligibleTool(currentStack) ? calculateSpeedVsBlock(currentStack, b.defaultBlockState()) : Double.NEGATIVE_INFINITY;
         double highestSpeed = Double.NEGATIVE_INFINITY;
         int lowestCost = Integer.MIN_VALUE;
         boolean bestSilkTouch = false;
         BlockState blockState = b.defaultBlockState();

         for (int i = 0; i < limit; i++) {
            ItemStack itemStack = inv.getItem(i);
            if (isEligibleTool(itemStack)) {
               double speed = calculateSpeedVsBlock(itemStack, blockState);
               boolean silkTouch = this.hasSilkTouch(itemStack);
               if (speed > highestSpeed) {
                  highestSpeed = speed;
                  best = i;
                  lowestCost = this.getMaterialCost(itemStack);
                  bestSilkTouch = silkTouch;
               } else if (speed == highestSpeed) {
                  int cost = this.getMaterialCost(itemStack);
                  if (cost < lowestCost && (silkTouch || !bestSilkTouch) || preferSilkTouch && !bestSilkTouch && silkTouch) {
                     highestSpeed = speed;
                     best = i;
                     lowestCost = cost;
                     bestSilkTouch = silkTouch;
                  } else if (!pathingCalculation && i == inv.selectedSlot && cost == lowestCost && silkTouch == bestSilkTouch) {
                     best = i;
                  }
               }
            }
         }

         // Keep currently selected hotbar slot when all candidates tie (e.g. instant-break foliage with bare hands).
         if (!pathingCalculation && currentSpeed >= highestSpeed && (best < 9 || currentSpeed == highestSpeed)) {
            return inv.selectedSlot;
         }

         return best;
      }
   }

   private boolean isEligibleTool(ItemStack itemStack) {
      return (this.baritone.settings().useSwordToMine.get() || !(itemStack.getItem() instanceof SwordItem))
         && (!this.baritone.settings().itemSaver.get() || itemStack.getDamageValue() < itemStack.getMaxDamage() || itemStack.getMaxDamage() <= 1);
   }

   private double getBestDestructionTime(Block b) {
      ItemStack stack = ((IInventoryProvider)this.player).getLivingInventory().getItem(this.getBestSlot(b, false, true));
      return calculateSpeedVsBlock(stack, b.defaultBlockState()) * this.avoidanceMultiplier(b);
   }

   private double avoidanceMultiplier(Block b) {
      return this.baritone.settings().blocksToAvoidBreaking.get().contains(b.builtInRegistryHolder().value()) ? 0.1 : 1.0;
   }

   public static double calculateSpeedVsBlock(ItemStack item, BlockState state) {
      float hardness = state.getDestroySpeed(null, null);
      if (hardness < 0.0F) {
         return -1.0;
      } else {
         float speed = item.getDestroySpeed(state);
         if (speed > 1.0F) {
            int effLevel = EnchantmentUtils.getEnchantmentLevel(item, Enchantments.EFFICIENCY);
            if (effLevel > 0 && !item.isEmpty()) {
               speed += (float)(effLevel * effLevel + 1);
            }
         }

         speed /= hardness;
         return !state.requiresCorrectToolForDrops() || !item.isEmpty() && item.isCorrectToolForDrops(state)
            ? (double)(speed / 30.0F)
            : (double)(speed / 100.0F);
      }
   }

   private double potionAmplifier() {
      double speed = 1.0;
      MobEffectInstance hasteEffect = this.player.getEffect(MobEffects.DIG_SPEED);
      if (hasteEffect != null) {
         speed *= 1.0 + (double)(hasteEffect.getAmplifier() + 1) * 0.2;
      }

      MobEffectInstance fatigueEffect = this.player.getEffect(MobEffects.DIG_SLOWDOWN);
      if (fatigueEffect != null) {
         switch (fatigueEffect.getAmplifier()) {
            case 0:
               speed *= 0.3;
               break;
            case 1:
               speed *= 0.09;
               break;
            case 2:
               speed *= 0.0027;
               break;
            default:
               speed *= 8.1E-4;
         }
      }

      return speed;
   }
}
