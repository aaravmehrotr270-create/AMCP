package com.player2.playerengine.automaton.behavior;

import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.automaton.api.entity.LivingEntityPlacementContext;
import com.player2.playerengine.automaton.utils.ToolSet;
import java.util.ArrayList;
import java.util.OptionalInt;
import java.util.Random;
import java.util.function.Predicate;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class InventoryBehavior extends Behavior {
   public InventoryBehavior(Baritone baritone) {
      super(baritone);
   }

   @Override
   public void onTickServer() {
      if (this.baritone.settings().allowInventory.get() && this.ctx.entity() instanceof IInventoryProvider player) {
         if (this.firstValidThrowaway(player.getLivingInventory()) >= 9) {
            this.swapWithHotBar(this.firstValidThrowaway(player.getLivingInventory()), 8, player.getLivingInventory());
         }

         int pick = this.bestToolAgainst(Blocks.STONE, PickaxeItem.class);
         if (pick >= 9) {
            for (int i = 0; i < 9; i++) {
               if (player.getLivingInventory().getItem(i).getItem() != Items.BUCKET) {
                  this.swapWithHotBar(pick, i, player.getLivingInventory());
                  break;
               }
            }
         }
      }
   }

   public void attemptToPutOnHotbar(int inMainInvy, Predicate<Integer> disallowedHotbar, LivingEntityInventory inventory) {
      OptionalInt destination = this.getTempHotbarSlot(disallowedHotbar);
      if (destination.isPresent()) {
         this.swapWithHotBar(inMainInvy, destination.getAsInt(), inventory);
      }
   }

   public OptionalInt getTempHotbarSlot(Predicate<Integer> disallowedHotbar) {
      LivingEntityInventory inventory = this.ctx.inventory();
      if (inventory == null) {
         return OptionalInt.empty();
      } else {
         ArrayList<Integer> candidates = new ArrayList<>();

         for (int i = 1; i < 8; i++) {
            if (((ItemStack)inventory.main.get(i)).isEmpty() && !disallowedHotbar.test(i)) {
               candidates.add(i);
            }
         }

         if (candidates.isEmpty()) {
            for (int ix = 1; ix < 8; ix++) {
               if (!disallowedHotbar.test(ix)) {
                  candidates.add(ix);
               }
            }
         }

         return candidates.isEmpty() ? OptionalInt.empty() : OptionalInt.of(candidates.get(new Random().nextInt(candidates.size())));
      }
   }

   private void swapWithHotBar(int inInventory, int inHotbar, LivingEntityInventory inventory) {
      ItemStack h = inventory.getItem(inHotbar);
      inventory.setItem(inHotbar, inventory.getItem(inInventory));
      inventory.setItem(inInventory, h);
   }

   private int throwawayTier(ItemStack stack, boolean requireSolidSupport) {
      if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
         return -1;
      }
      Item item = stack.getItem();
      if (!this.baritone.settings().acceptableThrowawayItems.get().contains(item)) {
         return -1;
      }
      boolean isFalling = blockItem.getBlock() instanceof net.minecraft.world.level.block.FallingBlock;
      if (requireSolidSupport && isFalling) {
         return -1;
      }
      boolean isCurrentTarget = this.baritone.settings().activeTaskTargetItems.contains(item);
      if (isCurrentTarget) {
         return 2;
      }
      return isFalling ? 1 : 0;
   }

   private int firstValidThrowaway(LivingEntityInventory inventory) {
      NonNullList<ItemStack> invy = inventory.main;
      int bestSlot = -1;
      int bestTier = Integer.MAX_VALUE;

      for (int i = 0; i < invy.size(); i++) {
         int tier = this.throwawayTier(invy.get(i), false);
         if (tier >= 0 && tier < bestTier) {
            bestTier = tier;
            bestSlot = i;
            if (bestTier == 0) {
               return bestSlot;
            }
         }
      }

      return bestSlot;
   }

   private int bestToolAgainst(Block against, Class<? extends TieredItem> cla$$) {
      NonNullList<ItemStack> invy = this.ctx.inventory().main;
      int bestInd = -1;
      double bestSpeed = -1.0;

      for (int i = 0; i < invy.size(); i++) {
         ItemStack stack = (ItemStack)invy.get(i);
         if (!stack.isEmpty()
            && (!this.baritone.settings().itemSaver.get() || stack.getDamageValue() < stack.getMaxDamage() || stack.getMaxDamage() <= 1)
            && cla$$.isInstance(stack.getItem())) {
            double speed = ToolSet.calculateSpeedVsBlock(stack, against.defaultBlockState());
            if (speed > bestSpeed) {
               bestSpeed = speed;
               bestInd = i;
            }
         }
      }

      return bestInd;
   }

   public boolean hasGenericThrowaway() {
      return this.throwaway(false, stack -> this.throwawayTier(stack, false) >= 0);
   }

   public boolean hasNonTargetSolidThrowaway() {
      return this.throwaway(false, stack -> this.throwawayTier(stack, false) == 0);
   }

   private boolean throwawayByTier(boolean select, boolean requireSolidSupport) {
      for (int targetTier = 0; targetTier <= 2; targetTier++) {
         final int tier = targetTier;
         if (this.throwaway(select, stack -> this.throwawayTier(stack, requireSolidSupport) == tier)) {
            return true;
         }
      }
      return false;
   }

   public boolean selectThrowawayForLocation(boolean select, int x, int y, int z) {
      BlockState maybe = (this.baritone.getBuilderProcess().isActive() && this.baritone.bsi != null)
         ? this.baritone.getBuilderProcess().placeAt(x, y, z, this.baritone.bsi.get0(x, y, z))
         : null;
      if (maybe != null
         && this.throwaway(
            select,
            stack -> stack.getItem() instanceof BlockItem blockItem
                  && maybe.equals(
                     LivingEntityPlacementContext.safePlacementState(
                        this.ctx.entity(),
                        blockItem,
                        LivingEntityPlacementContext.createContext(
                           this.ctx.world(),
                           this.ctx.entity(),
                           InteractionHand.MAIN_HAND,
                           stack,
                           new BlockHitResult(
                              new Vec3(this.ctx.entity().getX(), this.ctx.entity().getY(), this.ctx.entity().getZ()),
                              Direction.UP,
                              this.ctx.feetPos(),
                              false
                           )
                        )
                     )
                  )
         )) {
         return true;
      } else if (maybe != null
               && this.throwaway(select, stack -> stack.getItem() instanceof BlockItem && ((BlockItem)stack.getItem()).getBlock().equals(maybe.getBlock()))) {
         return true;
      } else {
         boolean requireSolidSupport = false;
         if (this.ctx.world() != null) {
            BlockState below = this.ctx.world().getBlockState(new net.minecraft.core.BlockPos(x, y - 1, z));
            requireSolidSupport = below.isAir() || below.canBeReplaced();
         }
         return this.throwawayByTier(select, requireSolidSupport);
      }
   }

   public boolean throwaway(boolean select, Predicate<? super ItemStack> desired) {
      if (!(this.ctx.entity() instanceof IInventoryProvider p)) {
         return false;
      } else {
         LivingEntityInventory inv = p.getLivingInventory();
         NonNullList<ItemStack> main = inv.main;

         for (int ix = 0; ix < 9; ix++) {
            ItemStack item = main.get(ix);
            if (!item.isEmpty() && item.getItem() instanceof BlockItem && desired.test(item)) {
               if (select) {
                  inv.selectedSlot = ix;
                  p.getLivingInventory();
               }

               return true;
            }
         }

         if (this.baritone.settings().allowInventory.get()) {
            for (int ix = 9; ix < 36; ix++) {
               ItemStack item = main.get(ix);
               if (!item.isEmpty() && item.getItem() instanceof BlockItem && desired.test(item)) {
                  if (select) {
                     int targetSlot = 8;
                     for (int h = 0; h < 9; h++) {
                        if (main.get(h).isEmpty()) {
                           targetSlot = h;
                           break;
                        }
                     }
                     this.swapWithHotBar(ix, targetSlot, inv);
                     inv.selectedSlot = targetSlot;
                     p.getLivingInventory();
                  }

                  return true;
               }
            }
         }

         return false;
      }
   }

   public static int getSlotWithStack(LivingEntityInventory inv, TagKey<Item> tag) {
      for (int i = 0; i < inv.main.size(); i++) {
         ItemStack stack = (ItemStack)inv.main.get(i);
         if (stack.isEmpty()) continue;
         if (stack.is(tag)
                 || (tag == com.player2.playerengine.PlayerEngine.WATER_BUCKETS
                         && stack.is(net.minecraft.world.item.Items.WATER_BUCKET))
                 || (tag == com.player2.playerengine.PlayerEngine.EMPTY_BUCKETS
                         && stack.is(net.minecraft.world.item.Items.BUCKET))) {
            return i;
         }
      }

      return -1;
   }
}
