package com.player2.playerengine.automaton.pathing.movement;

import com.player2.playerengine.PlayerEngine;
import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.api.IBaritone;
import com.player2.playerengine.automaton.api.Settings;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.automaton.behavior.InventoryBehavior;
import com.player2.playerengine.automaton.cache.WorldData;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import com.player2.playerengine.automaton.utils.ToolSet;
import com.player2.playerengine.automaton.utils.accessor.ILivingEntityAccessor;
import com.player2.playerengine.structureprotection.PlayerPlacedBlockStore;
import com.player2.playerengine.util.EnchantmentUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

public class CalculationContext {
   private static final ItemStack STACK_BUCKET_WATER = new ItemStack(Items.WATER_BUCKET);
   protected static final double MIN_PROTECT_PENALTY = 2.0;
   protected static final double MAX_PROTECT_PENALTY = 999999.0;

   public enum FallClutchType {
      NONE(1000000.0, false, 0),
      WATER_BUCKET(240.0, false, 256),
      SLIME_BLOCK(260.0, true, 256),
      HONEY_BLOCK(300.0, true, 18),
      HAY_BLOCK(320.0, true, 18),
      COBWEB(350.0, false, 256);

      public final double penaltyCost;
      public final boolean solidLandingBlock;
      public final int maxSafeFallHeight;

      FallClutchType(double penaltyCost, boolean solidLandingBlock, int maxSafeFallHeight) {
         this.penaltyCost = penaltyCost;
         this.solidLandingBlock = solidLandingBlock;
         this.maxSafeFallHeight = maxSafeFallHeight;
      }

      public boolean matchesStack(ItemStack stack) {
         if (stack == null || stack.isEmpty()) {
            return false;
         }
         return switch (this) {
            case NONE -> false;
            case WATER_BUCKET -> stack.is(PlayerEngine.WATER_BUCKETS) || stack.is(Items.WATER_BUCKET);
            case SLIME_BLOCK -> stack.is(Items.SLIME_BLOCK);
            case HONEY_BLOCK -> stack.is(Items.HONEY_BLOCK);
            case HAY_BLOCK -> stack.is(Items.HAY_BLOCK);
            case COBWEB -> stack.is(Items.COBWEB);
         };
      }
   }

   public final boolean safeForThreadedUse;
   public final IBaritone baritone;
   public final Level world;
   public final WorldData worldData;
   public final BlockStateInterface bsi;
   @Nullable
   public final ToolSet toolSet;
   public final FallClutchType fallClutch;
   public final boolean hasWaterBucket;
   public final boolean hasThrowaway;
   public final boolean canSprint;
   protected final double placeBlockCost;
   public final boolean allowBreak;
   public final boolean allowParkour;
   public final boolean allowParkourPlace;
   public final boolean allowJumpAt256;
   public final boolean allowParkourAscend;
   public final boolean assumeWalkOnWater;
   public final boolean allowDiagonalDescend;
   public final boolean allowDiagonalAscend;
   public final boolean allowDownward;
   public final int maxFallHeightNoWater;
   public final int maxFallHeightBucket;
   public final float entityHealth;
   public final double waterWalkSpeed;
   public final double breakBlockAdditionalCost;
   public double backtrackCostFavoringCoefficient;
   public double jumpPenalty;
   public final double walkOnWaterOnePenalty;
   public final int worldBottom;
   public final int worldTop;
   public final int width;
   public final int requiredSideSpace;
   public final int height;
   private final IInventoryProvider player;
   private final MutableBlockPos blockPos;
   private final String protectionDimId;
   public final int breathTime;
   public final int startingBreathTime;
   public final boolean allowSwimming;
   private final int airIncreaseOnLand;
   private final int airDecreaseInWater;

   public CalculationContext(IBaritone baritone) {
      this(baritone, false);
   }

