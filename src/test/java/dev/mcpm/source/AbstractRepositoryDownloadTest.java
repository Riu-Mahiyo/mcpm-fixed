package dev.mcpm.source;

import dev.mcpm.model.PluginVersion;
import dev.mcpm.util.HttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link AbstractRepository#download(PluginVersion, File)}.
 *
 * <p>This method is the single chokepoint for plugin downloads in MCPM. It must
 * 1) refuse downloads with no URL, 2) verify SHA-1 / SHA-256 checksums when
 * provided, 3) delete the partial file and throw on mismatch, and 4) skip
 * verification (with a warning) when no checksum is provided.</p>
 *
 * <p>We use a {@link SpigotMCRepository} as the concrete subject because
 * {@code SpigotMCRepository} does not override {@code download()} — it inherits
 * the AbstractRepository implementation, which is what we want to test.</p>
 */
class AbstractRepositoryDownloadTest {

    private File tempDir;
    private Logger log;
    /** A stub HTTP client that just writes a known payload to the dest file. */
    private HttpClient stubHttp;

    @BeforeEach
    void setUp() throws IOException {
        tempDir = Files.createTempDirectory("mcpm-dl-").toFile();
        log = Logger.getLogger("test");
        stubHttp = new HttpClient(1000, "test-ua") {
            String payload = "hello plugin";
            @Override public String get(String url) { return "ok"; }
            @Override public void downloadToFile(String url, File dest) {
                try (FileWriter w = new FileWriter(dest)) { w.write(payload); }
                catch (IOException e) { throw new RuntimeException(e); }
            }
        };
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(tempDir);
    }

    private SpigotMCRepository newRepo() {
        return new SpigotMCRepository(log, stubHttp, true);
    }

    private PluginVersion pv(String id, String ver, String url, String checksum) {
        return new PluginVersion(id, ver, url, checksum, 0L,
                List.of(), List.of(), List.of(), List.of(), 0L, null);
    }

    // ── No URL ────────────────────────────────────────────────────────────────

    @Test
    void download_throwsWhenUrlMissing() {
        SpigotMCRepository repo = newRepo();
        File dest = new File(tempDir, "x.jar");
        PluginVersion v = pv("p", "1.0", null, null);

        UnsupportedOperationException ex = assertThrows(
                UnsupportedOperationException.class,
                () -> repo.download(v, dest));
        assertTrue(ex.getMessage().contains("p@1.0"),
                "error should reference the plugin+version");
        assertFalse(dest.exists());
    }

    @Test
    void download_throwsWhenUrlBlank() {
        SpigotMCRepository repo = newRepo();
        File dest = new File(tempDir, "x.jar");
        PluginVersion v = pv("p", "1.0", "   ", null);

        assertThrows(UnsupportedOperationException.class,
                () -> repo.download(v, dest));
    }

    // ── No checksum → no verification ────────────────────────────────────────

    @Test
    void download_succeedsWithoutChecksum() throws Exception {
        SpigotMCRepository repo = newRepo();
        File dest = new File(tempDir, "x.jar");
        PluginVersion v = pv("p", "1.0", "https://example/x.jar", null);

        File result = repo.download(v, dest);
        assertEquals(dest, result);
        assertTrue(dest.exists());
        assertEquals("hello plugin", new String(Files.readAllBytes(dest.toPath())));
    }

    // ── SHA-256 ───────────────────────────────────────────────────────────────

    @Test
    void download_verifiesSha256_whenMatching() throws Exception {
        SpigotMCRepository repo = newRepo();
        File dest = new File(tempDir, "x.jar");

        // First download without checksum to get a real dest with content
        repo.download(pv("p", "1.0", "https://example/x.jar", null), dest);
        String correct = dev.mcpm.util.ChecksumUtil.sha256Hex(dest);
        assertNotNull(correct);

        // Now re-download and verify
        dest.delete();
        assertTrue(repo.download(pv("p", "1.0", "https://example/x.jar",
                "sha256:" + correct), dest).exists());
    }

    @Test
    void download_rejectsSha256Mismatch() throws Exception {
        SpigotMCRepository repo = newRepo();
        File dest = new File(tempDir, "x.jar");
        PluginVersion v = pv("p", "1.0", "https://example/x.jar",
                "sha256:0000000000000000000000000000000000000000000000000000000000000000");

        SecurityException ex = assertThrows(SecurityException.class,
                () -> repo.download(v, dest));
        assertTrue(ex.getMessage().contains("SHA-256"));
        // Partial file must be removed
        assertFalse(dest.exists(), "mismatched download must be deleted");
    }

    @Test
    void download_acceptsBareSha256WithoutPrefix() throws Exception {
        // The prefix "sha256:" is optional — bare hex should also work.
        SpigotMCRepository repo = newRepo();
        File dest = new File(tempDir, "x.jar");
        repo.download(pv("p", "1.0", "https://example/x.jar", null), dest);
        String correct = dev.mcpm.util.ChecksumUtil.sha256Hex(dest);

        dest.delete();
        // Now re-download with bare hex (no prefix)
        repo.download(pv("p", "1.0", "https://example/x.jar", correct), dest);
        assertTrue(dest.exists());
    }

    // ── SHA-1 (Modrinth) ─────────────────────────────────────────────────────

    @Test
    void download_verifiesSha1_whenMatching() throws Exception {
        SpigotMCRepository repo = newRepo();
        File dest = new File(tempDir, "x.jar");
        repo.download(pv("p", "1.0", "https://example/x.jar", null), dest);
        String correct = dev.mcpm.util.ChecksumUtil.sha1Hex(dest);

        dest.delete();
        repo.download(pv("p", "1.0", "https://example/x.jar",
                "sha1:" + correct), dest);
        assertTrue(dest.exists());
    }

    @Test
    void download_rejectsSha1Mismatch() throws Exception {
        SpigotMCRepository repo = newRepo();
        File dest = new File(tempDir, "x.jar");
        PluginVersion v = pv("p", "1.0", "https://example/x.jar",
                "sha1:0000000000000000000000000000000000000000");

        SecurityException ex = assertThrows(SecurityException.class,
                () -> repo.download(v, dest));
        assertTrue(ex.getMessage().contains("SHA-1"));
        assertFalse(dest.exists());
    }

    // ── isAvailable() ────────────────────────────────────────────────────────

    @Test
    void isAvailable_returnsTrueWhenPingSucceeds() {
        SpigotMCRepository repo = newRepo();
        assertTrue(repo.isAvailable());
    }

    @Test
    void isAvailable_returnsFalseWhenPingThrows() {
        HttpClient failing = new HttpClient(1000, "test-ua") {
            @Override public String get(String url) throws IOException { throw new IOException("down"); }
            @Override public void downloadToFile(String url, File dest) {}
        };
        SpigotMCRepository repo = new SpigotMCRepository(log, failing, true);
        assertFalse(repo.isAvailable());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursively(c);
        }
        f.delete();
    }
}
