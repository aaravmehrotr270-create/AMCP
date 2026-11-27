package io.github.amcp;

import io.github.amcp.mind.MindSettings;
import io.github.amcp.net.AddSkinPayload;
import io.github.amcp.net.ConfigResultPayload;
import io.github.amcp.net.OpenConfigPayload;
import io.github.amcp.net.SaveConfigPayload;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Server side of the right-click config GUI: collects a character's current
 * settings for the screen, and writes + hot-reloads them on save.
 */
public final class AmcpConfigService {
    private static final String MASK_MARK = "****";
    private static final int MAX_PERSONA = 12_000;

    private AmcpConfigService() {
    }

    /** Send the current config of {@code target} to {@code viewer} (OP only). */
    public static void open(ServerPlayer viewer, ServerPlayer target) {
        if (viewer == null || target == null) return;
        if (!viewer.hasPermissions(2)) {
            viewer.sendSystemMessage(Component.literal("[AMCP] 需要管理员权限才能修改配置"));
            return;
        }
        CharacterRuntime runtime = AMCP.REGISTRY.byName(target.getName().getString());
        if (runtime == null || runtime.mind() == null) {
            viewer.sendSystemMessage(Component.literal("[AMCP] 角色还没有就绪: " + target.getName().getString()));
            return;
        }
        if (!viewer.connection.hasChannel(OpenConfigPayload.TYPE)) {
            viewer.sendSystemMessage(Component.literal(
                    "[AMCP] 你的客户端没有安装 AMCP 模组，无法打开配置界面"));
            return;
        }
        MindSettings settings = MindSettings.load(runtime.mindConfigPath(), runtime.defaultMindConfigPath());
        String characters = String.join("\n",
                AMCP.REGISTRY.all().stream().map(CharacterRuntime::name).toList());
        PacketDistributor.sendToPlayer(viewer, new OpenConfigPayload(
                runtime.name(),
                new OpenConfigPayload.Core(
                        settings.baseUrl(),
                        settings.model(),
                        mask(settings.apiKey()),
                        runtime.mind().status(),
                        runtime.mind().personaText()),
                new OpenConfigPayload.Look(target.getId(), characters)));
    }

    /** Re-open the screen focused on another character (skin tab roster click). */
    public static void selectCharacter(ServerPlayer player, String character) {
        if (player == null) return;
        if (!player.hasPermissions(2)) {
            reply(player, character, false, "需要管理员权限");
            return;
        }
        CharacterRuntime runtime = AMCP.REGISTRY.byName(character);
        if (runtime == null || runtime.bot() == null) {
            reply(player, character, false, "角色不在线: " + character);
            return;
        }
        open(player, runtime.bot());
    }

    /** Write the per-character config/persona, apply the skin, reload the mind. */
    public static void apply(net.minecraft.world.entity.player.Player player, SaveConfigPayload payload) {
        if (!(player instanceof ServerPlayer serverPlayer)) return;
        if (!serverPlayer.hasPermissions(2)) {
            reply(serverPlayer, payload.character(), false, "需要管理员权限");
            return;
        }
        CharacterRuntime runtime = AMCP.REGISTRY.byName(payload.character());
        if (runtime == null || runtime.mind() == null) {
            reply(serverPlayer, payload.character(), false, "角色不在线: " + payload.character());
            return;
        }
        Path configPath = runtime.mindConfigPath();
        if (configPath == null) {
            reply(serverPlayer, payload.character(), false, "没有可写的配置路径");
            return;
        }
        String baseUrl = tidy(payload.baseUrl());
        String model = tidy(payload.model());
        if (baseUrl.isBlank() || model.isBlank()) {
            reply(serverPlayer, payload.character(), false, "接口地址和模型名不能为空");
            return;
        }
        if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        String apiKey = tidy(payload.apiKey());
        if (apiKey.contains(MASK_MARK)) apiKey = "";
        if (!apiKey.isEmpty() && (apiKey.startsWith("http://") || apiKey.startsWith("https://"))) {
            int skIdx = apiKey.indexOf("sk-");
            if (skIdx > 0) {
                AMCP.LOG.warn("[AMCP] stripped accidental URL prefix from API key for {}", runtime.name());
                apiKey = apiKey.substring(skIdx).strip();
            } else {
                reply(serverPlayer, payload.character(), false, "API Key 格式错误（不能填写网址）");
                return;
            }
        }

        boolean written = MindSettings.write(configPath, baseUrl, model, apiKey);
        if (!written) {
            reply(serverPlayer, payload.character(), false, "写入 " + configPath + " 失败（看服务器日志）");
            return;
        }
        String personaError = writePersona(runtime, payload.persona());
        if (personaError != null) {
            reply(serverPlayer, payload.character(), false, personaError);
            return;
        }
        runtime.mind().reload();
        AMCP.LOG.info("[AMCP] config saved for {}: base={} model={} key={} persona={}",
                runtime.name(), baseUrl, model,
                apiKey.isBlank() ? "(unchanged)" : "(updated)",
                payload.persona() == null || payload.persona().isBlank() ? "(default)" : "(custom)");
        reply(serverPlayer, payload.character(), true,
                "已保存 " + runtime.name() + " 的配置，正在重新连接模型…");
    }