   public CalculationContext(IBaritone baritone, boolean forUseOnAnotherThread) {
      this.safeForThreadedUse = forUseOnAnotherThread;
      this.baritone = baritone;
      LivingEntity entity = baritone.getEntityContext().entity();
      this.player = entity instanceof IInventoryProvider ? (IInventoryProvider)entity : null;
      this.world = baritone.getEntityContext().world();
      this.protectionDimId = this.world.dimension().location().toString();
      this.worldData = (WorldData)baritone.getWorldProvider().getCurrentWorld();
      this.bsi = new BlockStateInterface(this.world);
      this.toolSet = this.player == null ? null : new ToolSet(entity);
      this.hasThrowaway = baritone.settings().allowPlace.get() && ((Baritone)baritone).getInventoryBehavior().hasGenericThrowaway();
      boolean hasCleanThrowaway = this.hasThrowaway && ((Baritone)baritone).getInventoryBehavior().hasNonTargetSolidThrowaway();
      boolean allowInvClutch = baritone.settings().allowInventory.get();
      boolean ultraWarm = this.world.dimensionType().ultraWarm();
      this.entityHealth = entity != null ? entity.getHealth() : 20.0F;
      this.fallClutch = (this.player != null && baritone.settings().allowWaterBucketFall.get())
         ? detectBestFallClutch(this.player.getLivingInventory(), allowInvClutch, ultraWarm, this.entityHealth)
         : FallClutchType.NONE;
      this.hasWaterBucket = this.fallClutch == FallClutchType.WATER_BUCKET;
      this.canSprint = this.player != null && baritone.settings().allowSprint.get();
      double basePlaceCost = baritone.settings().blockPlacementPenalty.get();
      this.placeBlockCost = (this.hasThrowaway && !hasCleanThrowaway) ? Math.max(basePlaceCost * 6.0, 120.0) : basePlaceCost;
      this.allowBreak = baritone.settings().allowBreak.get();
      this.allowParkour = baritone.settings().allowParkour.get();
      this.allowParkourPlace = baritone.settings().allowParkourPlace.get();
      this.allowJumpAt256 = baritone.settings().allowJumpAt256.get();
      this.allowParkourAscend = baritone.settings().allowParkourAscend.get();
      this.assumeWalkOnWater = baritone.settings().assumeWalkOnWater.get();
      this.allowDiagonalDescend = baritone.settings().allowDiagonalDescend.get();
      this.allowDiagonalAscend = baritone.settings().allowDiagonalAscend.get();
      this.allowDownward = baritone.settings().allowDownward.get();
      int configuredNoWater = baritone.settings().maxFallHeightNoWater.get();
      this.maxFallHeightNoWater = this.hasFallClutch() ? configuredNoWater : Math.min(configuredNoWater, 3);
      this.maxFallHeightBucket = baritone.settings().maxFallHeightBucket.get();
      int depth = EnchantmentUtils.getEnchantmentLevel(entity.getItemBySlot(EquipmentSlot.FEET), Enchantments.DEPTH_STRIDER);
      if (depth > 3) {
         depth = 3;
      }

      float mult = (float)depth / 3.0F;
      this.waterWalkSpeed = 9.09090909090909 * (double)(1.0F - mult) + 4.63284688441047 * (double)mult;
      this.breakBlockAdditionalCost = baritone.settings().blockBreakAdditionalPenalty.get();
      this.backtrackCostFavoringCoefficient = baritone.settings().backtrackCostFavoringCoefficient.get();
      this.jumpPenalty = baritone.settings().jumpPenalty.get();
      this.walkOnWaterOnePenalty = baritone.settings().walkOnWaterOnePenalty.get();
      this.worldTop = this.world.getMaxBuildHeight();
      this.worldBottom = this.world.getMinBuildHeight();
      EntityDimensions dimensions = entity.getDimensions(Pose.STANDING);
      this.width = Mth.ceil(dimensions.width());
      this.requiredSideSpace = getRequiredSideSpace(dimensions);
      this.height = Mth.ceil(dimensions.height());
      this.blockPos = new MutableBlockPos();
      this.allowSwimming = baritone.settings().allowSwimming.get();
      this.breathTime = baritone.settings().ignoreBreath.get() ? Integer.MAX_VALUE : entity.getMaxAirSupply();
      this.startingBreathTime = entity.getAirSupply();
      this.airIncreaseOnLand = ((ILivingEntityAccessor)entity).automatone$getNextAirOnLand(0);
      this.airDecreaseInWater = this.breathTime - ((ILivingEntityAccessor)entity).automatone$getNextAirUnderwater(this.breathTime);
   }

   public static int getRequiredSideSpace(EntityDimensions dimensions) {
      return Mth.ceil((dimensions.width() - 1.0F) * 0.5F);
   }

   public final IBaritone getBaritone() {
      return this.baritone;
   }

   public BlockState get(int x, int y, int z) {
      return this.bsi.get0(x, y, z);
   }

   public boolean isLoaded(int x, int z) {
      return this.bsi.isLoaded(x, z);
   }

   public BlockState get(BlockPos pos) {
      return this.get(pos.getX(), pos.getY(), pos.getZ());
   }

   public Block getBlock(int x, int y, int z) {
      return this.get(x, y, z).getBlock();
   }

   protected double protectedBreakPenalty() {
      double p = this.baritone.settings().respectStructuresBreakPenalty.get();
      if (p < 2.0) {
         return 2.0;
      } else {
         return p > 1000000.0 ? 1000000.0 : p;
      }
   }

   protected double protectedPlaceCost() {
      double cost = this.placeBlockCost * this.protectedBreakPenalty();
      return cost > 999999.0 ? 999999.0 : cost;
   }

   public double costOfPlacingAt(int x, int y, int z, BlockState current) {
      if (!this.hasThrowaway) {
         return 1000000.0;
      } else {
         return this.isProtected(x, y, z) ? this.protectedPlaceCost() : this.placeBlockCost;
      }
   }

