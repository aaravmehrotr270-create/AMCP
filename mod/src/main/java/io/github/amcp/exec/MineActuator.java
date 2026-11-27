package io.github.amcp.exec;

import com.player2.playerengine.PlayerEngineController;
import com.player2.playerengine.automaton.api.utils.Rotation;
import com.player2.playerengine.automaton.api.utils.RotationUtils;
import com.player2.playerengine.automaton.behavior.LookBehavior;
import com.player2.playerengine.tasks.base.Task;
import io.github.amcp.BodyLook;
import io.github.amcp.BodyResourceLock;
import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;
import io.github.amcp.InventoryPolicy;
import io.github.amcp.MaterialHighlightEngine;
import io.github.amcp.ModpackRegistryAdapter;
import io.github.amcp.PuppetDriver;
import io.github.amcp.SafetyGovernor;
import io.github.amcp.ServerPlayerInteractionManager;
import io.github.amcp.ServerPlayerInventory;
import io.github.amcp.TerrainSafetyProbe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Kind.MINE: item collection (TaskCatalogue + MaterialHighlightEngine modpack fallback),
 * drop pickup, single-block breaking ({@code mine_block}), vein/cluster mining
 * ({@code mine_vein}), and bounded volume digging ({@code dig_area}, <= 5x5x5 top-down).
 * Success is always a world fact.
 */
public final class MineActuator implements Actuator {
    static final int STALL_NO_MOVE_TICKS = 240;
    static final int STALL_NO_GAIN_TICKS = 700;
    static final int POWDER_SNOW_ABORT_TICKS = 80;
    private static final double BLOCK_REACH_SQR = 22.0;
    private static final double BREAK_REACH_HYSTERESIS_SQR = 25.0;
    private static final int BREAK_LOS_GRACE_TICKS = 8;
    private static final int SWING_INTERVAL_TICKS = 4;
    private static final int SINGLE_BLOCK_TIMEOUT_TICKS = 200;
    private static final int MAX_AREA_AXIS = 5;
    private static final int DEFAULT_VEIN_MAX = 16;
    private static final int HARD_VEIN_MAX = 32;
    private static final int MAX_OCCLUDERS_PER_TARGET = 6;
    private static final int APPROACH_GOAL_RETRY_TICKS = 25;
    private static final long MINING_TORCH_INTERVAL_TICKS = 60L;
    private static final String MAINHAND_OWNER = "mine.block";

    private enum Mode {
        COLLECT,
        RADAR_COLLECT,
        PICKUP,
        MINE_BLOCK,
        MINE_VEIN,
        DIG_AREA
    }

    private enum StepOutcome {
        IN_PROGRESS,
        BROKEN,
        ALREADY_EMPTY,
        UNBREAKABLE,
        STALLED,
        DENIED
    }

    private final CharacterContext owner;

    private Intent current;
    private Mode mode = Mode.COLLECT;
    private Task task;
    private String item;
    private ModpackRegistryAdapter.TargetSpec radarSpec;
    private int target;
    private int pickupRadius = 16;
    private final int[] pickupState = new int[]{-1, 0};
    private int postTargetReclaimTicks;
    private int fullInventoryTicks;
    private int startCount;
    private int lastCount;
    private Vec3 lastProgressPos;
    private int noMoveTicks;
    private int noGainTicks;
    private int powderSnowTicks;

    // Fine-grained block breaking & dig_area / radar_collect state
    private BlockPos singleTargetPos;
    private String singleTargetBlockName = "";
    private final Deque<BlockPos> areaQueue = new ArrayDeque<>();
    private final Deque<BlockPos> veinQueue = new ArrayDeque<>();
    private final Set<BlockPos> veinVisited = new HashSet<>();
    private BlockPos veinSeedPos;
    private Block veinSeedBlock;
    private int veinMaxBlocks = DEFAULT_VEIN_MAX;
    private String veinStopReason = "";
    private long nextMiningTorchTick;
    private int dugCount;
    private int skippedCount;
    private int uncollectedDrops;
    private boolean areaClamped;
    private BlockPos activeBreakPos;
    private float breakProgress;
    private int breakSwingTicks;
    private int breakGraceTicks;
    private int blockMoveStallTicks;
    private int blockTotalTicks;
    private double bestTargetDistSq = Double.MAX_VALUE;
    private int nextApproachGoalTick;
    private int approachRetries;
    private int occludersBroken;
    private Vec3 lastApproachPos;
    private int savedHotbarSlot = -1;

    private IntentResult result;

    public MineActuator(CharacterContext owner) {
        this.owner = owner;
    }

    @Override
    public Intent.Kind kind() {
        return Intent.Kind.MINE;
    }

    /** True while MineActuator is actively holding position and breaking a block. */
    public boolean isActivelyBreakingBlock() {
        return current != null && activeBreakPos != null;
    }

    @Override
    public void start(Intent intent) {
        reset();
        current = intent;
        item = WorkSupport.stringArg(intent, "item");
        target = WorkSupport.intArg(intent, "target", WorkSupport.intArg(intent, "count", 1));
        String op = WorkSupport.stringArg(intent, "op");
        boolean isPickup = item == null && (intent.args().containsKey("radius")
                || "mind.pickup".equals(intent.source()));
        pickupRadius = Math.max(4, Math.min(WorkSupport.intArg(intent, "radius", 16), 32));

        PuppetDriver driver = owner.driver();
        if (driver == null) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        ServerPlayer body = owner.body();

        if ("mine_block".equals(op)) {
            startMineBlock(intent, driver, body);
            return;
        }
        if ("mine_vein".equals(op)) {
            startMineVein(intent, driver, body);
            return;
        }
        if ("dig_area".equals(op)) {
            startDigArea(intent, driver, body);
            return;
        }
        if (isPickup) {
            mode = Mode.PICKUP;
            if (body != null && InventoryPolicy.freeMainSlots(body) == 0) {
                boolean canMergeAny = body.level() instanceof ServerLevel sl
                        && !sl.getEntitiesOfClass(ItemEntity.class, body.getBoundingBox().inflate(pickupRadius),
                                e -> e.isAlive() && InventoryPolicy.shouldCollectDrop(body, e)).isEmpty();
                if (!canMergeAny) {
                    if ("java.drops".equals(intent.source())) {
                        result = IntentResult.succeeded(intent, "cleared");
                        return;
                    }
                    String nonEssential = InventoryPolicy.summarizeNonEssentialStacks(
                            body, java.util.Set.of());
                    result = IntentResult.failed(intent, "INVENTORY_FULL (kept tools & food; free non-essential slots: "
                            + (nonEssential.isEmpty() ? "backpack full" : nonEssential) + ")");
                    return;
                }
            }
            driver.allowWork(true);
            return;
        }

        mode = Mode.COLLECT;
        PlayerEngineController controller = owner.controller();
        if (controller == null || item == null) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        int haveAtStart = countTargetItems(body, driver, item, null);
        startCount = Math.max(0, haveAtStart);
        lastCount = startCount;
        lastProgressPos = body != null ? body.position() : null;
        if (body != null
                && !InventoryPolicy.hasRoomForCollection(
                        body, item, Math.max(1, target - haveAtStart))) {
            String nonEssential = InventoryPolicy.summarizeNonEssentialStacks(
                    body, java.util.Set.of(item));
            result = IntentResult.failed(intent, "INVENTORY_FULL (kept tools & food; store non-essential items first: "
                    + (nonEssential.isEmpty() ? "backpack full" : nonEssential) + ")");
            return;
        }
        MaterialHighlightEngine radar = owner.highlightEngine();
        ModpackTagFallback fallback = findModpackTagFallbackIfNeeded(body, radar, item);
        if (fallback != null) {
            int wantIncrement = Math.max(1, WorkSupport.intArg(intent, "count", Math.max(1, target - haveAtStart)));
            item = fallback.canonicalItem();
            radarSpec = fallback.spec();
            mode = Mode.RADAR_COLLECT;
            startCount = countTargetItems(body, driver, item, radarSpec);
            lastCount = startCount;
            target = targetCount(startCount, wantIncrement);
            singleTargetPos = fallback.nearestPos();
            driver.allowWork(true);
            return;
        }
        try {
            task = com.player2.playerengine.TaskCatalogue.getItemTask(item, target);
        } catch (RuntimeException error) {
            io.github.amcp.AMCP.LOG.debug("[AMCP] TaskCatalogue lookup unavailable for '{}': {}", item, error.toString());
            task = null;
        }
        if (task != null) {
            driver.allowWork(true);
            controller.getUserTaskChain().runTaskReplacing(controller, task, () -> { });
            return;
        }

        // Modpack / unlisted item fallback: MaterialHighlightEngine block radar + direct break/pickup
        radarSpec = ModpackRegistryAdapter.resolveTargetSpec(item);
        BlockPos hit = (radar != null && body != null) ? radar.nearestBlockHit(body, item) : null;
        ItemEntity dropHit = (body != null && body.level() instanceof ServerLevel sl)
                ? findNearestMatchingDrop(body, sl, 16, radarSpec)
                : null;
        if (hit == null && dropHit == null) {
            result = IntentResult.failed(intent, "NO_TARGET");
            return;
        }
        mode = Mode.RADAR_COLLECT;
        startCount = countTargetItems(body, driver, item, radarSpec);
        lastCount = startCount;
        singleTargetPos = hit;
        driver.allowWork(true);
    }

