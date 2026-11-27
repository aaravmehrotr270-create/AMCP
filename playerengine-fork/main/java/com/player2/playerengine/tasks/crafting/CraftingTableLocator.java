package com.player2.playerengine.tasks.crafting;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.construction.DestroyBlockTask;
import com.player2.playerengine.tasks.construction.PlaceBlockNearbyTask;
import com.player2.playerengine.tasks.movement.PickupDroppedItemTask;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.helpers.WorldHelper;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

public final class CraftingTableLocator {
   private static final double REACH = 3.5;
   public static final int MAX_RECLAIM_PICKUP_TICKS = 60;
   private static final TagKey<Block> C_CRAFTING_TABLES =
      TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c", "player_workstations/crafting_tables"));
   private static final TagKey<Block> FORGE_WORKBENCH =
      TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("forge", "workbench"));

   private CraftingTableLocator() {
   }

   /** True for vanilla crafting tables, VisualWorkbench converted tables, and modded crafting table blocks. */
   public static boolean isCraftingTableBlock(@Nullable BlockState state) {
      if (state == null || state.isAir()) {
         return false;
      }
      Block block = state.getBlock();
      return state.is(Blocks.CRAFTING_TABLE)
         || block instanceof CraftingTableBlock
         || block.asItem() == Items.CRAFTING_TABLE
         || state.is(C_CRAFTING_TABLES)
         || state.is(FORGE_WORKBENCH)
         || "visualworkbench".equals(BuiltInRegistries.BLOCK.getKey(block).getNamespace());
   }

   /** Matches {@code stationBlock}, expanding {@link Blocks#CRAFTING_TABLE} to modded/converted workbench blocks. */
   public static boolean matchesStationState(@Nullable BlockState state, @Nullable Block stationBlock) {
      if (state == null || stationBlock == null) {
         return false;
      }
      return stationBlock == Blocks.CRAFTING_TABLE ? isCraftingTableBlock(state) : state.is(stationBlock);
   }

   /** Matches any block in {@code targets}, expanding {@link Blocks#CRAFTING_TABLE} to modded/converted workbenches. */
   public static boolean matchesAnyTarget(@Nullable Block[] targets, @Nullable BlockState state) {
      if (targets == null || state == null) {
         return false;
      }
      Block block = state.getBlock();
      for (Block target : targets) {
         if (target == block || (target == Blocks.CRAFTING_TABLE && isCraftingTableBlock(state))) {
            return true;
         }
      }
      return false;
   }

   private static Item stationItem(Block stationBlock) {
      return stationBlock == Blocks.CRAFTING_TABLE ? Items.CRAFTING_TABLE : stationBlock.asItem();
   }

   /** Locates {@code stationBlock} via BlockScanner with a synchronous nearby-world fallback for freshly placed blocks. */
   public static Optional<BlockPos> findStationNearby(PlayerEngineController mod, Block stationBlock, double radius) {
      if (mod == null || stationBlock == null || mod.getPlayer() == null || mod.getWorld() == null) {
         return Optional.empty();
      }
      BlockPos center = mod.getPlayer().blockPosition();
      Vec3i playerPos = new Vec3i(center.getX(), center.getY(), center.getZ());
      if (mod.getBlockScanner() != null) {
         Optional<BlockPos> cached = mod.getBlockScanner().getNearestBlock(
            pos -> pos.closerThan(playerPos, radius) && matchesStationState(mod.getWorld().getBlockState(pos), stationBlock),
            stationBlock
         );
         if (cached.isPresent()) {
            return cached;
         }
      }
      int r = (int) Math.min(24, Math.max(1, Math.ceil(radius)));
      int ry = Math.min(6, r);
      BlockPos best = null;
      double bestDistSq = Double.MAX_VALUE;
      for (BlockPos p : BlockPos.betweenClosed(center.offset(-r, -ry, -r), center.offset(r, ry, r))) {
         if (!mod.getWorld().isLoaded(p) || !matchesStationState(mod.getWorld().getBlockState(p), stationBlock)) {
            continue;
         }
         if (mod.getBlockScanner() != null && mod.getBlockScanner().isUnreachable(p)) {
            continue;
         }
         double d = p.distSqr(center);
         if (d < bestDistSq) {
            bestDistSq = d;
            best = p.immutable();
         }
      }
      if (best != null && mod.getBlockScanner() != null) {
         mod.getBlockScanner().addBlock(stationBlock, best);
      }
      return Optional.ofNullable(best);
   }

   public static Optional<CraftingTableTarget> findReachable(PlayerEngineController mod, BlockPos remembered) {
      if (remembered != null && isCraftingTableBlock(mod.getWorld().getBlockState(remembered)) && isReachable(mod, remembered)) {
         return Optional.of(new CraftingTableTarget(remembered, false));
      }
      Optional<BlockPos> nearest = mod.getBlockScanner() != null
         ? mod.getBlockScanner().getNearestBlock(Blocks.CRAFTING_TABLE)
         : Optional.empty();
      if (nearest.isPresent() && (!mod.getModSettings().isPreferLocalCraftingTable() || isReachable(mod, nearest.get()))) {
         return Optional.of(new CraftingTableTarget(nearest.get(), false));
      }
      double fallbackRadius = mod.getModSettings().isPreferLocalCraftingTable()
         ? REACH
         : mod.getModSettings().getCraftingTableReuseRadius();
      Optional<BlockPos> nearby = findStationNearby(mod, Blocks.CRAFTING_TABLE, fallbackRadius);
      if (nearby.isPresent() && (!mod.getModSettings().isPreferLocalCraftingTable() || isReachable(mod, nearby.get()))) {
         return Optional.of(new CraftingTableTarget(nearby.get(), false));
      }
      return Optional.empty();
   }

   public static boolean isReachable(PlayerEngineController mod, BlockPos pos) {
      return pos.closerToCenterThan(mod.getPlayer().position(), 3.5) && WorldHelper.canReach(mod, pos);
   }

   public static Optional<BlockPos> findReusableNearby(PlayerEngineController mod, double radius) {
      return findStationNearby(mod, Blocks.CRAFTING_TABLE, radius);
   }

   public static Task placeNearbyTask() {
      return new PlaceBlockNearbyTask(Blocks.CRAFTING_TABLE);
   }

   /** True while a temporary self-placed workstation still exists in the world to reclaim. */
   public static boolean hasTemporaryStation(PlayerEngineController mod, BlockPos selfPlacedPos, Block stationBlock) {
      return mod != null
         && mod.getWorld() != null
         && selfPlacedPos != null
         && stationBlock != null
         && matchesStationState(mod.getWorld().getBlockState(selfPlacedPos), stationBlock);
   }

   /** True if breaking the temporary station dropped an item entity nearby still awaiting pickup. */
   public static boolean hasPendingStationDrop(PlayerEngineController mod, BlockPos selfPlacedPos, Item stationItem) {
      if (mod == null || mod.getEntityTracker() == null || mod.getPlayer() == null
         || selfPlacedPos == null || stationItem == null) {
         return false;
      }
      Optional<ItemEntity> drop = mod.getEntityTracker().getClosestItemDrop(selfPlacedPos.getCenter(), stationItem);
      return drop.isPresent()
         && drop.get().isAlive()
         && drop.get().position().distanceToSqr(selfPlacedPos.getCenter()) <= 36.0
         && drop.get().position().distanceToSqr(mod.getPlayer().position()) <= 144.0;
   }

   /** Pure read-only check for isFinished(): block still standing or dropped item awaiting pickup. */
   public static boolean hasPendingReclaim(PlayerEngineController mod, BlockPos selfPlacedPos, Block stationBlock, int pickupTicks) {
      return hasTemporaryStation(mod, selfPlacedPos, stationBlock)
         || (selfPlacedPos != null && stationBlock != null && pickupTicks < MAX_RECLAIM_PICKUP_TICKS
            && hasPendingStationDrop(mod, selfPlacedPos, stationItem(stationBlock)));
   }

   /** Mine and collect a temporary workstation after crafting/smelting completes. */
   public static Task reclaimTemporaryStationTask(PlayerEngineController mod, BlockPos selfPlacedPos, Block stationBlock) {
      if (hasTemporaryStation(mod, selfPlacedPos, stationBlock)) {
         return new DestroyBlockTask(selfPlacedPos);
      }
      Item item = stationBlock == null ? null : stationItem(stationBlock);
      if (mod != null && selfPlacedPos != null && item != null
         && hasPendingStationDrop(mod, selfPlacedPos, item)) {
         return new PickupDroppedItemTask(new ItemTarget(item, 1), false);
      }
      return null;
   }

   public static Task obtainTableItemTask(PlayerEngineController mod) {
      if (findReachable(mod, null).isPresent()) {
         return null;
      } else {
         return mod.getItemStorage().hasItem(Items.CRAFTING_TABLE) ? null : null;
      }
   }
}
