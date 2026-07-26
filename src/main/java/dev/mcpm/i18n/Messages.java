package dev.mcpm.i18n;

import dev.mcpm.McpmPlugin;
import org.bukkit.command.CommandSender;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Internationalised message catalogue for MCPM.
 *
 * <h2>Resource layout</h2>
 * <p>Translating strings live in {@code messages_<lang>.properties} on the
 * classpath. The fallback is always {@code messages.properties} (English).
 * Supported language codes (case-insensitive):</p>
 * <ul>
 *   <li>{@code en}  — English (default; bundled)</li>
 *   <li>{@code zh}  — Simplified Chinese (bundled)</li>
 *   <li>{@code ja}  — Japanese (bundled)</li>
 *   <li>{@code de}  — German (bundled)</li>
 *   <li>any other — silently falls back to {@code en}</li>
 * </ul>
 *
 * <h2>Placeholders</h2>
 * <p>Translation values use {@link MessageFormat} syntax: {@code {0}}, {@code {1}} …
 * {@code t(key, arg0, arg1)} passes them in order. Use {@code ''} to escape a
 * literal apostrophe.</p>
 *
 * <h2>Resolution order</h2>
 * <ol>
 *   <li>Caller-supplied language (e.g. {@code t(sender, key)}) — uses the
 *       sender's client locale if available, else falls back to plugin default.</li>
 *   <li>Default language from {@code config.yml → language: "…"} — initialised
 *       via {@link #init(McpmPlugin, String)}.</li>
 *   <li>Bundled English (always last resort).</li>
 * </ol>
 */
public final class Messages {

    private static final String BUNDLE_BASE = "messages";
    private static final Logger LOG = Logger.getLogger("MCPM.i18n");

    /** Default language used if no sender locale and no config default. */
    public static final String DEFAULT_LANGUAGE = "en";

    /** Currently-active default language (config-supplied). */
    private static String defaultLanguage = DEFAULT_LANGUAGE;

    /** Per-language cache of loaded bundles. */
    private static final Map<String, ResourceBundle> CACHE = new HashMap<>();

    /** Per-language fallback bundle (English) — always preloaded. */
    private static ResourceBundle fallback;

    // ── Initialisation ────────────────────────────────────────────────────────

    private Messages() {}

    /**
     * Initialise the message system. Safe to call multiple times — bundles
     * are cached.
     *
     * @param plugin   The owning plugin (used for config + classpath lookup)
     * @param language Default language code (e.g. "en", "zh"). Case-insensitive.
     */
    public static void init(McpmPlugin plugin, String language) {
        defaultLanguage = normaliseLanguage(language);
        // Preload fallback + active language so the first message is instant.
        preload(fallbackLanguageCode());
        preload(defaultLanguage);
        LOG.info("[MCPM:i18n] Active language: " + defaultLanguage
                + " (fallback: " + fallbackLanguageCode() + ")");
    }

    /**
     * Drop the cache and re-read every language from the classpath. Useful
     * for the {@code /mcpm reload} command without a server restart.
     */
    public static void reload() {
        CACHE.clear();
        preload(fallbackLanguageCode());
        preload(defaultLanguage);
    }

    private static void preload(String lang) {
        if (CACHE.containsKey(lang)) return;
        try {
            CACHE.put(lang, loadBundle(lang));
        } catch (MissingResourceException e) {
            LOG.warning("[MCPM:i18n] No bundle for '" + lang + "', will fall back to English.");
        }
    }

    private static ResourceBundle loadBundle(String lang) {
        // Java ResourceBundle convention: messages.properties is the
        // language-neutral default (used for English in this project).
        // Per-language files are messages_<lang>.properties.
        // We try the per-language file first, then fall back to the
        // language-neutral default.
        String[] candidates;
        if (lang.equals(fallbackLanguageCode())) {
            // English: prefer messages_en.properties, then messages.properties
            candidates = new String[]{
                    BUNDLE_BASE + "_" + lang,
                    BUNDLE_BASE
            };
        } else {
            candidates = new String[]{
                    BUNDLE_BASE + "_" + lang,
                    BUNDLE_BASE
            };
        }
        for (String name : candidates) {
            try (InputStream in = Messages.class.getClassLoader().getResourceAsStream(name + ".properties")) {
                if (in == null) continue;
                try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    return new PropertyResourceBundle(reader);
                }
            } catch (IOException e) {
                throw new MissingResourceException(
                        "Failed to read " + name + ": " + e.getMessage(),
                        Messages.class.getName(), name);
            }
        }
        throw new MissingResourceException(
                "Missing bundle", Messages.class.getName(), BUNDLE_BASE + "_" + lang);
    }

    // ── Translation lookup ───────────────────────────────────────────────────

    /**
     * Translate {@code key} using the plugin's default language. Returns
     * the key itself wrapped in {@code ??} if not found, so missing
     * translations are visible in-game.
     */
    public static String t(String key, Object... args) {
        return t(defaultLanguage, key, args);
    }

    /**
     * Translate {@code key} using {@code sender}'s client locale if known,
     * otherwise the plugin default.
     */
    public static String t(CommandSender sender, String key, Object... args) {
        String lang = sender != null ? detectSenderLanguage(sender) : defaultLanguage;
        return t(lang, key, args);
    }

    /**
     * Translate {@code key} using the given explicit language.
     *
     * <p><b>Why the explicit array, not varargs?</b> Three overloads of
     * {@code t} exist (1-String, 2-String, 3-String with sender) and
     * Java's overload resolution prefers the more specific match. With
     * varargs, calling {@code t("install.success", "Vault", "1.7.3")}
     * binds to the 2-String variant — treating "install.success" as the
     * language and "Vault" as the key. Using a non-vararg Object[]
     * forces the 1-String variant to claim any (String, Object...) call,
     * which is the intended user-facing API.</p>
     */
    public static String t(String language, String key, Object[] args) {
        if (key == null) return "";
        String lang = normaliseLanguage(language);

        String pattern = lookup(lang, key);
        if (pattern == null) pattern = lookup(fallbackLanguageCode(), key);
        if (pattern == null) return "[??" + key + "??]";

        if (args == null || args.length == 0) return pattern;
        try {
            // MessageFormat is locale-aware; pass an English locale to avoid
            // host-JVM locale interference (e.g. comma vs period in numbers).
            return new MessageFormat(pattern, Locale.ROOT).format(args);
        } catch (IllegalArgumentException e) {
            LOG.log(Level.WARNING, "[MCPM:i18n] Bad message format for key=" + key
                    + " lang=" + lang + ": " + e.getMessage(), e);
            return pattern;
        }
    }

    private static String lookup(String lang, String key) {
        ResourceBundle bundle = CACHE.get(lang);
        if (bundle == null) {
            try {
                bundle = loadBundle(lang);
                CACHE.put(lang, bundle);
            } catch (MissingResourceException e) {
                return null;
            }
        }
        try {
            return bundle.getString(key);
        } catch (MissingResourceException e) {
            return null;
        }
    }

    // ── Language detection ───────────────────────────────────────────────────

    /**
     * Best-effort detection of a {@link CommandSender}'s preferred language.
     * Falls back to plugin default for console senders and unsupported locales.
     */
    public static String detectSenderLanguage(CommandSender sender) {
        if (sender == null) return defaultLanguage;
        try {
            // Player has a getLocale() in Paper 1.12+; Spigot 1.16+.
            Object loc = sender.getClass().getMethod("getLocale").invoke(sender);
            if (loc instanceof String s && !s.isBlank()) {
                return normaliseLanguage(s);
            }
        } catch (ReflectiveOperationException ignored) {
            // Method missing or inaccessible — fall through.
        }
        return defaultLanguage;
    }

    public static String getDefaultLanguage() {
        return defaultLanguage;
    }

    /** Set the default language at runtime. Triggers a lazy reload. */
    public static void setDefaultLanguage(String lang) {
        defaultLanguage = normaliseLanguage(lang);
        preload(defaultLanguage);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static String normaliseLanguage(String lang) {
        if (lang == null || lang.isBlank()) return DEFAULT_LANGUAGE;
        // Take just the primary subtag: "zh_CN" → "zh", "en-US" → "en"
        String lower = lang.toLowerCase(Locale.ROOT);
        int dash = lower.indexOf('-');
        int under = lower.indexOf('_');
        int cut = Math.min(
                dash < 0 ? Integer.MAX_VALUE : dash,
                under < 0 ? Integer.MAX_VALUE : under);
        return cut == Integer.MAX_VALUE ? lower : lower.substring(0, cut);
    }

    private static String fallbackLanguageCode() {
        return DEFAULT_LANGUAGE;
    }

    // Test seam — allow tests to inject a custom classloader / bundles.
    static void clearForTests() {
        CACHE.clear();
        defaultLanguage = DEFAULT_LANGUAGE;
    }
}