    private record ModpackTagFallback(String canonicalItem, ModpackRegistryAdapter.TargetSpec spec, BlockPos nearestPos) {
    }

    private ModpackTagFallback findModpackTagFallbackIfNeeded(ServerPlayer body, MaterialHighlightEngine radar, String rawItem) {
        if (body == null || radar == null || rawItem == null || owner.building()) return null;
        String lower = rawItem.strip().toLowerCase(java.util.Locale.ROOT);
        if ("log".equals(lower) || "logs".equals(lower) || "wood".equals(lower)
                || "#minecraft:logs".equals(lower) || "原木".equals(lower) || "木头".equals(lower)) {
            BlockPos anyLog = radar.nearestBlockHit(body, "#minecraft:logs");
            if (isNonVanillaBlockAt(body, anyLog)) {
                return new ModpackTagFallback("#minecraft:logs", ModpackRegistryAdapter.resolveTargetSpec("#minecraft:logs"), anyLog);
            }
            return null;
        }
        if ("oak_log".equals(lower) || "minecraft:oak_log".equals(lower)) {
            BlockPos oakHit = radar.nearestBlockHit(body, "minecraft:oak_log");
            if (oakHit != null) {
                return null;
            }
            BlockPos anyLog = radar.nearestBlockHit(body, "#minecraft:logs");
            if (anyLog != null) {
                return new ModpackTagFallback("#minecraft:logs", ModpackRegistryAdapter.resolveTargetSpec("#minecraft:logs"), anyLog);
            }
            return null;
        }

        ModpackRegistryAdapter.TargetSpec spec = ModpackRegistryAdapter.resolveTargetSpec(rawItem);
        if (spec.isEmpty()) return null;
        boolean oreLike = "ore".equals(lower) || "ores".equals(lower) || "#c:ores".equals(lower)
                || "#forge:ores".equals(lower) || "矿".equals(lower) || "矿石".equals(lower)
                || spec.blocks().stream().anyMatch(b -> ModpackRegistryAdapter.isOreBlock(b.defaultBlockState()));
        if (!oreLike) return null;

        BlockPos hit = radar.nearestBlockHit(body, spec.canonicalKey());
        if (hit == null) {
            hit = radar.nearestBlockHit(body, rawItem);
        }
        if (hit == null) return null;
        boolean genericOreQuery = "ore".equals(lower) || "ores".equals(lower)
                || "#c:ores".equals(lower) || "#forge:ores".equals(lower)
                || "矿".equals(lower) || "矿石".equals(lower);
        if (genericOreQuery || isNonVanillaBlockAt(body, hit)) {
            return new ModpackTagFallback(spec.canonicalKey(), spec, hit);
        }
        return null;
    }

    private static boolean isNonVanillaBlockAt(ServerPlayer body, BlockPos pos) {
        if (pos == null || !(body.level() instanceof ServerLevel sl) || !sl.isLoaded(pos)) return false;
        Block b = sl.getBlockState(pos).getBlock();
        return !"minecraft".equals(BuiltInRegistries.BLOCK.getKey(b).getNamespace());
    }

