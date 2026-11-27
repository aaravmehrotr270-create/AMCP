package com.player2.playerengine.automaton.api.utils;

import com.player2.playerengine.automaton.api.BaritoneAPI;
import com.player2.playerengine.automaton.api.IBaritone;
import java.util.Collection;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction.Axis;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CaveVinesBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.GlowLichenBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.TallGrassBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WebBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.HitResult.Type;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class RotationUtils {
   public static final double DEG_TO_RAD = Math.PI / 180.0;
   public static final double RAD_TO_DEG = 180.0 / Math.PI;
   private static final Vec3[] BLOCK_SIDE_MULTIPLIERS = new Vec3[]{
      new Vec3(0.5, 0.0, 0.5), new Vec3(0.5, 1.0, 0.5), new Vec3(0.5, 0.5, 0.0), new Vec3(0.5, 0.5, 1.0), new Vec3(0.0, 0.5, 0.5), new Vec3(1.0, 0.5, 0.5)
   };

   private RotationUtils() {
   }

   public static Rotation calcRotationFromCoords(BlockPos orig, BlockPos dest) {
      return calcRotationFromVec3d(
         new Vec3((double)orig.getX(), (double)orig.getY(), (double)orig.getZ()), new Vec3((double)dest.getX(), (double)dest.getY(), (double)dest.getZ())
      );
   }

   public static Rotation wrapAnglesToRelative(Rotation current, Rotation target) {
      return current.yawIsReallyClose(target) ? new Rotation(current.getYaw(), target.getPitch()) : target.subtract(current).normalize().add(current);
   }

   public static Rotation calcRotationFromVec3d(Vec3 orig, Vec3 dest, Rotation current) {
      return wrapAnglesToRelative(current, calcRotationFromVec3d(orig, dest));
   }

   public static Rotation calcRotationFromVec3d(Vec3 orig, Vec3 dest) {
      double[] delta = new double[]{orig.x - dest.x, orig.y - dest.y, orig.z - dest.z};
      double yaw = Mth.atan2(delta[0], -delta[2]);
      double dist = Math.sqrt(delta[0] * delta[0] + delta[2] * delta[2]);
      double pitch = Mth.atan2(delta[1], dist);
      return new Rotation((float)(yaw * (180.0 / Math.PI)), (float)(pitch * (180.0 / Math.PI)));
   }

   public static Vec3 calcVector3dFromRotation(Rotation rotation) {
      float f = Mth.cos(-rotation.getYaw() * (float) (Math.PI / 180.0) - (float) Math.PI);
      float f1 = Mth.sin(-rotation.getYaw() * (float) (Math.PI / 180.0) - (float) Math.PI);
      float f2 = -Mth.cos(-rotation.getPitch() * (float) (Math.PI / 180.0));
      float f3 = Mth.sin(-rotation.getPitch() * (float) (Math.PI / 180.0));
      return new Vec3((double)(f1 * f2), (double)f3, (double)(f * f2));
   }

   public static Optional<Rotation> reachable(IEntityContext ctx, BlockPos pos) {
      return reachable(ctx.entity(), pos, ctx.playerController().getBlockReachDistance());
   }

   public static Optional<Rotation> reachable(IEntityContext ctx, BlockPos pos, boolean wouldSneak) {
      return reachable(ctx.entity(), pos, ctx.playerController().getBlockReachDistance(), wouldSneak);
   }

   public static Optional<Rotation> reachable(LivingEntity entity, BlockPos pos, double blockReachDistance) {
      return reachable(entity, pos, blockReachDistance, false);
   }

   public static Optional<Rotation> reachable(LivingEntity entity, BlockPos pos, double blockReachDistance, boolean wouldSneak) {
      IBaritone baritone = BaritoneAPI.getProvider().getBaritone(entity);
      if (entity.onGround() && !entity.isInWater() && baritone.getEntityContext().isLookingAt(pos)) {
         Rotation hypothetical = new Rotation(entity.getYRot(), entity.getXRot() + 1.0E-4F);
         if (!wouldSneak) {
            return Optional.of(hypothetical);
         }

         HitResult result = RayTraceUtils.rayTraceTowards(entity, hypothetical, blockReachDistance, true);
         if (result != null && result.getType() == Type.BLOCK && ((BlockHitResult)result).getBlockPos().equals(pos)) {
            return Optional.of(hypothetical);
         }
      }

      Optional<Rotation> possibleRotation = reachableCenter(entity, pos, blockReachDistance, wouldSneak);
      if (possibleRotation.isPresent()) {
         return possibleRotation;
      } else {
         BlockState state = entity.level().getBlockState(pos);
         VoxelShape shape = state.getShape(entity.level(), pos);
         if (shape.isEmpty()) {
            shape = Shapes.block();
         }

         Vec3 shapeCenter = shape.bounds().getCenter();
         possibleRotation = reachableOffset(
            entity,
            pos,
            new Vec3((double)pos.getX(), (double)pos.getY(), (double)pos.getZ()).add(shapeCenter.x, shapeCenter.y, shapeCenter.z),
            blockReachDistance,
            wouldSneak
         );
         if (possibleRotation.isPresent()) {
            return possibleRotation;
         }

         for (Vec3 sideOffset : BLOCK_SIDE_MULTIPLIERS) {
            double xDiff = shape.min(Axis.X) * sideOffset.x + shape.max(Axis.X) * (1.0 - sideOffset.x);
            double yDiff = shape.min(Axis.Y) * sideOffset.y + shape.max(Axis.Y) * (1.0 - sideOffset.y);
            double zDiff = shape.min(Axis.Z) * sideOffset.z + shape.max(Axis.Z) * (1.0 - sideOffset.z);
            possibleRotation = reachableOffset(
               entity, pos, new Vec3((double)pos.getX(), (double)pos.getY(), (double)pos.getZ()).add(xDiff, yDiff, zDiff), blockReachDistance, wouldSneak
            );
            if (possibleRotation.isPresent()) {
               return possibleRotation;
            }
         }

         return Optional.empty();
      }
   }

   /**
    * True when an obstructing block in the line of sight to a real mining target
    * (e.g. a snow layer on grass, vines, leaves, tall grass, or cobwebs) can be
    * cleared away first so the target becomes reachable.
    */
   public static boolean isClearableOccludingBlock(BlockState state, Collection<Block> blocksToAvoidBreaking) {
      if (state == null || state.isAir()) {
         return false;
      }
      Block block = state.getBlock();
      if (blocksToAvoidBreaking != null && blocksToAvoidBreaking.contains(block)) {
         return false;
      }
      if (!state.getFluidState().isEmpty()) {
         return false;
      }
      if (block instanceof SnowLayerBlock
         || state.is(BlockTags.LEAVES)
         || block instanceof VineBlock
         || block instanceof CaveVinesBlock
         || block instanceof GlowLichenBlock
         || block instanceof TallGrassBlock
         || block instanceof DoublePlantBlock
         || block instanceof SugarCaneBlock
         || block instanceof WebBlock
         || block instanceof CarpetBlock
         || state.is(BlockTags.FLOWERS)
         || state.is(BlockTags.SAPLINGS)
         || state.canBeReplaced()) {
         return true;
      }
      return block == Blocks.SWEET_BERRY_BUSH || block == Blocks.CAVE_VINES || block == Blocks.CAVE_VINES_PLANT;
   }

   /**
    * If {@code targetPos} cannot be reached directly because a soft/transparent/snow
    * block sits in the ray path (such as a snow layer above a grass block, or vines/leaves
    * in front of a tree trunk), returns a reachable obstructing block to break first.
    */
   public static Optional<BlockPos> findOccludingBreakableBlock(
      LivingEntity entity, BlockPos targetPos, double blockReachDistance, Collection<Block> blocksToAvoidBreaking
   ) {
      if (entity == null || targetPos == null) {
         return Optional.empty();
      }
      if (reachable(entity, targetPos, blockReachDistance, false).isPresent()) {
         return Optional.empty();
      }
      BlockPos above = targetPos.above();
      BlockState aboveState = entity.level().getBlockState(above);
      if (aboveState.getBlock() instanceof SnowLayerBlock
         && isClearableOccludingBlock(aboveState, blocksToAvoidBreaking)
         && reachable(entity, above, blockReachDistance, false).isPresent()) {
         return Optional.of(above);
      }

      Vec3 eyes = entity.getEyePosition(1.0F);
      Rotation currentRot = new Rotation(entity.getYRot(), entity.getXRot());
      BlockState targetState = entity.level().getBlockState(targetPos);
      VoxelShape shape = targetState.getShape(entity.level(), targetPos);
      if (shape.isEmpty()) {
         shape = Shapes.block();
      }

      Vec3 targetBase = new Vec3((double)targetPos.getX(), (double)targetPos.getY(), (double)targetPos.getZ());
      Vec3[] sampleOffsets = new Vec3[]{
         shape.bounds().getCenter(),
         new Vec3(shape.min(Axis.X), shape.max(Axis.Y), shape.min(Axis.Z)).add(shape.max(Axis.X), shape.min(Axis.Y), shape.max(Axis.Z)).scale(0.5),
         new Vec3(shape.min(Axis.X) * 0.0 + shape.max(Axis.X) * 1.0, (shape.min(Axis.Y) + shape.max(Axis.Y)) * 0.5, (shape.min(Axis.Z) + shape.max(Axis.Z)) * 0.5),
         new Vec3(shape.min(Axis.X), (shape.min(Axis.Y) + shape.max(Axis.Y)) * 0.5, (shape.min(Axis.Z) + shape.max(Axis.Z)) * 0.5),
         new Vec3((shape.min(Axis.X) + shape.max(Axis.X)) * 0.5, shape.max(Axis.Y), (shape.min(Axis.Z) + shape.max(Axis.Z)) * 0.5),
         new Vec3((shape.min(Axis.X) + shape.max(Axis.X)) * 0.5, shape.min(Axis.Y), (shape.min(Axis.Z) + shape.max(Axis.Z)) * 0.5),
         new Vec3((shape.min(Axis.X) + shape.max(Axis.X)) * 0.5, (shape.min(Axis.Y) + shape.max(Axis.Y)) * 0.5, shape.max(Axis.Z)),
         new Vec3((shape.min(Axis.X) + shape.max(Axis.X)) * 0.5, (shape.min(Axis.Y) + shape.max(Axis.Y)) * 0.5, shape.min(Axis.Z))
      };

      for (Vec3 offset : sampleOffsets) {
         Vec3 aimPoint = targetBase.add(offset);
         if (eyes.distanceToSqr(aimPoint) > blockReachDistance * blockReachDistance) {
            continue;
         }
         Rotation rot = calcRotationFromVec3d(eyes, aimPoint, currentRot);
         HitResult result = RayTraceUtils.rayTraceTowards(entity, rot, blockReachDistance, false);
         if (result != null && result.getType() == Type.BLOCK) {
            BlockPos hitPos = ((BlockHitResult)result).getBlockPos();
            if (!hitPos.equals(targetPos)) {
               BlockState hitState = entity.level().getBlockState(hitPos);
               if (isClearableOccludingBlock(hitState, blocksToAvoidBreaking)
                  && reachable(entity, hitPos, blockReachDistance, false).isPresent()) {
                  return Optional.of(hitPos);
               }
            }
         }
      }
      return Optional.empty();
   }

   public static Optional<Rotation> reachableOffset(Entity entity, BlockPos pos, Vec3 offsetPos, double blockReachDistance, boolean wouldSneak) {
      Vec3 eyes = wouldSneak ? RayTraceUtils.inferSneakingEyePosition(entity) : entity.getEyePosition(1.0F);
      Rotation rotation = calcRotationFromVec3d(eyes, offsetPos, new Rotation(entity.getYRot(), entity.getXRot()));
      HitResult result = RayTraceUtils.rayTraceTowards(entity, rotation, blockReachDistance, wouldSneak);
      if (result != null && result.getType() == Type.BLOCK) {
         if (((BlockHitResult)result).getBlockPos().equals(pos)) {
            return Optional.of(rotation);
         }

         if (entity.level().getBlockState(pos).getBlock() instanceof BaseFireBlock && ((BlockHitResult)result).getBlockPos().equals(pos.below())) {
            return Optional.of(rotation);
         }
      }

      return Optional.empty();
   }

   public static Optional<Rotation> reachableCenter(Entity entity, BlockPos pos, double blockReachDistance, boolean wouldSneak) {
      return reachableOffset(entity, pos, VecUtils.calculateBlockCenter(entity.level(), pos), blockReachDistance, wouldSneak);
   }
}
