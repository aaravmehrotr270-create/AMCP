package com.player2.playerengine.commands;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.eventbus.EventBus;
import com.player2.playerengine.eventbus.events.BlockPlaceEvent;
import com.player2.playerengine.multiversion.blockpos.BlockPosVer;
import com.player2.playerengine.trackers.blacklisting.WorldLocateBlacklist;
import com.player2.playerengine.util.Debug;
import com.player2.playerengine.util.Dimension;
import com.player2.playerengine.util.helpers.BaritoneHelper;
import com.player2.playerengine.util.helpers.WorldHelper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

public class BlockScanner {
   private static final int RESCAN_TICK_DELAY = 20;
   private static final int SCAN_RADIUS_BLOCKS = 48;
   private static final int CACHED_POSITIONS_PER_BLOCK = 40;
   private static final int MAX_ADD_BLOCK_CACHE = 64;
   private final PlayerEngineController mod;
   private final HashMap<Block, HashSet<BlockPos>> trackedBlocks = new HashMap<>();
   private final HashMap<Block, Long> lastScanTick = new HashMap<>();
   private final HashMap<Block, BlockPos> lastScanPos = new HashMap<>();
   private final WorldLocateBlacklist blacklist = new WorldLocateBlacklist();
   private Dimension scanDimension = Dimension.OVERWORLD;
   private Level scanWorld = null;

   public BlockScanner(PlayerEngineController mod) {
      this.mod = mod;
      EventBus.subscribe(BlockPlaceEvent.class, evt -> this.addBlock(evt.blockState.getBlock(), evt.blockPos));
   }

   public void addBlock(Block block, BlockPos pos) {
      if (block == null || pos == null || !this.isBlockAtPosition(pos, block)) {
         Debug.logInternal("INVALID SET: " + block + " " + pos);
         return;
      }
      HashSet<BlockPos> set = this.trackedBlocks.computeIfAbsent(block, k -> new HashSet<>());
      set.add(pos.immutable());
      if (set.size() > MAX_ADD_BLOCK_CACHE && this.mod.getPlayer() != null) {
         this.getFirstFewPositions(set, this.mod.getPlayer().position());
      }
   }

   public void requestBlockUnreachable(BlockPos pos, int allowedFailures) {
      this.blacklist.blackListItem(this.mod, pos, allowedFailures);
   }

   public void requestBlockUnreachable(BlockPos pos) {
      this.blacklist.blackListItem(this.mod, pos, 4);
   }

   public boolean isUnreachable(BlockPos pos) {
      return this.blacklist.unreachable(pos);
   }

   public List<BlockPos> getKnownLocationsIncludeUnreachable(Block... blocks) {
      this.ensureScanned(blocks);
      List<BlockPos> locations = new ArrayList<>();

      for (Block block : blocks) {
         HashSet<BlockPos> set = this.trackedBlocks.get(block);
         if (set != null) {
            locations.addAll(set);
         }
      }

      return locations;
   }

   public List<BlockPos> getKnownLocations(Block... blocks) {
      List<BlockPos> locations = this.getKnownLocationsIncludeUnreachable(blocks);
      locations.removeIf(this::isUnreachable);
      return locations;
   }

   public List<BlockPos> getKnownLocationsBounded(int maxVisited, Block... blocks) {
      if (maxVisited <= 0) {
         return List.of();
      } else {
         this.ensureScanned(blocks);
         ArrayList<BlockPos> locations = new ArrayList<>(Math.min(maxVisited, 256));
         int visited = 0;

         for (Block block : blocks) {
            HashSet<BlockPos> tracked = this.trackedBlocks.get(block);
            if (tracked != null) {
               for (BlockPos pos : tracked) {
                  if (visited >= maxVisited) {
                     return locations;
                  }

                  visited++;
                  if (!this.isUnreachable(pos)) {
                     locations.add(pos.immutable());
                  }
               }
            }
         }

         return locations;
      }
   }