    private void startMineBlock(Intent intent, PuppetDriver driver, ServerPlayer body) {
        mode = Mode.MINE_BLOCK;
        if (body == null || !(body.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        if (!intent.args().containsKey("x") || !intent.args().containsKey("y") || !intent.args().containsKey("z")) {
            result = IntentResult.failed(intent, "INVALID_ARGS");
            return;
        }
        singleTargetPos = new BlockPos(
                WorkSupport.intArg(intent, "x", 0),
                WorkSupport.intArg(intent, "y", 0),
                WorkSupport.intArg(intent, "z", 0));
        if (!level.isLoaded(singleTargetPos)) {
            result = IntentResult.failed(intent, "CHUNK_UNLOADED");
            return;
        }
        BlockState state = level.getBlockState(singleTargetPos);
        if (isEmptyOrLiquid(state)) {
            result = IntentResult.succeeded(intent, "already_empty " + singleTargetPos.toShortString());
            return;
        }
        if (state.getDestroySpeed(level, singleTargetPos) < 0.0f) {
            result = IntentResult.failed(intent, "UNBREAKABLE: " + BuiltInRegistries.BLOCK.getKey(state.getBlock()));
            return;
        }
        String unsafe = TerrainSafetyProbe.isUnsafeToBreak(level, singleTargetPos, body);
        if (unsafe != null) {
            result = IntentResult.failed(intent, "STOPPED_UNSAFE: " + unsafe
                    + " at " + singleTargetPos.toShortString());
            return;
        }
        singleTargetBlockName = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        driver.allowWork(true);
    }

    private void startMineVein(Intent intent, PuppetDriver driver, ServerPlayer body) {
        mode = Mode.MINE_VEIN;
        if (body == null || !(body.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        if (!intent.args().containsKey("x") || !intent.args().containsKey("y") || !intent.args().containsKey("z")) {
            result = IntentResult.failed(intent, "INVALID_ARGS");
            return;
        }
        veinSeedPos = new BlockPos(
                WorkSupport.intArg(intent, "x", 0),
                WorkSupport.intArg(intent, "y", 0),
                WorkSupport.intArg(intent, "z", 0));
        veinMaxBlocks = Math.max(1, Math.min(WorkSupport.intArg(intent, "maxBlocks", DEFAULT_VEIN_MAX), HARD_VEIN_MAX));
        if (!level.isLoaded(veinSeedPos)) {
            result = IntentResult.failed(intent, "CHUNK_UNLOADED");
            return;
        }
        BlockState state = level.getBlockState(veinSeedPos);
        if (isEmptyOrLiquid(state)) {
            result = IntentResult.succeeded(intent, "already_empty " + veinSeedPos.toShortString());
            return;
        }
        if (state.getDestroySpeed(level, veinSeedPos) < 0.0f) {
            result = IntentResult.failed(intent, "UNBREAKABLE: " + BuiltInRegistries.BLOCK.getKey(state.getBlock()));
            return;
        }
        String unsafe = TerrainSafetyProbe.isUnsafeToBreak(level, veinSeedPos, body);
        if (unsafe != null) {
            result = IntentResult.failed(intent, "STOPPED_UNSAFE: " + unsafe
                    + " at " + veinSeedPos.toShortString() + darkHint(body, level));
            return;
        }
        veinSeedBlock = state.getBlock();
        veinVisited.add(veinSeedPos);
        veinQueue.add(veinSeedPos);
        driver.allowWork(true);
    }

    private void startDigArea(Intent intent, PuppetDriver driver, ServerPlayer body) {
        mode = Mode.DIG_AREA;
        if (body == null || !(body.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        if (!intent.args().containsKey("x1") || !intent.args().containsKey("y1") || !intent.args().containsKey("z1")
                || !intent.args().containsKey("x2") || !intent.args().containsKey("y2") || !intent.args().containsKey("z2")) {
            result = IntentResult.failed(intent, "INVALID_ARGS");
            return;
        }
        int x1 = WorkSupport.intArg(intent, "x1", 0);
        int y1 = WorkSupport.intArg(intent, "y1", 0);
        int z1 = WorkSupport.intArg(intent, "z1", 0);
        int x2 = WorkSupport.intArg(intent, "x2", 0);
        int y2 = WorkSupport.intArg(intent, "y2", 0);
        int z2 = WorkSupport.intArg(intent, "z2", 0);

        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minY = Math.max(level.getMinBuildHeight(), Math.min(y1, y2));
        int maxY = Math.min(level.getMaxBuildHeight() - 1, Math.max(y1, y2));
        int minZ = Math.min(z1, z2);
        int maxZ = Math.max(z1, z2);

        if (maxX - minX + 1 > MAX_AREA_AXIS) {
            maxX = minX + MAX_AREA_AXIS - 1;
            areaClamped = true;
        }
        if (maxY - minY + 1 > MAX_AREA_AXIS) {
            maxY = minY + MAX_AREA_AXIS - 1;
            areaClamped = true;
        }
        if (maxZ - minZ + 1 > MAX_AREA_AXIS) {
            maxZ = minZ + MAX_AREA_AXIS - 1;
            areaClamped = true;
        }

        BlockPos botPos = body.blockPosition();
        for (int y = maxY; y >= minY; y--) {
            List<BlockPos> layer = new ArrayList<>();
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.isLoaded(pos)) continue;
                    BlockState state = level.getBlockState(pos);
                    if (isEmptyOrLiquid(state)) continue;
                    if (state.getDestroySpeed(level, pos) < 0.0f) {
                        skippedCount++;
                        continue;
                    }
                    layer.add(pos);
                }
            }
            layer.sort(Comparator.comparingDouble(p -> p.distSqr(botPos)));
            areaQueue.addAll(layer);
        }
        if (areaQueue.isEmpty()) {
            result = IntentResult.succeeded(intent, "dig_area already_clear (skipped=" + skippedCount + ")");
            return;
        }
        driver.allowWork(true);
    }

    @Override
    public Status tick() {
        Intent intent = current;
        if (intent == null || result != null) return Status.FINISHED;
        if (!owner.arbiter().isActive(intent.id())) return Status.FINISHED;
        switch (mode) {
            case PICKUP -> {
                tickPickup(intent);
                return finishIfResolved();
            }
            case MINE_BLOCK -> {
                tickMineBlock(intent);
                return finishIfResolved();
            }
            case MINE_VEIN -> {
                tickMineVein(intent);
                return finishIfResolved();
            }
            case DIG_AREA -> {
                tickDigArea(intent);
                return finishIfResolved();
            }
            case RADAR_COLLECT -> {
                tickRadarCollect(intent);
                return finishIfResolved();
            }
            case COLLECT -> {
                return tickCollect(intent);
            }
        }
        return Status.FINISHED;
    }

    private Status finishIfResolved() {
        if (result != null) {
            cleanupBreaking();
            return Status.FINISHED;
        }
        return Status.RUNNING;
    }

    private Status tickCollect(Intent intent) {
        PuppetDriver driver = owner.driver();
        if (driver == null) {
            result = IntentResult.failed(intent, "NOT_READY");
            return Status.FINISHED;
        }
        int have = driver.countItem(item);
        PlayerEngineController controller = owner.controller();
        if (have >= target) {
            boolean reclaiming = task != null && !task.isFinished()
                    && controller != null
                    && controller.getUserTaskChain().hasActiveNonIdleUserTask()
                    && postTargetReclaimTicks < 160;
            if (reclaiming) {
                postTargetReclaimTicks++;
                return Status.RUNNING;
            }
            result = IntentResult.succeeded(intent, "have=" + have + ", wanted=" + target);
            return Status.FINISHED;
        }
        boolean stillRunning = controller != null
                && controller.getUserTaskChain().hasActiveNonIdleUserTask();
        ServerPlayer body = owner.body();
        if (body != null
                && InventoryPolicy.freeMainSlots(body) == 0
                && !InventoryPolicy.hasRoomForCollection(body, item, 1)) {
            if (++fullInventoryTicks >= 20) {
                cancelTaskCleanly(controller);
                String nonEssential = InventoryPolicy.summarizeNonEssentialStacks(
                        body, item == null ? java.util.Set.of() : java.util.Set.of(item));
                result = IntentResult.failed(intent, "INVENTORY_FULL (kept tools & food; have=" + have
                        + ", wanted=" + target + ", store surplus: "
                        + (nonEssential.isEmpty() ? "backpack full" : nonEssential) + ")");
                return Status.FINISHED;
            }
        } else {
            fullInventoryTicks = 0;
        }

        if (have > lastCount) {
            lastCount = have;
            noGainTicks = 0;
            noMoveTicks = 0;
            powderSnowTicks = 0;
            if (body != null) lastProgressPos = body.position();
        } else {
            noGainTicks++;
            if (body != null) {
                if (body.isInPowderSnow) {
                    powderSnowTicks++;
                } else {
                    powderSnowTicks = 0;
                }
                Vec3 pos = body.position();
                if (driver.isMining()
                        || (lastProgressPos != null && pos.distanceToSqr(lastProgressPos) >= 2.25)) {
                    lastProgressPos = pos;
                    noMoveTicks = 0;
                } else {
                    if (lastProgressPos == null) lastProgressPos = pos;
                    noMoveTicks++;
                }
            }
        }

        if (powderSnowTicks >= POWDER_SNOW_ABORT_TICKS) {
            cancelTaskCleanly(controller);
            result = quantityResult(intent, have, target, "STUCK_IN_POWDER_SNOW | " + locationDiagnostics(body, have));
            return Status.FINISHED;
        }
        if (noMoveTicks >= STALL_NO_MOVE_TICKS) {
            cancelTaskCleanly(controller);
            result = quantityResult(intent, have, target, "STALLED_NO_MOVEMENT | " + locationDiagnostics(body, have));
            return Status.FINISHED;
        }
        if (noGainTicks >= STALL_NO_GAIN_TICKS) {
            cancelTaskCleanly(controller);
            result = quantityResult(intent, have, target, "NO_PROGRESS_35S | " + locationDiagnostics(body, have));
            return Status.FINISHED;
        }

        if (!stillRunning) {
            String detail = WorkSupport.describeTaskShortfall(controller, task, item);
            String diag = locationDiagnostics(body, have);
            String combined = (detail == null || detail.isBlank()) ? diag : detail + " | " + diag;
            result = quantityResult(intent, have, target, combined);
            return Status.FINISHED;
        }
        return Status.RUNNING;
    }

    private void tickMineBlock(Intent intent) {
        ServerPlayer bot = owner.body();
        PuppetDriver driver = owner.driver();
        if (bot == null || driver == null || !(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        String unsafe = TerrainSafetyProbe.isUnsafeToBreak(level, singleTargetPos, bot);
        if (unsafe != null) {
            result = IntentResult.failed(intent, "STOPPED_UNSAFE: " + unsafe
                    + " at " + singleTargetPos.toShortString() + darkHint(bot, level));
            return;
        }
        StepOutcome outcome = stepApproachAndBreak(bot, driver, level, singleTargetPos, SINGLE_BLOCK_TIMEOUT_TICKS);
        switch (outcome) {
            case IN_PROGRESS -> { }
            case BROKEN -> {
                tryPlaceMiningTorch(bot, level);
                String dropWarn = uncollectedDrops > 0
                        ? " (⚠ 背包已满，有 " + uncollectedDrops + " 处掉落物留在地面，请先存背囊/箱子后 pickup)"
                        : "";
                result = IntentResult.succeeded(intent,
                        "mined " + singleTargetPos.toShortString() + " (" + singleTargetBlockName + ")"
                                + darkHint(bot, level) + dropWarn);
            }
            case ALREADY_EMPTY -> result = IntentResult.succeeded(intent,
                    "already_empty " + singleTargetPos.toShortString());
            case UNBREAKABLE -> result = IntentResult.failed(intent,
                    "UNBREAKABLE: " + singleTargetPos.toShortString());
            case STALLED -> result = IntentResult.failed(intent,
                    "UNREACHABLE: " + singleTargetPos.toShortString());
            case DENIED -> result = IntentResult.failed(intent,
                    "BREAK_DENIED: " + singleTargetPos.toShortString());
        }
    }

    private void tickMineVein(Intent intent) {
        ServerPlayer bot = owner.body();
        PuppetDriver driver = owner.driver();
        if (bot == null || driver == null || !(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        while (!veinQueue.isEmpty() && dugCount < veinMaxBlocks) {
            BlockPos pos = veinQueue.peekFirst();
            if (!level.isLoaded(pos)) {
                skippedCount++;
                veinQueue.pollFirst();
                resetBlockBreakState();
                continue;
            }
            BlockState cur = level.getBlockState(pos);
            if (isEmptyOrLiquid(cur) || !isSameVeinBlock(veinSeedBlock, cur)) {
                veinQueue.pollFirst();
                resetBlockBreakState();
                continue;
            }
            String unsafe = TerrainSafetyProbe.isUnsafeToBreak(level, pos, bot);
            if (unsafe != null) {
                veinStopReason = unsafe + " (目标@" + pos.toShortString() + ")";
                skippedCount++;
                veinQueue.pollFirst();
                resetBlockBreakState();
                continue;
            }
            StepOutcome outcome = stepApproachAndBreak(bot, driver, level, pos, SINGLE_BLOCK_TIMEOUT_TICKS);
            switch (outcome) {
                case IN_PROGRESS -> {
                    return;
                }
                case BROKEN -> {
                    dugCount++;
                    veinQueue.pollFirst();
                    resetBlockBreakState();
                    expandVeinNeighbors(level, bot, pos);
                    tryPlaceMiningTorch(bot, level);
                }
                case ALREADY_EMPTY -> {
                    veinQueue.pollFirst();
                    resetBlockBreakState();
                }
                case UNBREAKABLE, STALLED, DENIED -> {
                    skippedCount++;
                    veinQueue.pollFirst();
                    resetBlockBreakState();
                }
            }
            if (dugCount >= veinMaxBlocks) break;
        }
        String hint = darkHint(bot, level);
        String dropWarn = uncollectedDrops > 0
                ? " (⚠ 背包已满，有 " + uncollectedDrops + " 处掉落物留在地面，请先存背囊/箱子后 pickup)"
                : "";
        if (!veinStopReason.isEmpty()) {
            if (dugCount == 0) {
                result = IntentResult.failed(intent, "STOPPED_UNSAFE: " + veinStopReason + hint);
            } else {
                result = IntentResult.partial(intent, dugCount, veinMaxBlocks,
                        "dug=" + dugCount + ", 已安全跳过危险方块: " + veinStopReason + hint + dropWarn);
            }
        } else if (dugCount == 0 && skippedCount > 0) {
            result = IntentResult.failed(intent,
                    "UNREACHABLE: 矿脉起点无法到达或被跳过 (skipped=" + skippedCount + ")" + hint);
        } else {
            result = IntentResult.succeeded(intent,
                    "mine_vein dug=" + dugCount + (skippedCount > 0 ? ", skipped=" + skippedCount : "") + hint + dropWarn);
        }
    }

    private void expandVeinNeighbors(ServerLevel level, ServerPlayer bot, BlockPos brokenPos) {
        if (veinVisited.size() >= veinMaxBlocks * 2 || veinSeedPos == null || veinSeedBlock == null) return;
        List<BlockPos> found = new ArrayList<>();
        BlockPos botPos = bot.blockPosition();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    BlockPos nb = brokenPos.offset(dx, dy, dz);
                    if (veinVisited.contains(nb)) continue;
                    int manhattan = Math.abs(nb.getX() - veinSeedPos.getX())
                            + Math.abs(nb.getY() - veinSeedPos.getY())
                            + Math.abs(nb.getZ() - veinSeedPos.getZ());
                    if (manhattan > 8 || !level.isLoaded(nb)) continue;
                    BlockState state = level.getBlockState(nb);
                    if (isSameVeinBlock(veinSeedBlock, state)) {
                        veinVisited.add(nb);
                        found.add(nb);
                    }
                }
            }
        }
        found.sort(Comparator.comparingDouble(p -> p.distSqr(botPos)));
        for (BlockPos nb : found) {
            veinQueue.addLast(nb);
        }
    }

    private static boolean isSameVeinBlock(Block seed, BlockState candidateState) {
        if (seed == null || candidateState == null || candidateState.isAir()) return false;
        Block candidate = candidateState.getBlock();
        if (candidate == seed) return true;
        String seedPath = BuiltInRegistries.BLOCK.getKey(seed).getPath();
        String candPath = BuiltInRegistries.BLOCK.getKey(candidate).getPath();
        if (seedPath.endsWith("_ore") && candPath.endsWith("_ore")) {
            return normalizeOrePath(seedPath).equals(normalizeOrePath(candPath));
        }
        return seed.defaultBlockState().is(BlockTags.LOGS) && candidateState.is(BlockTags.LOGS)
                && normalizeLogPath(seedPath).equals(normalizeLogPath(candPath));
    }

    private static String normalizeOrePath(String path) {
        return path.startsWith("deepslate_") ? path.substring("deepslate_".length()) : path;
    }

    private static String normalizeLogPath(String path) {
        return path.startsWith("stripped_") ? path.substring("stripped_".length()) : path;
    }

    private void tryPlaceMiningTorch(ServerPlayer bot, ServerLevel level) {
        if (bot == null || level == null || !bot.onGround()) return;
        if (bot.tickCount < nextMiningTorchTick) return;
        BlockPos feet = bot.blockPosition();
        if (level.canSeeSky(feet)) return;
        if (level.getBrightness(LightLayer.BLOCK, feet) > 2) return;
        var feetState = level.getBlockState(feet);
        if (!feetState.canBeReplaced() || !feetState.getFluidState().isEmpty()) return;
        BlockPos below = feet.below();
        if (!level.isLoaded(below) || !level.getBlockState(below).blocksMotion()) return;
        if (!Blocks.TORCH.defaultBlockState().canSurvive(level, feet)) return;

        var inv = bot.getInventory();
        int torchSlot = -1;
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).is(Items.TORCH)) {
                torchSlot = i;
                break;
            }
        }
        if (torchSlot < 0) return;

        BodyResourceLock lock = owner.resourceLock();
        boolean acquired = lock == null || lock.isHeldBy(BodyResourceLock.Slot.MAINHAND, MAINHAND_OWNER)
                || lock.tryAcquire(BodyResourceLock.Slot.MAINHAND, MAINHAND_OWNER, BodyResourceLock.PRIORITY_INTENT);
        if (!acquired) return;

        int prevSelected = inv.selected;
        boolean swapped = false;
        int swapHotbar = prevSelected;
        try {
            if (torchSlot < 9) {
                inv.selected = torchSlot;
            } else {
                swapHotbar = findSafeHotbarSlot(inv);
                ItemStack prev = inv.getItem(swapHotbar);
                inv.setItem(swapHotbar, inv.getItem(torchSlot));
                inv.setItem(torchSlot, prev);
                inv.selected = swapHotbar;
                swapped = true;
            }
            Vec3 hitVec = Vec3.atCenterOf(below).add(0.0, 0.5, 0.0);
            BodyLook.smoothLook(bot, hitVec);
            bot.swing(InteractionHand.MAIN_HAND, true);
            BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, below, false);
            InteractionResult res = bot.gameMode.useItemOn(bot, level, bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
            if (res.consumesAction() || level.getBlockState(feet).is(Blocks.TORCH)) {
                nextMiningTorchTick = bot.tickCount + MINING_TORCH_INTERVAL_TICKS;
                io.github.amcp.AMCP.LOG.info("[AMCP] mining torch placed at {}", feet.toShortString());
            }
        } finally {
            if (swapped) {
                ItemStack cur = inv.getItem(swapHotbar);
                inv.setItem(swapHotbar, inv.getItem(torchSlot));
                inv.setItem(torchSlot, cur);
            }
            inv.selected = prevSelected;
            ServerPlayerInventory.of(bot);
            if (lock != null) {
                lock.release(BodyResourceLock.Slot.MAINHAND, MAINHAND_OWNER);
            }
        }
    }

    private static String darkHint(ServerPlayer bot, ServerLevel level) {
        if (bot == null || level == null) return "";
        BlockPos feet = bot.blockPosition();
        if (level.canSeeSky(feet)) return "";
        if (level.getMaxLocalRawBrightness(feet) > 0) return "";
        int torches = bot.getInventory().countItem(Items.TORCH) + bot.getInventory().countItem(Items.SOUL_TORCH);
        return torches == 0 ? " (提示: 当前区域光照=0且背包无火把)" : "";
    }

    private void tickDigArea(Intent intent) {
        ServerPlayer bot = owner.body();
        PuppetDriver driver = owner.driver();
        if (bot == null || driver == null || !(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        if (areaQueue.isEmpty()) {
            String suffix = areaClamped ? " (clamped<=5x5x5)" : "";
            result = IntentResult.succeeded(intent,
                    "dig_area dug=" + dugCount + ", skipped=" + skippedCount + suffix);
            return;
        }
        BlockPos pos = areaQueue.peekFirst();
        StepOutcome outcome = stepApproachAndBreak(bot, driver, level, pos, 160);
        switch (outcome) {
            case IN_PROGRESS -> { }
            case BROKEN -> {
                dugCount++;
                areaQueue.pollFirst();
                resetBlockBreakState();
            }
            case ALREADY_EMPTY -> {
                areaQueue.pollFirst();
                resetBlockBreakState();
            }
            case UNBREAKABLE, STALLED, DENIED -> {
                skippedCount++;
                areaQueue.pollFirst();
                resetBlockBreakState();
            }
        }
        if (areaQueue.isEmpty() && result == null) {
            String suffix = areaClamped ? " (clamped<=5x5x5)" : "";
            result = IntentResult.succeeded(intent,
                    "dig_area dug=" + dugCount + ", skipped=" + skippedCount + suffix);
        }
    }

    private void tickRadarCollect(Intent intent) {
        ServerPlayer bot = owner.body();
        PuppetDriver driver = owner.driver();
        if (bot == null || driver == null || !(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        int have = countTargetItems(bot, driver, item, radarSpec);
        if (have >= target) {
            result = IntentResult.succeeded(intent, "have=" + have + ", wanted=" + target);
            return;
        }
        if (InventoryPolicy.freeMainSlots(bot) == 0
                && !InventoryPolicy.hasRoomForCollection(bot, item, 1)) {
            if (++fullInventoryTicks >= 20) {
                String nonEssential = InventoryPolicy.summarizeNonEssentialStacks(
                        bot, item == null ? java.util.Set.of() : java.util.Set.of(item));
                result = IntentResult.failed(intent, "INVENTORY_FULL (kept tools & food; have=" + have
                        + ", wanted=" + target + ", store surplus: "
                        + (nonEssential.isEmpty() ? "backpack full" : nonEssential) + ")");
                return;
            }
        } else {
            fullInventoryTicks = 0;
        }

        if (have > lastCount) {
            lastCount = have;
            noGainTicks = 0;
        } else {
            noGainTicks++;
        }
        if (noGainTicks >= STALL_NO_GAIN_TICKS) {
            result = quantityResult(intent, have, target, "NO_PROGRESS_35S | " + locationDiagnostics(bot, have));
            return;
        }

        ItemEntity nearbyDrop = findNearestMatchingDrop(bot, level, 8, radarSpec);
        if (nearbyDrop != null) {
            double d2 = nearbyDrop.distanceToSqr(bot);
            if (d2 <= 2.25) {
                nearbyDrop.setNoPickUpDelay();
                nearbyDrop.playerTouch(bot);
                return;
            }
            if (!driver.isPathing() || noGainTicks % 15 == 1) {
                driver.goTo(nearbyDrop.getBlockX(), nearbyDrop.getBlockY(), nearbyDrop.getBlockZ(), 0);
            }
            return;
        }

        if (singleTargetPos == null) {
            MaterialHighlightEngine radar = owner.highlightEngine();
            singleTargetPos = radar != null ? radar.nearestBlockHit(bot, item) : null;
            if (singleTargetPos == null) {
                result = quantityResult(intent, have, target, "NO_TARGET_LEFT | " + locationDiagnostics(bot, have));
                return;
            }
        }

        StepOutcome outcome = stepApproachAndBreak(bot, driver, level, singleTargetPos, 180);
        if (outcome != StepOutcome.IN_PROGRESS) {
            singleTargetPos = null;
            resetBlockBreakState();
        }
    }

    private StepOutcome stepApproachAndBreak(
            ServerPlayer bot,
            PuppetDriver driver,
            ServerLevel level,
            BlockPos pos,
            int approachStallLimit) {
        if (pos == null || !level.isLoaded(pos)) {
            clearActiveBreakCrack(bot);
            return StepOutcome.STALLED;
        }
        BlockState state = level.getBlockState(pos);
        if (isEmptyOrLiquid(state)) {
            clearActiveBreakCrack(bot);
            invalidateHighlight(level, bot, pos);
            return StepOutcome.ALREADY_EMPTY;
        }
        if (state.getDestroySpeed(level, pos) < 0.0f) {
            clearActiveBreakCrack(bot);
            return StepOutcome.UNBREAKABLE;
        }
        blockTotalTicks++;
        Vec3 eye = bot.getEyePosition();
        Vec3 center = Vec3.atCenterOf(pos);
        double distSq = eye.distanceToSqr(center);
        boolean stableFooting = bot.onGround() || bot.isInWater() || bot.onClimbable();
        boolean alreadyBreaking = activeBreakPos != null;
        double effectiveReachSqr = alreadyBreaking ? BREAK_REACH_HYSTERESIS_SQR : BLOCK_REACH_SQR;

        if (distSq > effectiveReachSqr || (!stableFooting && !alreadyBreaking)) {
            if (distSq > effectiveReachSqr) {
                boolean briefRippleDrift = alreadyBreaking
                        && distSq <= BREAK_REACH_HYSTERESIS_SQR + 4.0
                        && ++breakGraceTicks <= BREAK_LOS_GRACE_TICKS;
                if (briefRippleDrift) {
                    aimAtBlock(bot, activeBreakPos, Vec3.atCenterOf(activeBreakPos));
                    return StepOutcome.IN_PROGRESS;
                }
                clearActiveBreakCrack(bot);
            }
            boolean physicallyMoving = driver.isPathing()
                    && (lastApproachPos == null || bot.position().distanceToSqr(lastApproachPos) >= 0.36);
            if ((stableFooting && distSq < bestTargetDistSq - 0.5) || physicallyMoving) {
                if (distSq < bestTargetDistSq) {
                    bestTargetDistSq = distSq;
                }
                if (physicallyMoving) {
                    lastApproachPos = bot.position();
                }
                blockMoveStallTicks = 0;
            } else {
                blockMoveStallTicks++;
            }
            if (blockMoveStallTicks >= approachStallLimit || blockTotalTicks >= approachStallLimit * 3) {
                clearActiveBreakCrack(bot);
                return StepOutcome.STALLED;
            }
            if (!isPathSearching(driver) && (lastApproachPos == null || (!driver.isPathing() && blockTotalTicks >= nextApproachGoalTick))) {
                boolean allowBuried = mode == Mode.MINE_BLOCK || mode == Mode.MINE_VEIN;
                issueApproachGoal(driver, level, pos, allowBuried);
            }
            return StepOutcome.IN_PROGRESS;
        }

        if (InventoryPolicy.freeMainSlots(bot) <= 1 && bot.containerMenu == bot.inventoryMenu) {
            io.github.amcp.ModpackPlayerBridge.autoStowSurplusToBackpack(bot, owner.protectedBuildItemIds());
        }

        BlockPos breakTarget = pos;
        BlockPos blocker = findLineOfSightBlocker(level, bot, pos);
        if (blocker != null) {
            if (activeBreakPos != null
                    && !blocker.equals(activeBreakPos)
                    && !isEmptyOrLiquid(level.getBlockState(activeBreakPos))
                    && eye.distanceToSqr(Vec3.atCenterOf(activeBreakPos)) <= BREAK_REACH_HYSTERESIS_SQR
                    && ++breakGraceTicks <= BREAK_LOS_GRACE_TICKS) {
                if (driver.baritone() != null && driver.baritone().getCustomGoalProcess().isActive()) {
                    driver.clearCustomGoal();
                }
                aimAtBlock(bot, activeBreakPos, Vec3.atCenterOf(activeBreakPos));
                return StepOutcome.IN_PROGRESS;
            }
            BlockState blockerState = level.getBlockState(blocker);
            boolean canBreakBlocker = (mode == Mode.MINE_BLOCK || mode == Mode.MINE_VEIN || mode == Mode.DIG_AREA)
                    && occludersBroken < MAX_OCCLUDERS_PER_TARGET
                    && !isEmptyOrLiquid(blockerState)
                    && eye.distanceToSqr(Vec3.atCenterOf(blocker)) <= BLOCK_REACH_SQR
                    && blockerState.getDestroySpeed(level, blocker) >= 0.0f
                    && !io.github.amcp.AmcpContainer.isAnyContainer(level, blocker)
                    && TerrainSafetyProbe.isUnsafeToBreak(level, blocker, bot) == null;
            if (canBreakBlocker) {
                breakTarget = blocker;
            } else {
                clearActiveBreakCrack(bot);
                blockMoveStallTicks++;
                if (blockMoveStallTicks >= approachStallLimit || blockTotalTicks >= approachStallLimit + 100) {
                    return StepOutcome.STALLED;
                }
                if (!isPathSearching(driver) && !driver.isPathing() && blockTotalTicks >= nextApproachGoalTick) {
                    issueApproachGoal(driver, level, pos, false);
                }
                return StepOutcome.IN_PROGRESS;
            }
        }

        // Within reach with clear line of sight: clear custom walk goal cleanly so body holds position while breaking.
        if (driver.baritone() != null && driver.baritone().getCustomGoalProcess().isActive()) {
            driver.clearCustomGoal();
        }
        if (stableFooting && distSq < bestTargetDistSq - 0.5) {
            bestTargetDistSq = distSq;
        }
        blockMoveStallTicks = 0;
        lastApproachPos = bot.position();

        BodyResourceLock lock = owner.resourceLock();
        if (lock != null && !lock.tryAcquire(
                BodyResourceLock.Slot.MAINHAND, MAINHAND_OWNER, BodyResourceLock.PRIORITY_INTENT)) {
            // Defer cleanly to higher-priority reflex (e.g., emergency food/MLG/combat).
            return StepOutcome.IN_PROGRESS;
        }

        BlockState targetState = level.getBlockState(breakTarget);
        if (isEmptyOrLiquid(targetState)) {
            clearActiveBreakCrack(bot);
            invalidateHighlight(level, bot, breakTarget);
            return breakTarget.equals(pos) ? StepOutcome.ALREADY_EMPTY : StepOutcome.IN_PROGRESS;
        }
        if (targetState.getDestroySpeed(level, breakTarget) < 0.0f) {
            clearActiveBreakCrack(bot);
            return StepOutcome.UNBREAKABLE;
        }
        Vec3 aimCenter = Vec3.atCenterOf(breakTarget);
        equipBestTool(bot, targetState);
        aimAtBlock(bot, breakTarget, aimCenter);

        if (!breakTarget.equals(activeBreakPos)) {
            clearActiveBreakCrack(bot);
            activeBreakPos = breakTarget.immutable();
            breakProgress = 0.0f;
            breakSwingTicks = 0;
        }
        breakGraceTicks = 0;

        breakSwingTicks++;
        int maxBreakTicks = (bot.isInWater() || bot.isEyeInFluid(net.minecraft.tags.FluidTags.WATER)) ? 600 : 300;
        if (breakSwingTicks > maxBreakTicks) {
            clearActiveBreakCrack(bot);
            return StepOutcome.STALLED;
        }
        if (breakSwingTicks % SWING_INTERVAL_TICKS == 1) {
            bot.swing(InteractionHand.MAIN_HAND, true);
            level.playSound(null, breakTarget, targetState.getSoundType().getHitSound(), SoundSource.BLOCKS,
                    0.25f, 0.5f + bot.getRandom().nextFloat() * 0.2f);
        }

        float delta = Math.max(0.02f, targetState.getDestroyProgress(bot, level, breakTarget));
        breakProgress += delta;
        if (breakProgress >= 1.0f) {
            level.destroyBlockProgress(bot.getId(), breakTarget, -1);
            boolean broken = bot.gameMode.destroyBlock(breakTarget);
            activeBreakPos = null;
            breakProgress = 0.0f;
            breakSwingTicks = 0;
            if (broken) {
                invalidateHighlight(level, bot, breakTarget);
                uncollectedDrops += ServerPlayerInteractionManager.collectDropsAt(level, breakTarget, bot);
                if (breakTarget.equals(pos)) {
                    return StepOutcome.BROKEN;
                }
                occludersBroken++;
                blockMoveStallTicks = 0;
                return StepOutcome.IN_PROGRESS;
            }
            if (isEmptyOrLiquid(level.getBlockState(breakTarget))) {
                invalidateHighlight(level, bot, breakTarget);
                return breakTarget.equals(pos) ? StepOutcome.BROKEN : StepOutcome.IN_PROGRESS;
            }
            return StepOutcome.DENIED;
        }

        int stage = Math.min(9, Math.max(0, (int) (breakProgress * 10.0f)));
        level.destroyBlockProgress(bot.getId(), breakTarget, stage);
        return StepOutcome.IN_PROGRESS;
    }

    private static BlockPos findLineOfSightBlocker(ServerLevel level, ServerPlayer bot, BlockPos targetPos) {
        Vec3 eye = bot.getEyePosition();
        Vec3 center = Vec3.atCenterOf(targetPos);
        BlockHitResult centerHit = level.clip(new ClipContext(
                eye, center, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
        if (centerHit.getType() == HitResult.Type.MISS || centerHit.getBlockPos().equals(targetPos)) {
            return null;
        }
        BlockPos firstBlocker = centerHit.getBlockPos().immutable();
        for (Direction dir : Direction.values()) {
            Vec3 facePoint = center.add(dir.getStepX() * 0.45, dir.getStepY() * 0.45, dir.getStepZ() * 0.45);
            if (facePoint.subtract(eye).dot(Vec3.atLowerCornerOf(dir.getNormal())) > 0.0) {
                continue;
            }
            BlockHitResult faceHit = level.clip(new ClipContext(
                    eye, facePoint, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
            if (faceHit.getType() == HitResult.Type.MISS || faceHit.getBlockPos().equals(targetPos)) {
                return null;
            }
        }
        return firstBlocker;
    }

    private static void aimAtBlock(ServerPlayer bot, BlockPos pos, Vec3 center) {
        var reachable = RotationUtils.reachable(bot, pos, 4.5);
        if (reachable.isPresent()) {
            LookBehavior.applyEntityRotation(bot, reachable.get().getYaw(), reachable.get().getPitch(), 0.0F, 0.0F);
            return;
        }
        Vec3 eye = bot.getEyePosition();
        double dx = center.x - eye.x;
        double dz = center.z - eye.z;
        if (dx * dx + dz * dz < 1.0e-4) {
            float pitch = pos.getY() >= bot.getBlockY() + 1 ? -75.0f : 75.0f;
            LookBehavior.applyEntityRotation(bot, bot.getYRot(), pitch, 0.0F, 0.0F);
        } else {
            Rotation aim = RotationUtils.calcRotationFromVec3d(
                    eye, center, new Rotation(bot.getYRot(), bot.getXRot()));
            LookBehavior.applyEntityRotation(bot, aim.getYaw(), aim.getPitch(), 0.0F, 0.0F);
        }
    }

    private void equipBestTool(ServerPlayer bot, BlockState state) {
        if (bot == null || state == null) return;
        var inv = bot.getInventory();
        if (savedHotbarSlot < 0) {
            savedHotbarSlot = inv.selected;
        }
        float currentScore = scoreTool(inv.getItem(inv.selected), state);
        int bestSlot = -1;
        float bestScore = currentScore;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack st = inv.getItem(slot);
            if (st.isEmpty()) continue;
            float score = scoreTool(st, state);
            if (score > bestScore + 0.01f) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        if (bestSlot < 0) return;
        if (bestSlot < 9) {
            inv.selected = bestSlot;
        } else {
            int dest = findSafeHotbarSlot(inv);
            ItemStack displaced = inv.getItem(dest);
            inv.setItem(dest, inv.getItem(bestSlot));
            inv.setItem(bestSlot, displaced);
            inv.selected = dest;
        }
        ServerPlayerInventory.of(bot);
    }

    private static float scoreTool(ItemStack stack, BlockState state) {
        if (stack == null || stack.isEmpty()) {
            return state.requiresCorrectToolForDrops() ? 0.0f : 1.0f;
        }
        float speed = stack.getDestroySpeed(state);
        boolean correct = !state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state);
        return (correct ? 100.0f : 0.0f) + speed;
    }

    private static int findSafeHotbarSlot(net.minecraft.world.entity.player.Inventory inv) {
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).isEmpty()) return i;
        }
        for (int i = 0; i < 9; i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem() != Items.WATER_BUCKET
                    && !ModpackRegistryAdapter.isEdibleFood(s)
                    && !ModpackRegistryAdapter.isToolOrWeapon(s)) {
                return i;
            }
        }
        return inv.selected;
    }

    private static int countTargetItems(ServerPlayer bot, PuppetDriver driver, String rawItem,
                                        ModpackRegistryAdapter.TargetSpec spec) {
        if (bot == null) return driver != null && rawItem != null ? driver.countItem(rawItem) : 0;
        if (spec != null && !spec.isEmpty()) {
            int total = 0;
            var inv = bot.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack st = inv.getItem(i);
                if (spec.matchesItem(st)) {
                    total += st.getCount();
                }
            }
            return total;
        }
        return driver != null && rawItem != null ? driver.countItem(rawItem) : 0;
    }

    private static ItemEntity findNearestMatchingDrop(ServerPlayer bot, ServerLevel level,
                                                      int radius, ModpackRegistryAdapter.TargetSpec spec) {
        if (bot == null || level == null || spec == null || spec.isEmpty()) return null;
        List<ItemEntity> drops = level.getEntitiesOfClass(
                ItemEntity.class,
                bot.getBoundingBox().inflate(radius),
                e -> e.isAlive() && spec.matchesItem(e.getItem()));
        ItemEntity nearest = null;
        double best = Double.MAX_VALUE;
        for (ItemEntity drop : drops) {
            double d = drop.distanceToSqr(bot);
            if (d < best) {
                best = d;
                nearest = drop;
            }
        }
        return nearest;
    }

    private static boolean isEmptyOrLiquid(BlockState state) {
        return state == null || state.isAir() || state.getBlock() instanceof LiquidBlock;
    }

    private static boolean isPathSearching(PuppetDriver driver) {
        return driver.baritone() != null
                && driver.baritone().getPathingBehavior().getInProgress().isPresent();
    }

    private void invalidateHighlight(ServerLevel level, ServerPlayer bot, BlockPos pos) {
        MaterialHighlightEngine radar = owner.highlightEngine();
        if (radar != null && pos != null) {
            radar.invalidateBlock(level, bot, pos);
        }
    }

    private void issueApproachGoal(PuppetDriver driver, ServerLevel level, BlockPos pos, boolean allowBuriedNear) {
        ServerPlayer bot = owner.body();
        if (bot != null) {
            lastApproachPos = bot.position();
        }
        nextApproachGoalTick = blockTotalTicks + APPROACH_GOAL_RETRY_TICKS;
        if (approachRetries <= 1
                && bot != null
                && (bot.isInWater() || bot.isEyeInFluid(FluidTags.WATER))
                && !bot.onGround()) {
            BlockPos shore = findDryShoreStandForTarget(level, bot, pos);
            if (shore != null) {
                approachRetries++;
                driver.goTo(shore.getX(), shore.getY(), shore.getZ(), 0);
                return;
            }
        }
        boolean calcFailed = driver.baritone() != null
                && driver.baritone().getPathingBehavior() instanceof com.player2.playerengine.automaton.behavior.PathingBehavior pb
                && pb.calcFailedLastTick();
        boolean allowVeinOrRadarClimb = mode == Mode.MINE_VEIN || mode == Mode.RADAR_COLLECT;
        boolean elevatedTarget = allowVeinOrRadarClimb && bot != null && pos.getY() >= bot.getBlockY() + 3;
        if (elevatedTarget || (allowVeinOrRadarClimb && approachRetries >= 2)) {
            driver.allowWork(true, true);
        }
        boolean useNearReach = approachRetries >= 1 || calcFailed
                || (allowBuriedNear && TerrainSafetyProbe.isBuried(level, pos));
        int attempt = approachRetries++;
        if (useNearReach) {
            int nearRadius = attempt >= 2 ? 4 : 3;
            driver.goToNear(pos.getX(), pos.getY(), pos.getZ(), nearRadius);
        } else {
            driver.goTo(pos.getX(), pos.getY(), pos.getZ(), 2);
        }
    }

    private static BlockPos findDryShoreStandForTarget(ServerLevel level, ServerPlayer bot, BlockPos targetPos) {
        if (level == null || bot == null || targetPos == null) return null;
        Vec3 targetCenter = Vec3.atCenterOf(targetPos);
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos cand = targetPos.offset(dx, dy, dz);
                    if (cand.equals(targetPos) || !level.isLoaded(cand)) continue;
                    BlockState floor = level.getBlockState(cand.below());
                    if (!floor.blocksMotion()
                            || floor.is(Blocks.LAVA)
                            || floor.is(Blocks.MAGMA_BLOCK)
                            || floor.is(Blocks.FIRE)
                            || floor.is(Blocks.SOUL_FIRE)
                            || floor.is(Blocks.POWDER_SNOW)) {
                        continue;
                    }
                    BlockState feet = level.getBlockState(cand);
                    BlockState head = level.getBlockState(cand.above());
                    if (feet.blocksMotion()
                            || head.blocksMotion()
                            || !feet.getFluidState().isEmpty()
                            || !head.getFluidState().isEmpty()) {
                        continue;
                    }
                    Vec3 candEye = new Vec3(cand.getX() + 0.5, cand.getY() + 1.62, cand.getZ() + 0.5);
                    if (candEye.distanceToSqr(targetCenter) > BLOCK_REACH_SQR) continue;
                    BlockHitResult hit = level.clip(new ClipContext(
                            candEye, targetCenter, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, bot));
                    if (hit.getType() != HitResult.Type.MISS && !hit.getBlockPos().equals(targetPos)) {
                        continue;
                    }
                    double d = bot.position().distanceToSqr(Vec3.atBottomCenterOf(cand));
                    if (d < bestDistSq) {
                        bestDistSq = d;
                        best = cand.immutable();
                    }
                }
            }
        }
        return best;
    }

