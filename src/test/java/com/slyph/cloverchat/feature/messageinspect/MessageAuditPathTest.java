package com.slyph.cloverchat.feature.messageinspect;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.slyph.cloverchat.feature.messageinspect.MessageAuditService.confinedFile;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class MessageAuditPathTest {
    @Test
    void acceptsNestedPathsButConfinesDatabaseAndBackupLocations(@TempDir Path root) {
        assertEquals(root.resolve("storage/chat.db").toFile(), confinedFile(root, "storage/chat.db"));
        assertNull(confinedFile(root, "..\\outside.db"));
        assertNull(confinedFile(root, "../other"));
        assertNull(confinedFile(root, "."));
        assertNull(confinedFile(root, "storage/chat.db?mode=ro"));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void rejectsLinksEvenAtTheDefaultPath(@TempDir Path root) throws IOException {
        Path base = Files.createDirectory(root.resolve("plugin"));
        Files.createSymbolicLink(base.resolve("backups"), root);
        Files.createSymbolicLink(base.resolve("storage"), root.resolve("missing"));
        assertNull(confinedFile(base, "backups/message-inspector"));
        assertNull(confinedFile(base, "storage/message-inspector.db"));
    }
}
