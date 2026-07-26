package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.model.ScannedPlugin;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link FetchCommand}.
 *
 * <p>Fetch is mostly a presentation layer over Bukkit APIs, so
 * the tests focus on <i>what shows up</i> rather than data
 * accuracy (we mock the inputs).</p>
 */
class FetchCommandTest {

    private McpmPlugin plugin;
    private Server server;
    private CommandSender sender;
    private List<String> sent;
    private FetchCommand cmd;

    @BeforeEach
    void setUp() {
        plugin = mock(McpmPlugin.class);
        server = mock(Server.class);
        sender = mock(CommandSender.class);
        sent = new ArrayList<>();
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getName()).thenReturn("MCPM");
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.getServerPlatform()).thenReturn(ServerPlatform.PAPER);
        when(plugin.getDescription()).thenReturn(new PluginDescriptionFile(
                "MCPM", "0.2.0", "dev.mcpm.McpmPlugin"));
        when(sender.getServer()).thenReturn(server);
        when(sender.hasPermission(anyString())).thenReturn(true);
        doAnswer(inv -> {
            for (Object a : inv.getArguments()) if (a != null) sent.add(a.toString());
            return null;
        }).when(sender).sendMessage(anyString());

        // Server info
        when(server.getBukkitVersion()).thenReturn("1.21.4-R0.1-SNAPSHOT");
        when(server.getTPS()).thenReturn(new double[]{20.0, 19.8, 19.5});
        when(server.getOnlinePlayers()).thenReturn(new ArrayList<>());
        when(server.getMaxPlayers()).thenReturn(40);
        when(server.getWorldContainer()).thenReturn(new File("."));

        // Plugin scanner mock (empty)
        dev.mcpm.scanner.PluginScanner scanner = mock(dev.mcpm.scanner.PluginScanner.class);
        when(scanner.getLastScanResult()).thenReturn(List.of());
        when(plugin.getPluginScanner()).thenReturn(scanner);

        Messages.init(plugin, "en");
        cmd = new FetchCommand(plugin);
    }

    @Test
    void fetch_showsCoreAndMcVersion() {
        cmd.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        assertTrue(out.contains("PAPER"),  "expected core name, got:\n" + out);
        assertTrue(out.contains("1.21.4"), "expected MC version, got:\n" + out);
    }

    @Test
    void fetch_showsJavaAndOs() {
        cmd.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        assertTrue(out.contains("Java"), "expected Java row, got:\n" + out);
        assertTrue(out.contains("OS"),   "expected OS row, got:\n" + out);
    }

    @Test
    void fetch_showsTps() {
        cmd.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        assertTrue(out.contains("TPS"), "expected TPS row, got:\n" + out);
        assertTrue(out.contains("20.0"), "expected 20.0 TPS, got:\n" + out);
    }

    @Test
    void fetch_showsPluginCount() {
        // Build a list with one custom plugin
        ScannedPlugin p = mock(ScannedPlugin.class);
        when(p.isCustom()).thenReturn(true);
        ScannedPlugin p2 = mock(ScannedPlugin.class);
        when(p2.isCustom()).thenReturn(false);
        when(plugin.getPluginScanner().getLastScanResult())
                .thenReturn(List.of(p, p2));

        cmd.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        assertTrue(out.contains("Plugins"), "expected Plugins row");
        assertTrue(out.contains("2"),       "expected count 2, got:\n" + out);
        assertTrue(out.contains("1 custom"), "expected '1 custom' suffix, got:\n" + out);
    }

    @Test
    void fetch_showsHeap() {
        cmd.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        assertTrue(out.contains("Heap"), "expected Heap row, got:\n" + out);
    }

    @Test
    void fetch_admitsItLacksDiskIo() {
        cmd.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        // We don't fake disk I/O — we say so honestly.
        assertTrue(out.contains("Disk I/O"), "expected Disk I/O row, got:\n" + out);
        assertTrue(out.contains("n/a"),       "expected 'n/a' for disk I/O, got:\n" + out);
    }

    @Test
    void fetch_showsOnlineAndMax() {
        // Mock 3 online players
        org.bukkit.entity.Player p1 = mock(org.bukkit.entity.Player.class);
        org.bukkit.entity.Player p2 = mock(org.bukkit.entity.Player.class);
        org.bukkit.entity.Player p3 = mock(org.bukkit.entity.Player.class);
        java.util.Collection<org.bukkit.entity.Player> coll = java.util.Arrays.asList(p1, p2, p3);
        when(server.getOnlinePlayers()).thenReturn((java.util.Collection) coll);
        cmd.execute(sender, new String[0]);
        String out = String.join("\n", sent);
        assertTrue(out.contains("Online"), "expected Online row, got:\n" + out);
        assertTrue(out.contains("3"), "expected count 3, got:\n" + out);
        assertTrue(out.contains("40"), "expected max 40, got:\n" + out);
    }

    @Test
    void fetch_modsCount_usesWorldContainer() throws Exception {
        // Create a real mods dir with jars
        File mods = new File(server.getWorldContainer(), "mods");
        mods.mkdirs();
        try {
            java.nio.file.Files.writeString(mods.toPath().resolve("jei.jar"), "x");
            java.nio.file.Files.writeString(mods.toPath().resolve("forge.jar"), "y");
            cmd.execute(sender, new String[0]);
            String out = String.join("\n", sent);
            assertTrue(out.contains("Mods"), "expected Mods row, got:\n" + out);
            assertTrue(out.contains("2"), "expected mods count 2, got:\n" + out);
        } finally {
            mods.delete();
        }
    }
}
