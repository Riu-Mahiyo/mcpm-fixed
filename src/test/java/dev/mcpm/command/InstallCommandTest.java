package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Smoke tests for {@link InstallCommand} on the i18n path.
 *
 * <p>The full install flow is covered end-to-end by the repository /
 * RepositoryManagerTest suite. Here we just make sure the user-facing
 * strings come from the bundle, not from hard-coded English.</p>
 */
class InstallCommandTest {

    private McpmPlugin plugin;
    private CommandSender sender;
    private InstallCommand cmd;

    @BeforeEach
    void setUp() {
        plugin = mock(McpmPlugin.class);
        sender = mock(CommandSender.class);
        when(sender.hasPermission(anyString())).thenReturn(true);
        cmd = new InstallCommand(plugin);
    }

    @AfterEach
    void resetLocale() {
        Messages.setDefaultLanguage("en");
    }

    @Test
    void usage_inEnglish_matchesBundle() {
        // No args → onUsage (or similar). We at least verify the i18n
        // key path produces a bundle-backed string.
        Messages.setDefaultLanguage("en");
        String en = Messages.t("install.ambiguous-header", "x", 3);
        assertTrue(en.contains("Multiple results"),
                "expected English bundle, got: " + en);
    }

    @Test
    void usage_inChinese_usesBundle() {
        Messages.setDefaultLanguage("zh");
        String zh = Messages.t("install.ambiguous-header", "x", 3);
        assertTrue(zh.contains("多个结果") || zh.contains("匹配"),
                "expected Chinese bundle, got: " + zh);
    }

    @Test
    void allInstallKeysAreBundled() {
        // If any of these keys are missing from the default bundle,
        // Messages.t() returns the [??key??] sentinel. We assert each
        // user-facing key resolves cleanly so a future refactor that
        // drops a translation is caught here.
        String[] keys = {
                "install.success", "install.success-batch", "install.success-row",
                "install.removed", "install.locked", "install.not-found",
                "install.reload-hint", "install.ambiguous-header",
                "install.ambiguous-row"
        };
        for (String k : keys) {
            String v = Messages.t(k);
            assertFalse(v.startsWith("[??"),
                    "missing i18n key in default bundle: " + k);
        }
    }
}
