package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.scanner.PluginScanner;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link LsCommand}.
 *
 * <p>LsCommand is mostly a formatting job — it pulls data from the
 * RepositoryManager and PluginScanner and renders rows. We test:</p>
 * <ul>
 *   <li>Name resolution and rows appearing for managed plugins</li>
 *   <li>Empty-list hint when nothing is installed</li>
 *   <li>The {@code --all} flag switches to scanner output</li>
 *   <li>Short-hash formatting (first 8 chars, with prefix-stripping)</li>
 * </ul>
 */
class LsCommandTest {

    private McpmPlugin plugin;
    private PluginScanner scanner;
    private CommandSender sender;
    private LsCommand cmd;

    @BeforeEach
    void setUp() {
        plugin = mock(McpmPlugin.class);
        scanner = mock(PluginScanner.class);
        when(plugin.getPluginScanner()).thenReturn(scanner);
        sender = mock(CommandSender.class);
        cmd = new LsCommand(plugin);
    }

    @Test
    void nameAndAliases() {
        assertEquals("ls", cmd.getName());
        assertTrue(cmd.getAliases().contains("installed"));
        // "list" should NOT be an alias — that command has its own
        // short-summary view. ls is the detailed view.
        assertFalse(cmd.getAliases().contains("list"));
    }

    @Test
    void permissionIsUse() {
        // LsCommand shows what plugins are installed — that's read-only,
        // mcpm.use is enough. (We deliberately don't require admin.)
        assertEquals("mcpm.use", cmd.getPermission());
    }

    @Test
    void execute_emptyList_showsHint() {
        when(plugin.getRepositoryManager()).thenReturn(mock(dev.mcpm.source.RepositoryManager.class));
        when(plugin.getRepositoryManager().getInstalled()).thenReturn(Map.of());
        cmd.execute(sender, new String[0]);
        // Sent at least the "no plugins" line + hint
        verify(sender, atLeastOnce()).sendMessage(anyString());
    }