   public BlockScanner.KnownLocationWindow getKnownLocationsWindow(int cursor, int maxVisited, int cycleBound, Block... blocks) {
      if (maxVisited > 0 && blocks != null && blocks.length != 0) {
         this.ensureScanned(blocks);
         ArrayList<Collection<BlockPos>> orderedGroups = new ArrayList<>(blocks.length);
         HashSet<Block> seenBlocks = new HashSet<>();

         for (Block block : blocks) {
            if (block != null && seenBlocks.add(block)) {
               HashSet<BlockPos> tracked = this.trackedBlocks.get(block);
               if (tracked != null && !tracked.isEmpty()) {
                  orderedGroups.add(tracked);
               }
            }
         }

         return boundedWindow(cursor, maxVisited, cycleBound, orderedGroups, this::isUnreachable);
      } else {
         return new BlockScanner.KnownLocationWindow(List.of(), 0, 0);
      }
   }

   static BlockScanner.KnownLocationWindow boundedWindow(
      int cursor, int maxVisited, int cycleBound, List<? extends Collection<BlockPos>> orderedGroups, Predicate<BlockPos> unreachable
   ) {
      if (cycleBound <= 0) {
         throw new IllegalArgumentException("cycleBound must be positive");
      } else if (cursor < 0 || cursor >= cycleBound) {
         throw new IllegalArgumentException("cursor must be within the bounded cycle");
      } else if (maxVisited > 0 && orderedGroups != null && !orderedGroups.isEmpty()) {
         Predicate<BlockPos> unreachableTest = unreachable == null ? pos -> false : unreachable;
         ArrayList<BlockPos> locations = new ArrayList<>(Math.min(maxVisited, 256));
         int index = 0;
         int visited = 0;
         boolean reachedEnd = true;

         label77:
         for (Collection<BlockPos> group : orderedGroups) {
            if (group != null) {
               for (BlockPos position : group) {
                  if (index >= cycleBound) {
                     reachedEnd = false;
                     break label77;
                  }

                  if (index++ >= cursor) {
                     if (visited >= maxVisited) {
                        reachedEnd = false;
                        break label77;
                     }

                     visited++;
                     if (position != null && !unreachableTest.test(position)) {
                        locations.add(position.immutable());
                     }
                  }
               }
            }
         }

         if (visited >= maxVisited) {
            reachedEnd = false;
         }

         if (!reachedEnd) {
            int nextCursor = cursor + visited;
            if (nextCursor >= cycleBound) {
               nextCursor = 0;
            }

            return new BlockScanner.KnownLocationWindow(locations, nextCursor, visited);
         } else if (index == 0) {
            return new BlockScanner.KnownLocationWindow(List.of(), 0, 0);
         } else if (cursor >= index) {
            return boundedWindow(cursor % index, maxVisited, cycleBound, orderedGroups, unreachableTest);
         } else {
            int wrapVisits = Math.min(maxVisited - visited, cursor);
            if (wrapVisits > 0) {
               visited += collectPrefix(orderedGroups, wrapVisits, unreachableTest, locations);
            }

            int nextCursor = (cursor + visited) % index;
            return new BlockScanner.KnownLocationWindow(locations, nextCursor, visited);
         }
      } else {
         return new BlockScanner.KnownLocationWindow(List.of(), 0, 0);
      }
   }

   private static int collectPrefix(List<? extends Collection<BlockPos>> orderedGroups, int visitLimit, Predicate<BlockPos> unreachable, List<BlockPos> output) {
      int visited = 0;

      for (Collection<BlockPos> group : orderedGroups) {
         if (group != null) {
            for (BlockPos position : group) {
               if (visited >= visitLimit) {
                  return visited;
               }

               visited++;
               if (position != null && !unreachable.test(position)) {
                  output.add(position.immutable());
               }
            }
         }
      }

      return visited;
   }

   public Optional<BlockPos> getNearestWithinRange(Vec3 pos, double range, Block... blocks) {
      Optional<BlockPos> nearest = this.getNearestBlock(pos, blocks);
      return !nearest.isEmpty() && !nearest.get().closerThan(new Vec3i((int)pos.x, (int)pos.y, (int)pos.z), range) ? Optional.empty() : nearest;
   }

   public Optional<BlockPos> getNearestWithinRange(BlockPos pos, double range, Block... blocks) {
      return this.getNearestWithinRange(new Vec3((double)pos.getX(), (double)pos.getY(), (double)pos.getZ()), range, blocks);
   }

   public boolean anyFound(Block... blocks) {
      return this.anyFound(block -> true, blocks);
   }

