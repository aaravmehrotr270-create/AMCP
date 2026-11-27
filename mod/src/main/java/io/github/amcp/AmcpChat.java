package io.github.amcp;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.ServerChatEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 聊天通道：玩家说的话能进大脑，大脑能让机器人开口。
 */
public final class AmcpChat {

    private static final int MAX_RECENT = 50;
    private static final Deque<String> RECENT = new ArrayDeque<>();
    private static final Deque<String> SAID = new ArrayDeque<>();
    /** 自增序号：大脑靠它区分"同一句话又喊了一次"和"这条已经处理过了"。
     *  之前按文本去重，玩家连喊两次"挖沙子"只响应第一次，看起来像死了。 */
    private static long SEQ = 0;
    /** Wall clock of the last line a real host typed; §11.3 turn-taking reads it. */
    private static volatile long lastHostChatMillis;
    private static volatile long lastAnyChatMillis;
    private static int botExchangesSinceHuman;

    private AmcpChat() {
    }

    /** Milliseconds since the host last spoke, or MAX_VALUE before any line. */
    public static long millisSinceHostChat() {
        long last = lastHostChatMillis;
        return last == 0 ? Long.MAX_VALUE : System.currentTimeMillis() - last;
    }

    /** Milliseconds since any player or bot spoke publicly, or MAX_VALUE before any line. */
    public static long millisSinceAnyChat() {
        long last = lastAnyChatMillis;
        return last == 0 ? Long.MAX_VALUE : System.currentTimeMillis() - last;
    }

    /** 由 NeoForge 事件总线调用。 */
    public static void onChat(ServerChatEvent event) {
        record(event.getPlayer().getName().getString(), event.getPlayer(), event.getMessage().getString());
    }

    public static void record(String who, String text) {
        record(who, null, text);
    }

    private static synchronized void record(String who, ServerPlayer speaker, String text) {
        long now = System.currentTimeMillis();
        if (speaker != null) {
            lastHostChatMillis = now;
            botExchangesSinceHuman = 0;
        } else {
            botExchangesSinceHuman = 0;
        }
        lastAnyChatMillis = now;
        String line = (++SEQ) + "|" + who + ": " + text;
        RECENT.addLast(line);
        while (RECENT.size() > MAX_RECENT) {
            RECENT.removeFirst();
        }
        List<CharacterRuntime> online = AMCP.REGISTRY.all();
        if (online.isEmpty()) {
            AMCP.LOG.info("[AMCP] 收到聊天 {}: {} (没有角色在线)", who, text);
            return;
        }
        if (speaker != null) {
            ModpackWaypointBridge.tryCaptureChatWaypoint(speaker, text);
        }
        List<CharacterRuntime> addressed = AMCP.REGISTRY.chatAddressees(text, speaker, false);
        if (speaker != null && !addressed.isEmpty()) {
            AMCP.REGISTRY.noteConversation(who, addressed.get(0).name());
        }
        String fact = speaker != null ? rememberedFact(text) : null;
        StringBuilder targetNames = new StringBuilder();
        for (CharacterRuntime rt : addressed) {
            if (!targetNames.isEmpty()) targetNames.append(',');
            targetNames.append(rt.name());
        }
        AMCP.LOG.info("[AMCP] 收到公屏聊天 {}: {} (addressed=[{}], visibleTo={})",
                who, text, targetNames, online.size());
        for (CharacterRuntime rt : online) {
            io.github.amcp.mind.MindRuntime mind = rt.mind();
            if (addressed.contains(rt)) {
                rt.noteChatSpeaker(who);
                if (speaker != null && fact != null) {
                    rt.rememberHostFact(who, fact);
                }
                rt.perception().event(io.github.amcp.snapshot.EventKind.HOST_CHAT,
                        "CHAT|" + line, java.util.Map.of("speaker", who, "text", text));
                if (mind != null) mind.onChat(who, text, false);
            } else {
                if (mind != null) mind.observePublicChat(who, text, false);
            }
        }
    }

    /** A deterministic "记住/记得…" fact, or null; no language model involved. */
    static String rememberedFact(String text) {
        if (text == null) return null;
        int at = text.indexOf("记住");
        if (at < 0) at = text.indexOf("记得");
        if (at < 0) return null;
        String fact = text.substring(at + 2).strip();
        if (fact.startsWith("了") || fact.startsWith("，") || fact.startsWith(",")) {
            fact = fact.substring(1).strip();
        }
        if (fact.isBlank() || fact.length() > 200) return null;
        return fact;
    }

    public static synchronized List<String> recent(int limit) {
        List<String> all = new ArrayList<>(RECENT);
        int from = Math.max(0, all.size() - Math.max(1, limit));
        return all.subList(from, all.size());
    }

    public static synchronized String lastSaid() {
        return SAID.isEmpty() ? "" : SAID.peekLast();
    }

    public static synchronized void clear() {
        RECENT.clear();
    }

    /**
     * 让机器人以玩家身份说话。
     *
     * 用 chat.type.text 这个翻译键广播，客户端会渲染成 &lt;名字&gt; 内容，
     * 和真人发消息一模一样——不是灰色的系统提示。
     */
    public static void say(ServerPlayer speaker, String text) {
        if (speaker == null || speaker.getServer() == null || text == null || text.isBlank()) {
            return;
        }
        AMCP.LOG.info("[AMCP] say: {}", text);
        synchronized (AmcpChat.class) {
            lastAnyChatMillis = System.currentTimeMillis();
            SAID.addLast(text);
            while (SAID.size() > MAX_RECENT) SAID.removeFirst();
        }
        Component line = Component.translatable("chat.type.text",
                speaker.getDisplayName(), Component.literal(text));
        speaker.getServer().getPlayerList().broadcastSystemMessage(line, false);
        relayBotPublicChat(speaker, text);
    }

    private static synchronized void relayBotPublicChat(ServerPlayer speaker, String text) {
        CharacterRuntime senderRt = AMCP.REGISTRY.byBody(speaker.getUUID());
        String senderName = senderRt != null ? senderRt.name() : speaker.getName().getString();
        List<CharacterRuntime> addressed = AMCP.REGISTRY.chatAddressees(text, speaker, true);
        boolean canTriggerBotReply = botExchangesSinceHuman < 1 && !addressed.isEmpty();
        if (canTriggerBotReply) botExchangesSinceHuman++;
        for (CharacterRuntime rt : AMCP.REGISTRY.all()) {
            if (rt.bot() == speaker) continue;
            io.github.amcp.mind.MindRuntime mind = rt.mind();
            if (mind == null) continue;
            if (canTriggerBotReply && addressed.contains(rt)) {
                mind.onChat(senderName, text, true);
            } else {
                mind.observePublicChat(senderName, text, true);
            }
        }
    }
}