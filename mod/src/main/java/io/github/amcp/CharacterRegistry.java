package io.github.amcp;

import net.minecraft.server.level.ServerPlayer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The only owner of character runtimes (Vx1 §5.1). It is a registry, not a
 * facade: it exposes no domain getters, so a caller that wants an arbiter asks
 * its own {@link CharacterRuntime}.
 */
public final class CharacterRegistry {
    private final Map<UUID, CharacterRuntime> runtimes = new LinkedHashMap<>();
    private volatile CharacterRuntime primary;
    /** True when primary came from a primary bind, not from a lone extra. */
    private boolean primaryExplicit;
    private long tick;
    private final MultiplayerGuardSupport.ConversationTracker recentConversations =
            new MultiplayerGuardSupport.ConversationTracker();

    public synchronized void noteConversation(String speaker, String characterName) {
        noteConversation(speaker, characterName, System.currentTimeMillis());
    }

    synchronized void noteConversation(String speaker, String characterName, long nowMillis) {
        recentConversations.note(speaker, characterName, nowMillis);
    }

    synchronized String recentConversationPartner(String speaker, long nowMillis) {
        return recentConversations.recentPartner(speaker, nowMillis);
    }

    /** Bind one body. A primary bind replaces the previous primary runtime. */
    public synchronized CharacterRuntime bind(ServerPlayer body, String name, boolean primary) {
        if (body == null) return null;
        UUID id = body.getUUID();
        CharacterRuntime existing = runtimes.remove(id);
        if (existing != null) existing.dispose();
        if (primary) {
            CharacterRuntime old = this.primary;
            if (old != null && old.bot() != body && primaryExplicit) {
                runtimes.values().remove(old);
                old.dispose();
            }
            this.primary = null;
            this.primaryExplicit = false;
        }
        CharacterRuntime runtime = new CharacterRuntime(body, name, primary ? null : name, primary);
        runtimes.put(id, runtime);
        if (primary) {
            this.primary = runtime;
            this.primaryExplicit = true;
        } else if (this.primary == null) {
            this.primary = runtime;
        }
        return runtime;
    }

    public synchronized boolean remove(UUID id) {
        CharacterRuntime runtime = id == null ? null : runtimes.remove(id);
        if (runtime == null) return false;
        runtime.dispose();
        if (primary == runtime) {
            primary = runtimes.isEmpty() ? null : runtimes.values().iterator().next();
            primaryExplicit = false;
        }
        return true;
    }

    public synchronized CharacterRuntime byBody(UUID id) {
        return id == null ? null : runtimes.get(id);
    }

    /** Case-insensitive display-name lookup. */
    public synchronized CharacterRuntime byName(String name) {
        if (name == null || name.isBlank()) return null;
        for (CharacterRuntime runtime : runtimes.values()) {
            if (name.equalsIgnoreCase(runtime.name())) return runtime;
        }
        return null;
    }

    /** Explicit name/alias wins, else recent multi-turn partner (within 90s, unrestricted server range), else nearest, else primary. */
    public synchronized CharacterRuntime forChat(String text, ServerPlayer speaker) {
        List<CharacterRuntime> matched = matchedByName(text);
        if (!matched.isEmpty()) return matched.get(0);
        if (speaker != null) {
            String priorPartner = recentConversationPartner(
                    speaker.getName().getString(), System.currentTimeMillis());
            if (priorPartner != null) {
                CharacterRuntime prior = byName(priorPartner);
                ServerPlayer priorBot = prior == null ? null : prior.bot();
                if (priorBot != null && priorBot.isAlive()
                        && priorBot.level() == speaker.level()) {
                    return prior;
                }
            }
            CharacterRuntime nearest = null;
            double best = Double.MAX_VALUE;
            for (CharacterRuntime runtime : runtimes.values()) {
                ServerPlayer bot = runtime.bot();
                if (bot == null || bot.level() != speaker.level()) continue;
                double distance = bot.distanceToSqr(speaker);
                if (distance < best) {
                    best = distance;
                    nearest = runtime;
                }
            }
            if (nearest != null) return nearest;
        }
        return primary;
    }

