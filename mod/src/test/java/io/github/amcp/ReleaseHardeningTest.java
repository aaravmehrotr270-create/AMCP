package io.github.amcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseHardeningTest {

    @Test
    void validatesCharacterNamesForSafeMultiplayerRosterAndStorage() {
        assertTrue(MultiplayerGuardSupport.isValidCharacterName("XiaoJing"));
        assertTrue(MultiplayerGuardSupport.isValidCharacterName("Bot_01"));
        assertTrue(MultiplayerGuardSupport.isValidCharacterName("a"));

        assertFalse(MultiplayerGuardSupport.isValidCharacterName(null));
        assertFalse(MultiplayerGuardSupport.isValidCharacterName(""));
        assertFalse(MultiplayerGuardSupport.isValidCharacterName("   "));
        assertFalse(MultiplayerGuardSupport.isValidCharacterName("../evil"));
        assertFalse(MultiplayerGuardSupport.isValidCharacterName("has space"));
        assertFalse(MultiplayerGuardSupport.isValidCharacterName("name;rm"));
        assertFalse(MultiplayerGuardSupport.isValidCharacterName("12345678901234567"));
    }

    @Test
    void tracksConversationContinuityPerSpeakerAndExpiresAfterWindow() {
        var tracker = new MultiplayerGuardSupport.ConversationTracker();
        long t0 = 1_000_000L;

        tracker.note("Alice", "XiaoJing", t0);
        tracker.note("Bob", "LingLing", t0 + 1_000L);

        assertEquals("XiaoJing", tracker.recentPartner("Alice", t0 + 5_000L));
        assertEquals("XiaoJing", tracker.recentPartner("alice", t0 + 5_000L));
        assertEquals("LingLing", tracker.recentPartner("Bob", t0 + 5_000L));

        assertNull(tracker.recentPartner("Alice", t0 + 90_001L));
        assertEquals("LingLing", tracker.recentPartner("Bob", t0 + 90_001L));

        tracker.clear();
        assertNull(tracker.recentPartner("Bob", t0 + 5_000L));
    }
}
