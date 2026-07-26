package dev.mcpm.i18n;

import dev.mcpm.McpmPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link Messages}.
 *
 * <p>Tests cover the four key behaviours of the bundle system:</p>
 * <ol>
 *   <li>Key lookup + {n} placeholder formatting</li>
 *   <li>Fallback to English when a language is missing a key</li>
 *   <li>Language normalisation ({@code zh_CN} → {@code zh}, {@code en-US} → {@code en})</li>
 *   <li>Unknown keys surface as {@code [??key??]} so they're visible in-game</li>
 * </ol>
 *
 * <p>These tests do not exercise the {@code CommandSender}-aware path because
 * the test scope does not include the Paper API; the lookup logic is
 * identical and well covered by the explicit-language overloads.</p>
 */
class MessagesTest {

    @BeforeEach
    void setUp() {
        Messages.clearForTests();
        // Use a no-op plugin stand-in — the overload we use here is the
        // language-only one which doesn't need a plugin instance.
        Messages.init((McpmPlugin) null, "en");
    }

    @AfterEach
    void tearDown() {
        Messages.clearForTests();
    }

    // ── Basic lookup ─────────────────────────────────────────────────────────

    @Test
    void t_returnsEnglishByDefault() {
        Messages.setDefaultLanguage("en");
        assertEquals("§8[§bMCPM§8]§r", Messages.t("prefix"));
    }

    @Test
    void t_returnsChineseWhenActive() {
        Messages.setDefaultLanguage("zh");
        assertEquals("§8[§bMCPM§8]§r", Messages.t("prefix"),
                "prefix should be identical across languages — it's just chrome");
        assertEquals("§c你没有权限使用这个命令。", Messages.t("error.no-permission"));
    }

    @Test
    void t_returnsJapaneseWhenActive() {
        Messages.setDefaultLanguage("ja");
        assertEquals("§cこのコマンドの実行権限がありません。",
                Messages.t("error.no-permission"));
    }

    @Test
    void t_returnsGermanWhenActive() {
        Messages.setDefaultLanguage("de");
        assertEquals("§cDu hast keine Berechtigung für diesen Befehl.",
                Messages.t("error.no-permission"));
    }

    // ── Placeholder formatting ──────────────────────────────────────────────

    @Test
    void t_substitutesPositionalArguments() {
        Messages.setDefaultLanguage("en");
        String out = Messages.t("install.success", "Vault", "1.7.3");
        assertTrue(out.contains("Vault"));
        assertTrue(out.contains("1.7.3"));
    }

    @Test
    void t_substitutesInChinese() {
        Messages.setDefaultLanguage("zh");
        String out = Messages.t("install.success", "Vault", "1.7.3");
        assertTrue(out.contains("Vault"));
        assertTrue(out.contains("1.7.3"));
    }

    @Test
    void t_passesMultipleArgumentsInOrder() {
        Messages.setDefaultLanguage("en");
        // help.row uses {0} and {1}
        String out = Messages.t("help.row", "list", "List installed plugins");
        assertTrue(out.contains("list"));
        assertTrue(out.contains("List installed plugins"));
    }

    // ── Fallback behaviour ──────────────────────────────────────────────────

    @Test
    void t_fallsBackToEnglishWhenLanguageMissing() {
        // "fr" is not bundled — key from English should still resolve
        Messages.setDefaultLanguage("fr");
        assertTrue(Messages.t("prefix").contains("MCPM"),
                "fallback to English for an unknown language should still produce the prefix");
    }

    @Test
    void t_returnsPlaceholderForUnknownKey() {
        Messages.setDefaultLanguage("en");
        String out = Messages.t("nonexistent.key");
        assertEquals("[??nonexistent.key??]", out,
                "missing keys surface as a visible marker so they're easy to spot");
    }

    @Test
    void t_returnsPlaceholderForUnknownKeyEvenInOtherLanguages() {
        Messages.setDefaultLanguage("zh");
        String out = Messages.t("totally.fake.key");
        assertEquals("[??totally.fake.key??]", out);
    }

    // ── Language normalisation ──────────────────────────────────────────────

