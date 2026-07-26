package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.scanner.CustomPluginDetector;
import dev.mcpm.scanner.PluginScanner;
import dev.mcpm.source.RepositoryManager;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link CustomCommand}.
 *
 * <p>The command exposes a small stateful surface: the operator's
 * "not custom" overrides live in the detector and get persisted to
 * config.yml. We exercise both the in-memory and on-disk paths.</p>
 */
class CustomCommandTest {

    private McpmPlugin plugin;
    private PluginScanner scanner;
    private RepositoryManager repos;
    private CustomPluginDetector detector;
    private CustomCommand cmd;
    private CommandSender sender;
    private File dataFolder;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(McpmPlugin.class);
        scanner = mock(PluginScanner.class);
        repos = mock(RepositoryManager.class);
        sender = mock(CommandSender.class);
        when(sender.hasPermission(anyString())).thenReturn(true);

        // Use a real YamlConfiguration so getStringList() / set() work.
        dataFolder = java.nio.file.Files.createTempDirectory("mcpm-test").toFile();
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.getPluginScanner()).thenReturn(scanner);
        when(plugin.getRepositoryManager()).thenReturn(repos);

        detector = new CustomPluginDetector(repos, Logger.getLogger("test"));
        cmd = new CustomCommand(plugin, detector);
    }

    private ScannedPlugin sp(String id, String name) {
        ScannedPlugin p = new ScannedPlugin();
        p.setId(id);
        p.setDisplayName(name);
        return p;
    }

    @Test
    void list_runsDetectorAgainstScannedPlugins() {
        when(scanner.getLastScanResult()).thenReturn(List.of(
                sp("vault", "Vault"),
                sp("myplugin", "MyAwesomePlugin")
        ));
        when(repos.get("spigotmc")).thenReturn(java.util.Optional.empty());
        when(repos.get("modrinth")).thenReturn(java.util.Optional.empty());

        cmd.execute(sender, new String[]{"list"});
        // No match on either repo → both flagged as "not detected".
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) ->
                s.contains("Vault") || s.contains("MyAwesomePlugin")));
    }

    @Test
    void list_withNoScan_returnsHint() {
        when(scanner.getLastScanResult()).thenReturn(List.of());
        cmd.execute(sender, new String[]{"list"});
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) ->
                s.toLowerCase().contains("no plugins") || s.toLowerCase().contains("restart")));
    }

    @Test
    void mark_addsToDetectorAndPersistsToConfig() {
        cmd.execute(sender, new String[]{"mark", "internal"});
        assertTrue(detector.getNotCustomOverrides().contains("internal"));
        // Persisted to config.yml:custom-plugins.manual-not-custom
        List<String> marks = plugin.getConfig().getStringList("custom-plugins.manual-not-custom");
        assertTrue(marks.contains("internal"),
                "manual mark must be persisted; got: " + marks);
    }

    @Test
    void mark_isIdempotent() {
        cmd.execute(sender, new String[]{"mark", "vault"});
        cmd.execute(sender, new String[]{"mark", "vault"});
        List<String> marks = plugin.getConfig().getStringList("custom-plugins.manual-not-custom");
        assertEquals(1, marks.stream().filter("vault"::equals).count());
    }

    @Test
    void unmark_removesFromDetectorAndConfig() {
        cmd.execute(sender, new String[]{"mark", "internal"});
        cmd.execute(sender, new String[]{"unmark", "internal"});
        assertFalse(detector.getNotCustomOverrides().contains("internal"));
        List<String> marks = plugin.getConfig().getStringList("custom-plugins.manual-not-custom");
        assertFalse(marks.contains("internal"));
    }

    @Test
    void mark_requiresPluginId() {
        cmd.execute(sender, new String[]{"mark"});
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) ->
                s.toLowerCase().contains("usage")));
    }

    @Test
    void refresh_flagsScannedPluginsAsCustom() {
        when(scanner.getLastScanResult()).thenReturn(List.of(
                sp("a", "A"), sp("b", "B")
        ));
        when(repos.get("spigotmc")).thenReturn(java.util.Optional.empty());
        when(repos.get("modrinth")).thenReturn(java.util.Optional.empty());

        cmd.execute(sender, new String[]{"refresh"});
        // refresh should report "refreshed N plugin(s)".
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) -> s.contains("2")));
    }

    @Test
    void reloadFromConfig_reAppliesPersistedMarks() {
        // Pre-populate config
        plugin.getConfig().set("custom-plugins.manual-not-custom", List.of("alpha", "beta"));
        cmd.reloadFromConfig();
        assertTrue(detector.getNotCustomOverrides().contains("alpha"));
        assertTrue(detector.getNotCustomOverrides().contains("beta"));
    }
}
