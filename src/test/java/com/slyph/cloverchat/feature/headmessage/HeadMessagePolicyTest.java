package com.slyph.cloverchat.feature.headmessage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class HeadMessagePolicyTest {

    @Test
    void onlyPublicChannelsCanCreateHeadMessages() {
        assertTrue(HeadMessagePolicy.allows("LOCAL"));
        assertTrue(HeadMessagePolicy.allows("GLOBAL"));
        assertFalse(HeadMessagePolicy.allows("GROUP"));
        assertFalse(HeadMessagePolicy.allows("PRIVATE"));
        assertFalse(HeadMessagePolicy.allows("UNKNOWN"));
        assertFalse(HeadMessagePolicy.allows(null));
    }

    @Test
    void truncatesByCodePointEvenForTinyLimits() {
        assertEquals("🍀", HeadMessageService.truncate("🍀hello", 1));
        assertEquals("🍀hi", HeadMessageService.truncate("🍀hi", 3));
        assertEquals("a🍀...", HeadMessageService.truncate("a🍀test", 5));
    }
}