    /**
     * Resolves which character(s) a public chat line is addressed to.
     * Explicit name/alias wins; unaddressed bot remarks never wake other bots.
     */
    public synchronized List<CharacterRuntime> chatAddressees(
            String text, ServerPlayer speaker, boolean fromBot) {
        List<CharacterRuntime> named = matchedByName(text);
        if (!named.isEmpty()) return named;
        if (fromBot) return List.of();
        if (isGroupAddress(text)) return all();
        CharacterRuntime single = forChat(text, speaker);
        return single == null ? List.of() : List.of(single);
    }

    private List<CharacterRuntime> matchedByName(String text) {
        if (text == null || text.isBlank()) return List.of();
        String lower = text.toLowerCase(Locale.ROOT);
        record Candidate(CharacterRuntime runtime, String token) {}
        List<Candidate> candidates = new ArrayList<>();
        for (CharacterRuntime runtime : runtimes.values()) {
            String name = runtime.name();
            if (name == null || name.isBlank()) continue;
            String key = name.toLowerCase(Locale.ROOT);
            candidates.add(new Candidate(runtime, key));
            if ("xiaojing".equals(key)) candidates.add(new Candidate(runtime, "小鲸"));
            if ("lingling".equals(key)) {
                candidates.add(new Candidate(runtime, "玲玲"));
                candidates.add(new Candidate(runtime, "灵灵"));
            }
        }
        candidates.sort((a, b) -> Integer.compare(b.token().length(), a.token().length()));
        boolean[] covered = new boolean[lower.length()];
        List<CharacterRuntime> out = new ArrayList<>();
        for (Candidate c : candidates) {
            int from = 0;
            boolean matchedHere = false;
            while ((from = lower.indexOf(c.token(), from)) >= 0) {
                int end = from + c.token().length();
                boolean overlaps = false;
                for (int i = from; i < end; i++) {
                    if (covered[i]) {
                        overlaps = true;
                        break;
                    }
                }
                if (!overlaps) {
                    for (int i = from; i < end; i++) covered[i] = true;
                    matchedHere = true;
                }
                from++;
            }
            if (matchedHere && !out.contains(c.runtime())) {
                out.add(c.runtime());
            }
        }
        return out;
    }

    private static boolean isGroupAddress(String text) {
        if (text == null || text.isBlank()) return false;
        return text.contains("大家") || text.contains("你们") || text.contains("所有人") || text.contains("各位");
    }

    public synchronized List<CharacterRuntime> all() {
        return List.copyOf(new ArrayList<>(runtimes.values()));
    }

    public CharacterRuntime primary() {
        return primary;
    }

    public long tick() {
        return tick;
    }

    /** Pre-tick steering hook: steer live bodies before FakePlayer entity physics run. */
    public void tickPre() {
        for (CharacterRuntime runtime : all()) {
            if (runtime.ready()) {
                runtime.tickPre();
            }
        }
    }

    /** Server-thread tick: advance every live character, dispose dead ones. */
    public void tickServer() {
        long now = ++tick;
        for (CharacterRuntime runtime : all()) {
            if (!runtime.ready()) {
                AMCP.LOG.warn("[AMCP] bot 已经没了，自动解绑");
                remove(runtime.bot().getUUID());
                continue;
            }
            runtime.tick(now);
        }
    }

    /** Persist each character's current position into the save roster. */
    public void saveRoster() {
        for (CharacterRuntime runtime : all()) {
            ServerPlayer bot = runtime.bot();
            if (bot != null) {
                CharacterStore.upsert(runtime.name(), bot.getX(), bot.getY(), bot.getZ());
            }
        }
    }

    /** Dispose every runtime; used when the server stops. */
    public synchronized void clear() {
        for (CharacterRuntime runtime : new ArrayList<>(runtimes.values())) {
            runtime.dispose();
        }
        runtimes.clear();
        recentConversations.clear();
        primary = null;
        primaryExplicit = false;
    }

    /** Collision-free file/directory key for arbitrary character names. */
    public static String safeStorageKey(String characterName) {
        String raw = characterName == null ? "" : characterName.strip();
        if (raw.matches("[A-Za-z0-9_-]+")) return raw;
        String prefix = raw.replaceAll("[^A-Za-z0-9_-]", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        if (prefix.isEmpty()) prefix = "char";
        if (prefix.length() > 16) prefix = prefix.substring(0, 16);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(12);
            for (int i = 0; i < 6; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i]));
            }
            return prefix + "_" + hex;
        } catch (NoSuchAlgorithmException unreachable) {
            return prefix + "_" + Integer.toHexString(raw.hashCode());
        }
    }
}
