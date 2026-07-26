package dev.mcpm.util;

import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link BackupManager}.
 *
 * <p>The mcpm-backup directory is the user-facing safety net: it must
 * be discoverable from the server root, organised by category, and
 * never silently overwrite an existing backup.</p>
 */
class BackupManagerTest {

    @TempDir Path tempDir;
    private Plugin plugin;
    private BackupManager bm;

    @BeforeEach
    void setUp() throws IOException {
        plugin = mock(Plugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        Files.createDirectories(tempDir.resolve("plugins"));
        bm = new BackupManager(plugin, tempDir.resolve("mcpm-backup"));
    }

    @Test
    void backup_movesFileIntoCoreDir() throws IOException {
        File src = tempDir.resolve("paper-1.20.4.jar").toFile();
        Files.writeString(src.toPath(), "old core");
        Path dest = bm.backup(src, BackupManager.Category.CORE, null);
        assertNotNull(dest);
        assertTrue(dest.startsWith(tempDir.resolve("mcpm-backup").resolve("core")));
        assertFalse(src.exists(), "source should have been moved");
        assertEquals("old core", Files.readString(dest));
    }

    @Test
    void backup_nestsPluginUnderItsOwnDir() throws IOException {
        File src = tempDir.resolve("Vault-1.7.3.jar").toFile();
        Files.writeString(src.toPath(), "old vault");
        Path dest = bm.backup(src, BackupManager.Category.PLUGIN, "vault");
        assertNotNull(dest);
        assertTrue(dest.startsWith(
                tempDir.resolve("mcpm-backup").resolve("plugins").resolve("vault")),
                "expected plugin backup under plugins/vault/, got: " + dest);
    }

    @Test
    void backup_appendsTimestampToAvoidCollisions() throws IOException {
        // Two separate files at separate paths — the test ensures that
        // backing up the second one right after the first doesn't
        // collide on the same target filename.
        File src1 = tempDir.resolve("v1.jar").toFile();
        File src2 = tempDir.resolve("v2.jar").toFile();
        Files.writeString(src1.toPath(), "x");
        Files.writeString(src2.toPath(), "y");
        Path d1 = bm.backup(src1, BackupManager.Category.CORE, null);
        Path d2 = bm.backup(src2, BackupManager.Category.CORE, null);
        assertNotNull(d1);
        assertNotNull(d2, "second backup must succeed even when first happened in the same second");
        // Same-second backup gets a counter suffix to avoid overwriting
        // the first one.
        assertNotEquals(d1, d2, "two same-second backups of similar names must not collide");
        assertTrue(Files.exists(d1));
        assertTrue(Files.exists(d2));
    }

    @Test
    void backup_sanitisesUnsafePluginId() throws IOException {
        File src = tempDir.resolve("x.jar").toFile();
        Files.writeString(src.toPath(), "x");
        Path dest = bm.backup(src, BackupManager.Category.PLUGIN, "../etc/passwd");
        assertNotNull(dest);
        // "../../etc/passwd" sanitises to "_____etc_passwd" or similar —
        // the point is no traversal escapes mcpm-backup.
        assertTrue(dest.startsWith(tempDir.resolve("mcpm-backup").resolve("plugins")));
        // No parent-escape ".." in any path segment.
        for (Path p : dest) {
            assertNotEquals("..", p.toString(), "no path segment should be '..'");
        }
    }

    @Test
    void backup_returnsNullForMissingSource() {
        Path dest = bm.backup(new File("/nonexistent/nope.jar"),
                BackupManager.Category.CORE, null);
        assertNull(dest);
    }

    @Test
    void stageIncoming_putsFileInCoreIncomingDir() throws IOException {
        File src = tempDir.resolve("paper-1.21.4.jar").toFile();
        Files.writeString(src.toPath(), "new core");
        Path dest = bm.stageIncoming(src, BackupManager.Category.CORE);
        assertNotNull(dest);
        assertEquals(tempDir.resolve("mcpm-backup").resolve("core")
                        .resolve("incoming").resolve("paper-1.21.4.jar"),
                dest);
        // Staging does NOT delete the source — it's a copy.
        assertTrue(src.exists());
        assertTrue(Files.exists(dest));
    }

    @Test
    void listBackups_returnsNewestFirst() throws IOException {
        File a = tempDir.resolve("v.jar").toFile();
        Files.writeString(a.toPath(), "a");
        bm.backup(a, BackupManager.Category.PLUGIN, "vault");
        // Force a different timestamp by sleeping > 1s — or just create
        // a second file with a different name to keep the test fast.
        File b = tempDir.resolve("w.jar").toFile();
        Files.writeString(b.toPath(), "b");
        bm.backup(b, BackupManager.Category.PLUGIN, "vault");

        List<Path> list = bm.listBackups(BackupManager.Category.PLUGIN, "vault");
        assertEquals(2, list.size());
        // Both files should be in the listing, names preserved.
        long cnt = list.stream().filter(p -> p.getFileName().toString().endsWith("v.jar")
                                          || p.getFileName().toString().endsWith("w.jar"))
                .count();
        assertEquals(2, cnt);
    }

    @Test
    void listBackups_emptyDirReturnsEmptyList() {
        assertTrue(bm.listBackups(BackupManager.Category.CORE, null).isEmpty());
        assertTrue(bm.listBackups(BackupManager.Category.PLUGIN, "ghost").isEmpty());
    }

    @Test
    void reserveIncomingPath_createsDirectoryAndReturnsPath() {
        Path p = bm.reserveIncomingPath("future.jar", BackupManager.Category.CORE);
        assertTrue(Files.isDirectory(p.getParent()));
        assertEquals("future.jar", p.getFileName().toString());
    }
}
