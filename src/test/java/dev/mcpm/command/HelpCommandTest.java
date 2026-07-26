package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import dev.mcpm.command.SudoManager;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link HelpCommand}.
 *
 * <p>Help is essentially a presentation layer over the dispatcher,
 * so the tests focus on what shows up, not on the underlying
 * commands themselves (which have their own dedicated tests).</p>
 */
class HelpCommandTest {

    private McpmPlugin plugin;
    private Server server;
    private CommandSender sender;
    private List<String> sent;
    private McpmCommandDispatcher dispatcher;
    private HelpCommand help;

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
        // Capture all messages.
        org.mockito.Mockito.doAnswer(inv -> {
            for (Object a : inv.getArguments()) if (a != null) sent.add(a.toString());
            return null;
        }).when(sender).sendMessage(anyString());
        // Sender is OP for all permissions.
        when(sender.hasPermission(anyString())).thenReturn(true);
        Messages.init(plugin, "en");
        SudoManager sudo = mock(SudoManager.class);
        dispatcher = new McpmCommandDispatcher(plugin, sudo, null);
        help = dispatcher.find("help").getClass() == HelpCommand.class
                ? (HelpCommand) dispatcher.find("help")
                : new HelpCommand(plugin, dispatcher);
    }

    @Test
    void help_showsAllRegisteredCommands() {
        help.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        // Spot-check: each of the major categories must be present.
        assertTrue(out.contains("Browse"));
        assertTrue(out.contains("Install"));
        assertTrue(out.contains("Server"));
        assertTrue(out.contains("Snapshot"));
        assertTrue(out.contains("Admin"));
    }

    @Test
    void help_listsEveryCommand() {
        help.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        // All the commands the dispatcher has registered should appear.
        for (McpmCommand cmd : dispatcher.getAllCommands()) {
            assertTrue(out.contains("/mcpm " + cmd.getName()),
                    "expected '/mcpm " + cmd.getName() + "' in help output, got:\n" + out);
        }
    }

    @Test
    void help_specificCommand_showsUsageAndAliases() {
        // /mcpm reload has aliases; verify they show up.
        help.execute(sender, new String[]{"reload"});
        String out = String.join("\n", sent);
        assertTrue(out.contains("Usage:"), "expected Usage: line, got:\n" + out);
        assertTrue(out.contains("/mcpm reload"), "expected title, got:\n" + out);
        assertTrue(out.contains("Aliases:"), "expected aliases for reload, got:\n" + out);
        assertTrue(out.contains("refresh"), "expected alias 'refresh', got:\n" + out);
    }

    @Test
    void help_unknownSubcommand_fallsBackToSummary() {
        help.execute(sender, new String[]{"does-not-exist"});
        // Should still show the full help.
        String out = String.join("\n", sent);
        assertTrue(out.contains("MCPM"), "should still show MCPM banner");
    }

    @Test
    void help_respectsSenderPermissions() {
        // Sender has only mcpm.use. Help should hide every command
        // that requires mcpm.admin or mcpm.core.
        when(sender.hasPermission(anyString())).thenReturn(false);
        when(sender.hasPermission("mcpm.use")).thenReturn(true);
        help.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        // Commands requiring admin or core should be hidden.
        assertFalse(out.lines().anyMatch(l -> l.contains("/mcpm upgrade")),
                "mcpm upgrade (core) should be hidden, got:\n" + out);
        assertFalse(out.lines().anyMatch(l -> l.contains("/mcpm core")),
                "mcpm core (core) should be hidden, got:\n" + out);
        assertFalse(out.lines().anyMatch(l -> l.contains("/mcpm doctor")),
                "mcpm doctor (admin) should be hidden, got:\n" + out);
        // ls requires only mcpm.use and should be visible.
        assertTrue(out.lines().anyMatch(l -> l.contains("/mcpm ls")),
                "mcpm ls (use) should be visible, got:\n" + out);
    }

    @Test
    void tabComplete_suggestsAllCommands() {
        List<String> opts = help.tabComplete(sender, new String[]{""});
        assertTrue(opts.contains("help"));
        assertTrue(opts.contains("install"));
        assertTrue(opts.contains("reload"));
        assertTrue(opts.contains("export"));
    }
}