    private void clearActiveBreakCrack(ServerPlayer bot) {
        if (activeBreakPos != null && bot != null && bot.level() instanceof ServerLevel sl) {
            sl.destroyBlockProgress(bot.getId(), activeBreakPos, -1);
        }
        activeBreakPos = null;
        breakProgress = 0.0f;
        breakSwingTicks = 0;
        breakGraceTicks = 0;
    }

    private void resetBlockBreakState() {
        clearActiveBreakCrack(owner.body());
        blockMoveStallTicks = 0;
        blockTotalTicks = 0;
        bestTargetDistSq = Double.MAX_VALUE;
        nextApproachGoalTick = 0;
        approachRetries = 0;
        occludersBroken = 0;
        breakGraceTicks = 0;
        lastApproachPos = null;
    }

    private void cleanupBreaking() {
        ServerPlayer bot = owner.body();
        clearActiveBreakCrack(bot);
        BodyResourceLock lock = owner.resourceLock();
        if (savedHotbarSlot >= 0 && savedHotbarSlot < 9 && bot != null) {
            if (lock == null || lock.isHeldBy(BodyResourceLock.Slot.MAINHAND, MAINHAND_OWNER)) {
                bot.getInventory().selected = savedHotbarSlot;
                ServerPlayerInventory.of(bot);
            }
        }
        savedHotbarSlot = -1;
        if (lock != null) {
            lock.release(BodyResourceLock.Slot.MAINHAND, MAINHAND_OWNER);
        }
        PuppetDriver driver = owner.driver();
        if (driver != null && (mode == Mode.MINE_BLOCK || mode == Mode.MINE_VEIN
                || mode == Mode.DIG_AREA || mode == Mode.RADAR_COLLECT)) {
            driver.clearCustomGoal();
        }
    }

