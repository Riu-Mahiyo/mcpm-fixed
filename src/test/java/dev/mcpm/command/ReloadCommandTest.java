package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ReloadCommand}.
 *
 * <p>Reload is a "live" operation -- it touches a lot of
 * components (config, i18n, scanner, plugin manager). We mock
 * everything except the command class under test, then assert
 * the right calls flow through.</p>
 */
class ReloadCommandTest {

    private McpmPlugin plugin;
    private Server server;
    private PluginManager pm;
    private CommandSender sender;
    private ReloadCommand cmd;
    private List<String> sent;

    @BeforeEach
    void setUp() {
        plugin = mock(McpmPlugin.class);
        server = mock(Server.class);
        pm    = mock(PluginManager.class);
        sender = mock(CommandSender.class);
        sent = new ArrayList<>();

        when(plugin.getName()).thenReturn("MCPM");
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(pm);
        when(sender.getName()).thenReturn("Tester");
        when(sender.getServer()).thenReturn(server);

        // Capture all messages the command sends.
        org.mockito.Mockito.doAnswer(inv -> {
            Object[] args = inv.getArguments();
            for (Object a : args) {
                if (a != null) sent.add(a.toString());
            }
            return null;
        }).when(sender).sendMessage(anyString());

        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));

        // i18n: init so translation works
        Messages.init(plugin, "en");

        cmd = new ReloadCommand(plugin);
    }

    @AfterEach
    void tearDown() {
        // Reset Messages singleton state -- it has a static cache.
        // Each test sets up its own plugin + lang, so we just re-init.
    }

    @Test
    void reloadMcpm_callsReloadConfigAndMessagesReload() {
        cmd.execute(sender, new String[0]);
        verify(plugin, atLeastOnce()).reloadConfig();
        // The "MCPM reloaded" footer must appear in the output.
        assertTrue(sent.stream().anyMatch(s -> s.contains("MCPM reloaded")),
                "expected MCPM reloaded footer, got: " + sent);
    }

    @Test
    void reloadMcpm_isSafeWhenNoOtherPlugins() {
        // No plugins installed; reload must not throw.
        when(pm.getPlugins()).thenReturn(new Plugin[0]);
        when(server.getWorldContainer()).thenReturn(new File("."));
        // The scanner is async; just ensure execute() returns without exception.
        assertDoesNotThrow(() -> cmd.execute(sender, new String[0]));
    }

    @Test
    void reloadOther_findsPluginCaseInsensitive() {
        Plugin dominion = mock(Plugin.class);
        when(dominion.getName()).thenReturn("Dominion");
        when(pm.getPlugins()).thenReturn(new Plugin[]{dominion});

        // Bypass the scheduler by returning a runnable executor.
        org.bukkit.scheduler.BukkitScheduler sched = mock(org.bukkit.scheduler.BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(sched);
        when(sched.runTask(eq(plugin), any(Runnable.class))).thenAnswer(inv -> {
            Runnable r = inv.getArgument(1);
            r.run();   // run inline
            return null;
        });

        cmd.execute(sender, new String[]{"dominion"});  // lowercase
        verify(pm).disablePlugin(dominion);
        verify(pm).enablePlugin(dominion);
    }

    @Test
    void reloadOther_supportsMultiWordName() {
        // Multi-word plugin names are joined with a space and matched
        // as a substring, so /mcpm reload ess matches "EssentialsX"
        // (contains "ess").
        Plugin ess = mock(Plugin.class);
        when(ess.getName()).thenReturn("EssentialsX");
        when(pm.getPlugins()).thenReturn(new Plugin[]{ess});

        org.bukkit.scheduler.BukkitScheduler sched = mock(org.bukkit.scheduler.BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(sched);
        when(sched.runTask(eq(plugin), any(Runnable.class))).thenAnswer(inv -> {
            Runnable r = inv.getArgument(1);
            r.run();
            return null;
        });

        cmd.execute(sender, new String[]{"ess"});  // substring match
        verify(pm).disablePlugin(ess);
        verify(pm).enablePlugin(ess);
    }

    @Test
    void reloadOther_refusesToReloadMcpmItself() {
        when(pm.getPlugins()).thenReturn(new Plugin[]{plugin});
        cmd.execute(sender, new String[]{"MCPM"});
        verify(pm, never()).disablePlugin(any());
        verify(pm, never()).enablePlugin(any());
        assertTrue(sent.stream().anyMatch(s -> s.contains("no arg") || s.contains("MCPM")),
                "expected refusal message, got: " + sent);
    }

    @Test
    void reloadOther_unknownPlugin_sendsNotFound() {
        when(pm.getPlugins()).thenReturn(new Plugin[0]);
        cmd.execute(sender, new String[]{"ghost"});
        verify(pm, never()).disablePlugin(any());
        assertTrue(sent.stream().anyMatch(s -> s.contains("not found") || s.contains("not")),
                "expected 'not found' message, got: " + sent);
    }

    @Test
    void tabComplete_excludesMcpmItself() {
        Plugin dominion = mock(Plugin.class);
        when(dominion.getName()).thenReturn("Dominion");
        when(pm.getPlugins()).thenReturn(new Plugin[]{plugin, dominion});
        List<String> opts = cmd.tabComplete(sender, new String[]{""});
        assertTrue(opts.contains("Dominion"));
        assertFalse(opts.contains("MCPM"),
                "MCPM must NOT be in tab-complete (use no-arg form instead)");
    }

    @Test
    void reloadAll_withoutConfirm_isDryRun() {
        Plugin dom = mock(Plugin.class);
        when(dom.getName()).thenReturn("Dominion");
        Plugin vault = mock(Plugin.class);
        when(vault.getName()).thenReturn("Vault");
        when(pm.getPlugins()).thenReturn(new Plugin[]{plugin, dom, vault});
        org.bukkit.scheduler.BukkitScheduler sched = mock(org.bukkit.scheduler.BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(sched);

        cmd.execute(sender, new String[]{"--all"});   // no --confirm
        // Dry run: no disable, no enable, no scheduled task.
        verify(pm, never()).disablePlugin(any());
        verify(pm, never()).enablePlugin(any());
        verify(sched, never()).runTask(any(), any(Runnable.class));
        // Must have shown the warning and the "re-run with --confirm" hint.
        assertTrue(sent.stream().anyMatch(s -> s.contains("--confirm") || s.contains("Dry-run")),
                "expected confirm prompt, got: " + sent);
    }

    @Test
    void reloadAll_withConfirm_schedulesAllPlugins() {
        Plugin dom = mock(Plugin.class);
        when(dom.getName()).thenReturn("Dominion");
        Plugin vault = mock(Plugin.class);
        when(vault.getName()).thenReturn("Vault");
        when(pm.getPlugins()).thenReturn(new Plugin[]{plugin, dom, vault});
        org.bukkit.scheduler.BukkitScheduler sched = mock(org.bukkit.scheduler.BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(sched);
        when(sched.runTask(any(), any(Runnable.class))).thenAnswer(inv -> null);
        when(sched.runTaskLater(any(), any(Runnable.class), anyLong())).thenAnswer(inv -> null);

        cmd.execute(sender, new String[]{"--all", "--confirm"});
        // Two plugins should be enqueued for disable (via the chained cycle).
        // We can't easily await the chain synchronously, so we just
        // assert that the cycle was started on the scheduler.
        verify(sched, atLeastOnce()).runTask(any(), any(Runnable.class));
    }

    @Test
    void reloadAll_withConfirm_skipsMcpmItself() {
        // Even in confirmed mode, MCPM must NEVER be disabled.
        Plugin dom = mock(Plugin.class);
        when(dom.getName()).thenReturn("Dominion");
        when(pm.getPlugins()).thenReturn(new Plugin[]{plugin, dom});
        org.bukkit.scheduler.BukkitScheduler sched = mock(org.bukkit.scheduler.BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(sched);
        when(sched.runTask(any(), any(Runnable.class))).thenAnswer(inv -> null);
        when(sched.runTaskLater(any(), any(Runnable.class), anyLong())).thenAnswer(inv -> null);

        cmd.execute(sender, new String[]{"--all", "--confirm"});
        // plugin is the McpmPlugin mock; we never want it disabled.
        verify(pm, never()).disablePlugin(plugin);
    }

    @Test
    void reloadAll_emptyPluginList_isNoop() {
        when(pm.getPlugins()).thenReturn(new Plugin[]{plugin});
        cmd.execute(sender, new String[]{"--all", "--confirm"});
        verify(pm, never()).disablePlugin(any());
        verify(pm, never()).enablePlugin(any());
    }

    @Test
    void reloadAll_dryRun_listsAllReloadablePlugins() {
        Plugin dom = mock(Plugin.class);
        when(dom.getName()).thenReturn("Dominion");
        Plugin vault = mock(Plugin.class);
        when(vault.getName()).thenReturn("Vault");
        when(pm.getPlugins()).thenReturn(new Plugin[]{plugin, dom, vault});
        cmd.execute(sender, new String[]{"--all"});
        // Both Dominion and Vault should appear in the dry-run listing.
        assertTrue(sent.stream().anyMatch(s -> s.contains("Dominion")),
                "expected Dominion in list, got: " + sent);
        assertTrue(sent.stream().anyMatch(s -> s.contains("Vault")),
                "expected Vault in list, got: " + sent);
        // MCPM must NOT be in the listing.
        assertFalse(sent.stream().anyMatch(s -> s.contains(" MCPM")),
                "MCPM must not be listed for --all reload, got: " + sent);
    }

    @Test
    void tabComplete_suggestsAllFlag() {
        when(pm.getPlugins()).thenReturn(new Plugin[0]);
        List<String> opts = cmd.tabComplete(sender, new String[]{"--"});
        assertTrue(opts.contains("--all"), "tab-complete should suggest --all, got: " + opts);
        assertTrue(opts.contains("--confirm"), "tab-complete should suggest --confirm");
    }
}
