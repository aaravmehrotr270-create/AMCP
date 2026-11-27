package io.github.amcp.snapshot;

import com.player2.playerengine.PlayerEngineController;
import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.PerceptionEvents;
import io.github.amcp.PuppetDriver;
import io.github.amcp.Visibility;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The only producer of world snapshots. Runs on the server thread (v15 D7/9.2)
 * and publishes an immutable object through a volatile reference.
 */
public final class SnapshotPublisher {
    private static final java.util.Map<net.minecraft.world.level.block.Block, String> BLOCK_IDS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final CharacterContext owner;
    private final int period;
    private PerceptionEvents perception;
    private volatile Snapshot latest;
    private long seq;
    private long ticks;
    private String hostSeenName = "";
    private long hostSeenSince;
    private BlockPos lastNotableCenter;
    private long lastNotableTick = -1000L;
    private List<NotableBlock> cachedNotable = List.of();

    public SnapshotPublisher(CharacterContext owner) {
        this(owner, Integer.getInteger("amcp.snapshot.period", 4));
    }

    public SnapshotPublisher(CharacterContext owner, int period) {
        this.owner = owner;
        this.period = Math.max(1, period);
    }

    /** Wire this publisher to its character's perception buffer. */
    public void bindPerception(PerceptionEvents perception) {
        this.perception = perception;
    }

    public Snapshot latest() {
        return latest;
    }

    /**
     * Server-thread tick. This is the one sampler (vx1 §7.2): it reads Level,
     * publishes the immutable Snapshot, and feeds the same observations to the
     * character's typed event sink.
     */
    public void tick(ServerPlayer bot, PuppetDriver driver, PlayerEngineController controller) {
        ticks++;
        if (ticks % period != 0) return;

        long tick = bot.getServer() == null ? ticks : bot.getServer().getTickCount();
        SelfState self = self(bot, driver);
        Optional<HostState> host = host(bot);
        EngineState engine = engine(bot, driver);
        TerrainState terrain = terrain(bot, driver);
        List<PerceptionEvents.MobSeen> seenHostiles = new ArrayList<>();
        List<PerceptionEvents.DropSeen> seenDrops = new ArrayList<>();
        List<Threat> threats = threats(bot, seenHostiles);
        List<Drop> drops = drops(bot, seenDrops);

        latest = new Snapshot(
                ++seq,
                tick,
                self,
                host,
                threats,
                drops,
                terrain,
                engine
        );
        if (perception != null) {
            perception.observe(seenHostiles, seenDrops, seenHosts(bot));
        }
    }

    /** Real/unregistered host players on the same level; never another registered AMCP bot. */
    private static boolean isHostCandidate(ServerPlayer bot, ServerPlayer player) {
        return player != null && player != bot && player.level() == bot.level()
                && io.github.amcp.AMCP.REGISTRY.byBody(player.getUUID()) == null;
    }

    /** Every real player on the same dimension, excluding sibling registered bots. */
    private List<PerceptionEvents.HostSeen> seenHosts(ServerPlayer bot) {
        List<PerceptionEvents.HostSeen> seen = new ArrayList<>();
        if (bot.getServer() == null) return seen;
        for (ServerPlayer player : bot.getServer().getPlayerList().getPlayers()) {
            if (!isHostCandidate(bot, player)) continue;
            seen.add(new PerceptionEvents.HostSeen(player.getName().getString(),
                    Math.sqrt(player.distanceToSqr(bot))));
        }
        return seen;
    }

    private SelfState self(ServerPlayer bot, PuppetDriver driver) {
        String held = bot.getMainHandItem().isEmpty()
                ? ""
                : BuiltInRegistries.ITEM.getKey(bot.getMainHandItem().getItem()).toString();
        String offhand = bot.getOffhandItem().isEmpty()
                ? ""
                : BuiltInRegistries.ITEM.getKey(bot.getOffhandItem().getItem()).toString();
        List<String> effects = bot.getActiveEffects().stream()
                .map(effect -> effect.getEffect().value().getDescriptionId())
                .toList();

        Intent active = owner.arbiter().active();
        IntentState intent = active == null
                ? null
                : new IntentState(active.id(), active.kind().name(), 0);

        String armorSummary = String.format(java.util.Locale.ROOT,
                "头=%s,胸=%s,腿=%s,脚=%s",
                slotItemPath(bot, net.minecraft.world.entity.EquipmentSlot.HEAD),
                slotItemPath(bot, net.minecraft.world.entity.EquipmentSlot.CHEST),
                slotItemPath(bot, net.minecraft.world.entity.EquipmentSlot.LEGS),
                slotItemPath(bot, net.minecraft.world.entity.EquipmentSlot.FEET));

        return new SelfState(
                bot.position(),
                bot.level().dimension().location().toString(),
                bot.getHealth(),
                bot.getFoodData().getFoodLevel(),
                bot.getFoodData().getSaturationLevel(),
                bot.getArmorValue(),
                armorSummary,
                held,
                offhand,
                effects,
                InventoryReport.summary(bot, 8),
                bot.gameMode.getGameModeForPlayer().getName(),
                intent
        );
    }