    private void cancelTaskCleanly(PlayerEngineController controller) {
        if (controller != null) {
            try {
                controller.getUserTaskChain().cancel(controller);
            } catch (RuntimeException error) {
                io.github.amcp.AMCP.LOG.warn("[AMCP] mine actuator cancel failed: {}", error.toString());
            }
        }
    }

    private String locationDiagnostics(ServerPlayer body, int have) {
        int gained = Math.max(0, have - startCount);
        if (body == null) return "gained=" + gained;
        String biome = body.level() instanceof ServerLevel sl
                ? sl.getBiome(body.blockPosition()).unwrapKey().map(k -> k.location().getPath()).orElse("unknown")
                : "unknown";
        return "gained=" + gained
                + ", pos=" + body.blockPosition().toShortString()
                + ", biome=" + biome
                + ", free_slots=" + InventoryPolicy.freeMainSlots(body);
    }

    private void tickPickup(Intent intent) {
        ServerPlayer bot = owner.body();
        PuppetDriver driver = owner.driver();
        if (bot == null || driver == null) {
            result = IntentResult.failed(intent, "NOT_READY");
            return;
        }
        if (!(bot.level() instanceof ServerLevel level)) {
            result = IntentResult.failed(intent, "NO_LEVEL");
            return;
        }
        boolean active = WorkSupport.stepSweepPickup(bot, driver, level, pickupRadius, false, pickupState);
        if (!active) {
            result = IntentResult.succeeded(intent, "cleared");
        }
    }