   public boolean anyFound(Predicate<BlockPos> isValidTest, Block... blocks) {
      this.ensureScanned(blocks);
      for (Block block : blocks) {
         HashSet<BlockPos> set = this.trackedBlocks.get(block);
         if (set != null) {
            for (BlockPos pos : set) {
               if (isValidTest.test(pos) && this.mod.getWorld().getBlockState(pos).getBlock().equals(block) && !this.isUnreachable(pos)) {
                  return true;
               }
            }
         }
      }

      return false;
   }

   public Optional<BlockPos> getNearestBlock(Block... blocks) {
      return this.getNearestBlock(this.mod.getPlayer().position().add(0.0, 0.6F, 0.0), blocks);
   }

   public Optional<BlockPos> getNearestBlock(Vec3 pos, Block... blocks) {
      return this.getNearestBlock(pos, p -> true, blocks);
   }

   public Optional<BlockPos> getNearestBlock(Predicate<BlockPos> isValidTest, Block... blocks) {
      return this.getNearestBlock(this.mod.getPlayer().position().add(0.0, 0.6F, 0.0), isValidTest, blocks);
   }

   public Optional<BlockPos> getNearestBlock(Vec3 pos, Predicate<BlockPos> isValidTest, Block... blocks) {
      this.ensureScanned(blocks);
      Optional<BlockPos> closest = Optional.empty();

      for (Block block : blocks) {
         Optional<BlockPos> p = this.getNearestBlockCached(block, isValidTest, pos);
         if (p.isPresent()) {
            if (closest.isEmpty()) {
               closest = p;
            } else if (BaritoneHelper.calculateGenericHeuristic(pos, WorldHelper.toVec3d(closest.get()))
               > BaritoneHelper.calculateGenericHeuristic(pos, WorldHelper.toVec3d(p.get()))) {
               closest = p;
            }
         }
      }

      return closest;
   }

   public Optional<BlockPos> getNearestBlock(Block block, Vec3 fromPos) {
      return this.getNearestBlock(block, pos -> true, fromPos);
   }

   public Optional<BlockPos> getNearestBlock(Block block, Predicate<BlockPos> isValidTest, Vec3 fromPos) {
      this.ensureScanned(block);
      return this.getNearestBlockCached(block, isValidTest, fromPos);
   }

   private Optional<BlockPos> getNearestBlockCached(Block block, Predicate<BlockPos> isValidTest, Vec3 fromPos) {
      BlockPos pos = null;
      double nearest = Double.POSITIVE_INFINITY;
      HashSet<BlockPos> set = this.trackedBlocks.get(block);
      if (set == null || set.isEmpty()) {
         return Optional.empty();
      } else {
         for (BlockPos p : set) {
            if (this.mod.getWorld().getBlockState(p).getBlock().equals(block) && isValidTest.test(p) && !this.isUnreachable(p)) {
               double dist = BaritoneHelper.calculateGenericHeuristic(fromPos, WorldHelper.toVec3d(p));
               if (dist < nearest) {
                  nearest = dist;
                  pos = p;
               }
            }
         }

         return pos != null ? Optional.of(pos) : Optional.empty();
      }
   }

   public boolean anyFoundWithinDistance(double distance, Block... blocks) {
      return this.anyFoundWithinDistance(this.mod.getPlayer().position().add(0.0, 0.6F, 0.0), distance, blocks);
   }

   public boolean anyFoundWithinDistance(Vec3 pos, double distance, Block... blocks) {
      Optional<BlockPos> blockPos = this.getNearestBlock(blocks);
      return blockPos.<Boolean>map(value -> value.closerThan(new Vec3i((int)pos.x, (int)pos.y, (int)pos.z), distance)).orElse(false);
   }

   public double distanceToClosest(Block... blocks) {
      return this.distanceToClosest(this.mod.getPlayer().position().add(0.0, 0.6F, 0.0), blocks);
   }

   public double distanceToClosest(Vec3 pos, Block... blocks) {
      Optional<BlockPos> blockPos = this.getNearestBlock(blocks);
      return blockPos.<Double>map(value -> Math.sqrt(BlockPosVer.getSquaredDistance(value, pos))).orElse(Double.POSITIVE_INFINITY);
   }

