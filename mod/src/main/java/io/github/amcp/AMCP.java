package io.github.amcp;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(AMCP.MODID)
public class AMCP {
    public static final String MODID = "amcp";
    public static final Logger LOG = LoggerFactory.getLogger("AMCP");
    /** The one runtime registry (Vx1 §5.1); raw static fields of character state are banned. */
    public static final CharacterRegistry REGISTRY = new CharacterRegistry();
    /**
     * Bumped whenever a round of fixes lands, so a log or /amcp debug proves
     * which build is actually running (a stale server process was mistaken for
     * a failed fix once).
     */
    public static final String BUILD_TAG = "2026-11-28.r84";

    public AMCP(IEventBus modEventBus, ModContainer modContainer) {
        // 玩家说话 → 进 journal + Java mind；不再有 MCP 轮询。
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(AmcpChat::onChat);
        // 右键身体 → 打开该角色的配置界面。
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.register(ConfigInteractHooks.class);
        // 配置界面的网络包（两端共用，客户端逻辑在客户端类里）。
        modEventBus.addListener(io.github.amcp.net.AmcpNetwork::register);
        if (FMLEnvironment.dist.isClient()) {
            io.github.amcp.client.ClientBridge.install();
            // Tier 1 vision: capture offscreen after the main render pass.
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                    io.github.amcp.client.ClientBridge::onRenderFramePost);
            // Build projection ghost (vx1 §9.5b).
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                    io.github.amcp.client.BuildProjectionClient::onRenderStage);
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                    (net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut event)
                            -> io.github.amcp.client.BuildProjectionClient.clear());
        }
        // 真实服务器：启动 Java mind、生成假玩家、每 tick 驱动。
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.register(ServerHooks.class);
        LOG.info("[AMCP] booted. build={} dist={} production={}",
                BUILD_TAG, FMLEnvironment.dist, FMLEnvironment.production);
    }
}