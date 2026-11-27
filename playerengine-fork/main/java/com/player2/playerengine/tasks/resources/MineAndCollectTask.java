package com.player2.playerengine.tasks.resources;

import com.mojang.datafixers.util.Pair;
import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.automaton.api.process.IBuilderProcess;
import com.player2.playerengine.multiversion.ToolMaterialVer;
import com.player2.playerengine.multiversion.blockpos.BlockPosVer;
import com.player2.playerengine.tasks.AbstractDoToClosestObjectTask;
import com.player2.playerengine.tasks.ResourceTask;
import com.player2.playerengine.tasks.base.Task;
import com.player2.playerengine.tasks.construction.DestroyBlockTask;
import com.player2.playerengine.tasks.movement.GetToXZTask;
import com.player2.playerengine.tasks.movement.PickupDroppedItemTask;
import com.player2.playerengine.tasks.movement.TimeoutWanderTask;
import com.player2.playerengine.util.Debug;
import com.player2.playerengine.util.ItemTarget;
import com.player2.playerengine.util.MiningRequirement;
import com.player2.playerengine.util.helpers.AutomaticMiningSourcePolicy;
import com.player2.playerengine.util.helpers.MaterialAvailability;
import com.player2.playerengine.util.helpers.StorageHelper;
import com.player2.playerengine.util.helpers.WorldHelper;
import com.player2.playerengine.util.progresscheck.MovementProgressChecker;
import com.player2.playerengine.util.slots.CursorSlot;
import com.player2.playerengine.util.slots.PlayerSlot;
import com.player2.playerengine.util.time.TimerGame;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Tuple;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public class MineAndCollectTask extends ResourceTask {
   private final Block[] blocksToMine;
   private final MiningRequirement requirement;
   private final TimerGame cursorStackTimer = new TimerGame(3.0);
   private final MineAndCollectTask.MineOrCollectTask subtask;
   private SatisfyMiningRequirementTask satisfyTask;
   private boolean toolAcquisitionFailed;
   private String toolFailureHuman;
   private String toolFailureMachine;
   private boolean toolFailureReportedToPlayer;

   public MineAndCollectTask(ItemTarget[] itemTargets, Block[] blocksToMine, MiningRequirement requirement) {
      super(itemTargets);
      this.requirement = requirement;
      this.blocksToMine = blocksToMine;
      this.subtask = new MineAndCollectTask.MineOrCollectTask(this.blocksToMine, itemTargets);
   }

   public MineAndCollectTask(ItemTarget[] blocksToMine, MiningRequirement requirement) {
      this(blocksToMine, itemTargetToBlockList(blocksToMine), requirement);
   }

   public MineAndCollectTask(ItemTarget target, Block[] blocksToMine, MiningRequirement requirement) {
      this(new ItemTarget[]{target}, blocksToMine, requirement);
   }

   public MineAndCollectTask(Item item, int count, Block[] blocksToMine, MiningRequirement requirement) {
      this(new ItemTarget(item, count), blocksToMine, requirement);
   }

   public static Block[] itemTargetToBlockList(ItemTarget[] targets) {
      return AutomaticMiningSourcePolicy.blocksFor(targets);
   }

   @Override
   protected void onResourceStart(PlayerEngineController mod) {
      mod.getBehaviour().push();
      if (AutomaticMiningSourcePolicy.containsProtectedAcquisitionItem(this.itemTargets)) {
         mod.getBehaviour().avoidBlockBreaking((Predicate<BlockPos>)(pos -> mod.getWorld().getBlockState(pos).is(Blocks.CHEST)));
      }

      mod.getBehaviour().addProtectedItems(Items.WOODEN_PICKAXE, Items.STONE_PICKAXE, Items.IRON_PICKAXE, Items.DIAMOND_PICKAXE, Items.NETHERITE_PICKAXE);
      if (mod.getBaritoneSettings().activeBuildProtectedBlocks == null) {
         mod.getBaritoneSettings().placedThrowawayBlockPositions.clear();
      }
      java.util.List<Item> taskTargetItems = new java.util.ArrayList<>();
      if (this.itemTargets != null) {
         for (ItemTarget t : this.itemTargets) {
            if (t != null && t.getMatches() != null) {
               for (Item m : t.getMatches()) {
                  if (m != null && m != Items.AIR) taskTargetItems.add(m);
               }
            }
         }
      }
      if (this.blocksToMine != null) {
         for (Block b : this.blocksToMine) {
            if (b != null) {
               Item bi = b.asItem();
               if (bi != Items.AIR) taskTargetItems.add(bi);
            }
         }
      }
      if (!taskTargetItems.isEmpty()) {
         Item[] arr = taskTargetItems.toArray(new Item[0]);
         mod.getBehaviour().addProtectedItems(arr);
         mod.getBehaviour().addActiveTaskTargetItems(arr);
      }
      this.subtask.resetSearch();
      this.subtask.resetBreakCancelGuard();
   }

   @Override
   protected boolean shouldAvoidPickingUp(PlayerEngineController mod) {
      return true;
   }

   @Override
   protected Task onResourceTick(PlayerEngineController mod) {
      if (StorageHelper.itemTargetsMetInventory(mod, this.itemTargets)) {
         this.setDebugState("Strict inventory gate met; finishing (no over-mining).");
         return null;
      } else {
         boolean sufficiencyViaDrops = StorageHelper.itemTargetsMetSufficiency(
            mod, mod.getPlayer().position(), mod.getModSettings().getAggregateCountDropRadius(), this.itemTargets
         );
         this.subtask.setCollectOnly(sufficiencyViaDrops);
         if (this.toolAcquisitionFailed) {
            this.setDebugState(this.toolFailureHuman != null ? this.toolFailureHuman : "Could not acquire the required tool.");
            if (!this.toolFailureReportedToPlayer && this.toolFailureHuman != null) {
               mod.reportAgenticProgress(this.toolFailureHuman, true);
               this.toolFailureReportedToPlayer = true;
            }

            this.stop();
            return null;
         } else if (!StorageHelper.miningRequirementMet(mod, this.requirement)) {
            this.subtask.cancelActiveBreakOnce(mod);
            this.setDebugState("Need a " + this.requirement + " tool before mining; acquiring it first.");
            if (this.satisfyTask == null) {
               this.satisfyTask = new SatisfyMiningRequirementTask(this.requirement);
            }

            if (this.satisfyTask.acquisitionFailed()) {
               this.toolAcquisitionFailed = true;
               this.toolFailureHuman = this.satisfyTask.humanFailureReason().orElse(null);
               this.toolFailureMachine = this.satisfyTask.machineFailureReason().orElse(null);
               this.setDebugState(this.toolFailureHuman != null ? this.toolFailureHuman : "Could not acquire the required tool.");
               return null;
            } else {
               return this.satisfyTask;
            }
         } else {
            this.subtask.resetBreakCancelGuard();
            if (mod.isAmcpManaged() && this.subtask.hasYieldedNoSource()) {
               this.recordFailureReason("NO_LOCAL_SOURCE");
               this.stop();
               return null;
            }
            if (this.subtask.isMining()) {
               this.makeSureToolIsEquipped(mod);
            }

            return (Task)(!mod.isAmcpManaged() && this.subtask.wasWandering() && this.isInWrongDimension(mod) && !mod.getBlockScanner().anyFound(this.blocksToMine)
               ? this.getToCorrectDimensionTask(mod)
               : this.subtask);
         }
      }
   }

   public Optional<String> toolAcquisitionMachineReason() {
      return this.toolAcquisitionFailed && this.toolFailureMachine != null ? Optional.of(this.toolFailureMachine) : Optional.empty();
   }

   public boolean toolAcquisitionFailed() {
      return this.toolAcquisitionFailed;
   }

   @Override
   protected void onResourceStop(PlayerEngineController mod, Task interruptTask) {
      mod.getBehaviour().pop();
   }

   @Override
   protected boolean isEqualResource(ResourceTask other) {
      return other instanceof MineAndCollectTask task ? Arrays.equals(task.blocksToMine, this.blocksToMine) : false;
   }

   @Override
   protected String toDebugStringName() {
      return "Mine And Collect";
   }

   private void makeSureToolIsEquipped(PlayerEngineController mod) {
      if (this.cursorStackTimer.elapsed() && !mod.getFoodChain().needsToEat()) {
         assert this.controller.getPlayer() != null;

         ItemStack cursorStack = StorageHelper.getItemStackInCursorSlot(this.controller);
         if (cursorStack != null && !cursorStack.isEmpty()) {
            Item item = cursorStack.getItem();
            if (item.isCorrectToolForDrops(cursorStack, mod.getWorld().getBlockState(this.subtask.miningPos()))) {
               Item currentlyEquipped = StorageHelper.getItemStackInSlot(PlayerSlot.getEquipSlot(mod.getInventory())).getItem();
               if (item instanceof DiggerItem) {
                  if (currentlyEquipped instanceof DiggerItem currentPick) {
                     DiggerItem swapPick = (DiggerItem)item;
                     if (ToolMaterialVer.getMiningLevel(swapPick) > ToolMaterialVer.getMiningLevel(currentPick)) {
                        mod.getSlotHandler().forceEquipSlot(this.controller, CursorSlot.SLOT);
                     }
                  } else {
                     mod.getSlotHandler().forceEquipSlot(this.controller, CursorSlot.SLOT);
                  }
               }
            }
         }

         this.cursorStackTimer.reset();
      }
   }

   public static class MineOrCollectTask extends AbstractDoToClosestObjectTask<Object> {
      private final Block[] blocks;
      private final ItemTarget[] targets;
      private final Set<BlockPos> blacklist = new HashSet<>();
      private final MovementProgressChecker progressChecker = new MovementProgressChecker();
      private final Task pickupTask;
      private BlockPos miningPos;
      private final TimerGame settleTimer = new TimerGame(1.0);
      private boolean collectOnly;
      private boolean breakCancelFired;
      private TimeoutWanderTask boundedWanderInstance;
      private BlockPos biomeFallbackTarget = null;
      private int biomeSearchCooldownTicks = 0;
      private BlockPos lastStallTrackPos = null;
      private int sameMiningPosTicks = 0;
      private int lastObservedInventoryTotal = -1;
      private DestroyBlockTask activeDestroyTask = null;
      private int noSourceWanderTicks = 0;
      private boolean noLocalSourceYielded = false;

      public MineOrCollectTask(Block[] blocks, ItemTarget[] targets) {
         this.blocks = blocks;
         this.targets = targets;
         this.pickupTask = new PickupDroppedItemTask(targets, true);
      }

      @Override
      protected Vec3 getPos(PlayerEngineController mod, Object obj) {
         if (obj instanceof BlockPos b) {
            return WorldHelper.toVec3d(b);
         } else if (obj instanceof ItemEntity item) {
            return item.position();
         } else {
            throw new UnsupportedOperationException(
               "Shouldn't try to get the position of object " + obj + " of type " + (obj != null ? obj.getClass().toString() : "(null object)")
            );
         }
      }

      @Override
      protected Optional<Object> getClosestTo(PlayerEngineController mod, Vec3 pos) {
         Tuple<Double, Optional<ItemEntity>> closestDrop = getClosestItemDrop(mod, pos, this.targets);
         if (this.collectOnly) {
            return ((Optional)closestDrop.getB()).map(Object.class::cast);
         } else {
            Tuple<Double, Optional<BlockPos>> closestBlock = getClosestBlock(mod, pos, this.blocks);
            double blockSq = (Double)closestBlock.getA();
            double dropSq = (Double)closestDrop.getA();
            if (mod.getExtraBaritoneSettings().isInteractionPaused()) {
               return ((Optional)closestDrop.getB()).map(Object.class::cast);
            } else {
               return dropSq <= blockSq ? ((Optional)closestDrop.getB()).map(Object.class::cast) : ((Optional)closestBlock.getB()).map(Object.class::cast);
            }
         }
      }

      public static Tuple<Double, Optional<ItemEntity>> getClosestItemDrop(PlayerEngineController mod, Vec3 pos, ItemTarget... items) {
         Optional<ItemEntity> closestDrop = Optional.empty();
         if (mod.getEntityTracker().itemDropped(items)) {
            closestDrop = mod.getEntityTracker().getClosestItemDrop(pos, items);
         }

         return new Tuple(closestDrop.<Double>map(itemEntity -> itemEntity.distanceToSqr(pos) + 10.0).orElse(Double.POSITIVE_INFINITY), closestDrop);
      }

      public static Tuple<Double, Optional<BlockPos>> getClosestBlock(PlayerEngineController mod, Vec3 pos, Block... blocks) {
         java.util.List<BlockPos> candidates = mod.getBlockScanner().getKnownLocations(blocks);
         if (candidates.isEmpty()) {
            return new Tuple<>(Double.POSITIVE_INFINITY, Optional.empty());
         }
         int feetY = (int)Math.floor(pos.y);
         BlockPos best = null;
         double bestScore = Double.POSITIVE_INFINITY;
         double bestRawSq = Double.POSITIVE_INFINITY;
         for (BlockPos candidate : candidates) {
            if (candidate == null
               || mod.getBlockScanner().isUnreachable(candidate)
               || mod.getBaritoneSettings().isPlacedThrowaway(candidate)
               || !mod.getBlockScanner().isBlockAtPosition(candidate, blocks)
               || !WorldHelper.canBreak(mod, candidate)) {
               continue;
            }
            double sqDist = BlockPosVer.getSquaredDistance(candidate, pos);
            int dy = candidate.getY() - feetY;
            double score = sqDist;
            if (dy > 4) {
               int over = dy - 4;
               score += 180.0 + (double)(over * over) * 36.0;
            } else {
               if (mod.getWorld() != null && mod.getWorld().getBlockState(candidate).is(BlockTags.LOGS) && dy >= 0 && dy <= 2) {
                  score -= 8.0;
               }
               if (sqDist <= 22.0 && dy >= -1) {
                  score -= 12.0;
               }
               if (dy < -2) {
                  score += (double)Math.abs(dy + 2) * 10.0;
               }
            }
            if (score < bestScore) {
               bestScore = score;
               bestRawSq = sqDist;
               best = candidate;
            }
         }
         return new Tuple<>(best == null ? Double.POSITIVE_INFINITY : bestRawSq, Optional.ofNullable(best));
      }

      @Override
      protected Vec3 getOriginPos(PlayerEngineController mod) {
         return mod.getPlayer().position();
      }

      @Override
      protected Task onTick() {
         PlayerEngineController mod = this.controller;
         if (mod.getBaritone().getPathingBehavior().isPathing()) {
            this.progressChecker.reset();
         }

         if (this.miningPos != null) {
            this.noSourceWanderTicks = 0;
            int currentInvTotal = 0;
            if (this.targets != null) {
               for (ItemTarget t : this.targets) {
                  if (!ItemTarget.nullOrEmpty(t)) currentInvTotal += mod.getItemStorage().getItemCount(t);
               }
            }
            if (!this.miningPos.equals(this.lastStallTrackPos) || currentInvTotal > this.lastObservedInventoryTotal) {
               this.lastStallTrackPos = this.miningPos;
               this.lastObservedInventoryTotal = currentInvTotal;
               this.sameMiningPosTicks = 0;
            } else {
               this.sameMiningPosTicks++;
            }
         } else {
            this.lastStallTrackPos = null;
            this.sameMiningPosTicks = 0;
         }

         boolean exceededRestarts = this.activeDestroyTask != null && this.activeDestroyTask.hasExceededRestarts();
         if (this.miningPos != null && (!this.progressChecker.check(mod) || this.sameMiningPosTicks > 120 || exceededRestarts)) {
            mod.getBaritone().getPathingBehavior().forceCancel();
            IBuilderProcess builder = mod.getBaritone().getBuilderProcess();
            if (builder.isActive()) {
               builder.onLostControl();
            }
            Debug.logMessage("Failed to mine block. Suggesting it may be unreachable.");
            mod.getBlockScanner().requestBlockUnreachable(this.miningPos, 5);
            this.blacklist.add(this.miningPos);
            this.miningPos = null;
            this.activeDestroyTask = null;
            this.sameMiningPosTicks = 0;
            this.progressChecker.reset();
         }

         if (this.miningPos != null && this.boundedWanderInstance != null && !this.boundedWanderInstance.isFinished()) {
            this.boundedWanderInstance.resetNoImprovementClock();
         }

         return super.onTick();
      }

      @Override
      protected Task getGoalTask(Object obj) {
         if (!(obj instanceof BlockPos newPos)) {
            if (obj instanceof ItemEntity) {
               this.miningPos = null;
               return this.pickupTask;
            } else {
               throw new UnsupportedOperationException(
                  "Shouldn't try to get the goal from object " + obj + " of type " + (obj != null ? obj.getClass().toString() : "(null object)")
               );
            }
         } else {
            if (this.miningPos == null || !this.miningPos.equals(newPos)) {
               this.progressChecker.reset();
            }

            this.miningPos = newPos;
            this.settleTimer.reset();
            this.activeDestroyTask = new DestroyBlockTask(this.miningPos);
            return this.activeDestroyTask;
         }
      }

      @Override
      protected boolean isValid(PlayerEngineController mod, Object obj) {
         if (obj instanceof BlockPos b) {
            return !mod.getBaritoneSettings().isPlacedThrowaway(b)
               && mod.getBlockScanner().isBlockAtPosition(b, this.blocks) && WorldHelper.canBreak(this.controller, b);
         } else if (!(obj instanceof ItemEntity drop)) {
            return false;
         } else {
            Item item = drop.getItem().getItem();
            if (this.targets != null) {
               for (ItemTarget target : this.targets) {
                  if (target.matches(item)) {
                     return true;
                  }
               }
            }

            return false;
         }
      }

      @Override
      protected void onStart() {
         this.progressChecker.reset();
         this.miningPos = null;
         this.breakCancelFired = false;
         this.boundedWanderInstance = null;
         this.biomeFallbackTarget = null;
         this.biomeSearchCooldownTicks = 0;
         this.noSourceWanderTicks = 0;
         this.noLocalSourceYielded = false;
         this.settleTimer.setInterval(this.controller.getModSettings().getMineCollectSettleSeconds());
         this.settleTimer.forceElapse();
      }

      public boolean hasYieldedNoSource() {
         return this.noLocalSourceYielded;
      }

      @Override
      protected Task getWanderTask(PlayerEngineController mod) {
         double deadlineSeconds = (double)mod.getModSettings().getWanderBoundDefaultSeconds();
         long deadlineMs = (long)(deadlineSeconds * 1000.0);
         if (!mod.isAmcpManaged() && (this.boundedWanderInstance == null || this.boundedWanderInstance.isFinished())) {
            this.boundedWanderInstance = deadlineMs > 0L ? TimeoutWanderTask.bounded(deadlineMs) : new TimeoutWanderTask(true);
         }

         Task boundedWander = this.boundedWanderInstance;
         if (!mod.isAmcpManaged() && (this.targets == null || this.targets.length == 0)) {
            return boundedWander;
         } else if (!this.settleTimer.elapsed()) {
            this.setDebugState("Waiting for just-mined drop to settle before re-checking 'still short'.");
            return null;
         } else {
            Vec3 origin = mod.getPlayer().position();
            double dropRadius = mod.getModSettings().getAggregateCountDropRadius();
            double localSourceBlockRadius = Math.min(
               mod.getModSettings().getAggregateLocalSourceBlockRadius(), mod.getModSettings().getAgenticMaxTravelRadius()
            );
            if (this.targets != null && mod.getEntityTracker().itemDropped(this.targets)
               && mod.getEntityTracker().getClosestItemDrop(origin, this.targets).isPresent()) {
               this.setDebugState("Eligible nearby drops present; collecting before any new-source wander.");
               return this.pickupTask;
            } else {
               if (!this.collectOnly && this.targets != null) {
                  for (ItemTarget target : this.targets) {
                     if (!ItemTarget.nullOrEmpty(target)
                        && MaterialAvailability.localSourceCanCoverRemainder(mod, target, origin, dropRadius, localSourceBlockRadius)) {
                        this.noSourceWanderTicks = 0;
                        this.setDebugState("Local source can cover remainder; mining locally instead of wandering.");
                        return null;
                     }
                  }

                  if (mod.isAmcpManaged()) {
                     this.noSourceWanderTicks++;
                     if (this.noSourceWanderTicks >= 30) {
                        this.noLocalSourceYielded = true;
                        this.setDebugState("No local source blocks available; yielding to AI planner.");
                        this.stop();
                     }
                     return null;
                  }

                  if (this.biomeFallbackTarget != null) {
                     BlockPos cur = mod.getPlayer().blockPosition();
                     long dx = (long)cur.getX() - this.biomeFallbackTarget.getX();
                     long dz = (long)cur.getZ() - this.biomeFallbackTarget.getZ();
                     if (dx * dx + dz * dz <= 256L) {
                        this.biomeFallbackTarget = null;
                     }
                  }
                  if (this.biomeFallbackTarget == null) {
                     if (this.biomeSearchCooldownTicks <= 0) {
                        this.biomeFallbackTarget = this.findNearestResourceBiomeStep(mod).orElse(null);
                        this.biomeSearchCooldownTicks = 100;
                     } else {
                        this.biomeSearchCooldownTicks--;
                     }
                  }
                  if (this.biomeFallbackTarget != null) {
                     this.setDebugState("Moving toward nearest resource biome at " + this.biomeFallbackTarget.toShortString());
                     return new GetToXZTask(this.biomeFallbackTarget.getX(), this.biomeFallbackTarget.getZ());
                  }
               } else if (mod.isAmcpManaged()) {
                  this.noSourceWanderTicks++;
                  if (this.noSourceWanderTicks >= 30) {
                     this.noLocalSourceYielded = true;
                     this.setDebugState("No local source blocks available; yielding to AI planner.");
                     this.stop();
                  }
                  return null;
               }

               this.noSourceWanderTicks++;
               if (this.noSourceWanderTicks > 120) {
                  this.setDebugState("No local source found after bounded search; yielding to AI planner.");
                  this.stop();
                  return null;
               }
               this.setDebugState("No local source can cover remainder; bounded wander for a new source.");
               return boundedWander;
            }
         }
      }

      private Optional<BlockPos> findNearestResourceBiomeStep(PlayerEngineController mod) {
         if (this.blocks == null || this.blocks.length == 0 || mod == null || mod.getPlayer() == null) {
            return Optional.empty();
         }
         if (!(mod.getWorld() instanceof ServerLevel serverLevel)) {
            return Optional.empty();
         }
         Predicate<Holder<Biome>> predicate = biomePredicateForBlocks(this.blocks);
         if (predicate == null) {
            return Optional.empty();
         }
         BlockPos origin = mod.getPlayer().blockPosition();
         Pair<BlockPos, Holder<Biome>> found = serverLevel.findClosestBiome3d(predicate, origin, 2400, 32, 64);
         if (found == null) {
            return Optional.empty();
         }
         BlockPos target = found.getFirst();
         double dx = target.getX() - origin.getX();
         double dz = target.getZ() - origin.getZ();
         double dist = Math.hypot(dx, dz);
         if (dist <= 16.0) {
            return Optional.empty();
         }
         double stepDist = Math.min(dist, 96.0);
         int stepX = origin.getX() + (int)Math.round(dx / dist * stepDist);
         int stepZ = origin.getZ() + (int)Math.round(dz / dist * stepDist);
         return Optional.of(new BlockPos(stepX, origin.getY(), stepZ));
      }

      private static Predicate<Holder<Biome>> biomePredicateForBlocks(Block[] blocks) {
         boolean hasLogs = false;
         for (Block block : blocks) {
            if (block == Blocks.BIRCH_LOG) {
               return h -> h.is(Biomes.BIRCH_FOREST) || h.is(Biomes.OLD_GROWTH_BIRCH_FOREST)
                  || h.is(Biomes.FOREST) || h.is(Biomes.FLOWER_FOREST);
            }
            if (block == Blocks.SPRUCE_LOG) {
               return h -> h.is(BiomeTags.IS_TAIGA) || h.is(Biomes.WINDSWEPT_FOREST);
            }
            if (block == Blocks.JUNGLE_LOG) {
               return h -> h.is(BiomeTags.IS_JUNGLE);
            }
            if (block == Blocks.ACACIA_LOG) {
               return h -> h.is(BiomeTags.IS_SAVANNA);
            }
            if (block == Blocks.DARK_OAK_LOG) {
               return h -> h.is(Biomes.DARK_FOREST);
            }
            if (block == Blocks.CHERRY_LOG) {
               return h -> h.is(Biomes.CHERRY_GROVE);
            }
            if (block == Blocks.MANGROVE_LOG) {
               return h -> h.is(Biomes.MANGROVE_SWAMP);
            }
            if (block.defaultBlockState().is(BlockTags.LOGS)) {
               hasLogs = true;
            }
            if (block == Blocks.SAND) {
               return h -> h.is(Biomes.DESERT) || h.is(BiomeTags.IS_BEACH) || h.is(BiomeTags.IS_RIVER);
            }
            if (block == Blocks.RED_SAND || block == Blocks.TERRACOTTA) {
               return h -> h.is(BiomeTags.IS_BADLANDS);
            }
            if (block == Blocks.SNOW || block == Blocks.SNOW_BLOCK || block == Blocks.ICE || block == Blocks.PACKED_ICE) {
               return h -> h.is(Biomes.SNOWY_PLAINS) || h.is(Biomes.ICE_SPIKES) || h.is(Biomes.SNOWY_TAIGA)
                  || h.is(Biomes.GROVE) || h.is(Biomes.FROZEN_RIVER) || h.is(Biomes.FROZEN_PEAKS);
            }
            if (block == Blocks.CLAY || block == Blocks.MUD) {
               return h -> h.is(Biomes.SWAMP) || h.is(Biomes.MANGROVE_SWAMP) || h.is(BiomeTags.IS_RIVER);
            }
         }
         if (hasLogs) {
            return h -> h.is(BiomeTags.IS_FOREST) || h.is(BiomeTags.IS_TAIGA) || h.is(BiomeTags.IS_JUNGLE)
               || h.is(BiomeTags.IS_SAVANNA) || h.is(Biomes.CHERRY_GROVE) || h.is(Biomes.SWAMP)
               || h.is(Biomes.MANGROVE_SWAMP) || h.is(Biomes.WOODED_BADLANDS);
         }
         return null;
      }

      @Override
      protected void onStop(Task interruptTask) {
      }

      @Override
      protected boolean isEqual(Task other) {
         return other instanceof MineAndCollectTask.MineOrCollectTask task
            ? Arrays.equals(task.blocks, this.blocks) && Arrays.equals(task.targets, this.targets)
            : false;
      }

      @Override
      protected String toDebugString() {
         return "Mining or Collecting";
      }

      public boolean isMining() {
         return this.miningPos != null;
      }

      public void cancelActiveBreakOnce(PlayerEngineController mod) {
         if (!this.breakCancelFired) {
            this.breakCancelFired = true;
            IBuilderProcess builder = mod.getBaritone().getBuilderProcess();
            if (builder.isActive()) {
               builder.onLostControl();
            }

            this.miningPos = null;
            this.progressChecker.reset();
         }
      }

      public void resetBreakCancelGuard() {
         this.breakCancelFired = false;
      }

      public void setCollectOnly(boolean collectOnly) {
         this.collectOnly = collectOnly;
      }

      public BlockPos miningPos() {
         return this.miningPos;
      }
   }
}