   public boolean isBlockAtPosition(BlockPos pos, Block... blocks) {
      if (this.isUnreachable(pos)) {
         return false;
      } else if (!this.mod.getChunkTracker().isChunkLoaded(pos)) {
         return false;
      } else {
         Level world = this.mod.getWorld();
         if (world == null) {
            return false;
         } else {
            try {
               for (Block block : blocks) {
                  if (world.isEmptyBlock(pos) && WorldHelper.isAir(block)) {
                     return true;
                  }

                  BlockState state = world.getBlockState(pos);
                  if (state.getBlock() == block) {
                     return true;
                  }
               }

               return false;
            } catch (NullPointerException var9) {
               return false;
            }
         }
      }
   }

   public void reset() {
      this.trackedBlocks.clear();
      this.lastScanTick.clear();
      this.lastScanPos.clear();
      this.blacklist.clear();
   }

   public void tick() {
      Level world = this.mod.getWorld();
      if (world != null && this.mod.getPlayer() != null) {
         Dimension currentDim = WorldHelper.getCurrentDimension(this.mod);
         if (currentDim != this.scanDimension || world != this.scanWorld) {
            this.reset();
            this.scanWorld = world;
            this.scanDimension = currentDim;
         }
      }
   }

   private void ensureScanned(Block... blocks) {
      if (blocks == null || blocks.length == 0) {
         return;
      }
      Level world = this.mod.getWorld();
      var player = this.mod.getPlayer();
      if (world == null || player == null) {
         return;
      }
      if (!world.isClientSide()) {
         MinecraftServer server = world.getServer();
         if (server != null && !server.isSameThread()) {
            return;
         }
      }
      Dimension currentDim = WorldHelper.getCurrentDimension(this.mod);
      if (currentDim != this.scanDimension || world != this.scanWorld) {
         this.reset();
         this.scanWorld = world;
         this.scanDimension = currentDim;
      }

      long gameTime = world.getGameTime();
      BlockPos center = player.blockPosition();
      Vec3 playerPos = player.position();
      Set<Block> stale = new HashSet<>();
      for (Block b : blocks) {
         if (b == null || b.defaultBlockState().isAir()) {
            continue;
         }
         Long prevTick = this.lastScanTick.get(b);
         BlockPos prevPos = this.lastScanPos.get(b);
         if (prevTick == null || prevPos == null
            || gameTime - prevTick >= RESCAN_TICK_DELAY
            || center.distSqr(prevPos) >= 16.0) {
            stale.add(b);
         }
      }
      if (stale.isEmpty()) {
         return;
      }

      HashMap<Block, HashSet<BlockPos>> found = new HashMap<>(stale.size() * 2);
      for (Block b : stale) {
         HashSet<BlockPos> merged = new HashSet<>();
         HashSet<BlockPos> existing = this.trackedBlocks.get(b);
         if (existing != null) {
            for (BlockPos p : existing) {
               if (!this.isUnreachable(p) && this.mod.getChunkTracker().isChunkLoaded(p)
                  && world.getBlockState(p).getBlock() == b) {
                  merged.add(p);
               }
            }
         }
         found.put(b, merged);
         this.lastScanTick.put(b, gameTime);
         this.lastScanPos.put(b, center.immutable());
      }

      Set<Block> activeSearch = new HashSet<>(stale);
      int pcx = center.getX() >> 4;
      int pcz = center.getZ() >> 4;
      int chunkRadius = SCAN_RADIUS_BLOCKS >> 4;
      List<ChunkPos> orderedChunks = new ArrayList<>((chunkRadius * 2 + 1) * (chunkRadius * 2 + 1));
      for (int cx = pcx - chunkRadius; cx <= pcx + chunkRadius; cx++) {
         for (int cz = pcz - chunkRadius; cz <= pcz + chunkRadius; cz++) {
            orderedChunks.add(new ChunkPos(cx, cz));
         }
      }
      orderedChunks.sort(Comparator.comparingInt(cp -> (cp.x - pcx) * (cp.x - pcx) + (cp.z - pcz) * (cp.z - pcz)));

      int minSec = world.getMinSection();
      int playerSecIdx = (center.getY() >> 4) - minSec;
      Predicate<BlockState> sectionMatcher = state -> !state.isAir() && activeSearch.contains(state.getBlock());
      BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

      for (ChunkPos cp : orderedChunks) {
         if (activeSearch.isEmpty()) {
            break;
         }
         LevelChunk chunk = world.getChunkSource().getChunkNow(cp.x, cp.z);
         if (chunk == null) {
            continue;
         }
         LevelChunkSection[] sections = chunk.getSections();
         if (sections == null || sections.length == 0) {
            continue;
         }
         int baseX = cp.getMinBlockX();
         int baseZ = cp.getMinBlockZ();
         int chunkDistSq = (cp.x - pcx) * (cp.x - pcx) + (cp.z - pcz) * (cp.z - pcz);

         for (int d = 0; d < sections.length && !activeSearch.isEmpty(); d++) {
            int hi = playerSecIdx + d;
            int lo = playerSecIdx - d;
            if (hi >= sections.length && lo < 0) {
               break;
            }
            if (hi >= 0 && hi < sections.length) {
               scanSingleSection(world, sections[hi], minSec + hi, baseX, baseZ, cursor, sectionMatcher, activeSearch, found);
            }
            if (d > 0 && lo >= 0 && lo < sections.length && !activeSearch.isEmpty()) {
               scanSingleSection(world, sections[lo], minSec + lo, baseX, baseZ, cursor, sectionMatcher, activeSearch, found);
            }
         }

         if (chunkDistSq >= 4) {
            Iterator<Block> it = activeSearch.iterator();
            while (it.hasNext()) {
               Block b = it.next();
               if (found.get(b).size() >= CACHED_POSITIONS_PER_BLOCK) {
                  it.remove();
               }
            }
         }
      }

      for (Block b : stale) {
         HashSet<BlockPos> set = found.get(b);
         if (set.size() > CACHED_POSITIONS_PER_BLOCK) {
            this.getFirstFewPositions(set, playerPos);
         }
         if (set.isEmpty()) {
            this.trackedBlocks.remove(b);
         } else {
            this.trackedBlocks.put(b, set);
         }
      }
   }

