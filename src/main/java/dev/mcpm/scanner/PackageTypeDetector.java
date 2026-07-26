package dev.mcpm.scanner;

import dev.mcpm.model.PackageType;

import java.util.Set;
import java.util.zip.ZipFile;
import java.util.jar.Manifest;
import java.io.InputStream;

/**
 * Determines the {@link PackageType} of a jar by inspecting its contents.
 *
 * Detection order (first match wins):
 *
 *   1. PLUGIN       — has plugin.yml or paper-plugin.yml with a non-blank name field.
 *                     (Handled upstream in PluginScanner before this class is called;
 *                      if pluginYmlPresent=true, this detector returns PLUGIN immediately.)
 *
 *   2. DATAPACK     — has pack.mcmeta containing "type":"data" at top level.
 *
 *   3. RESOURCEPACK — has pack.mcmeta (but type is not "data").
 *
 *   4. LIBRARY      — no plugin.yml, but one or more of:
 *                     a) display-name from jar name matches a known library name
 *                     b) MANIFEST.MF has Bundle-SymbolicName (OSGi) or
 *                        Implementation-Title matching a known library
 *                     c) jar name is in the KNOWN_LIBRARY_NAMES set
 *
 *   5. UNKNOWN      — none of the above matched.
 */
public final class PackageTypeDetector {

    /** Known library jar name fragments (lowercase). */
    private static final Set<String> KNOWN_LIBRARY_NAMES = Set.of(
            // API provider libraries
            "vault", "protocollib", "placeholderapi", "bstats",
            "bstats-bukkit", "bstats-base",
            // Common shaded libraries that end up as standalone jars
            "guice", "reflections", "asm", "asm-all",
            // Paper/Spigot internal libs
            "authlib", "brigadier", "datafixerupper",
            // Adventure / Kyori
            "adventure-platform-bukkit", "adventure-api",
            // HikariCP / database
            "hikaricp", "sqlite-jdbc", "h2",
            // Misc
            "viaversion", "viabackwards"
    );

    private PackageTypeDetector() {}

    /**
     * Determine the {@link PackageType} for a jar that has already been opened.
     *
     * @param zip            Open {@link ZipFile} for the jar (do not close here).
     * @param pluginYmlFound Whether a valid plugin.yml / paper-plugin.yml was already found.
     * @param jarBaseName    The jar filename without the .jar extension (for library name matching).
     * @return Determined type, never null.
     */
    public static PackageType detect(ZipFile zip, boolean pluginYmlFound, String jarBaseName) {
        // ── 1. Plugin (fast path, caller already confirmed this) ──────────────
        if (pluginYmlFound) return PackageType.PLUGIN;

        // ── 2 & 3. Datapack / Resourcepack — check for pack.mcmeta ──────────
        var mcmeta = zip.getEntry("pack.mcmeta");
        if (mcmeta != null) {
            try (InputStream in = zip.getInputStream(mcmeta)) {
                String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                // Simple heuristic: look for "type":"data" near "pack" key
                if (content.contains("\"data\"") || content.contains("'data'")) {
                    return PackageType.DATAPACK;
                }
            } catch (Exception ignored) {}
            return PackageType.RESOURCEPACK;
        }

        // ── 4a. Library — known name list ─────────────────────────────────────
        if (jarBaseName != null) {
            String lower = jarBaseName.toLowerCase();
            for (String known : KNOWN_LIBRARY_NAMES) {
                // Match if the jar name starts with or equals the known name
                // e.g. "protocollib-5.1.0" starts with "protocollib"
                if (lower.equals(known) || lower.startsWith(known + "-") || lower.startsWith(known + "_")) {
                    return PackageType.LIBRARY;
                }
            }
        }

        // ── 4b. Library — OSGi / MANIFEST.MF heuristics ──────────────────────
        var manifestEntry = zip.getEntry("META-INF/MANIFEST.MF");
        if (manifestEntry != null) {
            try (InputStream in = zip.getInputStream(manifestEntry)) {
                Manifest manifest = new Manifest(in);
                var attrs = manifest.getMainAttributes();

                // OSGi bundle → definitely a library
                if (attrs.getValue("Bundle-SymbolicName") != null) {
                    return PackageType.LIBRARY;
                }

                // Check Implementation-Title against known library names
                String implTitle = attrs.getValue("Implementation-Title");
                if (implTitle != null) {
                    String titleLower = implTitle.toLowerCase().trim();
                    for (String known : KNOWN_LIBRARY_NAMES) {
                        if (titleLower.equals(known) || titleLower.contains(known)) {
                            return PackageType.LIBRARY;
                        }
                    }
                }

                // No plugin.yml but has Main-Class → likely a standalone tool, call it LIBRARY
                // (better than UNKNOWN; operator should investigate)
                if (attrs.getValue("Main-Class") != null) {
                    return PackageType.LIBRARY;
                }

            } catch (Exception ignored) {}
        }

        // ── 5. Unknown ────────────────────────────────────────────────────────
        return PackageType.UNKNOWN;
    }
}
