package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import dev.mcpm.rbac.RoleManager;
import dev.mcpm.rbac.RoleManager.Role;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link RoleCommand}.
 */
class RoleCommandTest {

    @TempDir java.nio.file.Path tempDir;
    private McpmPlugin plugin;
    private Server server;
    private CommandSender sender;
    private List<String> sent;
    private RoleManager rm;
    private RoleCommand cmd;

    @BeforeEach
    void setUp() {
        plugin = mock(McpmPlugin.class);
        server = mock(Server.class);
        sender = mock(CommandSender.class);
        sent = new ArrayList<>();
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getName()).thenReturn("MCPM");
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(sender.getServer()).thenReturn(server);
        when(sender.hasPermission(anyString())).thenReturn(true);
        when(sender.getName()).thenReturn("AdminOp");
        when(sender.isOp()).thenReturn(true);
        doAnswer(inv -> {
            for (Object a : inv.getArguments()) if (a != null) sent.add(a.toString());
            return null;
        }).when(sender).sendMessage(anyString());
        Messages.init(plugin, "en");
        rm = new RoleManager(plugin, Logger.getLogger("test"));
        cmd = new RoleCommand(plugin, rm);
    }

    @AfterEach
    void tearDown() {
        // Nothing to clean up; @TempDir handles the file.
    }

    @Test
    void noArgs_printsUsage() {
        cmd.execute(sender, new String[0]);
        assertTrue(sent.stream().anyMatch(s -> s.contains("Usage:")),
                "expected usage, got: " + sent);
    }

    @Test
    void list_showsAllRoles() {
        cmd.execute(sender, new String[]{"list"});
        String out = String.join("\n", sent);
        assertTrue(out.contains("viewer"),  "expected viewer, got:\n" + out);
        assertTrue(out.contains("admin"),   "expected admin, got:\n"  + out);
        assertTrue(out.contains("senior"),  "expected senior, got:\n" + out);
    }

    @Test
    void list_showsCurrentAssignments() {
        rm.set("alice", Role.SENIOR);
        rm.set("bob",   Role.VIEWER);
        sent.clear();
        cmd.execute(sender, new String[]{"list"});
        String out = String.join("\n", sent);
        assertTrue(out.contains("alice"), "expected alice, got:\n" + out);
        assertTrue(out.contains("bob"),   "expected bob, got:\n"   + out);
    }

    @Test
    void set_assignsRole() {
        cmd.execute(sender, new String[]{"set", "alice", "senior"});
        assertEquals(Role.SENIOR, rm.getAssignments().get("alice"));
        assertTrue(sent.stream().anyMatch(s -> s.contains("alice") && s.contains("senior")),
                "expected confirmation, got: " + sent);
    }

    @Test
    void set_rejectsUnknownRole() {
        cmd.execute(sender, new String[]{"set", "alice", "wizard"});
        assertTrue(rm.getAssignments().isEmpty(),
                "no role should be assigned for invalid input");
        assertTrue(sent.stream().anyMatch(s -> s.contains("Unknown role") || s.contains("unknown")),
                "expected unknown-role error, got: " + sent);
    }

    @Test
    void set_requiresThreeArgs() {
        cmd.execute(sender, new String[]{"set", "alice"});
        assertTrue(rm.getAssignments().isEmpty());
        assertTrue(sent.stream().anyMatch(s -> s.contains("Usage:")),
                "expected usage hint, got: " + sent);
    }

    @Test
    void clear_removesAssignment() {
        rm.set("alice", Role.SENIOR);
        sent.clear();
        cmd.execute(sender, new String[]{"clear", "alice"});
        assertTrue(rm.getAssignments().isEmpty());
        assertTrue(sent.stream().anyMatch(s -> s.contains("Cleared")),
                "expected cleared message, got: " + sent);
    }

    @Test
    void whoami_showsEffectiveRole() {
        when(sender.isOp()).thenReturn(true);
        when(sender.getName()).thenReturn("AdminOp");
        cmd.execute(sender, new String[]{"whoami"});
        String out = String.join("\n", sent);
        assertTrue(out.contains("admin"), "expected admin role, got:\n" + out);
    }

    @Test
    void tabComplete_suggestsSubcommands() {
        List<String> opts = cmd.tabComplete(sender, new String[]{""});
        assertTrue(opts.contains("list"));
        assertTrue(opts.contains("set"));
        assertTrue(opts.contains("clear"));
        assertTrue(opts.contains("whoami"));
    }

    @Test
    void tabComplete_suggestsRolesForSet() {
        // We test the role-suggesting path, which is the third arg
        // of `set`. The first (player name) suggestion would touch
        // Bukkit.getOnlinePlayers() which is null in unit tests.
        // We avoid that branch by passing a non-empty player name.
        List<String> opts = cmd.tabComplete(sender, new String[]{"set", "alice", ""});
        assertTrue(opts.contains("viewer"));
        assertTrue(opts.contains("admin"));
        assertTrue(opts.contains("senior"));
    }
}
