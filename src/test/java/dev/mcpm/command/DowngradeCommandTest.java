package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link DowngradeCommand}.
 *
 * <p>Downgrade delegates to {@link VersionTransitionCommand} for the
 * heavy lifting; the only logic owned by DowngradeCommand itself is:
 * <ul>
 *   <li>requiring the {@code --all} flag,</li>
 *   <li>re-ordering args so the version is in args[0], and</li>
 *   <li>showing its own usage hint.</li>
 * </ul>
 * So the tests focus on those. The full transition is exercised by
 * the existing {@code SyuCommandTest} / UpgradeCommandTest through
 * the shared base class.</p>
 */
class DowngradeCommandTest {

    private McpmPlugin plugin;
    private Server server;
    private CommandSender sender;
    private List<String> sent;
    private DowngradeCommand cmd;

    @BeforeEach
    void setUp() {
        plugin = mock(McpmPlugin.class);
        server = mock(Server.class);
        sender = mock(CommandSender.class);
        sent = new ArrayList<>();
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getName()).thenReturn("MCPM");
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(sender.getServer()).thenReturn(server);
        when(sender.hasPermission(anyString())).thenReturn(true);
        doAnswer(inv -> {
            for (Object a : inv.getArguments()) if (a != null) sent.add(a.toString());
            return null;
        }).when(sender).sendMessage(anyString());

        // Async scheduler: never run anything; the downgrade is async.
        org.bukkit.scheduler.BukkitScheduler sched = mock(org.bukkit.scheduler.BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(sched);

        Messages.init(plugin, "en");
        cmd = new DowngradeCommand(plugin);
    }

    @Test
    void noArgs_printsUsage() {
        cmd.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        assertTrue(out.contains("Usage:") || out.contains("downgrade"),
                "expected usage hint, got: " + out);
    }

    @Test
    void withoutAllFlag_refusesToRun() {
        cmd.execute(sender, new String[]{"1.20.1"});
        String out = String.join("\n", sent);
        // Should mention --all is required
        assertTrue(out.contains("--all"),
                "expected --all requirement message, got: " + out);
    }

    @Test
    void withAllAndVersion_showsPlan() {
        // Mock the server version so the same-version guard passes
        // and we proceed to the analysis phase (which is async, so
        // we don't actually run it here).
        when(server.getBukkitVersion()).thenReturn("1.21.4-R0.1-SNAPSHOT");
        when(server.getWorldContainer()).thenReturn(new java.io.File("."));
        // RepositoryManager mock
        dev.mcpm.source.RepositoryManager rm = mock(dev.mcpm.source.RepositoryManager.class);
        when(rm.getInstalled()).thenReturn(java.util.Map.of());
        when(plugin.getRepositoryManager()).thenReturn(rm);
        when(plugin.getServerPlatform()).thenReturn(dev.mcpm.model.ServerPlatform.PAPER);

        cmd.execute(sender, new String[]{"--all", "1.20.1"});
        // The async analysis was scheduled.
        ArgumentCaptor<Runnable> runCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(server.getScheduler()).runTaskAsynchronously(eq(plugin), runCaptor.capture());
        // Capture the async task and run it. The async task sends
        // messages to the sender via prefixed(), which delegates to
        // Messages.t() and then sender.sendMessage(). We don't need
        // to assert the full plan here -- just that scheduling happened.
        assertNotNull(runCaptor.getValue());
    }

    @Test
    void argsReordered_versionFirst_works() {
        when(server.getBukkitVersion()).thenReturn("1.21.4-R0.1-SNAPSHOT");
        when(server.getWorldContainer()).thenReturn(new java.io.File("."));
        dev.mcpm.source.RepositoryManager rm = mock(dev.mcpm.source.RepositoryManager.class);
        when(rm.getInstalled()).thenReturn(java.util.Map.of());
        when(plugin.getRepositoryManager()).thenReturn(rm);
        when(plugin.getServerPlatform()).thenReturn(dev.mcpm.model.ServerPlatform.PAPER);

        // Both orderings should be accepted (no exception, no --all refusal).
        cmd.execute(sender, new String[]{"--all", "1.20.1", "--confirm"});
        String after1 = String.join("\n", sent);
        assertFalse(after1.contains("requires"),
                "first call should NOT trigger --all refusal, got: " + after1);
        sent.clear();
        cmd.execute(sender, new String[]{"1.20.1", "--all", "--confirm"});
        String after2 = String.join("\n", sent);
        assertFalse(after2.contains("requires"),
                "second call (reordered) should NOT trigger --all refusal, got: " + after2);
    }

    @Test
    void getName_isDowngrade() {
        assertEquals("downgrade", cmd.getName());
        assertTrue(cmd.getAliases().contains("downgrade-all"));
    }

    @Test
    void getDescription_mentionsAll() {
        assertTrue(cmd.getDescription().toLowerCase().contains("global")
                        || cmd.getDescription().toLowerCase().contains("all"),
                "description should mention 'global' or 'all', got: " + cmd.getDescription());
    }

    @Test
    void usage_mentionsForceAndConfirm() {
        String usage = cmd.getUsage();
        assertTrue(usage.contains("--force"), "expected --force in usage, got: " + usage);
        assertTrue(usage.contains("--confirm"), "expected --confirm in usage, got: " + usage);
        assertTrue(usage.contains("--all"), "expected --all in usage, got: " + usage);
    }
}
