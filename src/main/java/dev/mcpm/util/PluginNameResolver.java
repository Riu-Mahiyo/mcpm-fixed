package dev.mcpm.util;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.*;
import java.util.*;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Extracts the true plugin name and version from a .jar file.
 *
 * Three-tier strategy (applied in order, first success wins):
 *
 * ── Tier 1: plugin.yml inside the jar ────────────────────────────────────────
 *   Every compliant Bukkit plugin contains a plugin.yml (or paper-plugin.yml).
 *   Reading the "name" and "version" fields from it is the only 100% reliable
 *   source of truth. A jar named "[基础]vault-Pre3.1.jar" whose plugin.yml says
 *   name=Vault, version=1.7.3 is unambiguously Vault 1.7.3.
 *
 * ── Tier 2: filename parsing ─────────────────────────────────────────────────
 *   Applied when plugin.yml is absent (rare) or when scanning uninstalled jars.
 *
 *   Pipeline:
 *     1. Strip extension (.jar)
 *     2. Strip bracket/paren prefix tags: "[基础]", "(重要)", "[CORE] ", etc.
 *     3. Separate the name token from the version token:
 *        The version starts at the first numeric segment that looks like a version
 *        (digits, possibly prefixed by one of: v, V, r, R, build, b, pre, beta,
 *        alpha, rc — but ONLY when separated from the name by a delimiter).
 *        "vault-3.1"     → name=vault,   version=3.1
 *        "vault-Pre3.1"  → name=vault,   version=Pre3.1   (Pre is a pre-release tag)
 *        "EssentialsX-2.21.0" → name=EssentialsX, version=2.21.0
 *     4. Normalize the name: lowercase, remove trailing dashes/underscores.
 *
 * ── Tier 3: abbreviation / fuzzy match ───────────────────────────────────────
 *   Applied after Tier 2 when the extracted name is short (≤ 3 characters) or
 *   matches a known abbreviation.
 *
 *   Examples:
 *     "v"    → "vault"        (known abbreviation)
 *     "we"   → "worldedit"   (initialism)
 *     "ess"  → "essentialsx" (prefix match)
 *     "plib" → "protocollib" (known abbreviation)
 *
 *   The abbreviation table is seeded with the most common Minecraft plugins.
 *   Administrators can extend it via mcpm-config.yml: plugin-aliases section.
 */
public class PluginNameResolver {