   private void scanSingleSection(
      Level world,
      LevelChunkSection sec,
      int secY,
      int baseX,
      int baseZ,
      BlockPos.MutableBlockPos cursor,
      Predicate<BlockState> sectionMatcher,
      Set<Block> activeSearch,
      HashMap<Block, HashSet<BlockPos>> found
   ) {
      if (sec == null || sec.hasOnlyAir() || !sec.maybeHas(sectionMatcher)) {
         return;
      }
      int secBottomY = secY << 4;
      for (int ly = 0; ly < 16; ly++) {
         int wy = secBottomY + ly;
         if (wy < world.getMinBuildHeight() || wy >= world.getMaxBuildHeight()) {
            continue;
         }
         for (int lz = 0; lz < 16; lz++) {
            int wz = baseZ + lz;
            for (int lx = 0; lx < 16; lx++) {
               BlockState state = sec.getBlockState(lx, ly, lz);
               if (state.isAir()) {
                  continue;
               }
               Block block = state.getBlock();
               if (!activeSearch.contains(block)) {
                  continue;
               }
               int wx = baseX + lx;
               cursor.set(wx, wy, wz);
               if (!this.isUnreachable(cursor)) {
                  found.get(block).add(cursor.immutable());
               }
            }
         }
      }
   }

   private void getFirstFewPositions(HashSet<BlockPos> set, Vec3 playerPos) {
      Queue<BlockPos> queue = new PriorityQueue<>(
         Comparator.comparingDouble(posx -> -BaritoneHelper.calculateGenericHeuristic(playerPos, WorldHelper.toVec3d(posx)))
      );

      for (BlockPos pos : set) {
         queue.add(pos);
         if (queue.size() > CACHED_POSITIONS_PER_BLOCK) {
            queue.poll();
         }
      }

      set.clear();

      for (int i = 0; i < CACHED_POSITIONS_PER_BLOCK && !queue.isEmpty(); i++) {
         set.add(queue.poll());
      }
   }

   public static record KnownLocationWindow(List<BlockPos> locations, int nextCursor, int visited) {
      public KnownLocationWindow(List<BlockPos> locations, int nextCursor, int visited) {
         locations = locations == null ? List.of() : List.copyOf(locations);
         if (nextCursor >= 0 && visited >= 0) {
            this.locations = locations;
            this.nextCursor = nextCursor;
            this.visited = visited;
         } else {
            throw new IllegalArgumentException("window metadata cannot be negative");
         }
      }
   }
}
