package io.github.amcp;

import io.github.amcp.memory.MemoryStore;
import io.github.amcp.memory.PlaceMemory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Unified minimap / world-map waypoint, Home, Death point, Gravestone, and FTB Essentials
 * location bridge. Captures chat-shared waypoints from JourneyMap, Xaero's Minimap, and
 * FTB Chunks, reads FTB Essentials server homes/warps and Corail Tombstone graves, and
 * persists named custom locations in {@link MemoryStore}.
 */
public final class ModpackWaypointBridge {

    private static final Logger LOG = LoggerFactory.getLogger("AMCP");

    public static boolean hasJourneyMapSupport() { return JOURNEYMAP_AVAILABLE; }
    public static boolean hasFtbChunksSupport() { return FTB_CHUNKS_AVAILABLE; }

    public record WaypointEntry(
            String name,
            String category,
            String dimension,
            int x,
            int y,
            int z
    ) {
    }

    // JourneyMap / VoxelMap style: [name:"家", x:120, y:70, z:-45, dim:minecraft:overworld]
    private static final Pattern JM_BRACKET_PATTERN = Pattern.compile(
            "\\[([^\\]]*\\bx\\s*[:=]\\s*-?\\d+[^\\]]*\\bz\\s*[:=]\\s*-?\\d+[^\\]]*)\\]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern KV_NAME_PATTERN = Pattern.compile(
            "\\bname\\s*[:=]\\s*\"?([^\",\\]]+)\"?", Pattern.CASE_INSENSITIVE);
    private static final Pattern KV_X_PATTERN = Pattern.compile("\\bx\\s*[:=]\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern KV_Y_PATTERN = Pattern.compile("\\by\\s*[:=]\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern KV_Z_PATTERN = Pattern.compile("\\bz\\s*[:=]\\s*(-?\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern KV_DIM_PATTERN = Pattern.compile(
            "\\bdim(?:ension)?\\s*[:=]\\s*\"?([a-z0-9_.:-]+)\"?", Pattern.CASE_INSENSITIVE);

    // Xaero's Minimap share format: xaero-waypoint:Name:I:120:70:-45:6:false:0:Internal-overworld-waypoints
    private static final Pattern XAERO_PATTERN = Pattern.compile(
            "xaero-waypoint:([^:]+):[^:]*:(-?\\d+):(-?\\d+|~):(-?\\d+):",
            Pattern.CASE_INSENSITIVE);

    // FTB Chunks share format: [Waypoint Name] (120, 70, -45)
    private static final Pattern FTB_SHARE_PATTERN = Pattern.compile(
            "\\[([^\\[\\]:]+)\\]\\s*\\(\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\)");

    // Natural-language waypoint / coordinate share patterns:
    // "标记家在 120 70 -45", "记下矿洞 @ (200, 32, -80)", "基地坐标 120, 70, -45"
    private static final Pattern NL_MARK_PATTERN = Pattern.compile(
            "(?:标记|记下|保存|记录)(?:地点|位置)?\\s*([^\\s,，:：()（）在@]{1,16})\\s*(?:在|坐标|位置|@|\\s)\\s*[:：=]?\\s*\\(?\\s*(-?\\d{1,6})(?:\\s*,\\s*|\\s+)(-?\\d{1,6})(?:\\s*,\\s*|\\s+)(-?\\d{1,6})\\s*\\)?");
    private static final Pattern NL_COORD_PATTERN = Pattern.compile(
            "(?:^|[\\s，。！？,.!?:;])([^\\s,，:：()（）]{1,16}?)\\s*(?:的)?(?:坐标|位置|waypoint|coords?)\\s*[:：=]?\\s*\\(?\\s*(-?\\d{1,6})(?:\\s*,\\s*|\\s+)(-?\\d{1,6})(?:\\s*,\\s*|\\s+)(-?\\d{1,6})\\s*\\)?",
            Pattern.CASE_INSENSITIVE);

    private static final boolean FTB_ESSENTIALS_AVAILABLE;
    private static final Method FTBE_GET_OR_CREATE;
    private static final Method FTBE_HOME_MANAGER;
    private static final Field FTBE_WORLD_INSTANCE;
    private static final Method FTBE_WARP_MANAGER;
    private static final Field FTBE_DESTINATIONS_MAP;
    private static final Method FTBE_TP_GET_POS;
    private static final Field FTBE_TP_DIMENSION;

    private static final boolean WAYSTONES_AVAILABLE;
    private static final Method WS_GET_ALL;
    private static final Method WS_GET_ACTIVATED;
    private static final Method WS_GET_NAME;
    private static final Method WS_GET_DIM;
    private static final Method WS_GET_POS;
    private static final Method WS_IS_VALID;

    private static final boolean FTB_CHUNKS_AVAILABLE;
    private static final Method FTBC_API;
    private static final Method FTBC_IS_LOADED;
    private static final Method FTBC_GET_MANAGER;
    private static final Method FTBC_GET_OR_CREATE_DATA;
    private static final Method FTBC_GET_CLAIMED_CHUNKS;
    private static final Method FTBC_CHUNK_GET_POS;
    private static final Method FTBC_DIMPOS_DIM;
    private static final Method FTBC_DIMPOS_X;
    private static final Method FTBC_DIMPOS_Z;
    private static final boolean FTB_CHUNKS_WAYPOINT_PUSH_AVAILABLE;
    private static final Constructor<?> FTBC_ADD_WAYPOINT_CTOR;
    private static final Method ARCH_SEND_TO_PLAYER;

    private static final boolean JOURNEYMAP_AVAILABLE;
    private static final Object JM_SERVER_API;
    private static final Method JM_GET_GLOBAL_WAYPOINTS;
    private static final Method JM_GET_PLAYER_WAYPOINTS;
    private static final Method JM_ADD_GLOBAL_WAYPOINT;
    private static final Method JM_DELETE_GLOBAL_WAYPOINT;
    private static final Method JM_CREATE_SERVER_WAYPOINT;
    private static final Method JM_WP_GET_GUID;
    private static final Method JM_WP_GET_NAME;
    private static final Method JM_WP_GET_X;
    private static final Method JM_WP_GET_Y;
    private static final Method JM_WP_GET_Z;
    private static final Method JM_WP_GET_DIM;
    private static final Method JM_WP_IS_ENABLED;
    private static final Method JM_WP_GET_MOD_ID;
    private static final Method JM_INSTANCE_GET;
    private static final Method JM_GET_WP_HANDLER;
    private static final Method JM_BROADCAST_GLOBAL;

    static {
        Method getOrCreate = null;
        Method homeMgr = null;
        Field worldInst = null;
        Method warpMgr = null;
        Field destMap = null;
        Method tpGetPos = null;
        Field tpDim = null;
        boolean ftbeOk = false;
        try {
            Class<?> pdClass = Class.forName("dev.ftb.mods.ftbessentials.util.FTBEPlayerData");
            Class<?> wdClass = Class.forName("dev.ftb.mods.ftbessentials.util.FTBEWorldData");
            Class<?> stmClass = Class.forName("dev.ftb.mods.ftbessentials.util.SavedTeleportManager");
            Class<?> tpClass = Class.forName("dev.ftb.mods.ftbessentials.util.TeleportPos");
            getOrCreate = pdClass.getMethod("getOrCreate", Player.class);
            homeMgr = pdClass.getMethod("homeManager");
            worldInst = wdClass.getField("instance");
            warpMgr = wdClass.getMethod("warpManager");
            destMap = stmClass.getDeclaredField("destinations");
            destMap.setAccessible(true);
            tpGetPos = tpClass.getMethod("getPos");
            tpDim = tpClass.getDeclaredField("dimension");
            tpDim.setAccessible(true);
            ftbeOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            ftbeOk = false;
        }
        FTB_ESSENTIALS_AVAILABLE = ftbeOk;
        FTBE_GET_OR_CREATE = getOrCreate;
        FTBE_HOME_MANAGER = homeMgr;
        FTBE_WORLD_INSTANCE = worldInst;
        FTBE_WARP_MANAGER = warpMgr;
        FTBE_DESTINATIONS_MAP = destMap;
        FTBE_TP_GET_POS = tpGetPos;
        FTBE_TP_DIMENSION = tpDim;

        Method wsAll = null;
        Method wsActivated = null;
        Method wsName = null;
        Method wsDim = null;
        Method wsPos = null;
        Method wsValid = null;
        boolean wsOk = false;
        try {
            Class<?> wsApiClass = Class.forName("net.blay09.mods.waystones.api.WaystonesAPI");
            Class<?> wsClass = Class.forName("net.blay09.mods.waystones.api.Waystone");
            wsAll = wsApiClass.getMethod("getAllWaystones", MinecraftServer.class);
            wsActivated = wsApiClass.getMethod("getActivatedWaystones", Player.class);
            wsName = wsClass.getMethod("getEffectiveName");
            wsDim = wsClass.getMethod("getDimension");
            wsPos = wsClass.getMethod("getPos");
            wsValid = wsClass.getMethod("isValid");
            wsOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            wsOk = false;
        }
        WAYSTONES_AVAILABLE = wsOk;
        WS_GET_ALL = wsAll;
        WS_GET_ACTIVATED = wsActivated;
        WS_GET_NAME = wsName;
        WS_GET_DIM = wsDim;
        WS_GET_POS = wsPos;
        WS_IS_VALID = wsValid;

        Method ftbcApi = null;
        Method ftbcLoaded = null;
        Method ftbcGetMgr = null;
        Method ftbcGetData = null;
        Method ftbcClaimed = null;
        Method ftbcChunkPos = null;
        Method ftbcDim = null;
        Method ftbcX = null;
        Method ftbcZ = null;
        boolean ftbcOk = false;
        try {
            Class<?> ftbcApiClass = Class.forName("dev.ftb.mods.ftbchunks.api.FTBChunksAPI");
            Class<?> ftbcApiIface = Class.forName("dev.ftb.mods.ftbchunks.api.FTBChunksAPI$API");
            Class<?> mgrClass = Class.forName("dev.ftb.mods.ftbchunks.api.ClaimedChunkManager");
            Class<?> teamDataClass = Class.forName("dev.ftb.mods.ftbchunks.api.ChunkTeamData");
            Class<?> chunkClass = Class.forName("dev.ftb.mods.ftbchunks.api.ClaimedChunk");
            Class<?> dimPosClass = Class.forName("dev.ftb.mods.ftblibrary.math.ChunkDimPos");
            ftbcApi = ftbcApiClass.getMethod("api");
            ftbcLoaded = ftbcApiIface.getMethod("isManagerLoaded");
            ftbcGetMgr = ftbcApiIface.getMethod("getManager");
            ftbcGetData = mgrClass.getMethod("getOrCreateData", ServerPlayer.class);
            ftbcClaimed = teamDataClass.getMethod("getClaimedChunks");
            ftbcChunkPos = chunkClass.getMethod("getPos");
            ftbcDim = dimPosClass.getMethod("dimension");
            ftbcX = dimPosClass.getMethod("x");
            ftbcZ = dimPosClass.getMethod("z");
            ftbcOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            ftbcOk = false;
        }
        FTB_CHUNKS_AVAILABLE = ftbcOk;
        FTBC_API = ftbcApi;
        FTBC_IS_LOADED = ftbcLoaded;
        FTBC_GET_MANAGER = ftbcGetMgr;
        FTBC_GET_OR_CREATE_DATA = ftbcGetData;
        FTBC_GET_CLAIMED_CHUNKS = ftbcClaimed;
        FTBC_CHUNK_GET_POS = ftbcChunkPos;
        FTBC_DIMPOS_DIM = ftbcDim;
        FTBC_DIMPOS_X = ftbcX;
        FTBC_DIMPOS_Z = ftbcZ;

        Constructor<?> ftbcWpCtor = null;
        Method archSend = null;
        boolean ftbcPushOk = false;
        try {
            Class<?> pktClass = Class.forName("dev.ftb.mods.ftbchunks.net.AddWaypointPacket");
            Class<?> nmClass = Class.forName("dev.architectury.networking.NetworkManager");
            ftbcWpCtor = pktClass.getConstructor(String.class, GlobalPos.class, int.class, boolean.class);
            archSend = nmClass.getMethod("sendToPlayer", ServerPlayer.class, CustomPacketPayload.class);
            ftbcPushOk = true;
        } catch (ReflectiveOperationException notInstalled) {
            ftbcPushOk = false;
        }
        FTB_CHUNKS_WAYPOINT_PUSH_AVAILABLE = ftbcPushOk;
        FTBC_ADD_WAYPOINT_CTOR = ftbcWpCtor;
        ARCH_SEND_TO_PLAYER = archSend;

        Object jmApi = null;
        Method jmGetGlobal = null;
        Method jmGetPlayer = null;
        Method jmAddGlobal = null;
        Method jmDelGlobal = null;
        Method jmCreateWp = null;
        Method jmWpGuid = null;
        Method jmWpName = null;
        Method jmWpX = null;
        Method jmWpY = null;
        Method jmWpZ = null;
        Method jmWpDim = null;
        Method jmWpEnabled = null;
        Method jmWpModId = null;
        Method jmInstGet = null;
        Method jmGetWpHandler = null;
        Method jmBroadcast = null;
        boolean jmOk = false;
        try {
            Class<?> apiClass = Class.forName("journeymap.api.server.ServerAPI");
            Class<?> wpIface = Class.forName("journeymap.api.v2.common.waypoint.Waypoint");
            Class<?> factoryClass = Class.forName("journeymap.common.waypoint.ServerWaypointFactoryImpl");
            jmApi = apiClass.getField("INSTANCE").get(null);
            jmGetGlobal = apiClass.getMethod("getGlobalWaypoints");
            jmGetPlayer = apiClass.getMethod("getWaypoints", ServerPlayer.class);
            jmAddGlobal = apiClass.getMethod("addGlobalWaypoint", wpIface);
            jmDelGlobal = apiClass.getMethod("deleteGlobalWaypoint", String.class);
            jmCreateWp = factoryClass.getMethod("createServerWaypoint",
                    String.class, BlockPos.class, String.class, String.class, boolean.class, boolean.class);
            jmWpGuid = wpIface.getMethod("getGuid");
            jmWpName = wpIface.getMethod("getName");
            jmWpX = wpIface.getMethod("getX");
            jmWpY = wpIface.getMethod("getY");
            jmWpZ = wpIface.getMethod("getZ");
            jmWpDim = wpIface.getMethod("getPrimaryDimension");
            jmWpEnabled = wpIface.getMethod("isEnabled");
            jmWpModId = wpIface.getMethod("getModId");
            try {
                Class<?> jmClass = Class.forName("journeymap.common.Journeymap");
                Class<?> handlerClass = Class.forName("journeymap.common.network.handler.ServerWaypointHandler");
                jmInstGet = jmClass.getMethod("getInstance");
                jmGetWpHandler = jmClass.getMethod("getServerWaypointHandler");
                jmBroadcast = handlerClass.getMethod("broadcastGlobalScope");
            } catch (ReflectiveOperationException broadcastAbsent) {
                LOG.debug("[AMCP] JourneyMap broadcastGlobalScope unavailable: {}", broadcastAbsent.toString());
            }
            jmOk = jmApi != null;
        } catch (ReflectiveOperationException notInstalled) {
            jmOk = false;
        }
        JOURNEYMAP_AVAILABLE = jmOk;
        JM_SERVER_API = jmApi;
        JM_GET_GLOBAL_WAYPOINTS = jmGetGlobal;
        JM_GET_PLAYER_WAYPOINTS = jmGetPlayer;
        JM_ADD_GLOBAL_WAYPOINT = jmAddGlobal;
        JM_DELETE_GLOBAL_WAYPOINT = jmDelGlobal;
        JM_CREATE_SERVER_WAYPOINT = jmCreateWp;
        JM_WP_GET_GUID = jmWpGuid;
        JM_WP_GET_NAME = jmWpName;
        JM_WP_GET_X = jmWpX;
        JM_WP_GET_Y = jmWpY;
        JM_WP_GET_Z = jmWpZ;
        JM_WP_GET_DIM = jmWpDim;
        JM_WP_IS_ENABLED = jmWpEnabled;
        JM_WP_GET_MOD_ID = jmWpModId;
        JM_INSTANCE_GET = jmInstGet;
        JM_GET_WP_HANDLER = jmGetWpHandler;
        JM_BROADCAST_GLOBAL = jmBroadcast;

        LOG.info("[AMCP] Waypoint bridge ready: priority={} (journeymap={}, ftbchunks={}, ftbcPush={}, waystones={}, ftbEssentials={})",
                WaypointPrioritySupport.formatPrioritySummary(AmcpConfig.mapPriority(), JOURNEYMAP_AVAILABLE, FTB_CHUNKS_AVAILABLE),
                JOURNEYMAP_AVAILABLE, FTB_CHUNKS_AVAILABLE, FTB_CHUNKS_WAYPOINT_PUSH_AVAILABLE,
                WAYSTONES_AVAILABLE, FTB_ESSENTIALS_AVAILABLE);
    }

    private ModpackWaypointBridge() {
    }

    /**
     * Parses a public chat line for shared minimap waypoints (JourneyMap, Xaero's Minimap, FTB Chunks)
     * and persists any discovered waypoint into every online character's {@link MemoryStore}.
     */
    public static Optional<WaypointEntry> tryCaptureChatWaypoint(ServerPlayer speaker, String text) {
        if (text == null || text.isBlank()) return Optional.empty();
        String fallbackDim = speaker != null && speaker.level() != null
                ? speaker.level().dimension().location().toString()
                : "minecraft:overworld";
        int fallbackY = speaker != null ? speaker.getBlockY() : 64;

        WaypointEntry parsed = parseWaypointFromText(text, fallbackDim, fallbackY);
        if (parsed == null) return Optional.empty();

        long nowMs = System.currentTimeMillis();
        for (CharacterRuntime rt : AMCP.REGISTRY.all()) {
            MemoryStore store = rt.memory();
            if (store != null) {
                store.rememberPlace(new PlaceMemory(
                        parsed.name(), parsed.dimension(),
                        parsed.x(), parsed.y(), parsed.z(),
                        "waypoint:custom", nowMs));
            }
        }
        AMCP.LOG.info("[AMCP] captured chat minimap waypoint '{}' @ {},{},{} ({})",
                parsed.name(), parsed.x(), parsed.y(), parsed.z(), parsed.dimension());
        return Optional.of(parsed);
    }

    public static WaypointEntry parseWaypointFromText(String text, String fallbackDim, int fallbackY) {
        if (text == null || text.isBlank()) return null;

        // 1. JourneyMap / VoxelMap [name:"...", x:..., y:..., z:..., dim:...]
        Matcher jm = JM_BRACKET_PATTERN.matcher(text);
        if (jm.find()) {
            String body = jm.group(1);
            Matcher mx = KV_X_PATTERN.matcher(body);
            Matcher mz = KV_Z_PATTERN.matcher(body);
            if (mx.find() && mz.find()) {
                int x = Integer.parseInt(mx.group(1));
                int z = Integer.parseInt(mz.group(1));
                Matcher my = KV_Y_PATTERN.matcher(body);
                int y = my.find() ? Integer.parseInt(my.group(1)) : fallbackY;
                Matcher mName = KV_NAME_PATTERN.matcher(body);
                String name = mName.find() ? mName.group(1).strip() : ("地图标记@" + x + "," + y + "," + z);
                Matcher mDim = KV_DIM_PATTERN.matcher(body);
                String dim = mDim.find() ? normalizeDimension(mDim.group(1)) : fallbackDim;
                return new WaypointEntry(name, "小地图分享", dim, x, y, z);
            }
        }

        // 2. Xaero's Minimap xaero-waypoint:Name:I:x:y:z:...
        Matcher xm = XAERO_PATTERN.matcher(text);
        if (xm.find()) {
            String name = xm.group(1).strip();
            int x = Integer.parseInt(xm.group(2));
            String yRaw = xm.group(3);
            int y = "~".equals(yRaw) ? fallbackY : Integer.parseInt(yRaw);
            int z = Integer.parseInt(xm.group(4));
            String dim = fallbackDim;
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.contains("nether")) dim = "minecraft:the_nether";
            else if (lower.contains("end")) dim = "minecraft:the_end";
            return new WaypointEntry(name.isEmpty() ? "地图标记" : name, "小地图分享", dim, x, y, z);
        }

        // 3. FTB Chunks [Name] (x, y, z)
        Matcher fm = FTB_SHARE_PATTERN.matcher(text);
        if (fm.find()) {
            String name = fm.group(1).strip();
            int x = Integer.parseInt(fm.group(2));
            int y = Integer.parseInt(fm.group(3));
            int z = Integer.parseInt(fm.group(4));
            return new WaypointEntry(name.isEmpty() ? "地图标记" : name, "小地图分享", fallbackDim, x, y, z);
        }

        // 4. Natural-language coordinate sharing ("标记家在 120 70 -45", "基地坐标 120, 70, -45")
        WaypointEntry nlMark = matchNaturalLanguageCoords(NL_MARK_PATTERN.matcher(text), fallbackDim);
        if (nlMark != null) return nlMark;
        WaypointEntry nlCoord = matchNaturalLanguageCoords(NL_COORD_PATTERN.matcher(text), fallbackDim);
        if (nlCoord != null) return nlCoord;
        return null;
    }

