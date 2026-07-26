package dev.mcpm.source;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.scanner.PluginScanner;
import dev.mcpm.util.PluginNameResolver;
import dev.mcpm.util.SemVer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link RepositoryManager#update(String, PluginVersion)}.
 *
 * <p>The update method is the heart of the transactional install/upgrade
 * machinery. These tests cover the failure modes and success paths:</p>
 * <ul>
 *   <li>Happy path: jar replaced, DB updated, old jar removed (if renamed)</li>
 *   <li>Locked plugin: returns LOCKED, no changes</li>
 *   <li>Unknown plugin: returns NOT_INSTALLED</li>
 *   <li>Download failure: previous jar preserved (rollback works)</li>
 *   <li>Same version: returns UNCHANGED, no IO</li>
 * </ul>
 */
class RepositoryManagerTest {

    @TempDir Path tempDir;

    private McpmPlugin plugin;
    private RepositoryManager manager;
    private File pluginsDir;
    private File backupDir;
    private File cacheDir;
    private FakeRepository repo;

    /** A repository that records download calls and can be made to fail. */
    static class FakeRepository extends AbstractRepository {
        int  downloadCalls = 0;
        boolean failNextDownload = false;
        FakeRepository(dev.mcpm.util.HttpClient http) {
            super(java.util.logging.Logger.getLogger("test"), http, true);
        }
        @Override public String  getId() { return "fake"; }
        @Override public String  getDisplayName() { return "Fake"; }
        @Override public boolean isAvailable() { return true; }
        @Override public java.util.List<dev.mcpm.model.PluginEntry> search(
                String k, dev.mcpm.model.ServerPlatform p, int l) { return List.of(); }
        @Override public dev.mcpm.model.PluginEntry getPlugin(String id) { return null; }
        @Override public java.util.List<dev.mcpm.model.PluginVersion> getVersions(
                String id, dev.mcpm.model.ServerPlatform p, String mc) { return List.of(); }
        @Override public dev.mcpm.model.PluginVersion getLatestVersion(
                String id, dev.mcpm.model.ServerPlatform p, String mc) { return null; }
        @Override protected String pingUrl() { return "http://localhost/ping"; }

        @Override
        public File download(PluginVersion version, File dest) throws Exception {
            downloadCalls++;
            if (failNextDownload) {
                failNextDownload = false;
                throw new java.io.IOException("simulated network failure");
            }
            // Write some bytes (a valid empty jar is not required here — we
            // just need a file to exist with a SHA-256).
            dest.getParentFile().mkdirs();
            try (var out = new java.io.FileOutputStream(dest)) {
                out.write(new byte[]{1, 2, 3, 4, 5});
            }
            return dest;
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        plugin     = mock(McpmPlugin.class);
        pluginsDir = tempDir.resolve("plugins").toFile();
        backupDir  = tempDir.resolve("mcpm-backups").toFile();
        cacheDir   = tempDir.resolve("jar-cache").toFile();
        pluginsDir.mkdirs();
        backupDir.mkdirs();

        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("test"));
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getConfig()).thenReturn(mock(org.bukkit.configuration.file.FileConfiguration.class));
        when(plugin.getServer()).thenReturn(mock(org.bukkit.Server.class));
        when(plugin.getServerPlatform()).thenReturn(dev.mcpm.model.ServerPlatform.PAPER);
        when(plugin.getServer().getBukkitVersion()).thenReturn("1.21.4-R0.1-SNAPSHOT");
        when(plugin.getServer().getWorldContainer()).thenReturn(tempDir.toFile());
        when(plugin.getConfig().getString("install.plugins-dir", "plugins")).thenReturn("plugins");
        when(plugin.getConfig().getString("install.backup-dir", "mcpm-backups")).thenReturn("mcpm-backups");
        when(plugin.getConfig().getString("install.jar-cache-dir", "jar-cache")).thenReturn("jar-cache");

        // PluginScanner can be a no-op stub; refreshJar() is a void method
        // so Mockito doesn't need a return-value stub for it.  getLastScanResult
        // returns the empty list so any code that asks for it does not NPE.
        PluginScanner scanner = mock(PluginScanner.class);
        when(scanner.getLastScanResult()).thenReturn(List.of());
        when(plugin.getPluginScanner()).thenReturn(scanner);