   public boolean isActiveBuildProtected(int x, int y, int z, BlockState current) {
      Settings.ProtectedBlockPredicate predicate = this.baritone.settings().activeBuildProtectedBlocks;
      return predicate != null && predicate.isProtected(x, y, z, current);
   }

   public double breakCostMultiplierAt(int x, int y, int z, BlockState current) {
      if (!this.allowBreak) {
         return 1000000.0;
      } else if (this.isActiveBuildProtected(x, y, z, current)) {
         return 1000000.0;
      } else {
         return this.isProtected(x, y, z) ? this.protectedBreakPenalty() : 1.0;
      }
   }

   public boolean hasFallClutch() {
      return this.fallClutch != FallClutchType.NONE;
   }

   public double fallClutchCost() {
      return this.fallClutch.penaltyCost;
   }

   public int maxSafeClutchFallHeight() {
      return Math.min(this.maxFallHeightBucket + 1, this.fallClutch.maxSafeFallHeight);
   }

   public double placeBucketCost() {
      return this.fallClutchCost();
   }

   public static FallClutchType detectBestFallClutch(LivingEntityInventory inv, boolean allowInventory, boolean ultraWarm) {
      return detectBestFallClutch(inv, allowInventory, ultraWarm, 20.0F);
   }

   public static FallClutchType detectBestFallClutch(LivingEntityInventory inv, boolean allowInventory, boolean ultraWarm, float entityHealth) {
      if (inv == null) {
         return FallClutchType.NONE;
      }
      FallClutchType[] priority = new FallClutchType[]{
         FallClutchType.WATER_BUCKET,
         FallClutchType.SLIME_BLOCK,
         FallClutchType.HONEY_BLOCK,
         FallClutchType.HAY_BLOCK,
         FallClutchType.COBWEB
      };
      int limit = allowInventory ? inv.main.size() : 9;
      for (FallClutchType candidate : priority) {
         if (candidate == FallClutchType.WATER_BUCKET && ultraWarm) {
            continue;
         }
         if ((candidate == FallClutchType.HONEY_BLOCK || candidate == FallClutchType.HAY_BLOCK) && entityHealth <= 6.0F) {
            continue;
         }
         for (int i = 0; i < limit && i < inv.main.size(); i++) {
            if (candidate.matchesStack(inv.getItem(i))) {
               return candidate;
            }
         }
      }
      return FallClutchType.NONE;
   }

   public static boolean equipFallClutchItem(LivingEntityInventory inv, FallClutchType clutch, boolean allowInventory) {
      if (inv == null || clutch == null || clutch == FallClutchType.NONE) {
         return false;
      }
      for (int i = 0; i < 9; i++) {
         if (clutch.matchesStack(inv.getItem(i))) {
            inv.selectedSlot = i;
            return true;
         }
      }
      if (!allowInventory) {
         return false;
      }
      for (int i = 9; i < inv.main.size(); i++) {
         if (clutch.matchesStack(inv.getItem(i))) {
            int targetSlot = MovementHelper.findHotbarSwapTarget(inv);
            ItemStack displaced = inv.getItem(targetSlot);
            inv.setItem(targetSlot, inv.getItem(i));
            inv.setItem(i, displaced);
            inv.selectedSlot = targetSlot;
            return true;
         }
      }
      return false;
   }

   public boolean canPlaceAgainst(BlockPos pos) {
      return this.canPlaceAgainst(pos.getX(), pos.getY(), pos.getZ());
   }

   public boolean canPlaceAgainst(int againstX, int againstY, int againstZ) {
      return this.canPlaceAgainst(againstX, againstY, againstZ, this.bsi.get0(againstX, againstY, againstZ));
   }

   public boolean canPlaceAgainst(int againstX, int againstY, int againstZ, BlockState state) {
      return MovementHelper.canPlaceAgainst(this.bsi, againstX, againstY, againstZ, state);
   }

   public boolean isProtected(int x, int y, int z) {
      if (this.isActiveBuildProtected(x, y, z, this.bsi.get0(x, y, z))) {
         return true;
      }
      if (!this.baritone.settings().respectStructuresEnabled.get()) {
         return false;
      } else {
         PlayerPlacedBlockStore store = PlayerPlacedBlockStore.get();
         if (store == null) {
            return false;
         } else {
            this.blockPos.set(x, y, z);
            return store.contains(this.protectionDimId, this.blockPos);
         }
      }
   }

   public double oxygenCost(double baseCost, BlockState headState) {
      return headState.getFluidState().is(FluidTags.WATER) && !headState.is(Blocks.BUBBLE_COLUMN)
         ? (double)this.airDecreaseInWater * baseCost
         : (double)(-1 * this.airIncreaseOnLand) * baseCost;
   }
}
