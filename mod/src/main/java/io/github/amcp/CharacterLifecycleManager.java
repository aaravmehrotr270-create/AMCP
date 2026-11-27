package io.github.amcp;

import io.github.amcp.memory.MemoryService;
import io.github.amcp.net.AmcpNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Character roster lifecycle: initial restore, death snapshot & vanilla respawn resolution,
 * periodic body re-bind/respawn, drop collection, and server startup/shutdown hooks.
 */
final class CharacterLifecycleManager {
    private static final TpsSampler TPS = new TpsSampler();
    private static final Map<String, ServerHooks.DeathRecord> DEATHS = new ConcurrentHashMap<>();
    private static final Map<String, WeakReference<ServerPlayer>> DEAD_BODIES = new ConcurrentHashMap<>();

    private static int ticksUntilSpawn = -1;
    private static int ensureTimer;
    private static int cooldown;
    private static int pendingSpawns;
    private static int pendingSpawnTicks;
    private static boolean charactersRestored;
    private static boolean recipeIndexesWarmed;

    private CharacterLifecycleManager() {
    }

    static double tps() { return TPS.tps(); }
    static int tpsWindowTicks() { return TPS.ticksInWindow(); }

    static String primaryBuildStatus() {
        CharacterRuntime primary = AMCP.REGISTRY.primary();
        return primary == null ? "none" : primary.buildStatus();
    }

    static void clearDeathRecord(String canonicalName) {
        if (canonicalName != null) DEATHS.remove(canonicalName.toLowerCase(Locale.ROOT));
    }

    static void onServerStarted(ServerStartedEvent event) {
        BodyAdapter.configure();
        AmcpNetwork.setVisionFrameSink((player, frame) -> {
            CharacterRuntime runtime = AMCP.REGISTRY.byName(frame.character());
            if (runtime == null) {
                AMCP.LOG.warn("[AMCP] vision frame for unknown character: {}", frame.character());
                return;
            }
            runtime.vision().onFrame(player, frame);
        });
        if (event.getServer() instanceof GameTestServer) {
            AMCP.LOG.info("[AMCP] GameTestServer detected; skipping production mind and auto-spawn hooks");
            ticksUntilSpawn = -1;
            return;
        }
        var amcpConfig = event.getServer().getServerDirectory().resolve("config").resolve("amcp");
        SkinPool.load(amcpConfig.resolve("skins.json"));
        AmcpConfig.bind(amcpConfig);
        if (io.github.amcp.mind.MindSettings.ensureTemplate(amcpConfig.resolve("mind.properties"))) {
            AMCP.LOG.info("[AMCP] generated default mind config template at {}", amcpConfig.resolve("mind.properties"));
        }
        SurvivalHandbook.bindAndSync(amcpConfig);
        SkinPool.ensureLocal(amcpConfig.resolve("skins"));
        ControlBridge.bind(event.getServer());
        CharacterStore.bind(event.getServer().getWorldPath(LevelResource.ROOT));
        if (CharacterStore.entries().isEmpty()) {
            var spawn = event.getServer().overworld().getSharedSpawnPos().getCenter();
            CharacterStore.upsert(ServerHooks.BOT_NAME, spawn.x, spawn.y, spawn.z);
        }
        charactersRestored = false;
        recipeIndexesWarmed = false;
        ticksUntilSpawn = 60;
    }

    static void onServerStopping() {
        AMCP.REGISTRY.saveRoster();
        MemoryService.closeAll();
        pendingSpawns = 0;
        recipeIndexesWarmed = false;
        AMCP.REGISTRY.clear();
    }

