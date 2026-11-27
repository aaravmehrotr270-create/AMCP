package io.github.amcp.mind;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** vx1 §10.2: routing is deterministic, never a model call. */
final class TierRouterTest {

    @Test
    void shortSocialChatGoesFast() {
        assertEquals(TierRouter.Tier.FAST, TierRouter.route("你好", false));
        assertEquals(TierRouter.Tier.FAST, TierRouter.route("今天天气怎么样", false));
        assertEquals(TierRouter.Tier.FAST, TierRouter.route("hello there", false));
    }

    @Test
    void actionVocabularyAndLongTextStayDeep() {
        assertEquals(TierRouter.Tier.DEEP, TierRouter.route("帮我挖点木头", false));
        assertEquals(TierRouter.Tier.DEEP, TierRouter.route("go to the chest", false));
        assertEquals(TierRouter.Tier.DEEP, TierRouter.route("stop", false));
        String longText = "你".repeat(TierRouter.FAST_MAX_CHARS + 1);
        assertEquals(TierRouter.Tier.DEEP, TierRouter.route(longText, false));
    }

    @Test
    void previousToolTurnForcesDeep() {
        assertEquals(TierRouter.Tier.DEEP, TierRouter.route("你好", true));
    }
}
