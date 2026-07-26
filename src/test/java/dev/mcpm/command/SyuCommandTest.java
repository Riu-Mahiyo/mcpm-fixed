package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link SyuCommand}.
 *
 * <p>Focuses on the new 0.1 flag surface: {@code --core}, {@code
 * --core --latest}, {@code --core <ver>}, {@code --force-incompatible}.
 * The full syu flow is integration-tested elsewhere; here we just
 * verify the argument parser via reflection so the syntax is pinned.</p>
 */
class SyuCommandTest {

    private McpmPlugin plugin;
    private CommandSender sender;
    private SyuCommand cmd;

    @BeforeEach
    void setUp() {
        plugin = mock(McpmPlugin.class);
        sender = mock(CommandSender.class);
        when(sender.isOp()).thenReturn(true);
        when(sender.hasPermission(anyString())).thenReturn(true);
        cmd = new SyuCommand(plugin);
    }

    private String extractCoreTarget(String[] args) throws Exception {
        Method m = SyuCommand.class.getDeclaredMethod("extractCoreTarget", String[].class);
        m.setAccessible(true);
        return (String) m.invoke(cmd, (Object) args);
    }

    @Test
    void coreFlag_aloneMeansLatest() throws Exception {
        assertEquals("latest", extractCoreTarget(new String[]{"--core"}));
    }

    @Test
    void coreFlag_withVersion() throws Exception {
        assertEquals("1.21.4", extractCoreTarget(new String[]{"--core", "1.21.4"}));
    }

    @Test
    void coreFlag_withLatestLiteral() throws Exception {
        // "latest" is a value, not a flag — extractCoreTarget doesn't
        // reclassify it.
        assertEquals("latest", extractCoreTarget(new String[]{"--core", "latest"}));
    }

    @Test
    void coreFlag_followedByAnotherFlag_meansLatest() throws Exception {
        // e.g. `--core --dry-run` → "latest"
        assertEquals("latest", extractCoreTarget(new String[]{"--core", "--dry-run"}));
    }

    @Test
    void noCoreFlag_returnsNull() throws Exception {
        assertNull(extractCoreTarget(new String[]{"--confirm", "--plugins-only"}));
        assertNull(extractCoreTarget(new String[]{}));
    }

    @Test
    void coreFlag_anywhereInArgs_isFound() throws Exception {
        assertEquals("1.21.4", extractCoreTarget(
                new String[]{"--confirm", "--core", "1.21.4", "--plugins-only"}));
    }

    @Test
    void shortCoreAliasWorks() throws Exception {
        assertEquals("1.21.4", extractCoreTarget(new String[]{"-c", "1.21.4"}));
    }

    @Test
    void usage_includesAllNewFlags() {
        String u = cmd.getUsage();
        assertTrue(u.contains("--force-incompatible"), "missing --force-incompatible in usage");
        assertTrue(u.contains("--core"), "missing --core in usage");
    }

    @Test
    void aliases_unchanged() {
        var aliases = cmd.getAliases();
        assertTrue(aliases.contains("upgrade-all"));
        assertTrue(aliases.contains("full-upgrade"));
    }
}