    @Override
    public void stop(String reason) {
        cleanupBreaking();
        PlayerEngineController controller = owner.controller();
        if (controller != null) {
            cancelTaskCleanly(controller);
            SafetyGovernor safety = owner.safety();
            if (safety == null || (safety.state() != SafetyGovernor.State.DANGER
                    && !safety.isFallRescueActive() && !safety.isCombatRunnerActive())) {
                controller.getTaskRunner().disable();
            }
        }
        WorkSupport.returnCarriedItemToInventory(owner.body());
        reset();
    }

    @Override
    public IntentResult evaluate(Intent intent) {
        if (result != null) return result;
        return IntentResult.unknown(intent, "no result");
    }

    /** World predicate used by tools/planning in later phases. */
    public boolean postcondition(Intent intent) {
        if (intent == null) return false;
        String op = WorkSupport.stringArg(intent, "op");
        ServerPlayer bot = owner.body();
        if ("mine_block".equals(op) && bot != null && bot.level() instanceof ServerLevel sl) {
            BlockPos pos = new BlockPos(
                    WorkSupport.intArg(intent, "x", 0),
                    WorkSupport.intArg(intent, "y", 0),
                    WorkSupport.intArg(intent, "z", 0));
            return isEmptyOrLiquid(sl.getBlockState(pos));
        }
        if ("dig_area".equals(op) || "mine_vein".equals(op)) {
            return result != null && result.status() == IntentResult.Status.SUCCEEDED;
        }
        PuppetDriver driver = owner.driver();
        if (driver == null) return false;
        if (mode == Mode.RADAR_COLLECT && radarSpec != null && current != null && current.id().equals(intent.id())) {
            return countTargetItems(bot, driver, item, radarSpec) >= target;
        }
        String wanted = WorkSupport.stringArg(intent, "item");
        if (wanted == null) return false;
        int wantedCount = WorkSupport.intArg(intent, "target", WorkSupport.intArg(intent, "count", 1));
        ModpackRegistryAdapter.TargetSpec spec = ModpackRegistryAdapter.resolveTargetSpec(wanted);
        return countTargetItems(bot, driver, wanted, spec) >= wantedCount;
    }

