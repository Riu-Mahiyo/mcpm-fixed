package dev.mcpm.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link FileUtils}.
 *
 * <p>Covers backup, atomic replace, cleanupOldJars, and the format helpers.
 * The atomic-replace path is exercised in detail because it is the safety
 * net for plugin upgrades on Windows-locked jars.</p>
 */
class FileUtilsTest {

    private File tempDir;

    @BeforeEach
    void setUp() throws IOException {
        tempDir = Files.createTempDirectory("mcpm-fu-").toFile();
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(tempDir);
    }

    // ── backup ───────────────────────────────────────────────────────────────

    @Test
    void backup_returnsNullWhenSourceMissing() {
        File ghost = new File(tempDir, "ghost.jar");
        File backupDir = new File(tempDir, "backups");
        assertNull(FileUtils.backup(ghost, backupDir));
    }

    @Test
    void backup_createsTimestampedCopy() throws IOException {
        File src = new File(tempDir, "vault-1.7.jar");
        writeFile(src, "binary content");
        File backupDir = new File(tempDir, "backups");

        File backup = FileUtils.backup(src, backupDir);
        assertNotNull(backup);
        assertTrue(backup.exists());
        assertEquals("vault-1.7-", backup.getName().substring(0, "vault-1.7-".length()),
                "backup name must start with plugin name + '-'");
        assertTrue(backup.getName().endsWith(".jar"));
        // Content preserved
        assertEquals("binary content", new String(Files.readAllBytes(backup.toPath())));
    }

    @Test
    void backup_overwritesExistingBackupWithSameName() throws Exception {
        // Timestamp is per-second; if two backups happen within the same
        // second the second one must overwrite the first (REPLACE_EXISTING),
        // not crash. We just exercise that path here — the per-second
        // uniqueness property is already covered by backup_createsTimestampedCopy.
        File src = new File(tempDir, "a.jar");
        File backupDir = new File(tempDir, "bk");
        writeFile(src, "v1");
        File b1 = FileUtils.backup(src, backupDir);
        writeFile(src, "v2");
        File b2 = FileUtils.backup(src, backupDir);
        assertNotNull(b1);
        assertNotNull(b2);
        // Content must reflect the latest source (REPLACE_EXISTING).
        assertEquals("v2", new String(Files.readAllBytes(b1.toPath())));
    }

    // ── atomicReplace ────────────────────────────────────────────────────────

    @Test
    void atomicReplace_movesIncomingOverCurrent() throws Exception {
        File current = new File(tempDir, "plugin.jar");
        File incoming = new File(tempDir, "plugin.jar.mcpm-download");
        writeFile(current, "old content");
        writeFile(incoming, "new content");

        FileUtils.atomicReplace(current, incoming);

        assertEquals("new content", readFile(current));
        assertFalse(incoming.exists(), "temp file should be moved away");
    }

    @Test
    void atomicReplace_createsOldMarkerForReplacedFile() throws Exception {
        File current = new File(tempDir, "plugin.jar");
        File incoming = new File(tempDir, "plugin.jar.mcpm-download");
        writeFile(current, "old");
        writeFile(incoming, "new");

        FileUtils.atomicReplace(current, incoming);
        File oldMarker = new File(tempDir, "plugin.jar.old");
        assertTrue(oldMarker.exists(), "old file must be moved to .old marker");
        assertEquals("old", readFile(oldMarker));
    }

    @Test
    void atomicReplace_worksWhenCurrentDoesNotExist() throws Exception {
        // First install: no existing jar. Must not crash.
        File current = new File(tempDir, "fresh.jar");
        File incoming = new File(tempDir, "fresh.jar.mcpm-download");
        writeFile(incoming, "first content");

        FileUtils.atomicReplace(current, incoming);
        assertEquals("first content", readFile(current));
        assertFalse(new File(tempDir, "fresh.jar.old").exists());
    }

    @Test
    void atomicReplace_clearsStaleOldMarkerBeforeSwap() throws Exception {
        // If a previous upgrade left a stale .old marker, it must be removed
        // before the new swap so we don't accumulate junk.
        File current = new File(tempDir, "p.jar");
        File incoming = new File(tempDir, "p.jar.mcpm-download");
        File stale = new File(tempDir, "p.jar.old");
        writeFile(stale, "stale");
        writeFile(current, "v1");
        writeFile(incoming, "v2");

        FileUtils.atomicReplace(current, incoming);
        // The stale .old is now the new (just-renamed) .old
        assertEquals("v1", readFile(stale));
    }

    // ── cleanupOldJars ───────────────────────────────────────────────────────

    @Test
    void cleanupOldJars_deletesAllOldMarkers() throws Exception {
        writeFile(new File(tempDir, "a.jar.old"), "x");
        writeFile(new File(tempDir, "b.jar.old"), "x");
        writeFile(new File(tempDir, "c.jar"), "x"); // current — should NOT be deleted

        int n = FileUtils.cleanupOldJars(tempDir);
        assertEquals(2, n);
        assertFalse(new File(tempDir, "a.jar.old").exists());
        assertFalse(new File(tempDir, "b.jar.old").exists());
        assertTrue(new File(tempDir, "c.jar").exists(), "current jars must not be touched");
    }

    @Test
    void cleanupOldJars_returnsZeroForEmptyDir() {
        assertEquals(0, FileUtils.cleanupOldJars(tempDir));
    }

    @Test
    void cleanupOldJars_returnsZeroForNonDirectory() {
        // Passing a file (not a dir) must not blow up.
        assertEquals(0, FileUtils.cleanupOldJars(new File(tempDir, "nofile.jar")));
    }

    // ── formatSize ───────────────────────────────────────────────────────────

    @Test
    void formatSize_handlesNegativeAsUnknown() {
        assertEquals("unknown size", FileUtils.formatSize(-1));
    }

    @Test
    void formatSize_handlesBytesRange() {
        assertEquals("0 B",        FileUtils.formatSize(0));
        assertEquals("1023 B",     FileUtils.formatSize(1_023));
    }

    @Test
    void formatSize_handlesKiloMega() {
        // 1024 bytes → "1.0 KB" (uses 1024 divisor)
        assertEquals("1.0 KB",     FileUtils.formatSize(1_024));
        // 1023 * 1024 = 1047552, 1047552 / 1024.0 = 1022.999... → "1023.0 KB"
        assertEquals("1023.0 KB",  FileUtils.formatSize(1023L * 1024));
        // Exactly 1 MiB → "1.0 MB"
        assertEquals("1.0 MB",     FileUtils.formatSize(1_048_576));
        // 2.5 MiB
        assertEquals("2.5 MB",     FileUtils.formatSize(2_621_440));
    }

    // ── formatCount ──────────────────────────────────────────────────────────

    @Test
    void formatCount_handlesAllRanges() {
        assertEquals("0",         FileUtils.formatCount(0));
        assertEquals("999",       FileUtils.formatCount(999));
        assertEquals("1.0K",      FileUtils.formatCount(1_000));
        assertEquals("1.5K",      FileUtils.formatCount(1_500));
        // 999_500 / 1000.0 = 999.5
        assertEquals("999.5K",    FileUtils.formatCount(999_500));
        assertEquals("1.0M",      FileUtils.formatCount(1_000_000));
        assertEquals("12.5M",     FileUtils.formatCount(12_500_000));
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static void writeFile(File f, String content) throws IOException {
        try (FileWriter w = new FileWriter(f)) { w.write(content); }
    }

    private static String readFile(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()));
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursively(c);
        }
        f.delete();
    }
}