    @Test
    void execute_rendersRowForManagedPlugin() {
        InstallRecord rec = new InstallRecord(
                "vault", "Vault", "1.7.3", "modrinth",
                "vault-1.7.3.jar", null, "sha1:abcdef1234567890");
        when(plugin.getRepositoryManager()).thenReturn(mock(dev.mcpm.source.RepositoryManager.class));
        when(plugin.getRepositoryManager().getInstalled()).thenReturn(Map.of("vault", rec));
        when(scanner.findById("vault")).thenReturn(Optional.empty());
        cmd.execute(sender, new String[0]);

        // Verify we sent a message containing the plugin name and the
        // short-hash (first 8 chars of sha1). The Mockito argThat with
        // String overload must cast explicitly to disambiguate from
        // BaseComponent overloads.
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) ->
                s.contains("Vault") && s.contains("1.7.3") && s.contains("vault-1.7.3.jar")));
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) ->
                s.contains("abcdef12")));
    }

    @Test
    void execute_rendersLoadedStatusWhenScannerKnowsThePlugin() {
        InstallRecord rec = new InstallRecord(
                "vault", "Vault", "1.7.3", "modrinth", "vault-1.7.3.jar", null, null);
        ScannedPlugin sp = new ScannedPlugin();
        sp.setId("vault");
        sp.setDisplayName("Vault");
        sp.setVersion("1.7.3");
        sp.setFilePath("/plugins/vault-1.7.3.jar");
        sp.setLoaded(true);
        sp.setEnabled(true);
        sp.setSource("modrinth");

        when(plugin.getRepositoryManager()).thenReturn(mock(dev.mcpm.source.RepositoryManager.class));
        when(plugin.getRepositoryManager().getInstalled()).thenReturn(Map.of("vault", rec));
        when(scanner.findById("vault")).thenReturn(Optional.of(sp));

        cmd.execute(sender, new String[0]);
        // "enabled" status text appears
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) ->
                s.contains("enabled")));
    }

    @Test
    void execute_allFlagPullsFromScanner() {
        // --all: no managed lookup, only the scanner list
        ScannedPlugin sp = new ScannedPlugin();
        sp.setId("manual-plugin");
        sp.setDisplayName("ManualPlugin");
        sp.setVersion("1.0");
        sp.setFilePath("/plugins/ManualPlugin.jar");
        sp.setLoaded(false);
        sp.setEnabled(false);
        sp.setSource("");

        when(scanner.getLastScanResult()).thenReturn(List.of(sp));
        when(plugin.getRepositoryManager()).thenReturn(mock(dev.mcpm.source.RepositoryManager.class));
        when(plugin.getRepositoryManager().getInstalled()).thenReturn(Map.of());

        cmd.execute(sender, new String[]{"--all"});
        // Plugin name appears in one line; "manual" tag appears in another.
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) -> s.contains("ManualPlugin")));
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) -> s.contains("manual")));
    }

    @Test
    void tabComplete_offersAllFlag() {
        List<String> out = cmd.tabComplete(sender, new String[]{""});
        assertTrue(out.contains("--all"));
        assertTrue(out.contains("-a"));
    }

    @Test
    void tabComplete_emptyBeyondFirstArg() {
        assertTrue(cmd.tabComplete(sender, new String[]{"--all", ""}).isEmpty());
    }

    @Test
    void execute_allFlag_showsCustomTagForPrivatePlugin() {
        // Plugin that is not mcpm-managed and not on any public repo
        // should display with the [custom] tag instead of [manual].
        ScannedPlugin sp = new ScannedPlugin();
        sp.setId("internal");
        sp.setDisplayName("Internal");
        sp.setVersion("1.0");
        sp.setFilePath("/plugins/Internal.jar");
        sp.setLoaded(true);
        sp.setEnabled(true);
        sp.setSource("");        // no source → not mcpm-managed
        sp.setCustom(true);      // detector (or operator) flagged it

        when(plugin.getRepositoryManager()).thenReturn(mock(dev.mcpm.source.RepositoryManager.class));
        when(plugin.getRepositoryManager().getInstalled()).thenReturn(Map.of());
        when(scanner.getLastScanResult()).thenReturn(List.of(sp));

        cmd.execute(sender, new String[]{"--all"});
        // Collect all sendMessage invocations via a captor. This
        // is more robust than chained argThat matchers when a single
        // command emits several rows.
        org.mockito.ArgumentCaptor<String> captor =
                org.mockito.ArgumentCaptor.forClass(String.class);
        verify(sender, atLeastOnce()).sendMessage(captor.capture());
        java.util.List<String> sent = captor.getAllValues();
        assertTrue(sent.stream().anyMatch(s -> s.contains("Internal")),
                "expected an 'Internal' row in: " + sent);
        // Note: the source tag has Bukkit colour codes wrapping the
        // brackets, so we match on the inner word, not the literal
        // "[custom]" / "[manual]" tokens.
        assertTrue(sent.stream().anyMatch(s -> s.contains("custom")),
                "expected a 'custom' tag in: " + sent);
        assertTrue(sent.stream().noneMatch(s -> s.contains("Internal") && s.contains("manual")),
                "should never show 'manual' for a custom plugin: " + sent);
    }

    /**
     * Regression test for the "SpigotMC install shows as [manual]" bug.
     *
     * <p>When a user installs resource id "119514" (Dominion) via
     * {@code /mcpm install 119514 --source spigotmc}, the resulting
     * {@code InstallRecord.name} must be "Dominion" (the human name),
     * not "119514" (the repo id). If the name is the repo id, the
     * scanner's mergeSource lookup fails, {@code isMcpmManaged()}
     * returns false, and {@code /mcpm ls --all} shows the freshly-
     * installed plugin as {@code [manual]} — even though mcpm
     * installed it seconds ago.</p>
     */
    @Test
    void execute_allFlag_showsMcpmManagedTagForInstalledPlugin() {
        // Simulate what the scanner would see AFTER the install-path
        // fix: InstallRecord with pluginId="119514" and name="Dominion".
        InstallRecord rec = new InstallRecord(
                "119514", "Dominion", "4.6.2-beta", "spigotmc",
                "Dominion-4.6.2-beta.jar", null, "sha1:deadbeef");
        // Scanner's mergeSource has set source on the ScannedPlugin to
        // "spigotmc" because the scanned id matches the record's name.
        ScannedPlugin sp = new ScannedPlugin();
        sp.setId("dominion");
        sp.setDisplayName("Dominion");
        sp.setVersion("4.6.2-beta");
        sp.setFilePath("/plugins/Dominion-4.6.2-beta.jar");
        sp.setLoaded(true);
        sp.setEnabled(true);
        sp.setSource("spigotmc");        // ← set by mergeSource

        when(plugin.getRepositoryManager()).thenReturn(mock(dev.mcpm.source.RepositoryManager.class));
        when(plugin.getRepositoryManager().getInstalled()).thenReturn(Map.of("dominion", rec));
        when(scanner.getLastScanResult()).thenReturn(List.of(sp));

        cmd.execute(sender, new String[]{"--all"});

        // Plugin is labelled as mcpm-managed (source = spigotmc), NOT
        // as [manual]. The "manual" tag only appears for plugins whose
        // scanner entry has no source set.
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) ->
                s.contains("Dominion") && s.contains("spigotmc") && !s.contains("[manual]")));
    }
}