        repo = new FakeRepository(mock(dev.mcpm.util.HttpClient.class));
        manager = new RepositoryManager(plugin, mock(dev.mcpm.security.TrustManager.class));
        manager.register(repo);
    }

    private InstallRecord seedInstalled(String id, String version, String filename, boolean locked) throws IOException {
        // Pre-populate the DB by creating a jar and reading the database.
        File jar = new File(pluginsDir, filename);
        try (var out = new FileOutputStream(jar)) {
            out.write(new byte[]{0, 0, 0, 0, 0});
        }
        // Use reflection to access the private `installed` map.
        try {
            java.lang.reflect.Field f = RepositoryManager.class.getDeclaredField("installed");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, InstallRecord> map = (Map<String, InstallRecord>) f.get(manager);
            InstallRecord r = new InstallRecord(id, id, version, "fake", filename,
                    "https://example/" + filename, "sha256:00000000");
            r.setLocked(locked);
            map.put(id.toLowerCase(), r);
            return r;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ── Tests ───────────────────────────────────────────────────────────────

    @Test
    void update_succeedsOnHappyPath() throws Exception {
        InstallRecord rec = seedInstalled("vault", "1.7.3", "vault-1.7.3.jar", false);
        PluginVersion newVer = new PluginVersion(
                "vault", "1.7.4", "https://example/vault-1.7.4.jar",
                null, 5, List.of(), List.of(), List.of(), List.of(), 0, null);

        RepositoryManager.UpdateOutcome out = manager.update("vault", newVer);

        assertEquals(RepositoryManager.UpdateOutcome.UPDATED, out);
        // New jar exists, old one is gone (filename changed).
        assertTrue(new File(pluginsDir, "vault-1.7.4.jar").exists());
        assertFalse(new File(pluginsDir, "vault-1.7.3.jar").exists());
        // DB updated.
        assertEquals("1.7.4", rec.getVersion());
        assertEquals("vault-1.7.4.jar", rec.getFileName());
        assertEquals(1, repo.downloadCalls);
    }

    @Test
    void update_returnsUnchangedForSameVersion() throws Exception {
        InstallRecord rec = seedInstalled("vault", "1.7.3", "vault-1.7.3.jar", false);
        PluginVersion newVer = new PluginVersion(
                "vault", "1.7.3", "https://example/vault-1.7.3.jar",
                null, 5, List.of(), List.of(), List.of(), List.of(), 0, null);

        RepositoryManager.UpdateOutcome out = manager.update("vault", newVer);

        assertEquals(RepositoryManager.UpdateOutcome.UNCHANGED, out);
        // No download, no file changes.
        assertEquals(0, repo.downloadCalls);
        assertTrue(new File(pluginsDir, "vault-1.7.3.jar").exists());
    }

    @Test
    void update_returnsLockedForLockedPlugin() throws Exception {
        InstallRecord rec = seedInstalled("locked", "1.0", "locked-1.0.jar", true);
        PluginVersion newVer = new PluginVersion(
                "locked", "1.1", "https://example/locked-1.1.jar",
                null, 5, List.of(), List.of(), List.of(), List.of(), 0, null);

        RepositoryManager.UpdateOutcome out = manager.update("locked", newVer);

        assertEquals(RepositoryManager.UpdateOutcome.LOCKED, out);
        assertEquals(0, repo.downloadCalls);
        assertEquals("1.0", rec.getVersion());
    }

    @Test
    void update_returnsNotInstalledForUnknownPlugin() throws Exception {
        PluginVersion newVer = new PluginVersion(
                "missing", "1.0", "https://example/missing-1.0.jar",
                null, 5, List.of(), List.of(), List.of(), List.of(), 0, null);

        RepositoryManager.UpdateOutcome out = manager.update("missing", newVer);
        assertEquals(RepositoryManager.UpdateOutcome.NOT_INSTALLED, out);
        assertEquals(0, repo.downloadCalls);
    }

    @Test
    void update_rollsBackOnDownloadFailure() throws Exception {
        InstallRecord rec = seedInstalled("vault", "1.7.3", "vault-1.7.3.jar", false);
        File oldJar = new File(pluginsDir, "vault-1.7.3.jar");
        long oldSize = oldJar.length();
        repo.failNextDownload = true;

        PluginVersion newVer = new PluginVersion(
                "vault", "1.7.4", "https://example/vault-1.7.4.jar",
                null, 5, List.of(), List.of(), List.of(), List.of(), 0, null);

        assertThrows(Exception.class, () -> manager.update("vault", newVer));

        // Old jar must still be there (rollback preserved it).
        assertTrue(oldJar.exists());
        assertEquals(oldSize, oldJar.length());
        // New filename should NOT exist (transaction aborted before commit).
        assertFalse(new File(pluginsDir, "vault-1.7.4.jar").exists());
        // Temp file should have been deleted by InstallTransaction.rollback().
        File temp = new File(pluginsDir, "vault-1.7.4.jar.mcpm-download");
        assertFalse(temp.exists(), "rollback should delete the .mcpm-download temp file");
        // DB record must NOT be updated.
        assertEquals("1.7.3", rec.getVersion());
        assertEquals("vault-1.7.3.jar", rec.getFileName());
    }
}