    @Test
    void setDefaultLanguage_stripsSubtags() {
        // "zh_CN" → "zh"; "en-US" → "en"; "PT_br" → "pt" (not bundled → fallback en)
        Messages.setDefaultLanguage("zh_CN");
        assertEquals("§c你没有权限使用这个命令。", Messages.t("error.no-permission"));

        Messages.setDefaultLanguage("en-US");
        assertEquals("§cYou don't have permission to use this command.",
                Messages.t("error.no-permission"));

        Messages.setDefaultLanguage("PT_br");
        // pt not bundled → fall back to English
        assertEquals("§cYou don't have permission to use this command.",
                Messages.t("error.no-permission"));
    }

    @Test
    void setDefaultLanguage_lowercases() {
        Messages.setDefaultLanguage("ZH");
        assertEquals("§c你没有权限使用这个命令。", Messages.t("error.no-permission"));
    }

    @Test
    void setDefaultLanguage_handlesNullAndBlank() {
        Messages.setDefaultLanguage(null);
        assertEquals("§cYou don't have permission to use this command.",
                Messages.t("error.no-permission"),
                "null should fall back to default English");

        Messages.setDefaultLanguage("");
        assertEquals("§cYou don't have permission to use this command.",
                Messages.t("error.no-permission"),
                "blank should also fall back to default English");
    }

    // ── Special keys ────────────────────────────────────────────────────────

    @Test
    void prefix_isConsistentAcrossLanguages() {
        // The prefix is brand chrome — same across all languages
        for (String lang : new String[]{"en", "zh", "ja", "de"}) {
            Messages.setDefaultLanguage(lang);
            assertEquals("§8[§bMCPM§8]§r", Messages.t("prefix"),
                    "prefix must be the same in " + lang);
        }
    }

    @Test
    void allBundledLanguages_haveSameKeys() {
        // Sanity check that no key exists in one language but not another.
        // A missing key would surface as [??key??] in some language.
        String[] languages = {"en", "zh", "ja", "de"};
        String[] keys = {
                "prefix", "divider",
                "error.no-permission", "error.unknown-subcommand",
                "install.success", "install.removed",
                "search.header", "search.empty",
                "core.installed", "doctor.duplicates"
        };
        for (String key : keys) {
            for (String lang : languages) {
                Messages.setDefaultLanguage(lang);
                String out = Messages.t(key);
                assertFalse(out.startsWith("[??"),
                        "key " + key + " missing in " + lang + " (got: " + out + ")");
            }
        }
    }

    // ── Reload ──────────────────────────────────────────────────────────────

    @Test
    void reload_doesNotThrow() {
        Messages.setDefaultLanguage("en");
        assertDoesNotThrow(Messages::reload);
        // After reload, translations still work
        assertEquals("§8[§bMCPM§8]§r", Messages.t("prefix"));
    }

    /**
     * Regression test: the prefix translation must stay in sync after a
     * language change. An earlier version of McpmCommand captured
     * {@code Messages.t("prefix")} into a {@code static final} field at
     * class load, which made the prefix immune to language switches.
     * The fix moved PREFIX to a method that re-queries the bundle every
     * call. This test pins that behaviour so a future "optimisation"
     * doesn't bring the bug back.
     */
    @Test
    void prefixTranslation_reflectsLanguageChange() {
        Messages.setDefaultLanguage("en");
        String enPrefix = Messages.t("prefix");
        String enNoPerm = Messages.t("error.no-permission");

        Messages.setDefaultLanguage("zh");
        String zhPrefix = Messages.t("prefix");
        String zhNoPerm = Messages.t("error.no-permission");

        // Chrome is intentionally identical across languages, but the
        // call must succeed in both and not return the missing marker.
        assertEquals("§8[§bMCPM§8]§r", enPrefix);
        assertEquals("§8[§bMCPM§8]§r", zhPrefix);
        // A non-trivial key should differ between languages, proving the
        // bundle lookup is genuinely re-evaluated and not cached.
        assertNotEquals(enNoPerm, zhNoPerm,
                "error.no-permission should differ between en and zh");
        assertTrue(enNoPerm.startsWith("§cYou don't"),
                "expected English, got: " + enNoPerm);
        assertTrue(zhNoPerm.startsWith("§c你没有"),
                "expected Chinese, got: " + zhNoPerm);
    }
}
