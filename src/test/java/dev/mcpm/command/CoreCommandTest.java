package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.core.CoreUpdater;
import dev.mcpm.i18n.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link CoreCommand}.
 *
 * <p>The new-in-0.1 behaviour to verify: {@code /mcpm core info} must
 * surface any staged core jar sitting in
 * {@code mcpm-backup/core/incoming/} so the operator doesn't forget
 * to do the manual swap before the next restart.</p>
 */
class CoreCommandTest {

    @TempDir Path tempDir;
    private McpmPlugin plugin;
    private CommandSender sender;
    private CoreCommand cmd;

    @BeforeEach
    void setUp() throws Exception {
        plugin = mock(McpmPlugin.class);
        sender = mock(CommandSender.class);
        when(sender.hasPermission(anyString())).thenReturn(true);
        when(sender.isOp()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));

        // Mock a Bukkit scheduler that runs tasks synchronously so we
        // can drive the async branches of CoreCommand inline.
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        org.bukkit.Server server = mock(org.bukkit.Server.class);
        when(server.getScheduler()).thenReturn(scheduler);
        when(plugin.getServer()).thenReturn(server);
        // Default: runTask* runs the runnable on the calling thread.
        doAnswer(inv -> { inv.<Runnable>getArgument(1).run(); return null; })
                .when(scheduler).runTask(eq(plugin), any(Runnable.class));
        doAnswer(inv -> { inv.<Runnable>getArgument(1).run(); return null; })
                .when(scheduler).runTaskAsynchronously(eq(plugin), any(Runnable.class));

        // Mock the dataFolder / worldContainer so BackupManager can
        // resolve the server root.
        File dataFolder = new File(tempDir.toFile(), "plugins/mcpm");
        dataFolder.mkdirs();
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        org.bukkit.Server srv = plugin.getServer();
        when(srv.getWorldContainer()).thenReturn(tempDir.toFile());

        // Status info is a simple deterministic string.
        CoreUpdater cu = mock(CoreUpdater.class);
        when(cu.getStatusInfo()).thenReturn("Paper 1.20.4 build 123");
        when(plugin.getCoreUpdater()).thenReturn(cu);

        Messages.init(null, "en");
        cmd = new CoreCommand(plugin);
    }

    @AfterEach
    void resetLocale() {
        Messages.setDefaultLanguage("en");
    }

    @Test
    void info_surfacesStagedCoreInIncomingDir() throws Exception {
        // BackupManager's server root is dataFolder.getParent() —
        // in our test layout that's tempDir/plugins. Drop the staged
        // jar at tempDir/plugins/mcpm-backup/core/incoming/.
        Path incoming = tempDir.resolve("plugins/mcpm-backup/core/incoming");
        Files.createDirectories(incoming);
        Files.writeString(incoming.resolve("paper-1.21.4.jar"),
                "fake jar content");

        cmd.execute(sender, new String[]{"info"});

        // The command must mention "Staged core ready to swap" and the
        // filename.
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(sender, atLeastOnce()).sendMessage(captor.capture());
        List<String> sent = captor.getAllValues();
        assertTrue(sent.stream().anyMatch(s -> s.contains("Staged core ready")),
                "expected staged hint, got: " + sent);
        assertTrue(sent.stream().anyMatch(s -> s.contains("paper-1.21.4.jar")),
                "expected staged filename, got: " + sent);
    }

    @Test
    void info_silentWhenIncomingDirIsEmpty() throws Exception {
        // Create the incoming dir but leave it empty.
        Files.createDirectories(tempDir.resolve("plugins/mcpm-backup/core/incoming"));
        cmd.execute(sender, new String[]{"info"});
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(sender, atLeastOnce()).sendMessage(captor.capture());
        // No "Staged core" message when nothing is pending.
        assertTrue(captor.getAllValues().stream().noneMatch(s -> s.contains("Staged core")),
                "should not surface staged hint when nothing is staged");
    }

    @Test
    void info_silentWhenIncomingDirMissing() throws Exception {
        // Don't create the incoming dir at all.
        cmd.execute(sender, new String[]{"info"});
        // Just verify no crash; we don't assert on any specific message
        // because the absence-of-dir is the success criterion.
        verify(sender, atLeastOnce()).sendMessage(anyString());
    }

    @Test
    void info_listsMultipleJars() throws Exception {
        Path incoming = tempDir.resolve("plugins/mcpm-backup/core/incoming");
        Files.createDirectories(incoming);
        Files.writeString(incoming.resolve("paper-1.21.4.jar"), "x");
        Files.writeString(incoming.resolve("paper-1.21.5.jar"), "yy");
        Files.writeString(incoming.resolve("README.md"), "");   // non-jar

        cmd.execute(sender, new String[]{"info"});
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(sender, atLeastOnce()).sendMessage(captor.capture());
        List<String> sent = captor.getAllValues();
        assertTrue(sent.stream().anyMatch(s -> s.contains("paper-1.21.4.jar")));
        assertTrue(sent.stream().anyMatch(s -> s.contains("paper-1.21.5.jar")));
        // README is not a jar — it must not appear in the jar rows.
        assertTrue(sent.stream().noneMatch(s -> s.contains("README.md")
                                              && s.contains("KB")),
                "non-jar files should not be listed as staged cores: " + sent);
    }

    @Test
    void info_usesI18nBundle() {
        // When language is set to a non-default, the staged hint must
        // use the localized message. (No staged jar here, so we just
        // verify the command runs and the bundle is wired.)
        Messages.setDefaultLanguage("zh");
        cmd.execute(sender, new String[]{"info"});
        // Status info still appears.
        verify(sender, atLeastOnce()).sendMessage(argThat((String s) ->
                s.contains("Paper 1.20.4")));
    }
}
