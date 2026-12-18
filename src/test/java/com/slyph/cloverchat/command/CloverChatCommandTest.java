package com.slyph.cloverchat.command;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class CloverChatCommandTest {
    @Test
    void inspectorShowsRecordedAuthorAndDoesNotExpandPlayerText() {
        Map<String, String> fields = Map.of("%player_name%", "Author", "%message_raw%", "%player_name% %rank% $1");
        String actual = CloverChatCommand.renderLine("%rank% %player_name%: %message_raw%", fields,
                part -> part.replace("%rank%", "Mod").replace("%player_name%", "Viewer"));
        assertEquals("Mod Author: %player_name% %rank% $1", actual);
    }
}