    private static String slotItemPath(ServerPlayer bot, net.minecraft.world.entity.EquipmentSlot slot) {
        var stack = bot.getItemBySlot(slot);
        return stack.isEmpty() ? "空" : BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
    }

    private Optional<HostState> host(ServerPlayer bot) {
        if (bot.getServer() == null) return Optional.empty();
        ServerPlayer nearest = null;
        double best = Double.MAX_VALUE;
        for (ServerPlayer player : bot.getServer().getPlayerList().getPlayers()) {
            if (!isHostCandidate(bot, player)) continue;
            double distance = player.position().distanceTo(bot.position());
            if (distance < best) {
                best = distance;
                nearest = player;
            }
        }
        if (nearest == null) {
            hostSeenName = "";
            return Optional.empty();
        }
        String name = nearest.getName().getString();
        if (!name.equals(hostSeenName)) {
            hostSeenName = name;
            hostSeenSince = ticks;
        }
        String crosshair = "";
        var hit = nearest.pick(25.0, 1.0f, false);
        if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
            crosshair = blockId(nearest.level().getBlockState(blockHit.getBlockPos()).getBlock());
        }
        String held = nearest.getMainHandItem().isEmpty() ? ""
                : BuiltInRegistries.ITEM.getKey(nearest.getMainHandItem().getItem()).toString();
        boolean eating = nearest.isUsingItem() && nearest.getUseItem()
                .has(net.minecraft.core.component.DataComponents.FOOD);
        boolean blocking = nearest.isBlocking();
        boolean lookingAtMe = Visibility.isLookingAt(nearest, bot);
        String blockAction = owner.hostBlockAction();
        return Optional.of(new HostState(
                name,
                nearest.position(),
                best,
                bearing(bot.position(), nearest.position()),
                nearest.getDeltaMovement().horizontalDistanceSqr() > 1.0e-4 ? "moving" : "still",
                nearest.getHealth(),
                crosshair,
                held,
                nearest.isShiftKeyDown(),
                eating,
                blocking,
                nearest.swinging,
                lookingAtMe,
                (int) Math.max(0, ticks - hostSeenSince),
                blockAction
        ));
    }

    private List<Threat> threats(ServerPlayer bot, List<PerceptionEvents.MobSeen> seen) {
        List<Threat> out = new ArrayList<>();
        ServerLevel level = (ServerLevel) bot.level();
        var box = bot.getBoundingBox().inflate(32.0);
        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != bot && e.getType().getCategory() == MobCategory.MONSTER)) {
            if (!Visibility.entityVisible(bot, entity)) continue;
            if (out.size() >= 12) break;
            String type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
            double distance = Math.sqrt(entity.distanceToSqr(bot));
            boolean targeting = entity instanceof Mob mob && mob.getTarget() == bot;
            out.add(new Threat(
                    type,
                    entity.getUUID(),
                    distance,
                    bearing(bot.position(), entity.position()),
                    targeting,
                    entity.getHealth(),
                    true
            ));
            seen.add(new PerceptionEvents.MobSeen(entity.getId(), type, distance, targeting));
        }
        return out;
    }

    private List<Drop> drops(ServerPlayer bot, List<PerceptionEvents.DropSeen> seen) {
        List<Drop> out = new ArrayList<>();
        ServerLevel level = (ServerLevel) bot.level();
        var box = bot.getBoundingBox().inflate(32.0);
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (!Visibility.entityVisible(bot, entity)) continue;
            if (out.size() >= 12) break;
            String item = BuiltInRegistries.ITEM.getKey(entity.getItem().getItem()).toString();
            double distance = Math.sqrt(entity.distanceToSqr(bot));
            out.add(new Drop(
                    item,
                    entity.getItem().getCount(),
                    distance,
                    bearing(bot.position(), entity.position()),
                    entity.getUUID()
            ));
            seen.add(new PerceptionEvents.DropSeen(entity.getId(), item,
                    entity.getItem().getCount(), distance));
        }
        return out;
    }

    private EngineState engine(ServerPlayer bot, PuppetDriver driver) {
        var behavior = driver.baritone().getPathingBehavior();
        boolean pathing = behavior.isPathing();
        String goal = behavior.getGoal() == null ? "" : behavior.getGoal().toString();
        boolean inventoryPresent = driver.baritone().getEntityContext().inventory() != null;
        return new EngineState(
                pathing ? "pathing" : "idle",
                goal,
                perception == null ? 0 : perception.stationaryPathTicks(),
                owner.safety().state().name(),
                inventoryPresent
        );
    }

    private TerrainState terrain(ServerPlayer bot, PuppetDriver driver) {
        BlockPos pos = bot.blockPosition();
        String biome = bot.level().getBiome(pos).unwrapKey()
                .map(key -> key.location().toString())
                .orElse("");
        String standing = blockId(bot.level().getBlockState(pos.below()).getBlock());
        boolean pathing = driver != null && driver.isPathing();
        double distThresholdSq = pathing ? 64.0 : 16.0;
        long tickThreshold = pathing ? 60L : 40L;
        if (lastNotableCenter == null || pos.distSqr(lastNotableCenter) >= distThresholdSq
                || ticks - lastNotableTick >= tickThreshold) {
            cachedNotable = scanNotableBlocks(bot, bot.serverLevel(), pos);
            lastNotableCenter = pos.immutable();
            lastNotableTick = ticks;
        }
        return new TerrainState(
                bot.level().getMaxLocalRawBrightness(pos),
                biome,
                bot.level().canSeeSky(pos),
                standing,
                bot.getAirSupply(),
                cachedNotable
        );
    }

    private static List<NotableBlock> scanNotableBlocks(ServerPlayer bot, ServerLevel sl, BlockPos center) {
        List<NotableBlock> candidates = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        int r = 10;
        int maxRaycasts = 48;
        int raycasts = 0;
        int minY = Math.max(sl.getMinBuildHeight(), center.getY() - r);
        int maxY = Math.min(sl.getMaxBuildHeight() - 1, center.getY() + r);
        int minSec = sl.getMinSection();
        int cMinX = (center.getX() - r) >> 4;
        int cMaxX = (center.getX() + r) >> 4;
        int cMinZ = (center.getZ() - r) >> 4;
        int cMaxZ = (center.getZ() + r) >> 4;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        chunkLoop:
        for (int cx = cMinX; cx <= cMaxX; cx++) {
            for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                if (!sl.hasChunk(cx, cz)) continue;
                LevelChunk chunk = sl.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;

                for (BlockPos bePos : chunk.getBlockEntities().keySet()) {
                    if (Math.abs(bePos.getX() - center.getX()) > r
                            || Math.abs(bePos.getY() - center.getY()) > r
                            || Math.abs(bePos.getZ() - center.getZ()) > r) {
                        continue;
                    }
                    BlockState state = chunk.getBlockState(bePos);
                    if (state.isAir()
                            || !io.github.amcp.ModpackRegistryAdapter.isNotableBlock(sl, bePos, state)) {
                        continue;
                    }
                    if (++raycasts > maxRaycasts) {
                        break chunkLoop;
                    }
                    if (!Visibility.blockVisible(bot, bePos)) {
                        continue;
                    }
                    BlockPos imm = bePos.immutable();
                    if (seen.add(imm)) {
                        candidates.add(new NotableBlock(
                                blockId(state.getBlock()),
                                imm,
                                Math.sqrt(bot.distanceToSqr(Vec3.atCenterOf(imm))),
                                bearing(bot.position(), Vec3.atCenterOf(imm))
                        ));
                    }
                }

                LevelChunkSection[] sections = chunk.getSections();
                int baseX = chunk.getPos().getMinBlockX();
                int baseZ = chunk.getPos().getMinBlockZ();
                for (int si = 0; si < sections.length; si++) {
                    int secBottomY = (minSec + si) << 4;
                    int secTopY = secBottomY + 15;
                    if (secTopY < minY || secBottomY > maxY) continue;
                    LevelChunkSection sec = sections[si];
                    if (sec == null || sec.hasOnlyAir()
                            || !sec.maybeHas(io.github.amcp.ModpackRegistryAdapter::isFastNotableBlock)) {
                        continue;
                    }
                    for (int ly = 0; ly < 16; ly++) {
                        int wy = secBottomY + ly;
                        if (wy < minY || wy > maxY) continue;
                        for (int lz = 0; lz < 16; lz++) {
                            int wz = baseZ + lz;
                            if (Math.abs(wz - center.getZ()) > r) continue;
                            for (int lx = 0; lx < 16; lx++) {
                                int wx = baseX + lx;
                                if (Math.abs(wx - center.getX()) > r) continue;
                                BlockState state = sec.getBlockState(lx, ly, lz);
                                if (state.isAir() || !io.github.amcp.ModpackRegistryAdapter.isFastNotableBlock(state)) {
                                    continue;
                                }
                                cursor.set(wx, wy, wz);
                                if (seen.contains(cursor)) continue;
                                if (++raycasts > maxRaycasts) {
                                    break chunkLoop;
                                }
                                if (!Visibility.blockVisible(bot, cursor)) continue;
                                BlockPos imm = cursor.immutable();
                                seen.add(imm);
                                candidates.add(new NotableBlock(
                                        blockId(state.getBlock()),
                                        imm,
                                        Math.sqrt(bot.distanceToSqr(Vec3.atCenterOf(imm))),
                                        bearing(bot.position(), Vec3.atCenterOf(imm))
                                ));
                            }
                        }
                    }
                }
            }
        }
        if (candidates.size() <= 1) {
            return List.copyOf(candidates);
        }
        candidates.sort(java.util.Comparator.comparingDouble(NotableBlock::distance));
        List<NotableBlock> notable = new ArrayList<>(Math.min(20, candidates.size()));
        Set<BlockPos> pickedPos = new HashSet<>();
        java.util.Map<String, Integer> perTypeCount = new java.util.HashMap<>();

        pickNotableQuota(candidates, 6, 2, 20, nb -> !isOreBlockId(nb.block()) && !isLogBlockId(nb.block()),
                notable, pickedPos, perTypeCount);
        pickNotableQuota(candidates, 8, 2, 20, nb -> isOreBlockId(nb.block()),
                notable, pickedPos, perTypeCount);
        pickNotableQuota(candidates, 4, 2, 20, nb -> isLogBlockId(nb.block()),
                notable, pickedPos, perTypeCount);
        pickNotableQuota(candidates, 20, 3, 20, nb -> true,
                notable, pickedPos, perTypeCount);

        notable.sort(java.util.Comparator.comparingDouble(NotableBlock::distance));
        return List.copyOf(notable);
    }

    private static void pickNotableQuota(List<NotableBlock> candidates, int categoryCap, int perTypeCap,
                                         int totalCap, java.util.function.Predicate<NotableBlock> filter,
                                         List<NotableBlock> out, Set<BlockPos> pickedPos,
                                         java.util.Map<String, Integer> perTypeCount) {
        int pickedInCategory = 0;
        for (NotableBlock nb : candidates) {
            if (out.size() >= totalCap || pickedInCategory >= categoryCap) break;
            if (pickedPos.contains(nb.pos()) || !filter.test(nb)) continue;
            int countForId = perTypeCount.getOrDefault(nb.block(), 0);
            if (countForId >= perTypeCap) continue;
            perTypeCount.put(nb.block(), countForId + 1);
            pickedPos.add(nb.pos());
            out.add(nb);
            pickedInCategory++;
        }
    }

    private static boolean isOreBlockId(String blockId) {
        ResourceLocation rl = ResourceLocation.tryParse(blockId);
        if (rl == null) return false;
        net.minecraft.world.level.block.Block b = BuiltInRegistries.BLOCK.getOptional(rl).orElse(null);
        return b != null && io.github.amcp.ModpackRegistryAdapter.isOreBlock(b.defaultBlockState());
    }

    private static boolean isLogBlockId(String blockId) {
        ResourceLocation rl = ResourceLocation.tryParse(blockId);
        if (rl == null) return false;
        net.minecraft.world.level.block.Block b = BuiltInRegistries.BLOCK.getOptional(rl).orElse(null);
        return b != null && io.github.amcp.ModpackRegistryAdapter.isLogBlock(b.defaultBlockState());
    }

    private static String blockId(net.minecraft.world.level.block.Block block) {
        return BLOCK_IDS.computeIfAbsent(block,
                b -> BuiltInRegistries.BLOCK.getKey(b).toString());
    }

    private static String bearing(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        if (Math.abs(dx) < 0.5 && Math.abs(dz) < 0.5) return "here";
        String[] dirs = {"north", "north-east", "east", "south-east",
                "south", "south-west", "west", "north-west"};
        int index = (int) Math.round(Math.atan2(dx, -dz) / (Math.PI / 4.0));
        return dirs[Math.floorMod(index, dirs.length)];
    }
}
