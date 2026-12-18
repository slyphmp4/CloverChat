package com.slyph.cloverchat.listener;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CardboardChatBridgeTest {
    @Test
    void onlyVerifiedVersionsSkipTheLegacyBridge() {
        assertTrue(CardboardChatBridge.hasVerifiedChatEvent("26.4"));
        assertTrue(CardboardChatBridge.hasVerifiedChatEvent("26.4.build.64-alpha"));
        assertFalse(CardboardChatBridge.hasVerifiedChatEvent("26.3.build.249-stable"));
        assertFalse(CardboardChatBridge.hasVerifiedChatEvent("26.40"));
        assertFalse(CardboardChatBridge.hasVerifiedChatEvent(null));
    }
}
