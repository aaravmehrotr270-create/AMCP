package io.github.amcp;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-JVM validation and multiplayer conversation continuity helpers shared by
 * {@link AmcpCommands} and {@link CharacterRegistry}.
 */
final class MultiplayerGuardSupport {

    static final long CONVERSATION_CONTINUITY_MS = 90_000L;
    static final int MAX_RECENT_CONVERSATIONS = 64;

    private MultiplayerGuardSupport() {
    }

    static boolean isValidCharacterName(String name) {
        return name != null && name.matches("[A-Za-z0-9_]{1,16}");
    }

    static final class ConversationTracker {
        private record Entry(String characterName, long millis) {}

        private final Map<String, Entry> bySpeaker = new LinkedHashMap<>();

        synchronized void note(String speaker, String characterName, long nowMillis) {
            if (speaker == null || speaker.isBlank() || characterName == null || characterName.isBlank()) {
                return;
            }
            String key = speaker.strip().toLowerCase(Locale.ROOT);
            bySpeaker.remove(key);
            bySpeaker.put(key, new Entry(characterName.strip(), nowMillis));
            while (bySpeaker.size() > MAX_RECENT_CONVERSATIONS) {
                var it = bySpeaker.entrySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else {
                    break;
                }
            }
        }

        synchronized String recentPartner(String speaker, long nowMillis) {
            if (speaker == null || speaker.isBlank()) return null;
            Entry entry = bySpeaker.get(speaker.strip().toLowerCase(Locale.ROOT));
            if (entry == null || (nowMillis - entry.millis()) > CONVERSATION_CONTINUITY_MS) {
                return null;
            }
            return entry.characterName();
        }

        synchronized void clear() {
            bySpeaker.clear();
        }
    }
}
