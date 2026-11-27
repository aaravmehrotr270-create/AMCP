package com.player2.playerengine.automaton.utils.player;

import com.player2.playerengine.automaton.api.BaritoneAPI;
import com.player2.playerengine.automaton.api.cache.IWorldData;
import com.player2.playerengine.automaton.api.entity.IHungerManagerProvider;
import com.player2.playerengine.automaton.api.entity.IInventoryProvider;
import com.player2.playerengine.automaton.api.entity.LivingEntityHungerManager;
import com.player2.playerengine.automaton.api.entity.LivingEntityInventory;
import com.player2.playerengine.automaton.api.pathing.calc.Avoidance;
import com.player2.playerengine.automaton.api.utils.BetterBlockPos;
import com.player2.playerengine.automaton.api.utils.IEntityContext;
import com.player2.playerengine.automaton.api.utils.IInteractionController;
import com.player2.playerengine.automaton.api.utils.RayTraceUtils;
import com.player2.playerengine.automaton.utils.accessor.ServerChunkManagerAccessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.ZombifiedPiglin;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.HitResult;
import org.jetbrains.annotations.Nullable;

public class EntityContext implements IEntityContext {
   private final LivingEntity entity;
   @Nullable
   private Supplier<List<Avoidance>> avoidanceFinder;
   /** Full, disabled manager for entities that have no hunger component (fake players). */
   private LivingEntityHungerManager fakePlayerHunger;

   public EntityContext(LivingEntity entity) {
      this.entity = entity;
   }

   @Override
   public LivingEntity entity() {
      return this.entity;
   }

   @Nullable
   @Override
   public LivingEntityInventory inventory() {
      return this.entity instanceof IInventoryProvider ? ((IInventoryProvider)this.entity).getLivingInventory() : null;
   }

   @Override
   public LivingEntityHungerManager hungerManager() {
      if (this.entity instanceof IHungerManagerProvider provider) {
         LivingEntityHungerManager manager = provider.getHungerManager();
         if (manager != null) {
            return manager;
         }
      }
      // AMCP fork patch: SiliconeDolls fake players have no hunger component, so
      // the provider is absent or returns null. Engine chains dereference this
      // every server tick (FoodChain, PathExecutor, InputOverrideHandler,
      // PlayerDefenseChain), which threw a NullPointerException on every tick and
      // aborted the task/tracker half of controller.serverTick(). A full, disabled
      // manager keeps those chains running; AMCP's SafetyGovernor owns real eating
      // for fake bodies.
      if (this.fakePlayerHunger == null) {
         LivingEntityHungerManager manager = new LivingEntityHungerManager();
         manager.setHungerEnabled(false);
         this.fakePlayerHunger = manager;
      }
      return this.fakePlayerHunger;
   }

   @Override
   public IInteractionController playerController() {
      return IInteractionController.KEY.get(this.entity);
   }

   @Override
   public ServerLevel world() {
      Level world = this.entity.level();
      if (world.isClientSide) {
         throw new IllegalStateException();
      } else {
         return (ServerLevel)world;
      }
   }

   @Override
   public IWorldData worldData() {
      // AMCP fork 补丁：原来这里绕回 getEntityContext().worldData()，和自己构成无限递归，
      // StackOverflowError 在后台线程被吞掉，表现为"任务提交了但一步不动"。
      // 走 WorldProvider 拿当前世界的 WorldData，一次到底。
      return BaritoneAPI.getProvider().getBaritone(this.entity).getWorldProvider().getCurrentWorld();
   }

   @Override
   public HitResult objectMouseOver() {
      boolean sneaking = this.entity().isShiftKeyDown()
              || this.entity().getPose() == net.minecraft.world.entity.Pose.CROUCHING;
      return RayTraceUtils.rayTraceTowards(this.entity(), this.entityRotations(),
              this.playerController().getBlockReachDistance(), sneaking);
   }

   @Override
   public BetterBlockPos feetPos() {
      double x = this.entity().getX();
      double z = this.entity().getZ();
      BetterBlockPos feet = new BetterBlockPos(x, this.entity().getY() + 0.1251, z);
      ServerLevel world = this.world();
      if (world != null) {
         LevelChunk chunk = ((ServerChunkManagerAccessor)world.getChunkSource()).automatone$getChunkNow(feet.x >> 4, feet.z >> 4);
         if (chunk != null) {
            Block block = chunk.getBlockState(feet).getBlock();
            if (block instanceof SlabBlock || block instanceof StairBlock) {
               return feet.up();
            }
         }
      }

      return feet;
   }

   private Stream<Entity> streamHostileEntities() {
      return this.worldEntitiesStream()
         .filter(entity -> entity instanceof Mob)
         .filter(entity -> !(entity instanceof Spider) || (double)entity.getLightLevelDependentMagicValue() < 0.5)
         .filter(entity -> !(entity instanceof ZombifiedPiglin) || ((ZombifiedPiglin)entity).getLastHurtByMob() != null)
         .filter(entity -> !(entity instanceof EnderMan) || ((EnderMan)entity).isCreepy());
   }

   @Override
   public void setAvoidanceFinder(@Nullable Supplier<List<Avoidance>> avoidanceFinder) {
      this.avoidanceFinder = avoidanceFinder;
   }

   @Override
   public List<Avoidance> listAvoidedAreas() {
      if (!this.baritone().settings().avoidance.get()) {
         return Collections.emptyList();
      } else if (this.avoidanceFinder != null) {
         return this.avoidanceFinder.get();
      } else {
         List<Avoidance> res = new ArrayList<>();
         double mobCoeff = this.baritone().settings().mobAvoidanceCoefficient.get();
         if (mobCoeff != 1.0) {
            this.streamHostileEntities()
               .forEach(entity -> res.add(new Avoidance(entity.blockPosition(), mobCoeff, this.baritone().settings().mobAvoidanceRadius.get())));
         }

         return res;
      }
   }
}
