package com.player2.playerengine.automaton.process;

import com.player2.playerengine.PlayerEngine;
import com.player2.playerengine.automaton.Baritone;
import com.player2.playerengine.automaton.behavior.LookBehavior;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.automaton.api.entity.LivingEntityPlacementContext;
import com.player2.playerengine.automaton.api.pathing.goals.Goal;
import com.player2.playerengine.automaton.api.pathing.goals.GoalBlock;
import com.player2.playerengine.automaton.api.pathing.goals.GoalComposite;
import com.player2.playerengine.automaton.api.pathing.goals.GoalGetToBlock;
import com.player2.playerengine.automaton.api.pathing.goals.GoalXZ;
import com.player2.playerengine.automaton.api.process.IBuilderProcess;
import com.player2.playerengine.automaton.api.process.PathingCommand;
import com.player2.playerengine.automaton.api.process.PathingCommandType;
import com.player2.playerengine.automaton.api.schematic.FillSchematic;
import com.player2.playerengine.automaton.api.schematic.ISchematic;
import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import com.player2.playerengine.automaton.api.schematic.format.ISchematicFormat;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.BlockOptionalMeta;
import com.player2.playerengine.automaton.api.utils.RayTraceUtils;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.api.utils.input.Input;
import com.player2.playerengine.automaton.pathing.movement.CalculationContext;
import com.player2.playerengine.automaton.pathing.movement.Movement;
import com.player2.playerengine.automaton.pathing.movement.MovementHelper;
import com.player2.playerengine.automaton.utils.BaritoneProcessHelper;
import com.player2.playerengine.automaton.utils.BlockStateInterface;
import com.player2.playerengine.automaton.utils.PathingCommandContext;
import com.player2.playerengine.automaton.utils.schematic.MapArtSchematic;
import com.player2.playerengine.automaton.utils.schematic.SchematicSystem;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.Tuple;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.AirBlock;
import net.minecraft.world.level.block.BannerBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.LoomBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.HitResult.Type;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class BuilderProcess extends BaritoneProcessHelper implements IBuilderProcess {
   private HashSet<BetterBlockPos> incorrectPositions;
   private LongOpenHashSet observedCompleted;
   private String name;
   private ISchematic realSchematic;
   private ISchematic authoritativeSchematic;
   private ISchematic schematic;
   private Vec3i origin;
   private int ticks;
   private boolean paused;
   private int layer;
   private int numRepeats;
   private List<BlockState> approxPlaceable;
   private String lastTick = "new";
   private String placeDiag = "";
   private String lastPauseDetail = "";
   private BetterBlockPos unreachableTargetPos;
   private boolean pausedForMissingMaterials;
   private boolean lastAssembleMissingOnly;
   private final Map<String, Integer> lastMissingMaterials = new TreeMap<>();
   private BetterBlockPos directFocusTarget;
   private int directFocusAttempts;
   private final Map<BetterBlockPos, Long> stalledStandUntilTick = new HashMap<>();
   private final Map<Long, Long> failedPlacementUntilTick = new HashMap<>();
   private BetterBlockPos lastProgressFeetPos;
   private int idleScanTicks;
   private BetterBlockPos workAnchorFeetPos;
   private int noWorkTicks;

   public BuilderProcess(Baritone baritone) {
      super(baritone);
   }

   @Override
   public void build(String name, ISchematic schematic, Vec3i origin) {
      this.name = name;
      this.schematic = schematic;
      this.realSchematic = null;
      this.authoritativeSchematic = null;
      int x = origin.getX();
      int y = origin.getY();
      int z = origin.getZ();
      if (this.baritone.settings().schematicOrientationX.get()) {
         x += schematic.widthX();
      }

      if (this.baritone.settings().schematicOrientationY.get()) {
         y += schematic.heightY();
      }

      if (this.baritone.settings().schematicOrientationZ.get()) {
         z += schematic.lengthZ();
      }

      this.origin = new Vec3i(x, y, z);
      this.paused = false;
      this.layer = this.baritone.settings().startAtLayer.get();
      this.numRepeats = 0;
      this.observedCompleted = new LongOpenHashSet();
      // A new build must not inherit the previous build's wrong-block set: with
      // buildInLayers that stale set keeps recalc() non-empty forever, so the
      // layer cursor never advances and every goal is computed against old data.
      PlayerEngine.LOGGER.info("[builder] build() name={} staleIncorrect={} startLayer={}",
              name, this.incorrectPositions == null ? -1 : this.incorrectPositions.size(), this.layer);
      this.resetTrackingState();
   }

   @Override
   public void resume() {
      this.paused = false;
      this.pausedForMissingMaterials = false;
   }

   @Override
   public void pause() {
      this.paused = true;
   }

   @Override
   public boolean isPaused() {
      return this.paused;
   }

   @Override
   public String lastPauseDetail() {
      return this.lastPauseDetail;
   }

   @Override
   public void setAuthoritativeSchematic(ISchematic schematic) {
      this.authoritativeSchematic = schematic;
   }

   @Override
   public BlockPos unreachableTargetPos() {
      return this.unreachableTargetPos;
   }

   @Override
   public boolean isPausedForMissingMaterials() {
      return this.paused && this.pausedForMissingMaterials;
   }

   @Override
   public Map<String, Integer> missingMaterials() {
      return Map.copyOf(this.lastMissingMaterials);
   }

   @Override
   public boolean build(String name, File schematic, Vec3i origin) {
      Optional<ISchematicFormat> format = SchematicSystem.INSTANCE.getByFile(schematic);
      if (format.isEmpty()) {
         return false;
      } else {
         ISchematic parsed;
         try {
            parsed = format.get().parse(new FileInputStream(schematic));
         } catch (Exception var7) {
            PlayerEngine.LOGGER.error(var7);
            return false;
         }

         if (this.baritone.settings().mapArtMode.get()) {
            parsed = new MapArtSchematic((IStaticSchematic)parsed);
         }

         this.build(name, parsed, origin);
         return true;
      }
   }

   @Override
   public void buildOpenSchematic() {
      this.logDirect("Schematica is not present");
   }

   @Override
   public void clearArea(BlockPos corner1, BlockPos corner2) {
      this.baritone.settings().buildInLayers.set(false);
      BlockPos origin = new BlockPos(
         Math.min(corner1.getX(), corner2.getX()), Math.min(corner1.getY(), corner2.getY()), Math.min(corner1.getZ(), corner2.getZ())
      );
      int widthX = Math.abs(corner1.getX() - corner2.getX()) + 1;
      int heightY = Math.abs(corner1.getY() - corner2.getY()) + 1;
      int lengthZ = Math.abs(corner1.getZ() - corner2.getZ()) + 1;
      this.build("clear area", new FillSchematic(widthX, heightY, lengthZ, new BlockOptionalMeta(this.baritone.getEntityContext().world(), Blocks.AIR)), origin);
   }

   @Override
   public List<BlockState> getApproxPlaceable() {
      return new ArrayList<>(this.approxPlaceable);
   }

   @Override
   public boolean isActive() {
      return this.schematic != null;
   }

   @Override
   public double priority() {
      // v15 building must own the body; the fork was missing this override.
      return 60.0;
   }

   public String debugState() {
      return "paused=" + this.paused
              + " incorrect=" + (this.incorrectPositions == null ? -1 : this.incorrectPositions.size())
              + " approx=" + (this.approxPlaceable == null ? -1 : this.approxPlaceable.size())
              + " ticks=" + this.ticks
              + " layer=" + this.layer
              + " last=" + this.lastTick
              + " origin=" + this.origin;
   }

   public BlockState placeAt(int x, int y, int z, BlockState current) {
      if (!this.isActive()) {
         return null;
      } else if (!this.schematic.inSchematic(x - this.origin.getX(), y - this.origin.getY(), z - this.origin.getZ(), current)) {
         return null;
      } else {
         BlockState state = this.schematic.desiredState(x - this.origin.getX(), y - this.origin.getY(), z - this.origin.getZ(), current, this.approxPlaceable);
         return state.getBlock() instanceof AirBlock ? null : state;
      }
   }

   private int activeMinY() {
      if (this.baritone.settings().buildInLayers.get() && this.realSchematic != null) {
         return this.baritone.settings().layerOrder.get()
                 ? Math.max(0, this.realSchematic.heightY() - this.layer)
                 : 0;
      }
      return 0;
   }

   private int activeMaxY() {
      if (this.schematic == null) return -1;
      if (this.baritone.settings().buildInLayers.get() && this.realSchematic != null) {
         return this.baritone.settings().layerOrder.get()
                 ? this.realSchematic.heightY() - 1
                 : Math.min(this.realSchematic.heightY() - 1, this.layer - 1);
      }
      return this.schematic.heightY() - 1;
   }

   private boolean hasQuickPlaceableCandidate(BlockState desired) {
      if (desired == null || this.approxPlaceable == null) return false;
      for (BlockState s : this.approxPlaceable) {
         if (!(s.getBlock() instanceof AirBlock) && this.valid(s, desired, true)) {
            return true;
         }
      }
      return false;
   }

   private boolean isPrepareClear() {
      return this.name != null && this.name.startsWith("prepare:");
   }

   private boolean isActiveAirScaffold(BlockPos pos, BlockState desired) {
      return pos != null
              && (desired == null || desired.getBlock() instanceof AirBlock)
              && this.baritone.settings().isPlacedThrowaway(pos);
   }

   private Optional<Tuple<BetterBlockPos, Rotation>> toBreakNearPlayer(BuilderProcess.BuilderCalculationContext bcc) {
      if (this.origin == null || this.schematic == null) return Optional.empty();
      BetterBlockPos center = this.ctx.feetPos();
      BetterBlockPos pathStart = this.baritone.getPathingBehavior().pathStart();
      int minX = Math.max(center.x - 5, this.origin.getX());
      int maxX = Math.min(center.x + 5, this.origin.getX() + this.schematic.widthX() - 1);
      int minY = Math.max(center.y + ((this.baritone.settings().breakFromAbove.get() || this.isPrepareClear()) ? -2 : 0),
              this.origin.getY() + this.activeMinY());
      int maxY = Math.min(center.y + 5, this.origin.getY() + this.activeMaxY());
      int minZ = Math.max(center.z - 5, this.origin.getZ());
      int maxZ = Math.min(center.z + 5, this.origin.getZ() + this.schematic.lengthZ() - 1);

      for (int x = minX; x <= maxX; x++) {
         int dx = x - center.x;
         for (int y = minY; y <= maxY; y++) {
            int dy = y - center.y;
            for (int z = minZ; z <= maxZ; z++) {
               int dz = z - center.z;
               if (dx * dx + dy * dy + dz * dz > 30) continue;
               if (dy >= 0 || x != pathStart.x || z != pathStart.z) {
                  BlockState curr = bcc.bsi.get0(x, y, z);
                  BlockState desired = bcc.getSchematic(x, y, z, curr);
                  if (desired != null) {
                     BetterBlockPos pos = new BetterBlockPos(x, y, z);
                     if (!(curr.getBlock() instanceof AirBlock)
                        && curr.getBlock() != Blocks.WATER
                        && curr.getBlock() != Blocks.LAVA
                        && !this.valid(curr, desired, false)
                        && !this.isActiveAirScaffold(pos, desired)
                        && !(this.isUnstrippedMatchForDesired(curr, desired) && this.hasAxeInInventory())) {
                        Optional<Rotation> rot = RotationUtils.reachable(this.ctx.entity(), pos, this.ctx.playerController().getBlockReachDistance());
                        if (rot.isPresent()) {
                           return Optional.of(new Tuple(pos, rot.get()));
                        }

                        List<net.minecraft.world.level.block.Block> avoid = java.util.List.of();
                        Optional<BlockPos> occluder = RotationUtils.findOccludingBreakableBlock(
                           this.ctx.entity(), pos, this.ctx.playerController().getBlockReachDistance(), avoid
                        );
                        if (occluder.isPresent()) {
                           BlockPos occPos = occluder.get();
                           BlockState occCurr = bcc.bsi.get0(occPos.getX(), occPos.getY(), occPos.getZ());
                           BlockState occDesired = bcc.getAuthoritativeSchematic(occPos.getX(), occPos.getY(), occPos.getZ(), occCurr);
                           boolean occAlreadyValid = bcc.isProtected(occPos.getX(), occPos.getY(), occPos.getZ())
                                   || (occDesired != null && !(occDesired.getBlock() instanceof AirBlock)
                                   && (this.valid(occCurr, occDesired, false)
                                   || (this.isUnstrippedMatchForDesired(occCurr, occDesired) && this.hasAxeInInventory())))
                                   || this.isActiveAirScaffold(occPos, occDesired);
                           if (!occAlreadyValid) {
                              BetterBlockPos blockerPos = new BetterBlockPos(occPos);
                              Optional<Rotation> blockerRot = RotationUtils.reachable(
                                 this.ctx.entity(), blockerPos, this.ctx.playerController().getBlockReachDistance()
                              );
                              if (blockerRot.isPresent()) {
                                 return Optional.of(new Tuple(blockerPos, blockerRot.get()));
                              }
                           }
                        }
                     }
                  }
               }
            }
         }
      }

      return Optional.empty();
   }

   private Optional<BuilderProcess.Placement> searchForPlacables(BuilderProcess.BuilderCalculationContext bcc, List<BlockState> desirableOnHotbar) {
      if (this.origin == null || this.schematic == null) return Optional.empty();
      BetterBlockPos center = this.ctx.feetPos();
      Vec3 eye = this.ctx.entity().getEyePosition();
      long nowTick = this.ctx.world().getGameTime();
      this.failedPlacementUntilTick.entrySet().removeIf(e -> e.getValue() <= nowTick);
      int candidates = 0;
      BetterBlockPos firstCandidate = null;
      BuilderProcess.Placement bestPlacement = null;
      int bestY = Integer.MAX_VALUE;
      boolean bestAttached = true;
      double bestEyeDistSq = -1.0;

      int minX = Math.max(center.x - 5, this.origin.getX());
      int maxX = Math.min(center.x + 5, this.origin.getX() + this.schematic.widthX() - 1);
      int minY = Math.max(center.y - 5, this.origin.getY() + this.activeMinY());
      int maxY = Math.min(center.y + 5, this.origin.getY() + this.activeMaxY());
      int minZ = Math.max(center.z - 5, this.origin.getZ());
      int maxZ = Math.min(center.z + 5, this.origin.getZ() + this.schematic.lengthZ() - 1);

      for (int x = minX; x <= maxX; x++) {
         int dx = x - center.x;
         for (int y = minY; y <= maxY; y++) {
            int dy = y - center.y;
            for (int z = minZ; z <= maxZ; z++) {
               int dz = z - center.z;
               if (dx * dx + dy * dy + dz * dz > 36) continue;
               if (this.failedPlacementUntilTick.containsKey(BetterBlockPos.longHash(x, y, z))) continue;
               BlockState curr = bcc.bsi.get0(x, y, z);
               if (!MovementHelper.isReplaceable(x, y, z, curr, bcc.bsi)) continue;
               BlockState desired = bcc.getSchematic(x, y, z, curr);
               if (desired != null && !this.valid(curr, desired, false) && this.hasQuickPlaceableCandidate(desired)) {
                  candidates++;
                  if (firstCandidate == null) firstCandidate = new BetterBlockPos(x, y, z);
                  desirableOnHotbar.add(desired);
                  Optional<BuilderProcess.Placement> opt = this.possibleToPlace(desired, x, y, z, bcc.bsi);
                  if (opt.isPresent()) {
                     boolean attached = isAttachedOrFragile(desired);
                     double ex = eye.x - (x + 0.5);
                     double ey = eye.y - (y + 0.5);
                     double ez = eye.z - (z + 0.5);
                     double eyeDistSq = ex * ex + ey * ey + ez * ez;
                     boolean better = bestPlacement == null
                             || y < bestY
                             || (y == bestY && !attached && bestAttached)
                             || (y == bestY && attached == bestAttached && eyeDistSq > bestEyeDistSq);
                     if (better) {
                        bestPlacement = opt.get();
                        bestY = y;
                        bestAttached = attached;
                        bestEyeDistSq = eyeDistSq;
                     }
                  }
               }
            }
         }
      }

      if (bestPlacement != null) {
         return Optional.of(bestPlacement);
      }
      if (candidates > 0 && (this.ctx.world().getGameTime() & 31L) == 0L) {
         PlayerEngine.LOGGER.info("[builder] placement scan candidates={} first={} diag={}",
                 candidates, firstCandidate, this.placeDiag);
      }
      return Optional.empty();
   }

   public boolean placementPlausible(BlockPos pos, BlockState state) {
      VoxelShape voxelshape = state.getCollisionShape(this.ctx.world(), pos);
      if (voxelshape.isEmpty()) {
         return true;
      }
      if (this.ctx.entity() != null && this.ctx.entity().getBoundingBox().intersects(
              pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0)) {
         return false;
      }
      return this.ctx.world().isUnobstructed(null, voxelshape.move((double)pos.getX(), (double)pos.getY(), (double)pos.getZ()));
   }

   private Optional<BuilderProcess.Placement> possibleToPlace(BlockState toPlace, int x, int y, int z, BlockStateInterface bsi) {
      BetterBlockPos targetPos = new BetterBlockPos(x, y, z);
      if (toPlace == null || !this.placementPlausible(targetPos, toPlace)) {
         this.placeDiag = "implausible:" + toPlace;
         return Optional.empty();
      }
      Vec3 eye = this.ctx.entity().getEyePosition();
      Vec3 center = Vec3.atCenterOf(targetPos);
      double reach = Math.max(4.5, this.ctx.playerController().getBlockReachDistance());
      if (eye.distanceToSqr(center) > reach * reach) {
         this.placeDiag = "reach";
         return Optional.empty();
      }
      OptionalInt hotbar = this.findHotbarSlotForDesired(toPlace);
      if (hotbar.isEmpty()) {
         this.placeDiag = "item:" + toPlace;
         return Optional.empty();
      }
      Rotation rot = RotationUtils.calcRotationFromVec3d(eye, center, this.ctx.entityRotations());
      this.placeDiag = "ok";
      return Optional.of(new BuilderProcess.Placement(hotbar.getAsInt(), targetPos.below(), Direction.UP, rot));
   }

   private OptionalInt findHotbarSlotForDesired(BlockState desired) {
      if (desired == null || !(this.ctx.entity() instanceof IInventoryProvider provider)) {
         return OptionalInt.empty();
      }
      LivingEntityInventory inv = provider.getLivingInventory();
      for (int i = 0; i < 9; i++) {
         ItemStack stack = (ItemStack)inv.main.get(i);
         if (!stack.isEmpty()
                 && stack.getItem() instanceof BlockItem blockItem
                 && this.valid(blockItem.getBlock().defaultBlockState(), desired, true)) {
            return OptionalInt.of(i);
         }
      }
      if (this.baritone.settings().allowInventory.get()) {
         for (int i = 9; i < inv.main.size(); i++) {
            ItemStack stack = (ItemStack)inv.main.get(i);
            if (!stack.isEmpty()
                    && stack.getItem() instanceof BlockItem blockItem
                    && this.valid(blockItem.getBlock().defaultBlockState(), desired, true)) {
               int hotbarTarget = MovementHelper.findHotbarSwapTarget(inv);
               ItemStack displaced = inv.getItem(hotbarTarget);
               inv.setItem(hotbarTarget, stack);
               inv.setItem(i, displaced);
               return OptionalInt.of(hotbarTarget);
            }
         }
      }
      return OptionalInt.empty();
   }

   @Override
   public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
      return this.onTick(calcFailed, isSafeToCancel, 0);
   }

   public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel, int recursions) {
      this.lastTick = "enter";
      if (recursions > 1000) {
         return new PathingCommand(null, PathingCommandType.SET_GOAL_AND_PATH);
      } else {
         LivingEntityInventory inventory = this.ctx.inventory();
         if (inventory == null) {
            this.schematic = null;
            return null;
         } else {
            this.approxPlaceable = this.approxPlaceable(36);
            if (this.baritone.getInputOverrideHandler().isInputForcedDown(Input.CLICK_LEFT)) {
               this.ticks = 2;
            } else {
               this.ticks--;
            }

            this.baritone.getInputOverrideHandler().clearAllKeys();
            if (this.paused) {
               this.lastTick = "paused";
               return new PathingCommand(null, PathingCommandType.CANCEL_AND_SET_GOAL);
            } else {
               if (this.baritone.settings().buildInLayers.get()) {
                  if (this.realSchematic == null) {
                     this.realSchematic = this.schematic;
                  }

                  final ISchematic realSchematic = this.realSchematic;
                  final int minYInclusive;
                  final int maxYInclusive;
                  if (this.baritone.settings().layerOrder.get()) {
                     maxYInclusive = realSchematic.heightY() - 1;
                     minYInclusive = realSchematic.heightY() - this.layer;
                  } else {
                     maxYInclusive = this.layer - 1;
                     minYInclusive = 0;
                  }

                  this.schematic = new ISchematic() {
                     @Override
                     public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approxPlaceable) {
                        return realSchematic.desiredState(x, y, z, current, BuilderProcess.this.approxPlaceable);
                     }

                     @Override
                     public boolean inSchematic(int x, int y, int z, BlockState currentState) {
                        return ISchematic.super.inSchematic(x, y, z, currentState)
                           && y >= minYInclusive
                           && y <= maxYInclusive
                           && realSchematic.inSchematic(x, y, z, currentState);
                     }

                     @Override
                     public void reset() {
                        realSchematic.reset();
                     }

                     @Override
                     public int widthX() {
                        return realSchematic.widthX();
                     }

                     @Override
                     public int heightY() {
                        return realSchematic.heightY();
                     }

                     @Override
                     public int lengthZ() {
                        return realSchematic.lengthZ();
                     }
                  };
               }

               BuilderProcess.BuilderCalculationContext bcc = new BuilderProcess.BuilderCalculationContext();
               if (!this.recalc(bcc)) {
                  if (this.baritone.settings().buildInLayers.get() && this.layer < this.realSchematic.heightY()) {
                     PlayerEngine.LOGGER.info("[builder] starting layer {} (origin {}, schematic {}x{}x{})",
                             this.layer, this.origin, this.realSchematic.widthX(),
                             this.realSchematic.heightY(), this.realSchematic.lengthZ());
                     this.logDirect("Starting layer " + this.layer);
                     this.layer++;
                     this.incorrectPositions = null;
                     return this.onTick(calcFailed, isSafeToCancel, recursions + 1);
                  } else {
                     Vec3i repeat = this.baritone.settings().buildRepeat.get();
                     int max = this.baritone.settings().buildRepeatCount.get();
                     this.numRepeats++;
                     if (!repeat.equals(new Vec3i(0, 0, 0)) && (max == -1 || this.numRepeats < max)) {
                        this.layer = 0;
                        this.origin = new BlockPos(this.origin).offset(repeat);
                        if (!this.baritone.settings().buildRepeatSneaky.get()) {
                           this.schematic.reset();
                        }

                        this.logDirect("Repeating build in vector " + repeat + ", new origin is " + this.origin);
                        return this.onTick(calcFailed, isSafeToCancel, recursions + 1);
                     } else {
                        this.onLostControl();
                        return null;
                     }
                  }
               } else {
                  if (this.baritone.settings().distanceTrim.get()) {
                     this.trim();
                  }

                  Optional<BetterBlockPos> toStrip = this.toStripNearPlayer(bcc);
                  if (toStrip.isPresent() && isSafeToCancel && this.ctx.entity().onGround() && this.ticks <= 0) {
                     if (this.tryStripBlock(toStrip.get())) {
                        this.noteWorkProgress();
                        this.lastTick = "strip";
                        return new PathingCommand(null, PathingCommandType.CANCEL_AND_SET_GOAL);
                     }
                  }

                  Optional<Tuple<BetterBlockPos, Rotation>> toBreak = this.toBreakNearPlayer(bcc);
                  if (toBreak.isPresent() && isSafeToCancel && this.ctx.entity().onGround()) {
                     Rotation rot = (Rotation)toBreak.get().getB();
                     BetterBlockPos pos = (BetterBlockPos)toBreak.get().getA();
                     this.baritone.getLookBehavior().updateTarget(rot, true);
                     MovementHelper.switchToBestToolFor(this.ctx, bcc.get(pos));
                     if (this.ctx.entity().isShiftKeyDown()) {
                        this.baritone.getInputOverrideHandler().setInputForceState(Input.SNEAK, true);
                     }

                     if (this.ctx.isLookingAt(pos) || this.ctx.entityRotations().isReallyCloseTo(rot)) {
                        this.baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_LEFT, true);
                     }

                     this.noteWorkProgress();
                     this.lastTick = "break";
                     return new PathingCommand(null, PathingCommandType.CANCEL_AND_SET_GOAL);
                  } else {
                     List<BlockState> desirableOnHotbar = new ArrayList<>();
                     Optional<BuilderProcess.Placement> toPlace = this.searchForPlacables(bcc, desirableOnHotbar);
                     if (toPlace.isPresent() && isSafeToCancel && this.ticks <= 0) {
                        boolean placedAny = false;
                        for (int pass = 0; pass < 8 && toPlace.isPresent(); pass++) {
                           Rotation rotx = toPlace.get().rot;
                           this.baritone.getLookBehavior().updateTarget(rotx, true);
                           // FakePlayer look targets can land one tick late; apply rotation
                           // AND keep head/body rotation synchronized before right-clicking.
                           LookBehavior.applyEntityRotation(this.ctx.entity(), rotx.getYaw(), rotx.getPitch(), 0.0F, 0.0F);
                           inventory.selectedSlot = toPlace.get().hotbarSelection;
                           if (this.ctx.entity() instanceof ServerPlayer sp) {
                              sp.getInventory().selected = inventory.selectedSlot;
                           }
                           BlockPos placedTargetPos = toPlace.get().placeAgainst.relative(toPlace.get().side);
                           BlockState desiredAtPlaced = bcc.getSchematic(placedTargetPos.getX(), placedTargetPos.getY(), placedTargetPos.getZ(),
                                   this.ctx.world().getBlockState(placedTargetPos));
                           ItemStack heldStack = inventory.getItem(inventory.selectedSlot);
                           BlockState stateToPlace = desiredAtPlaced;
                           boolean neededStrip = false;
                           if (desiredAtPlaced != null && !heldStack.isEmpty()) {
                              Block unstripped = unstrippedCounterpart(desiredAtPlaced.getBlock());
                              if (unstripped != null
                                      && heldStack.getItem() == unstripped.asItem()
                                      && heldStack.getItem() != desiredAtPlaced.getBlock().asItem()) {
                                 stateToPlace = unstripped.defaultBlockState();
                                 if (stateToPlace.hasProperty(BlockStateProperties.AXIS)
                                         && desiredAtPlaced.hasProperty(BlockStateProperties.AXIS)) {
                                    stateToPlace = stateToPlace.setValue(
                                            BlockStateProperties.AXIS,
                                            desiredAtPlaced.getValue(BlockStateProperties.AXIS));
                                 }
                                 neededStrip = true;
                              } else if (isDirtOrGrass(desiredAtPlaced) && heldStack.getItem() == Items.DIRT) {
                                 stateToPlace = Blocks.DIRT.defaultBlockState();
                              }
                           }
                           boolean placedOk = stateToPlace != null
                                   && LivingEntityPlacementContext.placeExactBlock(
                                           this.ctx.entity(), this.ctx.world(), placedTargetPos, heldStack, stateToPlace);
                           if (heldStack.isEmpty()) {
                              inventory.setItem(inventory.selectedSlot, ItemStack.EMPTY);
                           }
                           if (!placedOk) {
                              this.failedPlacementUntilTick.put(
                                      BetterBlockPos.longHash(placedTargetPos.getX(), placedTargetPos.getY(), placedTargetPos.getZ()),
                                      this.ctx.world().getGameTime() + 40L);
                              break;
                           }
                           placedAny = true;
                           BlockState afterPlace = this.ctx.world().getBlockState(placedTargetPos);
                           if (neededStrip || (desiredAtPlaced != null && this.isUnstrippedMatchForDesired(afterPlace, desiredAtPlaced))) {
                              neededStrip = true;
                              this.tryStripBlock(placedTargetPos);
                              afterPlace = this.ctx.world().getBlockState(placedTargetPos);
                           }
                           if (desiredAtPlaced != null && this.valid(afterPlace, desiredAtPlaced, false)) {
                              BetterBlockPos donePos = new BetterBlockPos(placedTargetPos);
                              this.incorrectPositions.remove(donePos);
                              this.observedCompleted.add(BetterBlockPos.longHash(donePos));
                           }
                           if (neededStrip && !this.hasAxeInInventory()) {
                              break;
                           }
                           if (pass < 7) {
                              this.approxPlaceable = this.approxPlaceable(36);
                              toPlace = this.searchForPlacables(bcc, desirableOnHotbar);
                           }
                        }
                        if (placedAny) {
                           this.noteWorkProgress();
                           this.ticks = 0;
                           this.lastTick = "clicked";
                           return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
                        }
                     }
                     if (this.baritone.settings().allowInventory.get()) {
                           ArrayList<Integer> usefulSlots = new ArrayList<>();
                           List<BlockState> noValidHotbarOption = new ArrayList<>();

                           label152:
                           for (BlockState desired : desirableOnHotbar) {
                              for (int i = 0; i < 9; i++) {
                                 if (this.valid(this.approxPlaceable.get(i), desired, true)) {
                                    usefulSlots.add(i);
                                    continue label152;
                                 }
                              }

                              noValidHotbarOption.add(desired);
                           }

                           label138:
                           for (int ix = 9; ix < 36; ix++) {
                              for (BlockState desired : noValidHotbarOption) {
                                 if (this.valid(this.approxPlaceable.get(ix), desired, true)) {
                                    this.baritone.getInventoryBehavior().attemptToPutOnHotbar(ix, usefulSlots::contains, inventory);
                                    break label138;
                                 }
                              }
                           }
                        }

                        long nowTick = this.ctx.world().getGameTime();
                        this.stalledStandUntilTick.entrySet().removeIf(e -> e.getValue() <= nowTick);
                        BetterBlockPos currentFeet = this.ctx.feetPos();
                        if (calcFailed && this.incorrectPositions != null && !this.incorrectPositions.isEmpty()) {
                           BetterBlockPos focus = this.selectNearestIncorrect(bcc, currentFeet);
                           if (focus != null && this.isPositionActionable(focus, bcc)) {
                              if (this.directFocusAttempts < 2) {
                                 if (!focus.equals(this.directFocusTarget)) {
                                    this.directFocusTarget = focus;
                                    this.directFocusAttempts = 0;
                                 }
                                 Goal focusGoal = this.goalForSingleTarget(focus, bcc);
                                 if (focusGoal == null) {
                                    return this.pauseForUnreachable(bcc, focus);
                                 }
                                 this.directFocusAttempts++;
                                 this.unreachableTargetPos = focus;
                                 this.idleScanTicks = 0;
                                 this.noWorkTicks = 0;
                                 this.workAnchorFeetPos = currentFeet;
                                 this.lastTick = "focus_retry";
                                 return new PathingCommand(focusGoal, PathingCommandType.CANCEL_AND_SET_GOAL);
                              }
                              return this.pauseForUnreachable(bcc, focus);
                           }
                        }
                        if (currentFeet != null && !currentFeet.equals(this.lastProgressFeetPos)) {
                           this.lastProgressFeetPos = currentFeet;
                           this.idleScanTicks = 0;
                        } else {
                           this.idleScanTicks++;
                        }
                        if (this.workAnchorFeetPos == null
                                || (currentFeet != null && currentFeet.distSqr(this.workAnchorFeetPos) > 256.0)) {
                           this.workAnchorFeetPos = currentFeet;
                           this.noWorkTicks = 0;
                        } else {
                           this.noWorkTicks++;
                        }

                        Goal goal = this.assemble(bcc, this.approxPlaceable.subList(0, 9));
                        if (goal == null) {
                           goal = this.assemble(bcc, this.approxPlaceable, true);
                           if (goal == null) {
                              if (this.baritone.settings().skipFailedLayers.get()
                                 && this.baritone.settings().buildInLayers.get()
                                 && this.layer < this.realSchematic.heightY()) {
                                 this.logDirect("Skipping layer that I cannot construct! Layer #" + this.layer);
                                 this.layer++;
                                 this.incorrectPositions = null;
                                 return this.onTick(calcFailed, isSafeToCancel, recursions + 1);
                              }

                              if (this.lastAssembleMissingOnly && !this.lastMissingMaterials.isEmpty()) {
                                 return this.pauseForMissingMaterials(bcc);
                              }
                              BetterBlockPos nearest = this.selectNearestIncorrect(bcc, currentFeet);
                              return this.pauseForUnreachable(bcc, nearest);
                           }
                        }

                        boolean stalledInsideGoal = this.idleScanTicks >= 30
                                && !this.baritone.getPathingBehavior().isPathing()
                                && goal.isInGoal(currentFeet);
                        boolean stalledWalking = this.idleScanTicks >= 120
                                && this.ctx.entity().getDeltaMovement().horizontalDistanceSqr() < 1.0E-4;
                        boolean stalledNoWork = this.noWorkTicks >= 80;
                        PathingCommandType cmdType = PathingCommandType.REVALIDATE_GOAL_AND_PATH;
                        if (stalledInsideGoal || stalledWalking || stalledNoWork) {
                           this.stalledStandUntilTick.put(currentFeet, nowTick + 120L);
                           if (stalledWalking || stalledNoWork) {
                              BetterBlockPos focus = this.selectNearestIncorrect(bcc, currentFeet);
                              if (focus != null && this.isPositionActionable(focus, bcc) && this.directFocusAttempts < 2) {
                                 if (!focus.equals(this.directFocusTarget)) {
                                    this.directFocusTarget = focus;
                                    this.directFocusAttempts = 0;
                                 }
                                 Goal focusGoal = this.goalForSingleTarget(focus, bcc);
                                 if (focusGoal == null) {
                                    return this.pauseForUnreachable(bcc, focus);
                                 }
                                 this.directFocusAttempts++;
                                 this.unreachableTargetPos = focus;
                                 this.idleScanTicks = 0;
                                 this.noWorkTicks = 0;
                                 this.workAnchorFeetPos = currentFeet;
                                 this.lastTick = "focus_stall_retry";
                                 return new PathingCommand(focusGoal, PathingCommandType.CANCEL_AND_SET_GOAL);
                              }
                              if (this.incorrectPositions != null && this.incorrectPositions.size() <= 1) {
                                 if (focus != null && !this.isPositionActionable(focus, bcc)) {
                                    return this.pauseForMissingMaterials(bcc);
                                 }
                                 return this.pauseForUnreachable(bcc, focus);
                              }
                              this.deferClosestBlockedIncorrect(currentFeet, nowTick + 160L);
                           }
                           this.lastPauseDetail = this.summarizeNoGoalPause(bcc);
                           this.idleScanTicks = 0;
                           this.noWorkTicks = 0;
                           this.workAnchorFeetPos = currentFeet;
                           goal = this.assemble(bcc, this.approxPlaceable.subList(0, 9));
                           if (goal == null) {
                              goal = this.assemble(bcc, this.approxPlaceable, true);
                           }
                           if (goal == null) {
                              if (this.lastAssembleMissingOnly && !this.lastMissingMaterials.isEmpty()) {
                                 return this.pauseForMissingMaterials(bcc);
                              }
                              return this.pauseForUnreachable(bcc, this.selectNearestIncorrect(bcc, currentFeet));
                           }
                           cmdType = (stalledWalking || stalledNoWork)
                                   ? PathingCommandType.CANCEL_AND_SET_GOAL
                                   : PathingCommandType.FORCE_REVALIDATE_GOAL_AND_PATH;
                        }

                        this.lastTick = "goal";
                        return new PathingCommandContext(goal, cmdType, bcc);
                  }
               }
            }
         }
      }
   }

   private boolean recalc(BuilderProcess.BuilderCalculationContext bcc) {
      if (this.incorrectPositions == null) {
         this.incorrectPositions = new HashSet<>();
         this.fullRecalc(bcc);
         if (this.incorrectPositions.isEmpty()) {
            return false;
         }
      }

      this.recalcNearby(bcc);
      if (this.incorrectPositions.isEmpty()) {
         this.fullRecalc(bcc);
      }

      return !this.incorrectPositions.isEmpty();
   }

   private void trim() {
      if (this.incorrectPositions == null || this.incorrectPositions.size() <= 256) {
         return;
      }
      HashSet<BetterBlockPos> copy = new HashSet<>(this.incorrectPositions);
      copy.removeIf(pos -> pos.distSqr(this.ctx.entity().blockPosition()) > 2304.0);
      if (!copy.isEmpty()) {
         this.incorrectPositions = copy;
      }
   }

   private void recalcNearby(BuilderProcess.BuilderCalculationContext bcc) {
      if (this.origin == null || this.schematic == null) return;
      BetterBlockPos center = this.ctx.feetPos();
      int radius = this.baritone.settings().builderTickScanRadius.get();
      int minX = Math.max(center.x - radius, this.origin.getX());
      int maxX = Math.min(center.x + radius, this.origin.getX() + this.schematic.widthX() - 1);
      int minY = Math.max(center.y - radius, this.origin.getY() + this.activeMinY());
      int maxY = Math.min(center.y + radius, this.origin.getY() + this.activeMaxY());
      int minZ = Math.max(center.z - radius, this.origin.getZ());
      int maxZ = Math.min(center.z + radius, this.origin.getZ() + this.schematic.lengthZ() - 1);

      for (int y = minY; y <= maxY; y++) {
         for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
               BlockState curr = bcc.bsi.get0(x, y, z);
               BlockState desired = bcc.getSchematic(x, y, z, curr);
               if (desired != null) {
                  BetterBlockPos pos = new BetterBlockPos(x, y, z);
                  if (this.valid(curr, desired, false) || this.isActiveAirScaffold(pos, desired)) {
                     this.incorrectPositions.remove(pos);
                     this.observedCompleted.add(BetterBlockPos.longHash(pos));
                  } else {
                     this.observedCompleted.remove(BetterBlockPos.longHash(pos));
                     if (!(curr.getBlock() instanceof AirBlock) || this.hasQuickPlaceableCandidate(desired)) {
                        this.incorrectPositions.add(pos);
                     } else {
                        this.incorrectPositions.remove(pos);
                     }
                  }
               }
            }
         }
      }
   }

   private void fullRecalc(BuilderProcess.BuilderCalculationContext bcc) {
      this.incorrectPositions = new HashSet<>();
      List<BetterBlockPos> missingFallback = new ArrayList<>();
      int maxActionable = Math.max(2048, this.baritone.settings().incorrectSize.get());

      for (int y = 0; y < this.schematic.heightY(); y++) {
         for (int z = 0; z < this.schematic.lengthZ(); z++) {
            for (int x = 0; x < this.schematic.widthX(); x++) {
               int blockX = x + this.origin.getX();
               int blockY = y + this.origin.getY();
               int blockZ = z + this.origin.getZ();
               BlockState current = bcc.bsi.get0(blockX, blockY, blockZ);
               if (this.schematic.inSchematic(x, y, z, current)) {
                  if (bcc.bsi.worldContainsLoadedChunk(blockX, blockZ)) {
                     BlockState desired = this.schematic.desiredState(x, y, z, current, this.approxPlaceable);
                     BetterBlockPos mismatchPos = new BetterBlockPos(blockX, blockY, blockZ);
                     if (this.valid(current, desired, false) || this.isActiveAirScaffold(mismatchPos, desired)) {
                        this.observedCompleted.add(BetterBlockPos.longHash(blockX, blockY, blockZ));
                     } else {
                        this.observedCompleted.remove(BetterBlockPos.longHash(blockX, blockY, blockZ));
                        if (!(current.getBlock() instanceof AirBlock) || this.hasQuickPlaceableCandidate(desired)) {
                           this.incorrectPositions.add(mismatchPos);
                           if (this.incorrectPositions.size() > maxActionable) {
                              return;
                           }
                        } else if (missingFallback.size() < 64) {
                           missingFallback.add(mismatchPos);
                        }
                     }
                  } else if (!this.observedCompleted.contains(BetterBlockPos.longHash(blockX, blockY, blockZ))) {
                     this.incorrectPositions.add(new BetterBlockPos(blockX, blockY, blockZ));
                     if (this.incorrectPositions.size() > maxActionable) {
                        return;
                     }
                  }
               }
            }
         }
      }
      if (this.incorrectPositions.isEmpty() && !missingFallback.isEmpty()) {
         int limit = Math.min(64, missingFallback.size());
         for (int i = 0; i < limit; i++) {
            this.incorrectPositions.add(missingFallback.get(i));
         }
      }
   }

   private Goal assemble(BuilderProcess.BuilderCalculationContext bcc, List<BlockState> approxPlaceable) {
      return this.assemble(bcc, approxPlaceable, false);
   }

   private void collectAssembleCandidates(
           BuilderProcess.BuilderCalculationContext bcc,
           List<BlockState> approxPlaceable,
           List<BetterBlockPos> placeable,
           List<BetterBlockPos> breakable,
           List<BetterBlockPos> sourceLiquids,
           List<BetterBlockPos> flowingLiquids,
           Map<BlockState, Integer> missing) {
      placeable.clear();
      breakable.clear();
      sourceLiquids.clear();
      flowingLiquids.clear();
      missing.clear();
      this.incorrectPositions.forEach(pos -> {
         if (this.failedPlacementUntilTick.containsKey(BetterBlockPos.longHash(pos.x, pos.y, pos.z))) {
            return;
         }
         BlockState state = bcc.bsi.get0(pos);
         if (state.getBlock() instanceof AirBlock) {
            BlockState desired = bcc.getSchematic(pos.x, pos.y, pos.z, state);
            if (desired != null && approxPlaceable.stream().anyMatch(placeableState -> this.valid(placeableState, desired, true))) {
               placeable.add(pos);
            } else {
               missing.put(desired, 1 + missing.getOrDefault(desired, 0));
            }
         } else if (state.getBlock() instanceof LiquidBlock) {
            if (!MovementHelper.possiblyFlowing(state)) {
               sourceLiquids.add(pos);
            } else {
               flowingLiquids.add(pos);
            }
         } else {
            BlockState desired = bcc.getSchematic(pos.x, pos.y, pos.z, state);
            if (desired != null && this.isUnstrippedMatchForDesired(state, desired) && this.hasAxeInInventory()) {
               placeable.add(pos);
            } else {
               breakable.add(pos);
            }
         }
      });
   }

   private Goal assemble(BuilderProcess.BuilderCalculationContext bcc, List<BlockState> approxPlaceable, boolean logMissing) {
      this.lastAssembleMissingOnly = false;
      this.lastMissingMaterials.clear();
      List<BetterBlockPos> placeable = new ArrayList<>();
      List<BetterBlockPos> breakable = new ArrayList<>();
      List<BetterBlockPos> sourceLiquids = new ArrayList<>();
      List<BetterBlockPos> flowingLiquids = new ArrayList<>();
      Map<BlockState, Integer> missing = new HashMap<>();
      this.collectAssembleCandidates(bcc, approxPlaceable, placeable, breakable, sourceLiquids, flowingLiquids, missing);
      if (placeable.isEmpty() && breakable.isEmpty() && sourceLiquids.isEmpty()
              && !this.failedPlacementUntilTick.isEmpty()) {
         this.failedPlacementUntilTick.clear();
         this.collectAssembleCandidates(bcc, approxPlaceable, placeable, breakable, sourceLiquids, flowingLiquids, missing);
      }
      if (placeable.isEmpty() && breakable.isEmpty() && sourceLiquids.isEmpty()
              && logMissing && this.baritone.settings().distanceTrim.get()) {
         this.fullRecalc(bcc);
         this.collectAssembleCandidates(bcc, approxPlaceable, placeable, breakable, sourceLiquids, flowingLiquids, missing);
      }
      List<Goal> toBreak = new ArrayList<>();
      if ((this.ctx.world().getGameTime() & 31L) == 0L) {
         PlayerEngine.LOGGER.debug("[builder] assemble placeable={} breakable={} missing={} incorrect={} layer={} buildInLayers={}",
                 placeable.size(), breakable.size(), missing.size(),
                 this.incorrectPositions == null ? -1 : this.incorrectPositions.size(),
                 this.layer, this.baritone.settings().buildInLayers.get());
      }
      BetterBlockPos feet = this.ctx.feetPos();
      breakable.sort(java.util.Comparator
              .comparingInt((BetterBlockPos p) -> p.y)
              .thenComparingDouble(p -> p.distSqr(feet))
              .thenComparingInt(p -> p.x)
              .thenComparingInt(p -> p.z));
      for (int i = 0; i < breakable.size() && toBreak.size() < 24; i++) {
         Goal g = this.breakGoal(breakable.get(i), bcc);
         if (g != null) {
            toBreak.add(g);
         }
      }
      HashSet<BetterBlockPos> placeableSet = new HashSet<>(placeable);
      // Place structural blocks first in each Y layer, then attached/decorative blocks (same layer or floating).
      placeable.sort(java.util.Comparator
              .comparingInt((BetterBlockPos p) -> p.y)
              .thenComparingInt(p -> isAttachedOrFragile(bcc.getSchematic(p.x, p.y, p.z, bcc.bsi.get0(p))) ? 1 : 0)
              .thenComparingDouble(p -> p.distSqr(feet))
              .thenComparingInt(p -> p.x)
              .thenComparingInt(p -> p.z));
      List<Goal> toPlace = new ArrayList<>();
      List<Goal> ceilingPlace = new ArrayList<>();
      for (BetterBlockPos pos : placeable) {
         if (!placeableSet.contains(pos.down()) && !placeableSet.contains(pos.down(2))) {
            Goal goal = this.placementGoal(pos, bcc);
            if (goal instanceof BuilderProcess.GoalBelow) {
               if (ceilingPlace.size() < 24) ceilingPlace.add(goal);
            } else {
               toPlace.add(goal);
               if (toPlace.size() >= 24) break;
            }
         }
      }
      // Finish the top-layer perimeter from outside before going inside for the
      // ceiling: mixing both stand sets makes the body walk in and out forever.
      if (toPlace.isEmpty()) toPlace.addAll(ceilingPlace);
      sourceLiquids.forEach(pos -> toPlace.add(new GoalBlock(pos.up())));
      if (!toPlace.isEmpty()) {
         return new BuilderProcess.JankyGoalComposite(new GoalComposite(toPlace.toArray(new Goal[0])), new GoalComposite(toBreak.toArray(new Goal[0])));
      } else if (toBreak.isEmpty()) {
         if (placeable.isEmpty() && breakable.isEmpty() && sourceLiquids.isEmpty() && !missing.isEmpty()) {
            this.lastAssembleMissingOnly = true;
            for (Map.Entry<BlockState, Integer> e : missing.entrySet()) {
               if (e.getKey() == null) continue;
               var item = e.getKey().getBlock().asItem();
               if (item == Items.AIR) continue;
               String id = BuiltInRegistries.ITEM.getKey(item).toString();
               this.lastMissingMaterials.merge(id, Math.max(1, e.getValue()), Integer::sum);
            }
         }
         if (logMissing && !missing.isEmpty()) {
            this.logDirect("Missing materials for at least:");
            this.logDirect(missing.entrySet().stream().map(e -> String.format("%sx %s", e.getValue(), e.getKey())).collect(Collectors.joining("\n")));
         }

         if (logMissing && !flowingLiquids.isEmpty()) {
            this.logDirect("Unreplaceable liquids at at least:");
            this.logDirect(flowingLiquids.stream().map(p -> String.format("%s %s %s", p.x, p.y, p.z)).collect(Collectors.joining("\n")));
         }

         return null;
      } else {
         return new GoalComposite(toBreak.toArray(new Goal[0]));
      }
   }

   private Goal placementGoal(BlockPos pos, BuilderProcess.BuilderCalculationContext bcc) {
      if (!(this.ctx.world().getBlockState(pos).getBlock() instanceof AirBlock)) {
         return new GoalGetToBlock(pos);
      }
      boolean allowSameLevel = !(this.ctx.world().getBlockState(pos.above()).getBlock() instanceof AirBlock);
      if (!allowSameLevel && this.interiorCeiling(pos, bcc)
              && !this.stalledStandUntilTick.containsKey(this.ctx.feetPos())) {
         return new BuilderProcess.GoalBelow(pos, 4, this.stalledStandUntilTick);
      }
      java.util.Set<BetterBlockPos> placeStands = bcc != null
              ? computeUnoccludedPlaceStands(pos, bcc.bsi, this.stalledStandUntilTick)
              : null;
      return new BuilderProcess.GoalReachPlace(pos, this.stalledStandUntilTick,
              (placeStands != null && !placeStands.isEmpty()) ? placeStands : null);
   }

   private static boolean isAttachedOrFragile(BlockState state) {
      if (state == null || state.isAir()) {
         return false;
      }
      Block block = state.getBlock();
      return block instanceof WallSignBlock
              || block instanceof SignBlock
              || block instanceof WallHangingSignBlock
              || block instanceof CeilingHangingSignBlock
              || block instanceof FaceAttachedHorizontalDirectionalBlock
              || block instanceof WallTorchBlock
              || block instanceof TorchBlock
              || block instanceof RedstoneWallTorchBlock
              || block instanceof LanternBlock
              || block instanceof WallBannerBlock
              || block instanceof BannerBlock
              || block instanceof LadderBlock
              || block instanceof TripWireHookBlock
              || block instanceof BushBlock
              || block instanceof CarpetBlock
              || block instanceof BasePressurePlateBlock
              || block instanceof DoorBlock
              || block instanceof TrapDoorBlock;
   }

   private boolean interior(BlockPos pos) {
      if (this.origin == null || this.schematic == null) return false;
      int rx = pos.getX() - this.origin.getX();
      int rz = pos.getZ() - this.origin.getZ();
      return rx > 0 && rx < this.schematic.widthX() - 1
              && rz > 0 && rz < this.schematic.lengthZ() - 1;
   }

   /** Strictly interior overhead ceiling cell with walkable headroom underneath. */
   private boolean interiorCeiling(BlockPos pos, BuilderProcess.BuilderCalculationContext bcc) {
      if (this.origin == null || this.schematic == null) return false;
      int relY = pos.getY() - this.origin.getY();
      if (relY < 2 || relY != this.schematic.heightY() - 1 || !this.interior(pos)) {
         return false;
      }
      if (bcc == null) return true;
      return !bcc.bsi.get0(pos.below()).blocksMotion()
              && !bcc.bsi.get0(pos.below(2)).blocksMotion();
   }

   private String summarizeNoGoalPause(BuilderProcess.BuilderCalculationContext bcc) {
      if (this.incorrectPositions == null || this.incorrectPositions.isEmpty()) return "empty";
      StringBuilder sb = new StringBuilder();
      sb.append("hasAxe=").append(this.hasAxeInInventory()).append(" samples=[");
      int shown = 0;
      for (BetterBlockPos p : this.incorrectPositions) {
         if (shown >= 3) break;
         BlockState curr = bcc.bsi.get0(p);
         BlockState want = bcc.getSchematic(p.x, p.y, p.z, curr);
         if (shown > 0) sb.append(", ");
         sb.append(p.x).append(",").append(p.y).append(",").append(p.z)
                 .append(":curr=").append(BuiltInRegistries.BLOCK.getKey(curr.getBlock()).getPath())
                 .append("->want=").append(want == null ? "null"
                         : BuiltInRegistries.BLOCK.getKey(want.getBlock()).getPath());
         shown++;
      }
      sb.append("]");
      return sb.toString();
   }

   public static java.util.Set<BetterBlockPos> computeUnoccludedBreakStands(
           BlockPos pos, BlockStateInterface bsi, Map<BetterBlockPos, Long> stalledStands) {
      return computeUnoccludedStands(pos, bsi, stalledStands, true);
   }

   public static java.util.Set<BetterBlockPos> computeUnoccludedPlaceStands(
           BlockPos pos, BlockStateInterface bsi, Map<BetterBlockPos, Long> stalledStands) {
      return computeUnoccludedStands(pos, bsi, stalledStands, false);
   }

   private static java.util.Set<BetterBlockPos> computeUnoccludedStands(
           BlockPos pos, BlockStateInterface bsi, Map<BetterBlockPos, Long> stalledStands, boolean breakMode) {
      java.util.Set<BetterBlockPos> stands = new HashSet<>();
      if (pos == null || bsi == null) {
         return stands;
      }
      for (int dy = -5; dy <= 2; dy++) {
         for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
               if (dx == 0 && dz == 0 && (dy == -1 || dy == 0 || (breakMode && dy == 1))) {
                  continue;
               }
               int horizSq = dx * dx + dz * dz;
               if (horizSq > 9) {
                  continue;
               }
               BetterBlockPos stand = new BetterBlockPos(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
               if (stalledStands != null && stalledStands.containsKey(stand)) {
                  continue;
               }
               if (bsi.get0(stand).blocksMotion() || bsi.get0(stand.above()).blocksMotion()) {
                  continue;
               }
               boolean clear = breakMode
                       ? hasUnobstructedBreakSightline(stand, pos, bsi)
                       : hasUnobstructedPlaceSightline(stand, pos, bsi);
               if (clear) {
                  stands.add(stand);
               }
            }
         }
      }
      return stands;
   }

   private Goal breakGoal(BlockPos pos, BuilderProcess.BuilderCalculationContext bcc) {
      java.util.Set<BetterBlockPos> validStands = bcc != null
              ? computeUnoccludedBreakStands(pos, bcc.bsi, this.stalledStandUntilTick)
              : null;
      if (validStands != null && validStands.isEmpty()) {
         return null;
      }
      BuilderProcess.GoalBreak breakPrimary = new BuilderProcess.GoalBreak(
              pos, validStands, this.stalledStandUntilTick);
      return (Goal)(this.baritone.settings().goalBreakFromAbove.get()
            && bcc.bsi.get0(pos.above()).getBlock() instanceof AirBlock
            && bcc.bsi.get0(pos.above(2)).getBlock() instanceof AirBlock
         ? new BuilderProcess.JankyGoalComposite(breakPrimary, new GoalGetToBlock(pos.above()) {
            @Override
            public boolean isInGoal(int x, int y, int z) {
               if (BuilderProcess.this.stalledStandUntilTick.containsKey(new BetterBlockPos(x, y, z))) {
                  return false;
               }
               return y > this.y || x == this.x && y == this.y && z == this.z ? false : super.isInGoal(x, y, z);
            }
         })
         : breakPrimary);
   }

   @Override
   public void onLostControl() {
      this.name = null;
      this.schematic = null;
      this.realSchematic = null;
      this.authoritativeSchematic = null;
      this.layer = this.baritone.settings().startAtLayer.get();
      this.numRepeats = 0;
      this.paused = false;
      this.observedCompleted = null;
      this.resetTrackingState();
   }

   private void resetTrackingState() {
      this.incorrectPositions = null;
      this.stalledStandUntilTick.clear();
      this.failedPlacementUntilTick.clear();
      this.lastProgressFeetPos = null;
      this.idleScanTicks = 0;
      this.workAnchorFeetPos = null;
      this.noWorkTicks = 0;
      this.lastPauseDetail = "";
      this.unreachableTargetPos = null;
      this.pausedForMissingMaterials = false;
      this.lastAssembleMissingOnly = false;
      this.lastMissingMaterials.clear();
      this.directFocusTarget = null;
      this.directFocusAttempts = 0;
   }

   private void noteWorkProgress() {
      this.idleScanTicks = 0;
      this.noWorkTicks = 0;
      this.workAnchorFeetPos = this.ctx.feetPos();
      this.directFocusTarget = null;
      this.directFocusAttempts = 0;
      this.unreachableTargetPos = null;
      this.pausedForMissingMaterials = false;
   }

   private boolean isPositionActionable(BetterBlockPos p, BuilderProcess.BuilderCalculationContext bcc) {
      if (p == null) return false;
      BlockState curr = bcc != null ? bcc.bsi.get0(p) : this.ctx.world().getBlockState(p);
      if (!(curr.getBlock() instanceof AirBlock)) {
         return true;
      }
      BlockState desired = bcc != null ? bcc.getSchematic(p.x, p.y, p.z, curr) : null;
      return desired != null && this.hasQuickPlaceableCandidate(desired);
   }

   private BetterBlockPos selectNearestIncorrect(BuilderProcess.BuilderCalculationContext bcc, BetterBlockPos feet) {
      if (this.incorrectPositions == null || this.incorrectPositions.isEmpty()) {
         return null;
      }
      BetterBlockPos bestActionable = null;
      double bestActionableDist = Double.MAX_VALUE;
      BetterBlockPos bestAny = null;
      double bestAnyDist = Double.MAX_VALUE;
      for (BetterBlockPos p : this.incorrectPositions) {
         if (this.failedPlacementUntilTick.containsKey(BetterBlockPos.longHash(p.x, p.y, p.z))) {
            continue;
         }
         double d = feet != null ? p.distSqr(feet) : 0.0;
         BlockState curr = bcc != null ? bcc.bsi.get0(p) : this.ctx.world().getBlockState(p);
         BlockState desired = bcc != null ? bcc.getSchematic(p.x, p.y, p.z, curr) : null;
         boolean actionable = !(curr.getBlock() instanceof AirBlock)
                 || (desired != null && this.hasQuickPlaceableCandidate(desired));
         if (actionable && (bestActionable == null || p.y < bestActionable.y
                 || (p.y == bestActionable.y && d < bestActionableDist))) {
            bestActionable = p;
            bestActionableDist = d;
         }
         if (bestAny == null || p.y < bestAny.y || (p.y == bestAny.y && d < bestAnyDist)) {
            bestAny = p;
            bestAnyDist = d;
         }
      }
      if (bestActionable != null) {
         return bestActionable;
      }
      if (bestAny != null) {
         return bestAny;
      }
      for (BetterBlockPos p : this.incorrectPositions) {
         double d = feet != null ? p.distSqr(feet) : 0.0;
         if (bestAny == null || d < bestAnyDist) {
            bestAny = p;
            bestAnyDist = d;
         }
      }
      return bestAny;
   }

   private Goal goalForSingleTarget(BetterBlockPos target, BuilderProcess.BuilderCalculationContext bcc) {
      BlockState curr = bcc.bsi.get0(target);
      if (!(curr.getBlock() instanceof AirBlock) && curr.getBlock() != Blocks.WATER && curr.getBlock() != Blocks.LAVA) {
         return this.breakGoal(target, bcc);
      }
      return this.placementGoal(target, bcc);
   }

   private PathingCommand pauseForMissingMaterials(BuilderProcess.BuilderCalculationContext bcc) {
      this.unreachableTargetPos = null;
      this.pausedForMissingMaterials = true;
      String summary = this.summarizeNoGoalPause(bcc);
      this.lastPauseDetail = "missing_materials=" + this.lastMissingMaterials + " " + summary;
      PlayerEngine.LOGGER.warn("[builder] pausing: missing materials (incorrect={}, layer={}, detail={})",
              this.incorrectPositions == null ? -1 : this.incorrectPositions.size(), this.layer, this.lastPauseDetail);
      this.logDirect("Missing materials. Pausing. resume to resume, cancel to cancel");
      this.paused = true;
      this.lastTick = "pause_missing";
      return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
   }

   private PathingCommand pauseForUnreachable(BuilderProcess.BuilderCalculationContext bcc, BetterBlockPos target) {
      this.pausedForMissingMaterials = false;
      this.lastMissingMaterials.clear();
      this.unreachableTargetPos = target;
      String summary = this.summarizeNoGoalPause(bcc);
      this.lastPauseDetail = target != null
              ? "unreachable=(" + target.x + "," + target.y + "," + target.z + ") " + summary
              : summary;
      PlayerEngine.LOGGER.warn("[builder] pausing: no placeable or breakable goal (incorrect={}, layer={}, detail={})",
              this.incorrectPositions == null ? -1 : this.incorrectPositions.size(), this.layer, this.lastPauseDetail);
      this.logDirect("Unable to do it. Pausing. resume to resume, cancel to cancel");
      this.paused = true;
      this.lastTick = "pause";
      return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
   }

   private void deferClosestBlockedIncorrect(BetterBlockPos feet, long untilTick) {
      if (feet == null || this.incorrectPositions == null || this.incorrectPositions.size() <= 1) return;
      BetterBlockPos closest = null;
      double bestDist = Double.MAX_VALUE;
      for (BetterBlockPos p : this.incorrectPositions) {
         long key = BetterBlockPos.longHash(p.x, p.y, p.z);
         if (this.failedPlacementUntilTick.containsKey(key)) continue;
         double d = p.distSqr(feet);
         if (d < bestDist) {
            bestDist = d;
            closest = p;
         }
      }
      if (closest != null) {
         this.failedPlacementUntilTick.put(BetterBlockPos.longHash(closest.x, closest.y, closest.z), untilTick);
      }
   }

   /**
    * Precomputes passable front-cone stand tiles that also have an unobstructed eye-to-target
    * sightline in {@code bsi}, preventing {@link GoalPlaceFacing} from accepting stands on the
    * far side of an already-built wall.
    */
   public static java.util.Set<BetterBlockPos> computeUnoccludedFrontStands(
           BlockPos pos, Direction facing, boolean allowSameLevel,
           BlockStateInterface bsi, Map<BetterBlockPos, Long> stalledStands) {
      java.util.Set<BetterBlockPos> stands = new HashSet<>();
      if (pos == null || facing == null || !facing.getAxis().isHorizontal() || bsi == null) {
         return stands;
      }
      int minDy = allowSameLevel ? -1 : 0;
      for (int dist = 1; dist <= 3; dist++) {
         int maxLat = Math.min(2, dist);
         for (int lat = -maxLat; lat <= maxLat; lat++) {
            for (int dy = minDy; dy <= 1; dy++) {
               BlockPos stand = pos.relative(facing, dist)
                       .relative(facing.getClockWise(), lat)
                       .offset(0, dy, 0);
               int dx = stand.getX() - pos.getX();
               int dz = stand.getZ() - pos.getZ();
               if (dx * dx + dz * dz > 10) continue;
               BetterBlockPos bStand = new BetterBlockPos(stand);
               if (stalledStands != null && stalledStands.containsKey(bStand)) continue;
               if (bsi.get0(stand).blocksMotion() || bsi.get0(stand.above()).blocksMotion()) continue;
               if (hasUnobstructedPlaceSightline(stand, pos, bsi)) {
                  stands.add(bStand);
               }
            }
         }
      }
      return stands;
   }

   public static boolean hasUnobstructedBreakSightline(BlockPos stand, BlockPos target, BlockStateInterface bsi) {
      return hasUnobstructedBreakSightline(stand, target, bsi, 4.35);
   }

   public static boolean hasUnobstructedBreakSightline(BlockPos stand, BlockPos target, BlockStateInterface bsi, double maxReach) {
      if (stand == null || target == null || bsi == null) {
         return false;
      }
      double eyeY = stand.getY() + (MovementHelper.isBottomSlab(bsi.get0(stand.below())) ? 1.12 : 1.62);
      Vec3 eye = new Vec3(stand.getX() + 0.5, eyeY, stand.getZ() + 0.5);
      BlockState targetState = bsi.get0(target);
      VoxelShape shape = targetState.getShape(bsi.access, target);
      if (shape.isEmpty()) {
         shape = Shapes.block();
      }
      AABB bounds = shape.bounds();
      double cx = bounds.getCenter().x;
      double cy = bounds.getCenter().y;
      double cz = bounds.getCenter().z;
      double eps = 0.01;
      Vec3[] offsets = new Vec3[]{
         new Vec3(cx, cy, cz),
         new Vec3(cx, Math.min(bounds.minY + eps, cy), cz),
         new Vec3(cx, Math.max(bounds.maxY - eps, cy), cz),
         new Vec3(Math.min(bounds.minX + eps, cx), cy, cz),
         new Vec3(Math.max(bounds.maxX - eps, cx), cy, cz),
         new Vec3(cx, cy, Math.min(bounds.minZ + eps, cz)),
         new Vec3(cx, cy, Math.max(bounds.maxZ - eps, cz))
      };
      double maxReachSq = maxReach * maxReach;
      for (Vec3 off : offsets) {
         Vec3 aim = new Vec3(target.getX() + off.x, target.getY() + off.y, target.getZ() + off.z);
         if (eye.distanceToSqr(aim) > maxReachSq) {
            continue;
         }
         BlockHitResult hit = bsi.access.clip(new ClipContext(
                 eye, aim, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, CollisionContext.empty()));
         if (hit.getType() == Type.BLOCK && target.equals(hit.getBlockPos())) {
            return true;
         }
      }
      return false;
   }

   public static boolean hasUnobstructedPlaceSightline(BlockPos stand, BlockPos target, BlockStateInterface bsi) {
      if (stand == null || target == null || bsi == null) {
         return false;
      }
      double eyeY = stand.getY() + (MovementHelper.isBottomSlab(bsi.get0(stand.below())) ? 1.12 : 1.62);
      Vec3 eye = new Vec3(stand.getX() + 0.5, eyeY, stand.getZ() + 0.5);
      Vec3[] aims = new Vec3[]{
         new Vec3(target.getX() + 0.5, target.getY() + 0.5, target.getZ() + 0.5),
         new Vec3(target.getX() + 0.5, target.getY() + 0.05, target.getZ() + 0.5),
         new Vec3(target.getX() + 0.5, target.getY() + 0.95, target.getZ() + 0.5),
         new Vec3(target.getX() + 0.05, target.getY() + 0.5, target.getZ() + 0.5),
         new Vec3(target.getX() + 0.95, target.getY() + 0.5, target.getZ() + 0.5),
         new Vec3(target.getX() + 0.5, target.getY() + 0.5, target.getZ() + 0.05),
         new Vec3(target.getX() + 0.5, target.getY() + 0.5, target.getZ() + 0.95)
      };
      double maxReachSq = 4.35 * 4.35;
      for (Vec3 aim : aims) {
         if (eye.distanceToSqr(aim) > maxReachSq) {
            continue;
         }
         BlockHitResult hit = bsi.access.clip(new ClipContext(
                 eye, aim, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()));
         if (hit.getType() == Type.MISS || target.equals(hit.getBlockPos())) {
            return true;
         }
      }
      return false;
   }

   @Override
   public String displayName0() {
      return this.paused ? "Builder Paused" : "Building " + this.name;
   }

   private List<BlockState> approxPlaceable(int size) {
      List<BlockState> result = new ArrayList<>();

      for (int i = 0; i < size; i++) {
         ItemStack stack = (ItemStack)((IInventoryProvider)this.ctx.entity()).getLivingInventory().main.get(i);
         if (!stack.isEmpty() && stack.getItem() instanceof BlockItem blockItem) {
            BlockPlaceContext context = LivingEntityPlacementContext.createContext(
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
            );
            BlockState placementState = LivingEntityPlacementContext.safePlacementState(
               this.ctx.entity(), blockItem, context
            );

            if (placementState != null) {
               result.add(placementState);
            } else {
               result.add(blockItem.getBlock().defaultBlockState());
            }
         } else {
            result.add(Blocks.AIR.defaultBlockState());
         }
      }

      return result;
   }

   public static boolean isTransientOrNeighborProperty(Property<?> prop) {
      return prop == BlockStateProperties.WATERLOGGED
              || prop == BlockStateProperties.OPEN
              || prop == BlockStateProperties.POWERED
              || prop == BlockStateProperties.TRIGGERED
              || prop == BlockStateProperties.LIT
              || prop == BlockStateProperties.PERSISTENT
              || prop == BlockStateProperties.DISTANCE
              || prop == BlockStateProperties.SNOWY
              || prop == BlockStateProperties.OCCUPIED
              || prop == BlockStateProperties.IN_WALL
              || prop == BlockStateProperties.STAIRS_SHAPE
              || prop == BlockStateProperties.CHEST_TYPE
              || prop == BlockStateProperties.NORTH
              || prop == BlockStateProperties.EAST
              || prop == BlockStateProperties.SOUTH
              || prop == BlockStateProperties.WEST
              || prop == BlockStateProperties.UP
              || prop == BlockStateProperties.NORTH_WALL
              || prop == BlockStateProperties.EAST_WALL
              || prop == BlockStateProperties.SOUTH_WALL
              || prop == BlockStateProperties.WEST_WALL;
   }

   private static boolean orientationMatches(BlockState a, BlockState b) {
      if (a == null || b == null) {
         return false;
      }
      if (a.getBlock() != b.getBlock()) {
         return false;
      }
      for (Property<?> prop : b.getProperties()) {
         if (isTransientOrNeighborProperty(prop)) {
            continue;
         }
         if (a.hasProperty(prop) && !Objects.equals(a.getValue(prop), b.getValue(prop))) {
            return false;
         }
      }
      return true;
   }

   public static boolean requiresExactHorizontalFacing(BlockState state) {
      if (state == null || !state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
         return false;
      }
      Block block = state.getBlock();
      return block instanceof ChestBlock
              || block instanceof EnderChestBlock
              || block instanceof BarrelBlock
              || block instanceof AbstractFurnaceBlock
              || block instanceof StonecutterBlock
              || block instanceof LoomBlock
              || block instanceof LecternBlock
              || block instanceof WallSignBlock
              || block instanceof WallHangingSignBlock
              || block instanceof FaceAttachedHorizontalDirectionalBlock
              || block instanceof WallBannerBlock
              || block instanceof WallTorchBlock
              || block instanceof RedstoneWallTorchBlock
              || block instanceof LadderBlock
              || block instanceof TripWireHookBlock;
   }

   private static Direction[] candidateSupportDirections(BlockState desired) {
      if (desired != null && desired.hasProperty(BlockStateProperties.AXIS)) {
         Direction.Axis axis = desired.getValue(BlockStateProperties.AXIS);
         if (axis == Direction.Axis.X) {
            return new Direction[]{Direction.WEST, Direction.EAST, Direction.DOWN, Direction.NORTH, Direction.SOUTH};
         }
         if (axis == Direction.Axis.Z) {
            return new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.DOWN, Direction.WEST, Direction.EAST};
         }
      }
      return Movement.HORIZONTALS_BUT_ALSO_DOWN_____SO_EVERY_DIRECTION_EXCEPT_UP;
   }

   private boolean valid(BlockState current, BlockState desired, boolean itemVerify) {
      if (desired == null) {
         return true;
      } else if (current.getBlock() instanceof LiquidBlock && this.baritone.settings().okIfWater.get()) {
         return true;
      } else if (current.isAir() && desired.isAir()) {
         return true;
      } else if (current.isAir() && desired.is(this.baritone.settings().okIfAir.get())) {
         return true;
      } else if (desired.isAir() && current.is(this.baritone.settings().buildIgnoreBlocks.get())) {
         return true;
      } else if (!current.isAir() && this.baritone.settings().buildIgnoreExisting.get() && !itemVerify) {
         return true;
      } else {
         if (current.getBlock() == desired.getBlock() && (itemVerify || orientationMatches(current, desired))) {
            return true;
         }
         if (itemVerify
                 && current.getBlock() != Blocks.AIR
                 && desired.getBlock() != Blocks.AIR
                 && current.getBlock().asItem() != Items.AIR
                 && current.getBlock().asItem() == desired.getBlock().asItem()) {
            return true;
         }
         if (isDirtOrGrass(current) && isDirtOrGrass(desired)) {
            return true;
         }
         if (itemVerify && this.hasAxeInInventory()) {
            Block unstripped = unstrippedCounterpart(desired.getBlock());
            if (unstripped != null && current.getBlock() == unstripped) {
               return true;
            }
         }
         return false;
      }
   }

   private static boolean isDirtOrGrass(BlockState state) {
      return state != null && (state.is(Blocks.DIRT)
              || state.is(Blocks.GRASS_BLOCK)
              || state.is(Blocks.FARMLAND)
              || state.is(Blocks.DIRT_PATH));
   }

   private static Block unstrippedCounterpart(Block desiredBlock) {
      if (desiredBlock == null) {
         return null;
      }
      ResourceLocation key = BuiltInRegistries.BLOCK.getKey(desiredBlock);
      if (key != null && key.getPath().startsWith("stripped_")) {
         ResourceLocation unstrippedKey = ResourceLocation.fromNamespaceAndPath(
                 key.getNamespace(), key.getPath().substring("stripped_".length()));
         return BuiltInRegistries.BLOCK.getOptional(unstrippedKey)
                 .filter(b -> b != Blocks.AIR)
                 .orElse(null);
      }
      return null;
   }

   private boolean hasAxeInInventory() {
      if (!(this.ctx.entity() instanceof IInventoryProvider provider)) {
         return false;
      }
      var inv = provider.getLivingInventory();
      for (int i = 0; i < inv.main.size(); i++) {
         ItemStack stack = inv.main.get(i);
         if (!stack.isEmpty() && stack.getItem() instanceof AxeItem) {
            return true;
         }
      }
      return false;
   }

   private OptionalInt findAxeHotbarSlot() {
      if (!(this.ctx.entity() instanceof IInventoryProvider provider)) {
         return OptionalInt.empty();
      }
      var inv = provider.getLivingInventory();
      for (int i = 0; i < 9; i++) {
         ItemStack stack = inv.main.get(i);
         if (!stack.isEmpty() && stack.getItem() instanceof AxeItem) {
            return OptionalInt.of(i);
         }
      }
      if (this.baritone.settings().allowInventory.get()) {
         for (int i = 9; i < inv.main.size(); i++) {
            ItemStack stack = inv.main.get(i);
            if (!stack.isEmpty() && stack.getItem() instanceof AxeItem) {
               int hotbarTarget = MovementHelper.findHotbarSwapTarget(inv);
               ItemStack displaced = inv.getItem(hotbarTarget);
               inv.setItem(hotbarTarget, stack);
               inv.setItem(i, displaced);
               return OptionalInt.of(hotbarTarget);
            }
         }
      }
      return OptionalInt.empty();
   }

   private boolean isUnstrippedMatchForDesired(BlockState current, BlockState desired) {
      if (current == null || desired == null) {
         return false;
      }
      Block unstripped = unstrippedCounterpart(desired.getBlock());
      return unstripped != null && current.getBlock() == unstripped && orientationMatches(current, desired);
   }

   private Optional<BetterBlockPos> toStripNearPlayer(BuilderProcess.BuilderCalculationContext bcc) {
      if (!this.hasAxeInInventory() || this.origin == null || this.schematic == null) {
         return Optional.empty();
      }
      BetterBlockPos center = this.ctx.feetPos();
      int minX = Math.max(center.x - 4, this.origin.getX());
      int maxX = Math.min(center.x + 4, this.origin.getX() + this.schematic.widthX() - 1);
      int minY = Math.max(center.y - 2, this.origin.getY() + this.activeMinY());
      int maxY = Math.min(center.y + 4, this.origin.getY() + this.activeMaxY());
      int minZ = Math.max(center.z - 4, this.origin.getZ());
      int maxZ = Math.min(center.z + 4, this.origin.getZ() + this.schematic.lengthZ() - 1);
      for (int x = minX; x <= maxX; x++) {
         int dx = x - center.x;
         for (int y = minY; y <= maxY; y++) {
            int dy = y - center.y;
            for (int z = minZ; z <= maxZ; z++) {
               int dz = z - center.z;
               if (dx * dx + dy * dy + dz * dz > 25) continue;
               BlockState curr = bcc.bsi.get0(x, y, z);
               BlockState desired = bcc.getSchematic(x, y, z, curr);
               if (desired != null && this.isUnstrippedMatchForDesired(curr, desired)) {
                  BetterBlockPos pos = new BetterBlockPos(x, y, z);
                  if (RotationUtils.reachable(this.ctx.entity(), pos, this.ctx.playerController().getBlockReachDistance()).isPresent()) {
                     return Optional.of(pos);
                  }
               }
            }
         }
      }
      return Optional.empty();
   }

   private boolean tryStripBlock(BlockPos pos) {
      if (!(this.ctx.entity() instanceof IInventoryProvider provider)) {
         return false;
      }
      OptionalInt axeSlot = this.findAxeHotbarSlot();
      if (axeSlot.isEmpty()) {
         return false;
      }
      var inv = provider.getLivingInventory();
      inv.selectedSlot = axeSlot.getAsInt();
      Vec3 eye = RayTraceUtils.inferSneakingEyePosition(this.ctx.entity());
      Vec3 center = Vec3.atCenterOf(pos);
      Direction face = Direction.getNearest(eye.x - center.x, eye.y - center.y, eye.z - center.z);
      Vec3 hitVec = center.add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
      Rotation stripRot = RotationUtils.calcRotationFromVec3d(eye, hitVec, this.ctx.entityRotations());
      this.baritone.getLookBehavior().updateTarget(stripRot, true);
      LookBehavior.applyEntityRotation(this.ctx.entity(), stripRot.getYaw(), stripRot.getPitch(), 0.0F, 0.0F);
      BlockHitResult stripHit = new BlockHitResult(hitVec, face, pos, false);
      var stripRes = this.ctx.playerController().processRightClickBlock(
              this.ctx.entity(), this.ctx.world(), InteractionHand.MAIN_HAND, stripHit);
      if (stripRes.consumesAction()) {
         return true;
      }
      if (this.origin != null && this.schematic != null) {
         BlockState curr = this.ctx.world().getBlockState(pos);
         BlockState desired = this.schematic.desiredState(
                 pos.getX() - this.origin.getX(),
                 pos.getY() - this.origin.getY(),
                 pos.getZ() - this.origin.getZ(),
                 curr,
                 this.approxPlaceable);
         if (desired != null && this.isUnstrippedMatchForDesired(curr, desired)) {
            BlockState sanitized = LivingEntityPlacementContext.sanitizeSchematicState(
                    this.ctx.world(), pos, desired);
            if (this.ctx.world().setBlock(pos, sanitized, LivingEntityPlacementContext.SCHEMATIC_PLACE_FLAGS)) {
               inv.getItem(axeSlot.getAsInt()).hurtAndBreak(1, this.ctx.entity(), EquipmentSlot.MAINHAND);
               this.ctx.entity().swing(InteractionHand.MAIN_HAND, true);
               return true;
            }
         }
      }
      return false;
   }

   public class BuilderCalculationContext extends CalculationContext {
      private final List<BlockState> placeable = BuilderProcess.this.approxPlaceable(9);
      private final ISchematic schematic;
      private final int originX;
      private final int originY;
      private final int originZ;

      public BuilderCalculationContext() {
         super(BuilderProcess.this.baritone, true);
         this.schematic = BuilderProcess.this.schematic;
         this.originX = BuilderProcess.this.origin.getX();
         this.originY = BuilderProcess.this.origin.getY();
         this.originZ = BuilderProcess.this.origin.getZ();
         this.jumpPenalty += 10.0;
         this.backtrackCostFavoringCoefficient = 1.0;
      }

      private BlockState getSchematic(int x, int y, int z, BlockState current) {
         return this.schematic.inSchematic(x - this.originX, y - this.originY, z - this.originZ, current)
            ? this.schematic.desiredState(x - this.originX, y - this.originY, z - this.originZ, current, BuilderProcess.this.approxPlaceable)
            : null;
      }

      private BlockState getFullSchematic(int x, int y, int z, BlockState current) {
         BlockState sch = this.getSchematic(x, y, z, current);
         if (sch != null) return sch;
         ISchematic full = BuilderProcess.this.realSchematic;
         if (full != null) {
            int rx = x - this.originX;
            int ry = y - this.originY;
            int rz = z - this.originZ;
            if (rx >= 0 && rx < full.widthX() && ry >= 0 && ry < full.heightY() && rz >= 0 && rz < full.lengthZ()
                    && full.inSchematic(rx, ry, rz, current)) {
               return full.desiredState(rx, ry, rz, current, BuilderProcess.this.approxPlaceable);
            }
         }
         ISchematic auth = BuilderProcess.this.authoritativeSchematic;
         if (auth != null) {
            int rx = x - this.originX;
            int ry = y - this.originY;
            int rz = z - this.originZ;
            if (rx >= 0 && rx < auth.widthX() && ry >= 0 && ry < auth.heightY() && rz >= 0 && rz < auth.lengthZ()
                    && auth.inSchematic(rx, ry, rz, current)) {
               return auth.desiredState(rx, ry, rz, current, BuilderProcess.this.approxPlaceable);
            }
         }
         return null;
      }

      private BlockState getAuthoritativeSchematic(int x, int y, int z, BlockState current) {
         ISchematic auth = BuilderProcess.this.authoritativeSchematic;
         if (auth != null) {
            int rx = x - this.originX;
            int ry = y - this.originY;
            int rz = z - this.originZ;
            if (rx >= 0 && rx < auth.widthX() && ry >= 0 && ry < auth.heightY() && rz >= 0 && rz < auth.lengthZ()
                    && auth.inSchematic(rx, ry, rz, current)) {
               return auth.desiredState(rx, ry, rz, current, BuilderProcess.this.approxPlaceable);
            }
            return null;
         }
         return this.getFullSchematic(x, y, z, current);
      }

      private boolean isInSchematicBounds(int x, int y, int z) {
         ISchematic auth = BuilderProcess.this.authoritativeSchematic;
         ISchematic full = auth != null ? auth : (BuilderProcess.this.realSchematic != null ? BuilderProcess.this.realSchematic : this.schematic);
         if (full == null) {
            return false;
         }
         int rx = x - this.originX;
         int ry = y - this.originY;
         int rz = z - this.originZ;
         return rx >= 0 && rx < full.widthX() && ry >= 0 && ry < full.heightY() && rz >= 0 && rz < full.lengthZ();
      }

      @Override
      public boolean isProtected(int x, int y, int z) {
         BlockState current = this.bsi.get0(x, y, z);
         if (this.isInSchematicBounds(x, y, z)) {
            BlockState sch = this.getAuthoritativeSchematic(x, y, z, current);
            return !(current.getBlock() instanceof AirBlock)
                    && sch != null
                    && !(sch.getBlock() instanceof AirBlock)
                    && BuilderProcess.this.valid(current, sch, false);
         }
         return super.isProtected(x, y, z);
      }

      @Override
      public double costOfPlacingAt(int x, int y, int z, BlockState current) {
         if (this.isProtected(x, y, z)) {
            return this.protectedPlaceCost();
         }
         BlockState sch = this.getSchematic(x, y, z, current);
         if (sch != null && !(sch.getBlock() instanceof AirBlock)) {
            if (this.placeable.contains(sch)) {
               return 0.0;
            }
            return !this.hasThrowaway ? 1000000.0 : this.placeBlockCost * 2.5;
         }
         if (!this.hasThrowaway) {
            return 1000000.0;
         }
         BlockState fullSch = this.getFullSchematic(x, y, z, current);
         if (fullSch != null && !(fullSch.getBlock() instanceof AirBlock)
                 && !BuilderProcess.this.valid(current, fullSch, false)) {
            return this.placeBlockCost * 2.0;
         }
         return this.placeBlockCost;
      }

      @Override
      public double breakCostMultiplierAt(int x, int y, int z, BlockState current) {
         if (!this.allowBreak) {
            return 1000000.0;
         }
         if (this.isProtected(x, y, z)) {
            return 1000000.0;
         }
         if (this.isInSchematicBounds(x, y, z)) {
            BlockState sch = this.getAuthoritativeSchematic(x, y, z, current);
            if (sch != null && !(sch.getBlock() instanceof AirBlock)) {
               return BuilderProcess.this.valid(current, sch, false) ? 1000000.0 : 1.0;
            }
            if (BuilderProcess.this.isPrepareClear()) {
               return 1.0;
            }
            if (BuilderProcess.this.baritone.settings().isPlacedThrowaway(new BlockPos(x, y, z))) {
               return 1.0;
            }
            return 20.0;
         }
         // Priority 3: breaking surrounding environment blocks (excluding already-built schematic blocks)
         // is strictly more expensive than walking directly (Priority 1) or throwaway scaffolding (Priority 2).
         return 20.0;
      }
   }

   public static class GoalAdjacent extends GoalGetToBlock {
      private boolean allowSameLevel;
      private BlockPos no;
      private final Map<BetterBlockPos, Long> stalledStands;

      public GoalAdjacent(BlockPos pos, BlockPos no, boolean allowSameLevel) {
         this(pos, no, allowSameLevel, Map.of());
      }

      public GoalAdjacent(BlockPos pos, BlockPos no, boolean allowSameLevel, Map<BetterBlockPos, Long> stalledStands) {
         super(pos);
         this.no = no;
         this.allowSameLevel = allowSameLevel;
         this.stalledStands = stalledStands != null ? stalledStands : Map.of();
      }

      @Override
      public boolean isInGoal(int x, int y, int z) {
         if (x == this.x && y == this.y && z == this.z) {
            return false;
         } else if (x == this.x && y == this.y + 1 && z == this.z) {
            return false;
         } else if (x == this.no.getX() && y == this.no.getY() && z == this.no.getZ()) {
            return false;
         } else if (this.stalledStands.containsKey(new BetterBlockPos(x, y, z))) {
            return false;
         } else if (!this.allowSameLevel && y == this.y - 1) {
            return false;
         } else {
            return y < this.y - 1 ? false : super.isInGoal(x, y, z);
         }
      }

      @Override
      public double heuristic(int x, int y, int z) {
         return (double)(this.y * 100) + super.heuristic(x, y, z);
      }
   }

   /**
    * Stand goal for directional blocks (chests, furnaces, barrels) whose placement
    * facing equals the opposite of the player's horizontal look direction: standing
    * in front of {@code desiredFacing} guarantees the block faces {@code desiredFacing}.
    */
   public static class GoalPlaceFacing extends GoalGetToBlock {
      private final Direction desiredFacing;
      private final boolean allowSameLevel;
      private final Map<BetterBlockPos, Long> stalledStands;
      private final java.util.Set<BetterBlockPos> validStands;

      public GoalPlaceFacing(BlockPos pos, Direction desiredFacing, boolean allowSameLevel,
                             Map<BetterBlockPos, Long> stalledStands) {
         this(pos, desiredFacing, allowSameLevel, stalledStands, null);
      }

      public GoalPlaceFacing(BlockPos pos, Direction desiredFacing, boolean allowSameLevel,
                             Map<BetterBlockPos, Long> stalledStands,
                             java.util.Set<BetterBlockPos> validStands) {
         super(pos);
         this.desiredFacing = desiredFacing != null && desiredFacing.getAxis().isHorizontal()
                 ? desiredFacing : Direction.NORTH;
         this.allowSameLevel = allowSameLevel;
         this.stalledStands = stalledStands != null ? stalledStands : Map.of();
         this.validStands = validStands;
      }

      @Override
      public boolean isInGoal(int x, int y, int z) {
         if (x == this.x && z == this.z) {
            return false;
         }
         BetterBlockPos stand = new BetterBlockPos(x, y, z);
         if (this.stalledStands.containsKey(stand)) {
            return false;
         }
         if (this.validStands != null) {
            return this.validStands.contains(stand);
         }
         int minY = this.allowSameLevel ? this.y - 1 : this.y;
         if (y < minY || y > this.y + 1) {
            return false;
         }
         int dx = x - this.x;
         int dz = z - this.z;
         int forward = dx * this.desiredFacing.getStepX() + dz * this.desiredFacing.getStepZ();
         int lateral = Math.abs(dx * this.desiredFacing.getStepZ()) + Math.abs(dz * this.desiredFacing.getStepX());
         return forward >= 1 && forward <= 4 && lateral <= forward;
      }

      @Override
      public double heuristic(int x, int y, int z) {
         return (double)(this.y * 100) + this.localSearchEstimate(x, y, z);
      }

      @Override
      public boolean prefersCompletePathWithinLocalRange() {
         return this.validStands != null && !this.validStands.isEmpty();
      }

      @Override
      public double localSearchEstimate(int x, int y, int z) {
         int idealX = this.x + this.desiredFacing.getStepX() * 2;
         int idealZ = this.z + this.desiredFacing.getStepZ() * 2;
         return GoalXZ.calculate(x - idealX, z - idealZ) + Math.abs(y - this.y) * 10.0;
      }

      @Override
      public boolean equals(Object o) {
         if (this == o) return true;
         if (!(o instanceof GoalPlaceFacing other)) return false;
         return this.x == other.x && this.y == other.y && this.z == other.z
                 && this.desiredFacing == other.desiredFacing
                 && this.allowSameLevel == other.allowSameLevel
                 && this.stalledStands.size() == other.stalledStands.size()
                 && Objects.equals(this.validStands, other.validStands);
      }

      @Override
      public int hashCode() {
         return Objects.hash(this.x, this.y, this.z, this.desiredFacing, this.allowSameLevel,
                 this.stalledStands.size(), this.validStands);
      }

      @Override
      public String toString() {
         return "GoalPlaceFacing{x=" + this.x + ",y=" + this.y + ",z=" + this.z
                 + ",facing=" + this.desiredFacing + "}";
      }
   }

   /** Computes box-clamped pathing heuristic toward precomputed stand bounds. */
   public static double boxHeuristic(int x, int y, int z,
                                     int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
      int xDiff = x < minX ? x - minX : (x > maxX ? x - maxX : 0);
      int yDiff = y < minY ? y - minY : (y > maxY ? y - maxY : 0);
      int zDiff = z < minZ ? z - minZ : (z > maxZ ? z - maxZ : 0);
      return GoalBlock.calculate((double)xDiff, yDiff, (double)zDiff);
   }

   /**
    * A ceiling cell cannot be placed from a stand above or beside it: the far
    * face is occluded by the neighbour's top. It is placed from below, so the
    * engine must path under the target instead of onto the finished surface.
    */
   public static class GoalBelow extends GoalGetToBlock {
      private final int maxDrop;
      private final Map<BetterBlockPos, Long> stalledStands;

      public GoalBelow(BlockPos pos, int maxDrop) {
         this(pos, maxDrop, Map.of());
      }

      public GoalBelow(BlockPos pos, int maxDrop, Map<BetterBlockPos, Long> stalledStands) {
         super(pos);
         this.maxDrop = maxDrop;
         this.stalledStands = stalledStands != null ? stalledStands : Map.of();
      }

      @Override
      public boolean isInGoal(int x, int y, int z) {
         if (this.stalledStands.containsKey(new BetterBlockPos(x, y, z))) {
            return false;
         }
         int dx = x - this.x;
         int dz = z - this.z;
         double eyeDx = (x + 0.5) - (this.x + 0.5);
         double eyeDy = (y + 1.54) - (this.y + 0.5);
         double eyeDz = (z + 0.5) - (this.z + 0.5);
         return dx * dx + dz * dz <= 4
                 && y < this.y
                 && y >= this.y - this.maxDrop
                 && eyeDx * eyeDx + eyeDy * eyeDy + eyeDz * eyeDz <= 4.2 * 4.2;
      }

      @Override
      public double heuristic(int x, int y, int z) {
         double horizontal = GoalXZ.calculate(x - this.x, z - this.z);
         double below = y >= this.y ? (y - this.y) * 20.0 : 0.0;
         double tooLow = y < this.y - this.maxDrop ? (this.y - this.maxDrop - y) * 20.0 : 0.0;
         return horizontal + below + tooLow;
      }

      @Override
      public String toString() {
         return "GoalBelow{x=" + this.x + ",y=" + this.y + ",z=" + this.z + "}";
      }
   }

   public static class GoalBreak extends GoalGetToBlock {
      private final java.util.Set<BetterBlockPos> validStands;
      private final Map<BetterBlockPos, Long> stalledStands;
      private final boolean hasBounds;
      private final int minX;
      private final int maxX;
      private final int minY;
      private final int maxY;
      private final int minZ;
      private final int maxZ;

      public GoalBreak(BlockPos pos) {
         this(pos, null, Map.of());
      }

      public GoalBreak(BlockPos pos, java.util.Set<BetterBlockPos> validStands,
                       Map<BetterBlockPos, Long> stalledStands) {
         super(pos);
         this.validStands = validStands;
         this.stalledStands = stalledStands != null ? stalledStands : Map.of();
         int loX = Integer.MAX_VALUE, hiX = Integer.MIN_VALUE;
         int loY = Integer.MAX_VALUE, hiY = Integer.MIN_VALUE;
         int loZ = Integer.MAX_VALUE, hiZ = Integer.MIN_VALUE;
         boolean bounds = false;
         if (this.validStands != null && !this.validStands.isEmpty()) {
            bounds = true;
            for (BetterBlockPos stand : this.validStands) {
               if (stand.x < loX) loX = stand.x;
               if (stand.x > hiX) hiX = stand.x;
               if (stand.y < loY) loY = stand.y;
               if (stand.y > hiY) hiY = stand.y;
               if (stand.z < loZ) loZ = stand.z;
               if (stand.z > hiZ) hiZ = stand.z;
            }
         }
         this.hasBounds = bounds;
         this.minX = loX;
         this.maxX = hiX;
         this.minY = loY;
         this.maxY = hiY;
         this.minZ = loZ;
         this.maxZ = hiZ;
      }

      @Override
      public boolean isInGoal(int x, int y, int z) {
         if (y > this.y + 1) {
            return false;
         }
         BetterBlockPos stand = new BetterBlockPos(x, y, z);
         if (this.stalledStands.containsKey(stand)) {
            return false;
         }
         if (this.validStands != null) {
            return this.validStands.contains(stand);
         }
         int dx = Math.abs(x - this.x);
         int dz = Math.abs(z - this.z);
         int dy = this.y - y;
         if (this.validStands == null && dx == 0 && dz == 0 && dy >= 0 && dy <= 5) {
            return true;
         }
         if (y < this.y - 2) {
            return false;
         }
         if (dx == 0 && dz == 0 && (dy == 0 || dy == 1)) {
            return false;
         }
         if (dx == 0 && dz == 0 && dy == 2) {
            return true;
         }
         if (dx + dz <= 2 && dy >= -1 && dy <= 2) {
            return true;
         }
         return super.isInGoal(x, y, z);
      }

      @Override
      public double heuristic(int x, int y, int z) {
         if (this.hasBounds) {
            return boxHeuristic(x, y, z, this.minX, this.maxX, this.minY, this.maxY, this.minZ, this.maxZ);
         }
         return super.heuristic(x, y, z);
      }

      @Override
      public double heuristic() {
         return this.hasBounds ? 0.0 : super.heuristic();
      }

      @Override
      public boolean prefersCompletePathWithinLocalRange() {
         return this.hasBounds;
      }

      @Override
      public boolean equals(Object o) {
         if (this == o) return true;
         if (!(o instanceof GoalBreak other)) return false;
         return this.x == other.x && this.y == other.y && this.z == other.z
                 && this.stalledStands.size() == other.stalledStands.size()
                 && Objects.equals(this.validStands, other.validStands);
      }

      @Override
      public int hashCode() {
         return Objects.hash(this.x, this.y, this.z, this.stalledStands.size(), this.validStands);
      }

      @Override
      public String toString() {
         return "GoalBreak{x=" + this.x + ",y=" + this.y + ",z=" + this.z
                 + (this.validStands != null ? ",stands=" + this.validStands.size() : "") + "}";
      }
   }

   public static class GoalPlace extends GoalBlock {
      public GoalPlace(BlockPos placeAt) {
         super(placeAt.above());
      }

      @Override
      public double heuristic(int x, int y, int z) {
         return (double)(this.y * 100) + super.heuristic(x, y, z);
      }
   }

   /** Reach-only stand goal for direct air-placement without requiring adjacent wall/floor contact. */
   public static class GoalReachPlace extends GoalGetToBlock {
      private final Map<BetterBlockPos, Long> stalledStands;
      private final java.util.Set<BetterBlockPos> validStands;
      private final boolean hasBounds;
      private final int minX;
      private final int maxX;
      private final int minY;
      private final int maxY;
      private final int minZ;
      private final int maxZ;

      public GoalReachPlace(BlockPos pos, Map<BetterBlockPos, Long> stalledStands) {
         this(pos, stalledStands, null);
      }

      public GoalReachPlace(BlockPos pos, Map<BetterBlockPos, Long> stalledStands,
                            java.util.Set<BetterBlockPos> validStands) {
         super(pos);
         this.stalledStands = stalledStands != null ? stalledStands : Map.of();
         this.validStands = validStands;
         int loX = Integer.MAX_VALUE, hiX = Integer.MIN_VALUE;
         int loY = Integer.MAX_VALUE, hiY = Integer.MIN_VALUE;
         int loZ = Integer.MAX_VALUE, hiZ = Integer.MIN_VALUE;
         boolean bounds = false;
         if (this.validStands != null && !this.validStands.isEmpty()) {
            bounds = true;
            for (BetterBlockPos stand : this.validStands) {
               if (stand.x < loX) loX = stand.x;
               if (stand.x > hiX) hiX = stand.x;
               if (stand.y < loY) loY = stand.y;
               if (stand.y > hiY) hiY = stand.y;
               if (stand.z < loZ) loZ = stand.z;
               if (stand.z > hiZ) hiZ = stand.z;
            }
         }
         this.hasBounds = bounds;
         this.minX = loX;
         this.maxX = hiX;
         this.minY = loY;
         this.maxY = hiY;
         this.minZ = loZ;
         this.maxZ = hiZ;
      }

      @Override
      public boolean isInGoal(int x, int y, int z) {
         BetterBlockPos stand = new BetterBlockPos(x, y, z);
         if (this.stalledStands.containsKey(stand)) {
            return false;
         }
         if (this.validStands != null) {
            return this.validStands.contains(stand);
         }
         if (x == this.x && z == this.z && (y == this.y || y + 1 == this.y)) {
            return false;
         }
         double eyeDx = (x + 0.5) - (this.x + 0.5);
         double eyeDy = (y + 1.1) - (this.y + 0.5);
         double eyeDz = (z + 0.5) - (this.z + 0.5);
         return eyeDx * eyeDx + eyeDy * eyeDy + eyeDz * eyeDz <= 3.8 * 3.8;
      }

      @Override
      public double heuristic(int x, int y, int z) {
         return (double)(this.y * 100) + this.localSearchEstimate(x, y, z);
      }

      @Override
      public double heuristic() {
         return this.hasBounds ? 0.0 : super.heuristic();
      }

      @Override
      public boolean prefersCompletePathWithinLocalRange() {
         return this.hasBounds;
      }

      @Override
      public double localSearchEstimate(int x, int y, int z) {
         if (this.hasBounds) {
            return boxHeuristic(x, y, z, this.minX, this.maxX, this.minY, this.maxY, this.minZ, this.maxZ);
         }
         return super.heuristic(x, y, z);
      }

      @Override
      public boolean equals(Object o) {
         if (this == o) return true;
         if (!(o instanceof GoalReachPlace other)) return false;
         return this.x == other.x && this.y == other.y && this.z == other.z
                 && this.stalledStands.size() == other.stalledStands.size()
                 && Objects.equals(this.validStands, other.validStands);
      }

      @Override
      public int hashCode() {
         return Objects.hash(this.x, this.y, this.z, this.stalledStands.size(), this.validStands);
      }

      @Override
      public String toString() {
         return "GoalReachPlace{x=" + this.x + ",y=" + this.y + ",z=" + this.z
                 + (this.validStands != null ? ",stands=" + this.validStands.size() : "") + "}";
      }
   }

   public static class JankyGoalComposite implements Goal {
      private final Goal primary;
      private final Goal fallback;

      public JankyGoalComposite(Goal primary, Goal fallback) {
         this.primary = primary;
         this.fallback = fallback;
      }

      @Override
      public boolean isInGoal(int x, int y, int z) {
         return this.primary.isInGoal(x, y, z) || this.fallback.isInGoal(x, y, z);
      }

      @Override
      public double heuristic(int x, int y, int z) {
         return this.primary.heuristic(x, y, z);
      }

      @Override
      public boolean prefersCompletePathWithinLocalRange() {
         return this.primary.prefersCompletePathWithinLocalRange() || this.fallback.prefersCompletePathWithinLocalRange();
      }

      @Override
      public double localSearchEstimate(int x, int y, int z) {
         if (this.primary.prefersCompletePathWithinLocalRange()) {
            return this.primary.localSearchEstimate(x, y, z);
         }
         if (this.fallback.prefersCompletePathWithinLocalRange()) {
            return this.fallback.localSearchEstimate(x, y, z);
         }
         return this.heuristic(x, y, z);
      }

      @Override
      public boolean equals(Object o) {
         if (this == o) return true;
         if (!(o instanceof JankyGoalComposite other)) return false;
         return Objects.equals(this.primary, other.primary) && Objects.equals(this.fallback, other.fallback);
      }

      @Override
      public int hashCode() {
         return Objects.hash(this.primary, this.fallback);
      }

      @Override
      public String toString() {
         return "JankyComposite Primary: " + this.primary + " Fallback: " + this.fallback;
      }
   }

   public static class Placement {
      private final int hotbarSelection;
      private final BlockPos placeAgainst;
      private final Direction side;
      private final Rotation rot;

      public Placement(int hotbarSelection, BlockPos placeAgainst, Direction side, Rotation rot) {
         this.hotbarSelection = hotbarSelection;
         this.placeAgainst = placeAgainst;
         this.side = side;
         this.rot = rot;
      }
   }
}