    // ── Known abbreviations (name all lowercase) ──────────────────────────────
    private static final Map<String, String> BUILTIN_ALIASES;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        // Format: abbreviation → canonical plugin name (lowercase)
        m.put("v",      "vault");
        m.put("va",     "vault");
        m.put("we",     "worldedit");
        m.put("wg",     "worldguard");
        m.put("ess",    "essentialsx");
        m.put("essx",   "essentialsx");
        m.put("ex",     "essentialsx");
        m.put("plib",   "protocollib");
        m.put("pl",     "protocollib");
        m.put("proto",  "protocollib");
        m.put("fawe",   "fastasyncworldedit");
        m.put("cmi",    "cmi");
        m.put("lp",     "luckperms");
        m.put("luck",   "luckperms");
        m.put("perms",  "luckperms");
        m.put("gp",     "griefprevention");
        m.put("mvc",    "multiverse-core");
        m.put("mv",     "multiverse-core");
        m.put("vp",     "viaversion");
        m.put("vb",     "viabackwards");
        m.put("cr",     "crazycrates");
        m.put("holo",   "holographicdisplays");
        m.put("hd",     "holographicdisplays");
        m.put("npc",    "citizens");
        m.put("cit",    "citizens");
        m.put("sk",     "skript");
        m.put("auth",   "authme");
        m.put("res",    "residence");
        m.put("shop",   "shopguiplus");
        BUILTIN_ALIASES = Collections.unmodifiableMap(m);
    }

    // ── Patterns ──────────────────────────────────────────────────────────────

    /** Strip bracket/paren tags at the start of the filename: "[基础]", "(重要) ", "[CORE]_" */
    private static final Pattern PREFIX_TAG =
            Pattern.compile("^(?:[\\[\\(（【][^\\]\\)）】]*[\\]\\)）】][\\s_\\-]*)++");

    /**
     * Detect the start of a version token in a dash/underscore-split name.
     *
     * A segment is a version token if it:
     *   - starts with one or more digits                  (e.g., "3", "3.1")
     *   - starts with a version-prefix letter + digit     (e.g., "v3", "V1", "r2", "b5")
     *   - starts with a pre-release word + digit          (e.g., "Pre3", "Beta2", "RC1", "Alpha1")
     *     BUT only recognised pre-release prefixes count; arbitrary words don't.
     *
     * Note: "Pre3.1" → version="Pre3.1" (the "Pre" is kept as part of version label)
     *       "vault"  → NOT a version (no digit start after optional prefix)
     */
    private static final Pattern VERSION_SEGMENT =
            Pattern.compile("^(?:\\d|[vVrRbB]\\d|(?i:pre|alpha|beta|rc|snapshot|dev|build)\\d)", Pattern.CASE_INSENSITIVE);

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Resolved plugin identity from a jar file.
     */
    public record PluginIdentity(
            /** Canonical plugin name (never null, never empty). */
            String name,
            /** Version string, or "unknown" if not determined. */
            String version,
            /** How the identity was determined. */
            Source source,
            /** The raw string from which name was extracted (filename or plugin.yml value). */
            String rawInput
    ) {
        public enum Source { PLUGIN_YML, FILENAME, FUZZY_MATCH }
    }

    private final Map<String, String> aliases;
    private final Logger log;

    /**
     * @param userAliases  Additional aliases from config, e.g. {"myv": "vault"}. May be null.
     * @param log          Logger for debug messages.
     */
    public PluginNameResolver(Map<String, String> userAliases, Logger log) {
        Map<String, String> combined = new LinkedHashMap<>(BUILTIN_ALIASES);
        if (userAliases != null) {
            userAliases.forEach((k, v) -> combined.put(k.toLowerCase(), v.toLowerCase()));
        }
        this.aliases = Collections.unmodifiableMap(combined);
        this.log     = log;
    }

    // ── Tier 1: plugin.yml ────────────────────────────────────────────────────

    /**
     * Read the plugin name and version from a jar's plugin.yml.
     * Returns null if the jar has no plugin.yml, or it lacks the name field.
     */
    public PluginIdentity readFromJar(File jarFile) {
        if (jarFile == null || !jarFile.exists()) return null;
        try (ZipFile zip = new ZipFile(jarFile)) {
            // Try plugin.yml first, then paper-plugin.yml
            for (String entry : new String[]{"plugin.yml", "paper-plugin.yml"}) {
                ZipEntry ze = zip.getEntry(entry);
                if (ze == null) continue;
                try (InputStream in = zip.getInputStream(ze)) {
                    YamlConfiguration yml = new YamlConfiguration();
                    yml.load(new InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
                    String name    = yml.getString("name");
                    String version = yml.getString("version", "unknown");
                    if (name != null && !name.isBlank()) {
                        log.fine("[MCPM:NameResolver] plugin.yml → name='" + name
                                + "' version='" + version + "' from " + jarFile.getName());
                        return new PluginIdentity(
                                name.trim(), version.trim(),
                                PluginIdentity.Source.PLUGIN_YML, name);
                    }
                }
            }
        } catch (Exception e) {
            log.fine("[MCPM:NameResolver] Could not read plugin.yml from "
                    + jarFile.getName() + ": " + e.getMessage());
        }
        return null;
    }

    // ── Tier 2 + 3: filename parsing ──────────────────────────────────────────

    /**
     * Parse a jar filename (with or without .jar extension) to extract
     * the plugin name and version.
     *
     * Examples:
     *   "[基础]vault-3.1.jar"       → name=vault,        version=3.1
     *   "[基础]vault-Pre3.1.jar"    → name=vault,        version=Pre3.1
     *   "EssentialsX-2.21.0.jar"    → name=EssentialsX,  version=2.21.0
     *   "v.jar"                     → name=vault,        version=unknown  (fuzzy)
     *   "ProtocolLib-5.1.0.jar"     → name=ProtocolLib,  version=5.1.0
     *   "worldedit-bukkit-7.3.1.jar"→ name=worldedit,    version=7.3.1
     *   "CMI9.7.3.1.jar"            → name=CMI,          version=9.7.3.1
     */
    public PluginIdentity parseFilename(String filename) {
        if (filename == null || filename.isBlank()) return null;

        // Strip .jar extension
        String base = filename.endsWith(".jar")
                ? filename.substring(0, filename.length() - 4) : filename;

        // Tier 2: structured parsing
        ParsedFilename parsed = parseStructured(base);

        // Tier 3: fuzzy match on the extracted name if it's short / an abbreviation
        String resolvedName = parsed.name;
        PluginIdentity.Source source = PluginIdentity.Source.FILENAME;
        String fuzzy = aliases.get(parsed.name.toLowerCase());
        if (fuzzy != null) {
            resolvedName = fuzzy;
            source = PluginIdentity.Source.FUZZY_MATCH;
            log.fine("[MCPM:NameResolver] fuzzy '" + parsed.name + "' → '" + resolvedName + "'");
        }

        return new PluginIdentity(resolvedName, parsed.version, source, filename);
    }

    /**
     * Full resolution: try plugin.yml first, fall back to filename parsing.
     */
    public PluginIdentity resolve(File jarFile) {
        PluginIdentity fromJar = readFromJar(jarFile);
        if (fromJar != null) return fromJar;
        return parseFilename(jarFile.getName());
    }

    // ── Structured filename parsing ───────────────────────────────────────────

    private record ParsedFilename(String name, String version) {}

    private ParsedFilename parseStructured(String base) {
        // Step 1: strip bracket/paren prefix tags
        Matcher tagMatcher = PREFIX_TAG.matcher(base);
        if (tagMatcher.find()) base = base.substring(tagMatcher.end());

        // Step 2: split on delimiters (dash, underscore, space)
        // We do a careful split: find the first segment that looks like a version
        // Everything before that split is the name; everything from there is version.
        String[] parts = base.split("[-_\\s]+");
        if (parts.length == 0) return new ParsedFilename(base.toLowerCase(), "unknown");

        // Find where the version starts
        int versionStartIdx = -1;
        for (int i = 0; i < parts.length; i++) {
            if (i == 0) continue; // name must have at least one part
            if (VERSION_SEGMENT.matcher(parts[i]).find()) {
                versionStartIdx = i;
                break;
            }
        }

        String name, version;
        if (versionStartIdx < 0) {
            // No version found — entire string is the name
            name    = String.join("-", parts);
            version = "unknown";
        } else {
            // Name = parts before version index, joined with dash
            String[] nameParts    = Arrays.copyOfRange(parts, 0, versionStartIdx);
            String[] versionParts = Arrays.copyOfRange(parts, versionStartIdx, parts.length);

            // Filter out platform suffixes like "bukkit", "spigot", "paper" from the name
            List<String> filteredName = new ArrayList<>();
            for (String p : nameParts) {
                String lo = p.toLowerCase();
                if (lo.equals("bukkit") || lo.equals("spigot") || lo.equals("paper")
                        || lo.equals("folia") || lo.equals("mc") || lo.equals("minecraft"))
                    continue;
                filteredName.add(p);
            }
            if (filteredName.isEmpty()) filteredName = List.of(nameParts);

            name    = String.join("-", filteredName);
            version = String.join("-", versionParts);
        }

        // Step 3: handle "CMI9.7.3.1" — no delimiter between name and version
        // If name still ends in a digit sequence, it might have been merged
        if (version.equals("unknown") && name.matches(".*[a-zA-Z]\\d+.*")) {
            ParsedFilename merged = splitMergedNameVersion(name);
            if (!merged.version().equals("unknown")) return merged;
        }

        return new ParsedFilename(
                name.isBlank() ? base : name,
                version.isBlank() ? "unknown" : version);
    }

    /**
     * Handle names like "CMI9.7.3.1" where there's no delimiter.
     * Finds the transition from letters to digits that marks the version start.
     */
    private ParsedFilename splitMergedNameVersion(String s) {
        // Find last position where letters end and version begins
        // Pattern: one or more letters, followed by digits/dot that form a version
        Pattern merged = Pattern.compile("^([a-zA-Z][a-zA-Z0-9]*?[a-zA-Z])(\\d+[\\.\\d]*)$");
        Matcher m = merged.matcher(s);
        if (m.matches()) {
            return new ParsedFilename(m.group(1), m.group(2));
        }
        // Also handle "CMI9" → CMI, 9
        Pattern simple = Pattern.compile("^([a-zA-Z]+)(\\d[\\d\\.\\-]*)$");
        Matcher m2 = simple.matcher(s);
        if (m2.matches()) {
            return new ParsedFilename(m2.group(1), m2.group(2));
        }
        return new ParsedFilename(s, "unknown");
    }

    // ── Scan installed plugins folder ─────────────────────────────────────────

    /**
     * Scan a directory for .jar files and resolve each one's identity.
     * Used by /mcpm list to show names even for manually installed plugins.
     *
     * @param pluginsDir  The server plugins directory
     * @return Map of jar filename → resolved PluginIdentity
     */
    public Map<String, PluginIdentity> scanDirectory(File pluginsDir) {
        Map<String, PluginIdentity> results = new LinkedHashMap<>();
        if (pluginsDir == null || !pluginsDir.isDirectory()) return results;

        File[] jars = pluginsDir.listFiles((d, n) -> n.endsWith(".jar"));
        if (jars == null) return results;

        for (File jar : jars) {
            try {
                PluginIdentity id = resolve(jar);
                if (id != null) results.put(jar.getName(), id);
            } catch (Exception e) {
                log.fine("[MCPM:NameResolver] Failed to scan " + jar.getName() + ": " + e.getMessage());
            }
        }
        return results;
    }
}
