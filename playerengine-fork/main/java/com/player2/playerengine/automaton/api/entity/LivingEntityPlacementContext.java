package com.player2.playerengine.automaton.api.entity;

import java.util.ArrayDeque;
import java.util.Deque;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;

public final class LivingEntityPlacementContext {
   public static final int SCHEMATIC_PLACE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
   private static final ThreadLocal<Deque<LivingEntity>> STACK = ThreadLocal.withInitial(ArrayDeque::new);

   private LivingEntityPlacementContext() {
   }

   public static void push(LivingEntity entity) {
      STACK.get().push(entity);
   }

   public static void pop() {
      Deque<LivingEntity> d = STACK.get();
      if (!d.isEmpty()) {
         d.pop();
      }
   }

   public static LivingEntity peek() {
      return STACK.get().peek();
   }

   /** Builds a non-null-safe BlockPlaceContext carrying the actor player when available. */
   public static net.minecraft.world.item.context.BlockPlaceContext createContext(
         net.minecraft.world.level.Level world,
         LivingEntity entity,
         net.minecraft.world.InteractionHand hand,
         net.minecraft.world.item.ItemStack stack,
         net.minecraft.world.phys.BlockHitResult hit
   ) {
      net.minecraft.world.entity.player.Player player = entity instanceof net.minecraft.world.entity.player.Player p ? p : null;
      return new net.minecraft.world.item.context.BlockPlaceContext(
         new net.minecraft.world.item.context.UseOnContext(world, player, hand, stack, hit) {
            @Override
            public boolean isSecondaryUseActive() {
               return false;
            }
         }
      );
   }

   /**
    * Computes {@code Block.getStateForPlacement} with {@code LivingEntityPlacementContext} active
    * so directional blocks never throw NPE in {@code Direction.orderedByNearest(null)}.
    */
   public static net.minecraft.world.level.block.state.BlockState safePlacementState(
         LivingEntity entity,
         net.minecraft.world.item.BlockItem blockItem,
         net.minecraft.world.item.context.BlockPlaceContext context
   ) {
      if (blockItem == null || context == null) {
         return null;
      }
      push(entity);
      try {
         return blockItem.getBlock().getStateForPlacement(context);
      } catch (Exception ignored) {
         return null;
      } finally {
         pop();
      }
   }

   /** Strips fluid-incompatible waterlogged bits so floating/air-placed schematic blocks stay dry unless submerged. */
   public static BlockState sanitizeSchematicState(Level world, BlockPos pos, BlockState desired) {
      if (desired == null) {
         return Blocks.AIR.defaultBlockState();
      }
      if (desired.hasProperty(BlockStateProperties.WATERLOGGED)
              && desired.getValue(BlockStateProperties.WATERLOGGED)
              && (world == null || pos == null || !world.getFluidState(pos).is(Fluids.WATER))) {
         return desired.setValue(BlockStateProperties.WATERLOGGED, false);
      }
      return desired;
   }

   /**
    * Places the exact schematic {@link BlockState} directly at {@code pos} using
    * {@link #SCHEMATIC_PLACE_FLAGS} ({@code UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE}) so
    * attached, floating, and directional blocks keep their exact orientation without
    * requiring an adjacent support face or triggering neighbor pop-offs, while still
    * consuming one survival inventory item, swinging the arm, and playing sound.
    */
   public static boolean placeExactBlock(
         LivingEntity entity,
         Level world,
         BlockPos pos,
         ItemStack stack,
         BlockState desiredState
   ) {
      if (world == null || pos == null || desiredState == null || desiredState.isAir()
              || stack == null || stack.isEmpty()) {
         return false;
      }
      BlockState curr = world.getBlockState(pos);
      if (!curr.isAir() && !curr.canBeReplaced()) {
         return false;
      }
      BlockState stateToSet = sanitizeSchematicState(world, pos, desiredState);
      if (!world.setBlock(pos, stateToSet, SCHEMATIC_PLACE_FLAGS)) {
         return false;
      }
      Block block = stateToSet.getBlock();
      if (!(block instanceof DoorBlock) && !(block instanceof BedBlock) && !(block instanceof DoublePlantBlock)) {
         block.setPlacedBy(world, pos, stateToSet, entity, stack);
      }
      SoundType sound = stateToSet.getSoundType(world, pos, entity);
      world.playSound(
         null,
         pos,
         sound.getPlaceSound(),
         SoundSource.BLOCKS,
         (sound.getVolume() + 1.0F) / 2.0F,
         sound.getPitch() * 0.8F
      );
      if (entity != null) {
         entity.swing(InteractionHand.MAIN_HAND, true);
         if (!(entity instanceof Player p && p.getAbilities().instabuild)) {
            stack.shrink(1);
         }
         if (entity instanceof ServerPlayer sp) {
            sp.getInventory().setChanged();
            sp.containerMenu.broadcastChanges();
         }
      }
      return true;
   }
}