    /** Add a custom skin and push a refreshed screen to the requester. */
    public static void addSkin(ServerPlayer player, AddSkinPayload payload) {
        if (player == null || payload == null) return;
        CharacterRuntime runtime = AMCP.REGISTRY.byName(payload.character());
        if (!player.hasPermissions(2) || runtime == null || runtime.bot() == null) {
            reply(player, payload.character(), false, "无法添加皮肤（权限或角色状态）");
            return;
        }
        byte[] png = payload.png();
        int[] size = pngSize(png);
        if (size == null) {
            reply(player, payload.character(), false, "这不是有效的 PNG 文件");
            return;
        }
        if (size[0] != 64 || (size[1] != 64 && size[1] != 32)) {
            reply(player, payload.character(), false,
                    "皮肤尺寸必须是 64x64（旧版 64x32），当前是 " + size[0] + "x" + size[1]);
            return;
        }
        if (png.length > 256 * 1024) {
            reply(player, payload.character(), false, "图片太大（上限 256KB）");
            return;
        }
        String id = skinId(payload.fileName());
        for (int n = 2; n < 10; n++) {
            if (SkinPool.get(id) == null) break;
            id = skinId(payload.fileName()) + "-" + n;
        }
        if (!SkinPool.addLocal(id, png)) {
            reply(player, payload.character(), false, "写入皮肤失败（看服务器日志）");
            return;
        }
        CharacterStore.setSkin(runtime.name(), id);
        SkinSync.broadcast(runtime.name());
        AMCP.LOG.info("[AMCP] skin {} applied to {} from {}", id, runtime.name(), payload.fileName());
        player.sendSystemMessage(Component.literal("[AMCP] 已使用皮肤 " + id));
        open(player, runtime.bot());
    }

    /** Lowercase file name without extension, limited to the skin id charset. */
    private static String skinId(String fileName) {
        String base = fileName == null ? "" : fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        String id = base.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "_")
                .replaceAll("^_+|_+$", "");
        if (id.isEmpty()) id = "custom";
        return id.length() > 28 ? id.substring(0, 28) : id;
    }

    /** Width/height from the PNG header, or null when the bytes are not a PNG. */
    private static int[] pngSize(byte[] png) {
        if (png == null || png.length < 24) return null;
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < signature.length; i++) {
            if (png[i] != signature[i]) return null;
        }
        if (png[12] != 'I' || png[13] != 'H' || png[14] != 'D' || png[15] != 'R') return null;
        int width = readInt(png, 16);
        int height = readInt(png, 20);
        return new int[]{width, height};
    }

    private static int readInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    /** Returns an error message, or null on success. Blank persona removes the override. */
    private static String writePersona(CharacterRuntime runtime, String persona) {
        Path path = runtime.personaPath();
        if (path == null) return null;
        try {
            if (persona == null || persona.isBlank()) {
                Files.deleteIfExists(path);
                return null;
            }
            if (persona.length() > MAX_PERSONA) {
                return "人设太长（上限 " + MAX_PERSONA + " 字符）";
            }
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            Files.writeString(path, persona, StandardCharsets.UTF_8);
            return null;
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] could not write persona {}: {}", path, error.toString());
            return "写入人设文件失败（看服务器日志）";
        }
    }

    private static void reply(ServerPlayer player, String character, boolean ok, String message) {
        if (player.connection.hasChannel(ConfigResultPayload.TYPE)) {
            PacketDistributor.sendToPlayer(player, new ConfigResultPayload(character, ok, message));
        } else {
            player.sendSystemMessage(Component.literal("[AMCP] " + message));
        }
    }

    private static String tidy(String value) {
        return value == null ? "" : value.strip();
    }

    static String mask(String key) {
        if (key == null || key.isBlank()) return "";
        if (key.length() <= 8) return MASK_MARK;
        return key.substring(0, 4) + MASK_MARK + key.substring(key.length() - 4);
    }
}