    static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var server = player.getServer();
        if (server == null) return;
        SkinSync.pushAll(player);
        ModpackQuestBridge.ensureAllBotsInHostTeam(server);
        if (!AmcpConfig.isOperator(player.getGameProfile().getName())) return;
        if (!server.getPlayerList().isOp(player.getGameProfile())) {
            server.getPlayerList().op(player.getGameProfile());
            AMCP.LOG.info("[AMCP] 已给 {} 管理员权限", player.getGameProfile().getName());
        }
    }

    static void onAmcpDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (!BodyAdapter.isAmcpBody(player)) return;
        BlockPos respawnPos = player.getRespawnPosition();
        ServerHooks.RespawnPoint respawn = respawnPos == null ? null : new ServerHooks.RespawnPoint(
                player.getRespawnDimension(), respawnPos.immutable(),
                player.getRespawnAngle(), player.isRespawnForced());
        BlockPos deathBlockPos = player.blockPosition().immutable();
        String deathDim = player.level().dimension().location().toString();
        String lowerName = player.getName().getString().toLowerCase(Locale.ROOT);
        player.setLastDeathLocation(Optional.of(GlobalPos.of(player.level().dimension(), deathBlockPos)));
        DEATHS.put(lowerName, new ServerHooks.DeathRecord(deathDim, deathBlockPos, respawn));
        DEAD_BODIES.put(lowerName, new WeakReference<>(player));
        CharacterRuntime dyingRuntime = AMCP.REGISTRY.byBody(player.getUUID());
        if (dyingRuntime == null) {
            dyingRuntime = AMCP.REGISTRY.byName(player.getName().getString());
        }
        if (dyingRuntime != null && dyingRuntime.memory() != null) {
            long nowMs = System.currentTimeMillis();
            dyingRuntime.memory().rememberPlace(new io.github.amcp.memory.PlaceMemory(
                    "上次死亡地点", deathDim, deathBlockPos.getX(), deathBlockPos.getY(), deathBlockPos.getZ(),
                    "waypoint:death", nowMs));
            dyingRuntime.memory().rememberPlace(new io.github.amcp.memory.PlaceMemory(
                    "我的坟墓", deathDim, deathBlockPos.getX(), deathBlockPos.getY(), deathBlockPos.getZ(),
                    "waypoint:grave", nowMs));
            dyingRuntime.memory().rememberEpisode(
                    "我在 " + deathDim + " 的 (" + deathBlockPos.toShortString() + ") 死亡(死因:"
                            + event.getSource().getMsgId() + ")，坟墓与遗物留在该坐标，可用 map(\"grave\") 找回",
                    5, "death");
        }
        AMCP.LOG.info("[AMCP] BOT_DIED source={} pos={} respawn={} fall={} build={}",
                event.getSource().getMsgId(), deathBlockPos,
                respawn == null ? "world-spawn" : respawn.dimension().location() + "@" + respawn.pos(),
                player.fallDistance, primaryBuildStatus());
    }

    static void onTickPre(ServerTickEvent.Pre event) {
        MinecraftServer server = event.getServer();
        if (server instanceof GameTestServer) return;
        AMCP.REGISTRY.tickPre();
    }

    static void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server instanceof GameTestServer) return;
        TPS.tick(System.nanoTime());
        if (ticksUntilSpawn > 0) {
            ticksUntilSpawn--;
        } else {
            if (!charactersRestored) {
                charactersRestored = true;
                restoreCharacters(server);
            }
            if (!recipeIndexesWarmed) {
                boolean outDone = ModpackRegistryAdapter.stepWarmup(
                        server.getRecipeManager(), server.registryAccess(), 8_000_000L);
                boolean revDone = outDone && ModpackSalienceEngine.stepReverseWarmup(
                        server.getRecipeManager(), server.registryAccess(), 8_000_000L);
                if (outDone && revDone) {
                    recipeIndexesWarmed = true;
                }
            }
            if (++ensureTimer % 40 == 0) {
                ensureBot(server);
                ModpackQuestBridge.ensureAllBotsInHostTeam(server);
            }
            if (ensureTimer % 600 == 0) AMCP.REGISTRY.saveRoster();
        }
        AMCP.REGISTRY.tickServer();
        pickUpDrops();
        ControlBridge.tick(server);
    }

    private static void pickUpDrops() {
        for (CharacterRuntime runtime : AMCP.REGISTRY.all()) {
            ServerPlayer bot = runtime.bot();
            if (bot == null || !bot.isAlive()) continue;
            var level = bot.level();
            for (var item : level.getEntitiesOfClass(
                    ItemEntity.class, bot.getBoundingBox().inflate(1.5), ItemEntity::isAlive)) {
                if (!InventoryPolicy.shouldCollectDrop(bot, item)) continue;
                if (item.hasPickUpDelay() && item.tickCount >= 8) item.setNoPickUpDelay();
                item.playerTouch(bot);
            }
        }
    }

    private static void restoreCharacters(MinecraftServer server) {
        for (CharacterStore.Entry entry : CharacterStore.entries()) {
            if (server.getPlayerList().getPlayerByName(entry.name()) != null) continue;
            spawnCharacter(server, entry.name(), new Vec3(entry.x(), entry.y(), entry.z()), null, true);
        }
    }

    private static void ensureBot(MinecraftServer server) {
        if (pendingSpawns > 0) {
            if (++pendingSpawnTicks > 200) {
                AMCP.LOG.warn("[AMCP] {} spawn request(s) never completed; rescanning the roster", pendingSpawns);
                pendingSpawns = 0;
            }
            return;
        }
        pendingSpawnTicks = 0;
        if (cooldown > 0) {
            cooldown--;
            return;
        }
        var entries = CharacterStore.entries();
        if (entries.isEmpty()) {
            AMCP.LOG.warn("[AMCP] character roster is empty; nothing to ensure");
            return;
        }
        for (CharacterStore.Entry entry : entries) {
            var existing = server.getPlayerList().getPlayerByName(entry.name());
            if (existing != null) {
                if (BodyAdapter.isAmcpBody(existing)) {
                    ensureBotOp(server, existing);
                    if (!existing.isRemoved() && existing.isAlive()
                            && AMCP.REGISTRY.byName(entry.name()) == null) {
                        AMCP.LOG.info("[AMCP] 发现已经在线的 SiliconeDolls 身体，重新绑定: {}", entry.name());
                        bindCharacter(existing, entry.name());
                    }
                }
                continue;
            }
            ServerHooks.DeathRecord death = DEATHS.remove(entry.name().toLowerCase(Locale.ROOT));
            Vec3 position = server.overworld().getSharedSpawnPos().getCenter();
            spawnCharacter(server, entry.name(), position, death, false);
        }
    }

    private static void spawnCharacter(MinecraftServer server, String name, Vec3 position,
                                       ServerHooks.DeathRecord death, boolean restore) {
        ServerLevel level = server.overworld();
        AMCP.LOG.info("[AMCP] {} 不在线（死亡 / 被踢 / 刚启动），重新生成", name);
        pendingSpawns++;
        pendingSpawnTicks = 0;
        boolean accepted = BodyAdapter.spawn(server, name, level, position, player -> {
            pendingSpawns = Math.max(0, pendingSpawns - 1);
            player.setHealth(20.0f);
            if (death != null) {
                WeakReference<ServerPlayer> deadRef = DEAD_BODIES.remove(name.toLowerCase(Locale.ROOT));
                ServerPlayer deadBody = deadRef == null ? null : deadRef.get();
                if (deadBody != null && deadBody != player) {
                    try {
                        player.getPersistentData().merge(deadBody.getPersistentData().copy());
                    } catch (RuntimeException error) {
                        AMCP.LOG.warn("[AMCP] persistentData merge on death respawn failed: {}", error.toString());
                    }
                }
                ResourceLocation dimRl = ResourceLocation.tryParse(death.dimension());
                ResourceKey<Level> deathDimKey = dimRl != null
                        ? ResourceKey.create(Registries.DIMENSION, dimRl)
                        : Level.OVERWORLD;
                player.setLastDeathLocation(Optional.of(GlobalPos.of(deathDimKey, death.deathPos())));

                var transition = resolveVanillaRespawn(player, death.respawn(), true);
                Vec3 targetPos = transition.pos();
                player.teleportTo(transition.newLevel(), targetPos.x, targetPos.y, targetPos.z,
                        transition.yRot(), transition.xRot());
                CharacterStore.upsert(name, targetPos.x, targetPos.y, targetPos.z);

                if (deadBody != null && deadBody != player) {
                    try {
                        EventHooks.onPlayerClone(player, deadBody, true);
                    } catch (RuntimeException error) {
                        AMCP.LOG.warn("[AMCP] PlayerEvent.Clone hook for {} raised: {}", name, error.toString());
                    }
                }
                try {
                    EventHooks.firePlayerRespawnEvent(player, false);
                } catch (RuntimeException error) {
                    AMCP.LOG.warn("[AMCP] PlayerRespawnEvent hook for {} raised: {}", name, error.toString());
                }
            } else if (!restore) {
                var adjusted = player.adjustSpawnLocation(
                        server.overworld(), server.overworld().getSharedSpawnPos()).getBottomCenter();
                player.teleportTo(server.overworld(), adjusted.x, adjusted.y, adjusted.z,
                        player.getYRot(), player.getXRot());
            }
            AMCP.LOG.info("[AMCP] SiliconeDolls 假玩家已生成: {} @ {}", name, player.blockPosition());
            bindCharacter(player, name);
            SkinSync.broadcast(name);
        });
        if (!accepted) {
            pendingSpawns = Math.max(0, pendingSpawns - 1);
            cooldown = 200;
            AMCP.LOG.error("[AMCP] SiliconeDolls createFake() 未接受生成请求: {}", name);
        }
    }

    static DimensionTransition resolveVanillaRespawn(ServerPlayer player,
                                                     ServerHooks.RespawnPoint captured,
                                                     boolean fromDeath) {
        if (captured != null) {
            player.setRespawnPosition(captured.dimension(), captured.pos(),
                    captured.angle(), captured.forced(), false);
        } else if (fromDeath) {
            player.setRespawnPosition(Level.OVERWORLD, null, 0.0F, false, false);
        }
        var transition = player.findRespawnPositionAndUseSpawnBlock(false, DimensionTransition.DO_NOTHING);
        if (transition.missingRespawnBlock()) {
            player.setRespawnPosition(Level.OVERWORLD, null, 0.0F, false, false);
        }
        return transition;
    }

    static String respawnLine(String place, boolean hasPlan) {
        return "我死在那边的 " + place + " 了，"
                + (hasPlan ? "建造计划还在，要我接着盖吗？" : "我回来了。");
    }

    static void ensureBotOp(MinecraftServer server, ServerPlayer bot) {
        if (server == null || bot == null || !AmcpConfig.isBotAutoOp()) return;
        var list = server.getPlayerList();
        if (list == null) return;
        if (!list.isOp(bot.getGameProfile())) {
            list.op(bot.getGameProfile());
            list.sendPlayerPermissionLevel(bot);
            AMCP.LOG.info("[AMCP] 已自动授予 AI 角色 {} 管理员(OP)权限", bot.getGameProfile().getName());
        }
    }

    static String teleportPlayerSafe(ServerPlayer bot, PuppetDriver driver,
                                     String targetDim, int rawX, int rawY, int rawZ, String label) {
        if (bot == null || bot.getServer() == null) {
            return "FAILED (身体或服务端未就绪，无法传送)";
        }
        MinecraftServer server = bot.getServer();
        if (!bot.hasPermissions(2)
                && (server.getPlayerList() == null
                || !server.getPlayerList().isOp(bot.getGameProfile()))) {
            return "FAILED (当前无传送权限 OP>=2；请开启 amcp.properties 的 bot.auto_op=true 或由管理员执行 /op "
                    + bot.getGameProfile().getName() + ")";
        }
        String effectiveDim = (targetDim == null || targetDim.isBlank())
                ? bot.level().dimension().location().toString()
                : targetDim;
        ResourceLocation dimRl = ResourceLocation.tryParse(effectiveDim);
        ResourceKey<Level> dimKey = dimRl != null ? ResourceKey.create(Registries.DIMENSION, dimRl) : Level.OVERWORLD;
        ServerLevel targetLevel = server.getLevel(dimKey);
        if (targetLevel == null) {
            return "FAILED (目标维度不存在或未加载: " + effectiveDim + ")";
        }

        targetLevel.getChunk(rawX >> 4, rawZ >> 4);
        BlockPos safePos = findSafeStandPos(targetLevel, new BlockPos(rawX, rawY, rawZ));

        if (driver != null) {
            driver.stop();
        }
        bot.stopRiding();
        bot.fallDistance = 0.0f;
        bot.setDeltaMovement(Vec3.ZERO);
        bot.teleportTo(targetLevel,
                safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5,
                bot.getYRot(), bot.getXRot());
        bot.setDeltaMovement(Vec3.ZERO);
        bot.hasImpulse = true;
        bot.fallDistance = 0.0f;
        CharacterStore.upsert(bot.getGameProfile().getName(),
                safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5);
        return "SUCCEEDED (已传送至「" + label + "」 @ "
                + safePos.getX() + "," + safePos.getY() + "," + safePos.getZ()
                + " [" + targetLevel.dimension().location() + "])";
    }

    private static BlockPos findSafeStandPos(ServerLevel level, BlockPos approx) {
        int minY = level.getMinBuildHeight() + 1;
        int maxY = level.getMaxBuildHeight() - 2;
        int baseY = Math.max(minY, Math.min(maxY, approx.getY()));
        int[] dxs = {0, 1, -1, 0, 0};
        int[] dzs = {0, 0, 0, 1, -1};
        int[] dys = {0, 1, -1, 2, -2, 3, -3, 4, -4};
        for (int i = 0; i < dxs.length; i++) {
            for (int dy : dys) {
                int cy = baseY + dy;
                if (cy < minY || cy > maxY) continue;
                BlockPos cand = new BlockPos(approx.getX() + dxs[i], cy, approx.getZ() + dzs[i]);
                if (isSafeStandPos(level, cand)) {
                    return cand;
                }
            }
        }
        if (!level.dimensionType().hasCeiling()) {
            int topY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, approx.getX(), approx.getZ());
            for (int dy = 0; dy <= 2; dy++) {
                int cy = Math.max(minY, Math.min(maxY, topY + dy));
                BlockPos cand = new BlockPos(approx.getX(), cy, approx.getZ());
                if (isSafeStandPos(level, cand)) {
                    return cand;
                }
            }
            return new BlockPos(approx.getX(), Math.max(minY, Math.min(maxY, topY)), approx.getZ());
        }
        return new BlockPos(approx.getX(), baseY, approx.getZ());
    }

    private static boolean isSafeStandPos(ServerLevel level, BlockPos feet) {
        BlockPos head = feet.above();
        BlockPos below = feet.below();
        BlockState feetState = level.getBlockState(feet);
        BlockState headState = level.getBlockState(head);
        BlockState belowState = level.getBlockState(below);
        if (!feetState.getCollisionShape(level, feet).isEmpty()
                || !headState.getCollisionShape(level, head).isEmpty()) {
            return false;
        }
        if (feetState.getFluidState().is(Fluids.LAVA) || feetState.getFluidState().is(Fluids.FLOWING_LAVA)
                || headState.getFluidState().is(Fluids.LAVA) || headState.getFluidState().is(Fluids.FLOWING_LAVA)
                || belowState.getFluidState().is(Fluids.LAVA) || belowState.getFluidState().is(Fluids.FLOWING_LAVA)) {
            return false;
        }
        if (belowState.is(Blocks.MAGMA_BLOCK) || belowState.is(Blocks.CACTUS) || belowState.is(Blocks.CAMPFIRE)) {
            return false;
        }
        return !belowState.getCollisionShape(level, below).isEmpty();
    }

    static void bindCharacter(ServerPlayer player, String name) {
        ensureBotOp(player.getServer(), player);
        ModpackPlayerBridge.onBotRespawnedFromDeath(player);
        if (ServerHooks.BOT_NAME.equalsIgnoreCase(name)) {
            AMCP.REGISTRY.bind(player, ServerHooks.BOT_NAME, true);
        } else {
            AMCP.REGISTRY.bind(player, name, false);
        }
        CharacterRuntime bound = AMCP.REGISTRY.byName(name);
        if (bound != null && bound.memory() != null) {
            ModpackPlayerBridge.findLastGraveLocation(player).ifPresent(grave -> {
                long nowMs = System.currentTimeMillis();
                bound.memory().rememberPlace(new io.github.amcp.memory.PlaceMemory(
                        "我的坟墓", grave.dimension(),
                        grave.pos().getX(), grave.pos().getY(), grave.pos().getZ(),
                        "waypoint:grave", nowMs));
            });
        }
    }
}