    private static WaypointEntry matchNaturalLanguageCoords(Matcher m, String fallbackDim) {
        if (!m.find()) return null;
        try {
            int x = Integer.parseInt(m.group(2));
            int y = Integer.parseInt(m.group(3));
            int z = Integer.parseInt(m.group(4));
            if (y < -128 || y > 512) return null;
            String rawName = m.group(1) == null ? "" : m.group(1).strip();
            if ("地点".equals(rawName) || "位置".equals(rawName) || "坐标".equals(rawName)) {
                rawName = "";
            }
            String name = rawName.isEmpty() ? "地图标记@" + x + "," + y + "," + z : rawName;
            return new WaypointEntry(name, "小地图分享", fallbackDim, x, y, z);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String normalizeDimension(String rawDim) {
        if (rawDim == null || rawDim.isBlank()) return "minecraft:overworld";
        String d = rawDim.strip().toLowerCase(Locale.ROOT);
        if ("overworld".equals(d) || "0".equals(d)) return "minecraft:overworld";
        if ("the_nether".equals(d) || "nether".equals(d) || "-1".equals(d)) return "minecraft:the_nether";
        if ("the_end".equals(d) || "end".equals(d) || "1".equals(d)) return "minecraft:the_end";
        return d.contains(":") ? d : "minecraft:" + d;
    }

    /**
     * Collects all known waypoints for {@code bot}:
     * Grave, Last Death, Home/Respawn Bed, Custom Waypoints, Waystones, and FTB Essentials Homes/Warps.
     */
    public static List<WaypointEntry> collectWaypoints(ServerPlayer bot, MemoryStore store, String preferredHostName) {
        Map<String, WaypointEntry> byKey = new LinkedHashMap<>();
        String currentDim = bot != null && bot.level() != null
                ? bot.level().dimension().location().toString()
                : "minecraft:overworld";

        // 1. Live Gravestone / Death Key / Vanilla Last Death Location
        if (bot != null) {
            ModpackPlayerBridge.findLastGraveLocation(bot).ifPresent(grave -> {
                BlockPos gp = grave.pos();
                byKey.put("我的坟墓", new WaypointEntry("我的坟墓", "坟墓(待取回)", grave.dimension(),
                        gp.getX(), gp.getY(), gp.getZ()));
            });
            bot.getLastDeathLocation().ifPresent(gp ->
                    byKey.putIfAbsent("上次死亡地点", new WaypointEntry("上次死亡地点", "死亡点",
                            gp.dimension().location().toString(), gp.pos().getX(), gp.pos().getY(), gp.pos().getZ())));
        }

        // 2. Bot & Host Respawn Bed / Home & Host Last Death
        if (bot != null && bot.getRespawnPosition() != null) {
            String rDim = bot.getRespawnDimension().location().toString();
            BlockPos rp = bot.getRespawnPosition();
            byKey.put("我的重生床", new WaypointEntry("我的重生床", "家/床", rDim, rp.getX(), rp.getY(), rp.getZ()));
        }
        ServerPlayer host = resolveHostPlayer(bot, preferredHostName);
        if (host != null && host.getRespawnPosition() != null) {
            String hDim = host.getRespawnDimension().location().toString();
            BlockPos hp = host.getRespawnPosition();
            byKey.put("玩家的床(" + host.getName().getString() + ")",
                    new WaypointEntry("玩家的床(" + host.getName().getString() + ")", "家/床",
                            hDim, hp.getX(), hp.getY(), hp.getZ()));
        }
        if (host != null) {
            host.getLastDeathLocation().ifPresent(gp -> {
                String label = host.getName().getString() + "的死亡点";
                byKey.putIfAbsent(label, new WaypointEntry(label, "死亡点",
                        gp.dimension().location().toString(), gp.pos().getX(), gp.pos().getY(), gp.pos().getZ()));
            });
        }

        // 3. Map Mods in configured priority order (default: JourneyMap > FTB Chunks)
        List<WaypointPrioritySupport.MapBackend> mapOrder = WaypointPrioritySupport.resolveOrder(
                AmcpConfig.mapPriority(), JOURNEYMAP_AVAILABLE, FTB_CHUNKS_AVAILABLE);
        for (WaypointPrioritySupport.MapBackend backend : mapOrder) {
            if (backend == WaypointPrioritySupport.MapBackend.JOURNEYMAP) {
                appendJourneyMapWaypoints(bot, host, currentDim, byKey);
            } else if (backend == WaypointPrioritySupport.MapBackend.FTBCHUNKS && bot != null) {
                appendFtbClaimedCenter(bot, host, currentDim, byKey);
            }
        }

        // 3b. FTB Essentials Homes & Server Warps + Waystones
        if (FTB_ESSENTIALS_AVAILABLE) {
            if (bot != null) {
                appendFtbHomes(bot, "我的家:", byKey);
            }
            if (host != null) {
                appendFtbHomes(host, host.getName().getString() + "的家:", byKey);
            }
            appendFtbWarps(byKey);
        }
        if (WAYSTONES_AVAILABLE && bot != null) {
            appendWaystones(bot, host, byKey);
        }

        // 4. Persisted MemoryStore places (home, death, grave, custom waypoints, waystones)
        if (store != null) {
            for (PlaceMemory p : store.places()) {
                if (p == null || p.name() == null || p.kind() == null) continue;
                String kind = p.kind();
                String dim = p.dimension() == null || p.dimension().isBlank() ? currentDim : p.dimension();
                if ("waypoint:grave".equals(kind)) {
                    byKey.putIfAbsent("我的坟墓", new WaypointEntry(p.name(), "坟墓", dim, p.x(), p.y(), p.z()));
                } else if ("waypoint:death".equals(kind)) {
                    byKey.putIfAbsent("上次死亡地点", new WaypointEntry(p.name(), "死亡点", dim, p.x(), p.y(), p.z()));
                } else if ("waypoint:home".equals(kind)) {
                    byKey.putIfAbsent(p.name(), new WaypointEntry(p.name(), "家", dim, p.x(), p.y(), p.z()));
                } else if ("waypoint:custom".equals(kind)) {
                    byKey.putIfAbsent(p.name(), new WaypointEntry(p.name(), "自定义标记", dim, p.x(), p.y(), p.z()));
                } else if ("bed_respawn".equals(kind)) {
                    byKey.putIfAbsent("绑定床", new WaypointEntry("绑定床", "家/床", dim, p.x(), p.y(), p.z()));
                } else if (kind.contains("waystone") || kind.contains("sharestone")
                        || kind.contains("grave") || kind.contains("tombstone")) {
                    String cat = (kind.contains("grave") || kind.contains("tombstone")) ? "坟墓方块" : "传送石碑";
                    byKey.putIfAbsent(p.name(), new WaypointEntry(p.name(), cat, dim, p.x(), p.y(), p.z()));
                }
            }
        }
        return new ArrayList<>(byKey.values());
    }

    private static void appendFtbHomes(ServerPlayer player, String prefix, Map<String, WaypointEntry> out) {
        try {
            Optional<?> pdOpt = (Optional<?>) FTBE_GET_OR_CREATE.invoke(null, player);
            if (pdOpt == null || pdOpt.isEmpty()) return;
            Object homeMgr = FTBE_HOME_MANAGER.invoke(pdOpt.get());
            extractFtbDestinations(homeMgr, prefix, "FTB家", out);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private static void appendFtbWarps(Map<String, WaypointEntry> out) {
        try {
            Object worldData = FTBE_WORLD_INSTANCE.get(null);
            if (worldData == null) return;
            Object warpMgr = FTBE_WARP_MANAGER.invoke(worldData);
            extractFtbDestinations(warpMgr, "地标:", "FTB地标", out);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private static void extractFtbDestinations(Object manager, String prefix, String category,
                                               Map<String, WaypointEntry> out) throws ReflectiveOperationException {
        if (manager == null || FTBE_DESTINATIONS_MAP == null) return;
        Map<?, ?> map = (Map<?, ?>) FTBE_DESTINATIONS_MAP.get(manager);
        if (map == null) return;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String name = String.valueOf(e.getKey());
            Object tp = e.getValue();
            if (tp == null) continue;
            BlockPos pos = (BlockPos) FTBE_TP_GET_POS.invoke(tp);
            Object dimObj = FTBE_TP_DIMENSION.get(tp);
            String dim = dimObj instanceof ResourceKey<?> rk ? rk.location().toString() : "minecraft:overworld";
            if (pos != null) {
                String label = prefix + name;
                out.putIfAbsent(label, new WaypointEntry(label, category, dim, pos.getX(), pos.getY(), pos.getZ()));
            }
        }
    }

    private static void appendWaystones(ServerPlayer bot, ServerPlayer host, Map<String, WaypointEntry> out) {
        try {
            if (host != null) {
                appendActivatedWaystonesFor(host, "传送石碑(已激活)", out);
            }
            appendActivatedWaystonesFor(bot, "传送石碑(已激活)", out);

            MinecraftServer server = bot.getServer();
            if (server != null && WS_GET_ALL != null) {
                Object streamObj = WS_GET_ALL.invoke(null, server);
                if (streamObj instanceof Stream<?> stream) {
                    try (stream) {
                        int added = 0;
                        var it = stream.iterator();
                        while (it.hasNext() && added < 12) {
                            if (addWaystoneEntry(it.next(), "传送石碑", false, out)) {
                                added++;
                            }
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] Waystones inspection failed: {}", error.toString());
        }
    }

    private static void appendActivatedWaystonesFor(ServerPlayer player, String category,
                                                    Map<String, WaypointEntry> out) throws ReflectiveOperationException {
        Object colObj = WS_GET_ACTIVATED.invoke(null, player);
        if (colObj instanceof Collection<?> col) {
            int added = 0;
            for (Object ws : col) {
                if (added >= 12) break;
                if (addWaystoneEntry(ws, category, true, out)) {
                    added++;
                }
            }
        }
    }

    private static boolean addWaystoneEntry(Object ws, String category, boolean overwrite,
                                            Map<String, WaypointEntry> out) throws ReflectiveOperationException {
        if (ws == null) return false;
        if (WS_IS_VALID != null && !Boolean.TRUE.equals(WS_IS_VALID.invoke(ws))) return false;
        BlockPos pos = (BlockPos) WS_GET_POS.invoke(ws);
        if (pos == null) return false;
        Object dimObj = WS_GET_DIM.invoke(ws);
        String dim = dimObj instanceof ResourceKey<?> rk ? rk.location().toString() : "minecraft:overworld";
        Object nameObj = WS_GET_NAME.invoke(ws);
        String name = nameObj instanceof Component comp ? comp.getString().strip() : String.valueOf(nameObj).strip();
        if (name.isEmpty()) name = pos.toShortString();
        String label = "传送石碑:" + name;
        WaypointEntry entry = new WaypointEntry(label, category, dim, pos.getX(), pos.getY(), pos.getZ());
        if (overwrite) {
            out.put(label, entry);
        } else {
            out.putIfAbsent(label, entry);
        }
        return true;
    }

    private static void appendFtbClaimedCenter(ServerPlayer bot, ServerPlayer host, String currentDim,
                                               Map<String, WaypointEntry> out) {
        try {
            Object api = FTBC_API.invoke(null);
            if (api == null || !Boolean.TRUE.equals(FTBC_IS_LOADED.invoke(api))) return;
            Object mgr = FTBC_GET_MANAGER.invoke(api);
            if (mgr == null) return;

            ServerPlayer target = host != null ? host : bot;
            Object teamData = FTBC_GET_OR_CREATE_DATA.invoke(mgr, target);
            if (teamData == null) return;
            Object chunksObj = FTBC_GET_CLAIMED_CHUNKS.invoke(teamData);
            if (!(chunksObj instanceof Collection<?> chunks) || chunks.isEmpty()) return;

            Map<String, List<int[]>> byDim = new LinkedHashMap<>();
            for (Object chunk : chunks) {
                Object dimPos = FTBC_CHUNK_GET_POS.invoke(chunk);
                if (dimPos == null) continue;
                Object dimObj = FTBC_DIMPOS_DIM.invoke(dimPos);
                String dim = dimObj instanceof ResourceKey<?> rk ? rk.location().toString() : currentDim;
                int cx = (Integer) FTBC_DIMPOS_X.invoke(dimPos);
                int cz = (Integer) FTBC_DIMPOS_Z.invoke(dimPos);
                byDim.computeIfAbsent(dim, k -> new ArrayList<>()).add(new int[]{cx * 16 + 8, cz * 16 + 8});
            }

            boolean multiDim = byDim.size() > 1;
            for (var entry : byDim.entrySet()) {
                String dim = entry.getKey();
                List<int[]> pts = entry.getValue();
                long sumX = 0;
                long sumZ = 0;
                for (int[] pt : pts) {
                    sumX += pt[0];
                    sumZ += pt[1];
                }
                int avgX = (int) Math.round((double) sumX / pts.size());
                int avgZ = (int) Math.round((double) sumZ / pts.size());
                int y = dim.equals(currentDim) && bot != null ? bot.getBlockY() : 64;
                String dimShort = dim.contains(":") ? dim.substring(dim.indexOf(':') + 1) : dim;
                String label = multiDim ? "团队领地中心(" + dimShort + ")" : "团队领地中心";
                out.putIfAbsent(label, new WaypointEntry(label, "FTB领地/基地", dim, avgX, y, avgZ));
            }
        } catch (ReflectiveOperationException error) {
            AMCP.LOG.warn("[AMCP] FTB Chunks territory lookup failed: {}", error.toString());
        }
    }

    public static Optional<WaypointEntry> resolveWaypoint(ServerPlayer bot, MemoryStore store,
                                                          String preferredHostName, String query) {
        List<WaypointEntry> all = collectWaypoints(bot, store, preferredHostName);
        if (all.isEmpty()) return Optional.empty();
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return Optional.of(all.get(0));

        boolean wantGrave = q.contains("坟") || q.contains("墓") || q.contains("grave") || q.contains("tomb");
        boolean wantDeath = q.contains("死") || q.contains("death") || q.contains("back");
        boolean wantHome = q.equals("家") || q.contains("home") || q.contains("回家")
                || q.contains("床") || q.contains("基地") || q.contains("领地");

        if (wantGrave) {
            for (WaypointEntry w : all) {
                if (w.category().contains("坟") || w.name().contains("坟") || w.name().contains("墓")) {
                    return Optional.of(w);
                }
            }
            for (WaypointEntry w : all) {
                if (w.category().contains("死") || w.name().contains("死")) {
                    return Optional.of(w);
                }
            }
        }
        if (wantDeath) {
            for (WaypointEntry w : all) {
                if (w.category().contains("死") || w.name().contains("死") || w.category().contains("坟")) {
                    return Optional.of(w);
                }
            }
        }
        if (wantHome) {
            for (WaypointEntry w : all) {
                if ("家".equals(w.name()) || "家".equals(w.category())) {
                    return Optional.of(w);
                }
            }
            for (WaypointEntry w : all) {
                if (w.category().contains("家") || w.category().contains("床") || w.name().contains("家") || w.name().contains("床")) {
                    return Optional.of(w);
                }
            }
        }
        for (WaypointEntry w : all) {
            if (w.name().equalsIgnoreCase(q)) return Optional.of(w);
        }
        for (WaypointEntry w : all) {
            if (w.name().toLowerCase(Locale.ROOT).contains(q)
                    || q.contains(w.name().toLowerCase(Locale.ROOT))) {
                return Optional.of(w);
            }
        }
        return Optional.empty();
    }

    /**
     * Teleports {@code bot} (requires OP >= 2) to a resolved waypoint, inline coordinate string,
     * or fallback coordinates, supporting cross-dimension travel and searching a safe 2-block landing spot.
     */
    public static String teleportToWaypoint(ServerPlayer bot, PuppetDriver driver, MemoryStore store,
                                            String preferredHostName, String query, int x, int y, int z) {
        if (bot == null || bot.getServer() == null) {
            return "FAILED (身体或服务端未就绪，无法传送)";
        }
        String cleanQuery = query == null ? "" : query.strip();
        String targetDim;
        int rawX;
        int rawY;
        int rawZ;
        String label;
        int[] parsedCoords = WaypointPrioritySupport.parseCoordinateQuery(cleanQuery);
        if (parsedCoords != null) {
            targetDim = null;
            rawX = parsedCoords[0];
            rawY = parsedCoords[1];
            rawZ = parsedCoords[2];
            label = "坐标(" + rawX + "," + rawY + "," + rawZ + ")";
        } else if (!cleanQuery.isEmpty()) {
            Optional<WaypointEntry> resolved = resolveWaypoint(bot, store, preferredHostName, cleanQuery);
            if (resolved.isEmpty()) {
                return "FAILED (未找到匹配的地图标记「" + cleanQuery + "」，可先调 waypoints(\"list\", \"\", 0, 0, 0) 查看)";
            }
            WaypointEntry wp = resolved.get();
            targetDim = normalizeDimension(wp.dimension());
            rawX = wp.x();
            rawY = wp.y();
            rawZ = wp.z();
            label = wp.name();
        } else if (x != 0 || z != 0 || y > -64) {
            targetDim = null;
            rawX = x;
            rawY = y;
            rawZ = z;
            label = "坐标(" + x + "," + y + "," + z + ")";
        } else {
            return "FAILED (请提供要传送的地图标记名或有效坐标)";
        }
        return CharacterLifecycleManager.teleportPlayerSafe(
                bot, driver, targetDim, rawX, rawY, rawZ, label);
    }

    public static String manageWaypoints(ServerPlayer bot, MemoryStore store, String preferredHostName,
                                         String action, String name, int x, int y, int z) {
        String act = action == null ? "list" : action.strip().toLowerCase(Locale.ROOT);
        String cleanName = name == null ? "" : name.strip();
        String currentDim = bot != null && bot.level() != null
                ? bot.level().dimension().location().toString()
                : "minecraft:overworld";
        String priorityBanner = WaypointPrioritySupport.formatPrioritySummary(
                AmcpConfig.mapPriority(), JOURNEYMAP_AVAILABLE, FTB_CHUNKS_AVAILABLE);

        if ("mark".equals(act) || "set".equals(act) || "add".equals(act) || "save".equals(act) || "home".equals(act)) {
            if (store == null) return "记忆库未就绪，无法保存地图标记";
            String label = cleanName.isEmpty() ? ("home".equals(act) ? "家" : "自定义地点") : cleanName;
            boolean useCurrentPos = (x == 0 && y == 0 && z == 0) || y < -64;
            BlockPos targetPos;
            if (useCurrentPos) {
                if (bot == null) return "身体未就绪，请明确传入 x, y, z 坐标";
                targetPos = bot.blockPosition();
            } else {
                targetPos = new BlockPos(x, y, z);
            }
            String kind = ("家".equals(label) || "home".equalsIgnoreCase(label) || "home".equals(act))
                    ? "waypoint:home" : "waypoint:custom";
            store.rememberPlace(new PlaceMemory(
                    label, currentDim, targetPos.getX(), targetPos.getY(), targetPos.getZ(),
                    kind, System.currentTimeMillis()));
            List<String> syncedMaps = pushWaypointToMapMods(bot, label, currentDim, targetPos);
            String syncSuffix = syncedMaps.isEmpty()
                    ? "（已存入 AMCP 记忆库；优先级: " + priorityBanner + "）"
                    : "；已同步地图: " + String.join(" + ", syncedMaps) + "（优先级: " + priorityBanner + "）";
            return "SUCCEEDED (已标记地点「" + label + "」 @ "
                    + targetPos.getX() + "," + targetPos.getY() + "," + targetPos.getZ()
                    + " [" + currentDim + "]" + syncSuffix + ")";
        }

        if ("delete".equals(act) || "remove".equals(act) || "forget".equals(act)) {
            if (store == null || cleanName.isEmpty()) return "请提供要删除的标记名称";
            store.forgetPlace(cleanName);
            boolean deletedJm = deleteJourneyMapWaypointsByName(cleanName);
            String extra = deletedJm ? "（已同步移除 JourneyMap 全局标记）" : "";
            return "SUCCEEDED (已删除地图标记「" + cleanName + "」" + extra + ")";
        }

        // Default: list all waypoints
        List<WaypointEntry> list = collectWaypoints(bot, store, preferredHostName);
        if (list.isEmpty()) {
            return "当前地图标记为空（优先级: " + priorityBanner
                    + "；暂无记录的家、死亡点、坟墓或自定义坐标；可用 map(\"mark\", \"家\", \"x y z\") 标记，或让玩家在聊天框分享小地图坐标）";
        }
        BlockPos origin = bot != null ? bot.blockPosition() : BlockPos.ZERO;
        StringBuilder sb = new StringBuilder("【地图标记与关键位置列表（共 ").append(list.size())
                .append(" 处 | 优先级: ").append(priorityBanner).append("）】\n");
        for (WaypointEntry w : list) {
            sb.append("- [").append(w.category()).append("] ").append(w.name())
                    .append(" @ (").append(w.x()).append(", ").append(w.y()).append(", ").append(w.z())
                    .append(") 维度=").append(w.dimension());
            if (bot != null && currentDim.equals(w.dimension())) {
                int dist = (int) Math.round(Math.hypot(w.x() - origin.getX(), w.z() - origin.getZ()));
                String dir = BiomeLocator.directionTo(origin, new BlockPos(w.x(), w.y(), w.z()));
                sb.append(" (距离=").append(dist).append("格, 方位=").append(dir).append(')');
            }
            sb.append('\n');
        }
        sb.append("提示：近距离可调 map(\"go\", \"地点名\") 寻路前往；远距离/跨维度可调 map(\"tp\", \"地点名或坐标\") 直接传送，或调 map(\"grave\") 自动找回坟墓遗物。");
        return sb.toString().stripTrailing();
    }

    private static void appendJourneyMapWaypoints(ServerPlayer bot, ServerPlayer host, String currentDim,
                                                  Map<String, WaypointEntry> out) {
        if (!JOURNEYMAP_AVAILABLE || JM_SERVER_API == null) return;
        try {
            Object globalRaw = JM_GET_GLOBAL_WAYPOINTS.invoke(JM_SERVER_API);
            if (globalRaw instanceof Collection<?> globals) {
                for (Object wp : globals) {
                    addJourneyMapEntry(wp, "JourneyMap(全局)", currentDim, out);
                }
            }
            if (host != null) {
                Object hostRaw = JM_GET_PLAYER_WAYPOINTS.invoke(JM_SERVER_API, host);
                if (hostRaw instanceof Collection<?> list) {
                    for (Object wp : list) {
                        addJourneyMapEntry(wp, "JourneyMap(" + host.getName().getString() + ")", currentDim, out);
                    }
                }
            }
            if (bot != null) {
                Object botRaw = JM_GET_PLAYER_WAYPOINTS.invoke(JM_SERVER_API, bot);
                if (botRaw instanceof Collection<?> list) {
                    for (Object wp : list) {
                        addJourneyMapEntry(wp, "JourneyMap", currentDim, out);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException err) {
            AMCP.LOG.warn("[AMCP] JourneyMap waypoint query failed: {}", err.toString());
        }
    }

    private static void addJourneyMapEntry(Object wp, String category, String fallbackDim,
                                           Map<String, WaypointEntry> out) throws ReflectiveOperationException {
        if (wp == null) return;
        if (JM_WP_IS_ENABLED != null && !Boolean.TRUE.equals(JM_WP_IS_ENABLED.invoke(wp))) return;
        String name = String.valueOf(JM_WP_GET_NAME.invoke(wp)).strip();
        if (name.isEmpty()) return;
        int x = (Integer) JM_WP_GET_X.invoke(wp);
        int y = (Integer) JM_WP_GET_Y.invoke(wp);
        int z = (Integer) JM_WP_GET_Z.invoke(wp);
        String rawDim = String.valueOf(JM_WP_GET_DIM.invoke(wp));
        String dim = rawDim == null || rawDim.isBlank() ? fallbackDim : normalizeDimension(rawDim);
        out.putIfAbsent(name, new WaypointEntry(name, category, dim, x, y, z));
    }

    private static List<String> pushWaypointToMapMods(ServerPlayer bot, String label, String dimId, BlockPos pos) {
        List<String> synced = new ArrayList<>(2);
        if (bot == null || bot.getServer() == null) return synced;
        List<WaypointPrioritySupport.MapBackend> order = WaypointPrioritySupport.resolveOrder(
                AmcpConfig.mapPriority(), JOURNEYMAP_AVAILABLE, FTB_CHUNKS_AVAILABLE || FTB_CHUNKS_WAYPOINT_PUSH_AVAILABLE);
        boolean syncSecondary = AmcpConfig.isMapSyncSecondary();
        for (WaypointPrioritySupport.MapBackend backend : order) {
            boolean ok = false;
            if (backend == WaypointPrioritySupport.MapBackend.JOURNEYMAP) {
                ok = pushWaypointToJourneyMap(label, dimId, pos);
                if (ok) synced.add("JourneyMap" + (synced.isEmpty() ? "(主)" : "(备)"));
            } else if (backend == WaypointPrioritySupport.MapBackend.FTBCHUNKS) {
                ok = pushWaypointToFtbChunks(bot.getServer(), label, dimId, pos);
                if (ok) synced.add("FTB Chunks" + (synced.isEmpty() ? "(主)" : "(备)"));
            }
            if (ok && !syncSecondary) {
                break;
            }
        }
        return synced;
    }

    private static boolean pushWaypointToJourneyMap(String label, String dimId, BlockPos pos) {
        if (!JOURNEYMAP_AVAILABLE || JM_SERVER_API == null || JM_CREATE_SERVER_WAYPOINT == null) return false;
        try {
            deleteJourneyMapWaypointsByNameInternal(label, true);
            Object wp = JM_CREATE_SERVER_WAYPOINT.invoke(null, AMCP.MODID, pos, label, dimId, false, true);
            if (wp == null) return false;
            JM_ADD_GLOBAL_WAYPOINT.invoke(JM_SERVER_API, wp);
            broadcastJourneyMapGlobalScope();
            return true;
        } catch (ReflectiveOperationException | RuntimeException err) {
            AMCP.LOG.warn("[AMCP] JourneyMap addGlobalWaypoint failed: {}", err.toString());
            return false;
        }
    }

    private static boolean deleteJourneyMapWaypointsByName(String label) {
        return deleteJourneyMapWaypointsByNameInternal(label, false);
    }

    private static boolean deleteJourneyMapWaypointsByNameInternal(String label, boolean onlyAmcpOwned) {
        if (!JOURNEYMAP_AVAILABLE || JM_SERVER_API == null || label == null || label.isBlank()) return false;
        try {
            Object globalRaw = JM_GET_GLOBAL_WAYPOINTS.invoke(JM_SERVER_API);
            if (!(globalRaw instanceof Collection<?> globals)) return false;
            List<String> toDelete = new ArrayList<>();
            for (Object wp : globals) {
                if (wp == null) continue;
                String wpName = String.valueOf(JM_WP_GET_NAME.invoke(wp)).strip();
                if (!label.equalsIgnoreCase(wpName)) continue;
                if (onlyAmcpOwned && JM_WP_GET_MOD_ID != null) {
                    String modId = String.valueOf(JM_WP_GET_MOD_ID.invoke(wp));
                    if (!AMCP.MODID.equals(modId)) continue;
                }
                toDelete.add(String.valueOf(JM_WP_GET_GUID.invoke(wp)));
            }
            for (String guid : toDelete) {
                JM_DELETE_GLOBAL_WAYPOINT.invoke(JM_SERVER_API, guid);
            }
            if (!toDelete.isEmpty()) {
                broadcastJourneyMapGlobalScope();
                return true;
            }
            return false;
        } catch (ReflectiveOperationException | RuntimeException err) {
            AMCP.LOG.warn("[AMCP] JourneyMap deleteGlobalWaypoint failed: {}", err.toString());
            return false;
        }
    }

    private static void broadcastJourneyMapGlobalScope() {
        if (JM_INSTANCE_GET == null || JM_GET_WP_HANDLER == null || JM_BROADCAST_GLOBAL == null) return;
        try {
            Object inst = JM_INSTANCE_GET.invoke(null);
            if (inst == null) return;
            Object handler = JM_GET_WP_HANDLER.invoke(inst);
            if (handler != null) {
                JM_BROADCAST_GLOBAL.invoke(handler);
            }
        } catch (ReflectiveOperationException | RuntimeException err) {
            AMCP.LOG.warn("[AMCP] JourneyMap broadcastGlobalScope failed: {}", err.toString());
        }
    }

    private static boolean pushWaypointToFtbChunks(MinecraftServer server, String label, String dimId, BlockPos pos) {
        if (!FTB_CHUNKS_WAYPOINT_PUSH_AVAILABLE || server == null
                || FTBC_ADD_WAYPOINT_CTOR == null || ARCH_SEND_TO_PLAYER == null) {
            return false;
        }
        try {
            ResourceLocation dimRl = ResourceLocation.tryParse(normalizeDimension(dimId));
            ResourceKey<Level> dimKey = dimRl != null
                    ? ResourceKey.create(Registries.DIMENSION, dimRl)
                    : Level.OVERWORLD;
            GlobalPos gpos = GlobalPos.of(dimKey, pos);
            int color = ("家".equals(label) || "home".equalsIgnoreCase(label)) ? 0xFF55FF55 : 0xFF55CCFF;
            Object packet = FTBC_ADD_WAYPOINT_CTOR.newInstance(label, gpos, color, false);
            int sent = 0;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (BodyAdapter.isAmcpBody(player)) continue;
                ARCH_SEND_TO_PLAYER.invoke(null, player, packet);
                sent++;
            }
            return sent > 0;
        } catch (ReflectiveOperationException | RuntimeException err) {
            AMCP.LOG.warn("[AMCP] FTB Chunks AddWaypointPacket send failed: {}", err.toString());
            return false;
        }
    }

    public static String summarizeWaypointsForStatus(ServerPlayer bot, MemoryStore store, String preferredHostName) {
        List<WaypointEntry> list = collectWaypoints(bot, store, preferredHostName);
        if (list.isEmpty()) return "";
        BlockPos origin = bot != null ? bot.blockPosition() : BlockPos.ZERO;
        String currentDim = bot != null && bot.level() != null
                ? bot.level().dimension().location().toString()
                : "minecraft:overworld";
        List<String> items = new ArrayList<>();
        int shown = 0;
        for (WaypointEntry w : list) {
            if (shown++ >= 8) break;
            String distTag = "";
            if (bot != null && currentDim.equals(w.dimension())) {
                int dist = (int) Math.round(Math.hypot(w.x() - origin.getX(), w.z() - origin.getZ()));
                distTag = ",d=" + dist + "m";
            }
            items.add(w.name() + "[" + w.category() + "]@("
                    + w.x() + "," + w.y() + "," + w.z() + distTag + ")");
        }
        return "地图标记(家/坟墓/死亡点/自定义): " + String.join(", ", items);
    }

    private static ServerPlayer resolveHostPlayer(ServerPlayer bot, String preferredHostName) {
        if (bot == null || bot.getServer() == null) return null;
        MinecraftServer server = bot.getServer();
        if (preferredHostName != null && !preferredHostName.isBlank()) {
            ServerPlayer named = server.getPlayerList().getPlayerByName(preferredHostName.strip());
            if (named != null && named != bot && !BodyAdapter.isAmcpBody(named)) {
                return named;
            }
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p != bot && !BodyAdapter.isAmcpBody(p)) {
                return p;
            }
        }
        return null;
    }
}
