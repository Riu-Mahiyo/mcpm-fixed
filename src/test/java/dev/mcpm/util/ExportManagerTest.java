package dev.mcpm.util;

import dev.mcpm.model.ServerPlatform;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ExportManager}.
 *
 * <p>The output is a sha256sum-style list. The exact byte values
 * of the hashes depend on the OS, so the tests verify the *format*
 * and the *contents* (filename + presence in /plugins or /mods)
 * rather than the hash bytes themselves.</p>
 */
class ExportManagerTest {

    @TempDir Path tempDir;
    private Plugin plugin;
    private ExportManager em;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(Plugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.getDataFolder()).thenReturn(tempDir.resolve("plugins/mcpm").toFile());

        // Mock Bukkit: getWorldContainer() returns the server root
        // directly (NOT its parent -- the previous code took
        // getParentFile() and ended up one level too high, which
        // made the export silently produce 0KB on real servers).
        Server server = mock(Server.class);
        when(server.getWorldContainer()).thenReturn(tempDir.toFile());
        when(plugin.getServer()).thenReturn(server);
        em = new ExportManager(plugin);
    }

    @Test
    void export_plugins_writesListOfJars() throws Exception {
        Path plugins = tempDir.resolve("plugins");
        Files.createDirectories(plugins);
        Files.writeString(plugins.resolve("Vault.jar"), "vault-bytes");
        Files.writeString(plugins.resolve("EssentialsX.jar"), "essentials-bytes");
        // Subdirs and non-jars must be excluded.
        Files.createDirectories(plugins.resolve("MyPlugin"));
        Files.writeString(plugins.resolve("MyPlugin/config.yml"), "");
        Files.writeString(plugins.resolve("README.md"), "ignore me");

        Path out = tempDir.resolve("out.txt");
        List<Path> written = em.export(ExportManager.Scope.PLUGINS, out);

        assertEquals(1, written.size());
        assertTrue(Files.exists(out));
        String content = Files.readString(out);
        // Each line is "<hex64>  <relpath>"; filename appears after two spaces.
        assertTrue(content.contains("Vault.jar"),  "missing Vault.jar in: " + content);
        assertTrue(content.contains("EssentialsX.jar"), "missing EssentialsX.jar");
        assertFalse(content.contains("README.md"), "should skip non-jar files");
        assertFalse(content.contains("MyPlugin/config.yml"),
                "should not recurse into subdirs");
    }

    @Test
    void export_mods_worksForYouer() throws Exception {
        Path mods = tempDir.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("jei-1.20.jar"), "mod-bytes");
        Files.writeString(mods.resolve("Forge.jar"), "forge-bytes");

        Path out = tempDir.resolve("mods.txt");
        List<Path> written = em.export(ExportManager.Scope.MODS, out);
        assertEquals(1, written.size());
        String content = Files.readString(out);
        assertTrue(content.contains("jei-1.20.jar"));
        assertTrue(content.contains("Forge.jar"));
    }

    @Test
    void export_both_writesTwoFiles() throws Exception {
        Files.createDirectories(tempDir.resolve("plugins"));
        Files.writeString(tempDir.resolve("plugins/A.jar"), "a");
        Files.createDirectories(tempDir.resolve("mods"));
        Files.writeString(tempDir.resolve("mods/B.jar"), "b");

        List<Path> written = em.export(ExportManager.Scope.BOTH, null);
        assertEquals(2, written.size());
        // Each file lists its own directory
        String pluginsContent = Files.readString(written.stream()
                .filter(p -> p.toString().contains("plugins")).findFirst().orElseThrow());
        String modsContent = Files.readString(written.stream()
                .filter(p -> p.toString().contains("mods")).findFirst().orElseThrow());
        assertTrue(pluginsContent.contains("A.jar"));
        assertFalse(pluginsContent.contains("B.jar"));
        assertTrue(modsContent.contains("B.jar"));
        assertFalse(modsContent.contains("A.jar"));
    }

    @Test
    void export_pluginsWithMissingDir_stillWritesEmptyFile() throws Exception {
        // No /plugins directory exists at all.
        Path out = tempDir.resolve("missing.txt");
        List<Path> written = em.export(ExportManager.Scope.PLUGINS, out);
        assertEquals(1, written.size());
        assertTrue(Files.exists(out), "operator can see the file was written (even if empty)");
        assertEquals("", Files.readString(out),
                "missing directory should produce an empty (not absent) export file");
    }

    @Test
    void export_usesSha256SumFormat() throws Exception {
        Path plugins = tempDir.resolve("plugins");
        Files.createDirectories(plugins);
        Files.writeString(plugins.resolve("X.jar"), "x");
        Path out = tempDir.resolve("format.txt");
        em.export(ExportManager.Scope.PLUGINS, out);
        byte[] raw = Files.readAllBytes(out);
        // CRITICAL: must NOT contain CRLF. sha256sum -c verifies the
        // hash of the raw file bytes, so a Windows-written file with
        // \r\n would not verify on Linux (and vice-versa). We pin
        // LF-only so the export is byte-identical across platforms.
        for (int i = 0; i < raw.length; i++) {
            assertNotEquals((byte) '\r', raw[i],
                    "export file must not contain CR (would break sha256sum -c): " + out);
        }
        String content = new String(raw, StandardCharsets.UTF_8);
        // sha256sum -c expects "<64 hex chars>  <path>" (two spaces).
        String[] lines = content.split("\n");
        assertEquals(1, lines.length, "expected exactly one line: " + content);
        String[] parts = lines[0].split("  ", -1);
        assertEquals(2, parts.length, "expected '<hash>  <path>' but got: " + lines[0]);
        assertEquals(64, parts[0].length(),
                "sha256 hex must be 64 chars: " + parts[0]);
        assertEquals("X.jar", parts[1]);
        // Verify the hash is actually correct
        assertEquals(actualSha256(plugins.resolve("X.jar")), parts[0]);
    }

    @Test
    void serverPlatform_supportsMods_youerAndMagma() {
        assertTrue(ServerPlatform.YOUER.supportsMods());
        assertTrue(ServerPlatform.MAGMA.supportsMods());
        assertFalse(ServerPlatform.PAPER.supportsMods());
        assertFalse(ServerPlatform.SPIGOT.supportsMods());
        assertFalse(ServerPlatform.PURPUR.supportsMods());
    }

    @Test
    void serverRoot_usesWorldContainerDirectly() throws Exception {
        // Regression: an earlier version took wc.getParentFile()
        // and ended up one level too high, so the export produced
        // 0KB files on real servers. Pin that getWorldContainer()
        // is used as-is and is NOT relativised to its parent.
        Files.createDirectories(tempDir.resolve("plugins"));
        Files.writeString(tempDir.resolve("plugins/X.jar"), "x");
        Path out = tempDir.resolve("r.txt");
        em.export(ExportManager.Scope.PLUGINS, out);
        // The file at <tempDir>/plugins/X.jar MUST be picked up.
        String content = Files.readString(out);
        assertTrue(content.contains("X.jar"),
                "serverRoot should be tempDir itself, not its parent. Got: " + content);
    }

    private String actualSha256(Path file) throws Exception {
        var md = java.security.MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[8192];
        try (var in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }
    @Test
    void export_includesPluginDisplayNameAsComment() throws Exception {
        // Build a real plugin.jar with plugin.yml in it. The export
        // row should be "<sha>  <relpath>  # <displayName>". The
        // display name comes from plugin.yml "name:", NOT from the
        // jar filename.
        Path plugins = tempDir.resolve("plugins");
        Files.createDirectories(plugins);
        Path jar = plugins.resolve("some-internal-name.jar");
        try (var zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("plugin.yml"));
            zos.write("name: MyAwesomePlugin\nversion: 1.0\nmain: com.example.Main\n"
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        Path out = tempDir.resolve("with-name.txt");
        em.export(ExportManager.Scope.PLUGINS, out);
        String content2 = Files.readString(out);
        // The # MyAwesomePlugin comment must appear (informational).
        assertTrue(content2.contains("# MyAwesomePlugin"),
                "expected plugin display name in: " + content2);
        assertTrue(content2.contains("some-internal-name.jar"),
                "expected jar filename in: " + content2);
    }

    @Test
    void export_jarWithoutPluginYml_omitsComment() throws Exception {
        // A jar that doesn't open as a valid plugin should still be
        // listed, but without the display-name comment.
        Path plugins = tempDir.resolve("plugins");
        Files.createDirectories(plugins);
        Files.writeString(plugins.resolve("garbage.jar"), "not a real jar");
        Path out = tempDir.resolve("no-name.txt");
        em.export(ExportManager.Scope.PLUGINS, out);
        String content2 = Files.readString(out);
        assertTrue(content2.contains("garbage.jar"));
        assertFalse(content2.contains("# "),
                "should not emit empty comment for invalid jar: " + content2);
    }

}