    private void reset() {
        current = null;
        mode = Mode.COLLECT;
        task = null;
        item = null;
        radarSpec = null;
        target = 0;
        pickupState[0] = -1;
        pickupState[1] = 0;
        postTargetReclaimTicks = 0;
        fullInventoryTicks = 0;
        startCount = 0;
        lastCount = 0;
        lastProgressPos = null;
        noMoveTicks = 0;
        noGainTicks = 0;
        powderSnowTicks = 0;
        singleTargetPos = null;
        singleTargetBlockName = "";
        areaQueue.clear();
        veinQueue.clear();
        veinVisited.clear();
        veinSeedPos = null;
        veinSeedBlock = null;
        veinMaxBlocks = DEFAULT_VEIN_MAX;
        veinStopReason = "";
        dugCount = 0;
        skippedCount = 0;
        uncollectedDrops = 0;
        areaClamped = false;
        activeBreakPos = null;
        breakProgress = 0.0f;
        breakSwingTicks = 0;
        blockMoveStallTicks = 0;
        blockTotalTicks = 0;
        bestTargetDistSq = Double.MAX_VALUE;
        nextApproachGoalTick = 0;
        approachRetries = 0;
        occludersBroken = 0;
        lastApproachPos = null;
        savedHotbarSlot = -1;
        result = null;
    }

    /** v15 quantity rule: "get N more" becomes have+N. */
    public static int targetCount(int have, int want) {
        int increment = Math.max(1, want);
        return have >= 0 ? have + increment : increment;
    }

    /** Typed quantity result read from the real inventory. */
    public static IntentResult quantityResult(Intent intent, int finalCount, int target) {
        return quantityResult(intent, finalCount, target, null);
    }

    /** Typed quantity result read from the real inventory with optional root-cause detail. */
    public static IntentResult quantityResult(Intent intent, int finalCount, int target, String detail) {
        if (finalCount < 0) return IntentResult.failed(intent, "ENGINE_ERROR");
        if (finalCount >= target) {
            return IntentResult.succeeded(intent, "have=" + finalCount + ", wanted=" + target);
        }
        String suffix = (detail == null || detail.isBlank()) ? "" : "; " + detail;
        return IntentResult.partial(intent, finalCount, target,
                "shortfall=" + (target - finalCount) + suffix);
    }
}
