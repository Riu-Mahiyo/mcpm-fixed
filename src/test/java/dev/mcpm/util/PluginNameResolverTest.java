package dev.mcpm.util;

import dev.mcpm.util.PluginNameResolver.PluginIdentity;
import dev.mcpm.util.PluginNameResolver.PluginIdentity.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * JUnit tests for {@link PluginNameResolver}.
 *
 * <p>This class is the workhorse for identifying plugins from jar filenames
 * and embedded {@code plugin.yml}. It has three tiers of resolution:
 * <ol>
 *   <li>Read {@code plugin.yml} inside the jar (most reliable)</li>
 *   <li>Parse the filename with bracket-tag stripping, name/version split,
 *       and platform-suffix filtering</li>
 *   <li>Fuzzy-match the parsed name against a built-in alias table</li>
 * </ol>
 * </p>
 *
 * <p>Earlier this class was covered only by a verbose-startup "self-test"
 * that ran on production startup. We promote that to proper JUnit so the
 * regressions catch in {@code mvn test}.</p>
 */
class PluginNameResolverTest {

    private PluginNameResolver r;
    private File tempDir;

    @BeforeEach
    void setUp() throws IOException {
        r = new PluginNameResolver(Map.of("myv", "vault"), Logger.getLogger("test"));
        tempDir = Files.createTempDirectory("mcpm-pnr-").toFile();
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(tempDir);
    }

    // ── Tier 2: standard name-version filenames ──────────────────────────────

    @Test
    void parsesStandardNameVersion() {
        PluginIdentity id = r.parseFilename("vault-1.7.3.jar");
        assertEquals("vault", id.name());
        assertEquals("1.7.3", id.version());
        assertEquals(Source.FILENAME, id.source());
    }

    @Test
    void preservesCamelCaseInName() {
        // Capital letters in the name are NOT lowercased — they're the
        // canonical display name.
        assertEquals("EssentialsX", r.parseFilename("EssentialsX-2.21.0.jar").name());
        assertEquals("WorldEdit",   r.parseFilename("WorldEdit-7.3.1.jar").name());
    }

    @Test
    void handlesPreReleasePrefixes() {
        // "Pre" is a recognized pre-release prefix; the digit-start rule means
        // the version token includes the "Pre" word.
        assertEquals("Pre3.1", r.parseFilename("vault-Pre3.1.jar").version());
        // Same for other pre-release labels
        assertEquals("Alpha1", r.parseFilename("plugin-Alpha1.jar").version());
        assertEquals("Beta2",  r.parseFilename("plugin-Beta2.jar").version());
        assertEquals("RC1",    r.parseFilename("plugin-RC1.jar").version());
    }

    @Test
    void handlesVersionPrefixLetters() {
        // v, V, r, R, b, B are version-prefix *characters* — the parser keeps
        // them in the version string (e.g. "v3.1" stays as "v3.1"), because
        // stripping them would change the displayed label.
        assertEquals("v3.1", r.parseFilename("plugin-v3.1.jar").version());
        assertEquals("V1.0", r.parseFilename("plugin-V1.0.jar").version());
        assertEquals("r2",   r.parseFilename("plugin-r2.jar").version());
        assertEquals("b5",   r.parseFilename("plugin-b5.jar").version());
    }

    @Test
    void parsesMultiSegmentName() {
        // Dashes split name and version
        assertEquals("worldedit", r.parseFilename("worldedit-bukkit-7.3.1.jar").name());
        assertEquals("7.3.1",     r.parseFilename("worldedit-bukkit-7.3.1.jar").version());
    }

    @Test
    void filtersPlatformSuffixesFromName() {
        // "bukkit", "spigot", "paper", "folia", "mc", "minecraft" stripped from name
        assertEquals("worldedit", r.parseFilename("worldedit-bukkit-7.3.1.jar").name());
        assertEquals("worldedit", r.parseFilename("worldedit-spigot-7.3.1.jar").name());
        assertEquals("worldedit", r.parseFilename("worldedit-paper-7.3.1.jar").name());
        assertEquals("worldedit", r.parseFilename("worldedit-folia-7.3.1.jar").name());
    }

    @Test
    void stripsBracketPrefixTags() {
        // "[基础]", "[CORE]", "(重要)", Chinese brackets, mixed
        assertEquals("vault", r.parseFilename("[基础]vault-3.1.jar").name());
        assertEquals("vault", r.parseFilename("[CORE]_vault-3.1.jar").name());
        assertEquals("vault", r.parseFilename("(重要) vault-3.1.jar").name());
        assertEquals("3.1",   r.parseFilename("[基础]vault-3.1.jar").version());
    }

    @Test
    void unknownVersionWhenNoVersionDetected() {
        // No digit segment — entire string is the name
        assertEquals("unknown", r.parseFilename("myplugin.jar").version());
        assertEquals("myplugin", r.parseFilename("myplugin.jar").name());
    }

    @Test
    void handlesMergedNameVersion() {
        // "CMI9.7.3.1" has no delimiter between name and version.
        // Note: "CMI" then gets fuzzy-matched to the built-in alias "cmi"
        // (which is its own alias, mapping "cmi" → "cmi" for normalization),
        // so the resolved name ends up lowercase. This is fine for matching
        // but the parser retains the casing for unknown names.
        PluginIdentity id = r.parseFilename("CMI9.7.3.1.jar");
        assertEquals("cmi", id.name(),
                "CMI hits the builtin 'cmi' alias (self-mapped to lowercase)");
        assertEquals("9.7.3.1", id.version());
        assertEquals(Source.FUZZY_MATCH, id.source());
    }

    @Test
    void handlesNullAndBlank() {
        assertNull(r.parseFilename(null));
        assertNull(r.parseFilename(""));
        assertNull(r.parseFilename("   "));
    }

    @Test
    void handlesJarExtensionOptional() {
        // Filename with or without .jar
        assertEquals("vault", r.parseFilename("vault-1.0").name());
        assertEquals("1.0",   r.parseFilename("vault-1.0").version());
    }

    // ── Tier 3: fuzzy / alias matching ──────────────────────────────────────

    @Test
    void fuzzy_matchesBuiltInAbbreviations() {
        PluginIdentity v = r.parseFilename("v.jar");
        assertEquals("vault",   v.name());
        assertEquals(Source.FUZZY_MATCH, v.source());

        PluginIdentity we = r.parseFilename("we-7.3.1.jar");
        assertEquals("worldedit", we.name());
        assertEquals("7.3.1",     we.version());
        assertEquals(Source.FUZZY_MATCH, we.source());
    }

    @Test
    void fuzzy_matchesUserProvidedAlias() {
        // "myv" is in the user-provided aliases in setUp
        PluginIdentity id = r.parseFilename("myv-1.0.jar");
        assertEquals("vault", id.name());
        assertEquals(Source.FUZZY_MATCH, id.source());
    }

    @Test
    void fuzzy_doesNotMatchLongNames() {
        // Long names don't get fuzzy-matched — they're already explicit
        PluginIdentity id = r.parseFilename("EssentialsX-2.21.0.jar");
        assertEquals("EssentialsX", id.name());
        assertEquals(Source.FILENAME, id.source(),
                "long names must stay as FILENAME source, not FUZZY_MATCH");
    }

    // ── Tier 1: readFromJar ──────────────────────────────────────────────────

    @Test
    void readFromJar_extractsNameAndVersion() throws IOException {
        File jar = makeJar("plugin.jar", "name: Vault\nversion: 1.7.3\n");
        PluginIdentity id = r.readFromJar(jar);
        assertNotNull(id);
        assertEquals("Vault", id.name());
        assertEquals("1.7.3", id.version());
        assertEquals(Source.PLUGIN_YML, id.source());
    }

    @Test
    void readFromJar_fallsBackToPaperPluginYml() throws IOException {
        // paper-plugin.yml is tried if plugin.yml is missing
        File jar = makeJar("plugin.jar", null,
                "name: Vault\nversion: 1.7.3\n");
        PluginIdentity id = r.readFromJar(jar);
        assertNotNull(id);
        assertEquals("Vault", id.name());
    }

    @Test
    void readFromJar_returnsNullWhenNoPluginYml() throws IOException {
        // Jar without plugin.yml or paper-plugin.yml
        File jar = makeJar("noplug.jar", null);
        assertNull(r.readFromJar(jar));
    }

    @Test
    void readFromJar_returnsNullWhenNameMissing() throws IOException {
        // plugin.yml exists but has no name
        File jar = makeJar("p.jar", "version: 1.0\n");
        assertNull(r.readFromJar(jar));
    }

    @Test
    void readFromJar_returnsNullForMissingFile() {
        assertNull(r.readFromJar(new File(tempDir, "ghost.jar")));
    }

    @Test
    void readFromJar_returnsNullForNullArg() {
        assertNull(r.readFromJar(null));
    }

    // ── resolve() — full pipeline ───────────────────────────────────────────

    @Test
    void resolve_prefersPluginYmlOverFilename() throws IOException {
        // Filename says "X" but plugin.yml says "Vault"
        File jar = makeJar("X-9.9.9.jar", "name: Vault\nversion: 1.7.3\n");
        PluginIdentity id = r.resolve(jar);
        assertEquals("Vault", id.name());
        assertEquals("1.7.3", id.version());
        assertEquals(Source.PLUGIN_YML, id.source());
    }

    @Test
    void resolve_fallsBackToFilename() throws IOException {
        // No plugin.yml in the jar
        File jar = makeJar("vault-2.0.jar", null);
        PluginIdentity id = r.resolve(jar);
        assertEquals("vault", id.name());
        assertEquals("2.0",   id.version());
        assertEquals(Source.FILENAME, id.source());
    }

    // ── scanDirectory ───────────────────────────────────────────────────────

    @Test
    void scanDirectory_resolvesAllJars() throws IOException {
        // Three jars in the dir; each one resolved.
        makeJar("vault-1.7.jar",   "name: Vault\nversion: 1.7\n");
        makeJar("EssentialsX-2.21.0.jar", "name: EssentialsX\nversion: 2.21.0\n");
        // No plugin.yml — falls back to filename
        writeEmptyJar("we-7.3.jar");

        Map<String, PluginIdentity> res = r.scanDirectory(tempDir);
        assertEquals(3, res.size());
        assertEquals("Vault",       res.get("vault-1.7.jar").name());
        assertEquals("EssentialsX", res.get("EssentialsX-2.21.0.jar").name());
        assertEquals("worldedit",   res.get("we-7.3.jar").name()); // fuzzy via "we"
    }

    @Test
    void scanDirectory_skipsNonJars() throws IOException {
        writeFile(new File(tempDir, "README.txt"), "not a jar");
        writeFile(new File(tempDir, "vault-1.7.jar"), "x");
        Map<String, PluginIdentity> res = r.scanDirectory(tempDir);
        assertEquals(1, res.size());
        assertTrue(res.containsKey("vault-1.7.jar"));
    }

    @Test
    void scanDirectory_emptyForNonExistentDir() {
        assertTrue(r.scanDirectory(new File(tempDir, "nope")).isEmpty());
    }

    @Test
    void scanDirectory_emptyForNullDir() {
        assertTrue(r.scanDirectory(null).isEmpty());
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    /** Make a jar with plugin.yml content (UTF-8). */
    private File makeJar(String name, String pluginYml) throws IOException {
        return makeJar(name, pluginYml, null);
    }

    private File makeJar(String name, String pluginYml, String paperPluginYml) throws IOException {
        File f = new File(tempDir, name);
        try (JarOutputStream out = new JarOutputStream(new FileOutputStream(f))) {
            if (pluginYml != null) {
                out.putNextEntry(new JarEntry("plugin.yml"));
                out.write(pluginYml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
            if (paperPluginYml != null) {
                out.putNextEntry(new JarEntry("paper-plugin.yml"));
                out.write(paperPluginYml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return f;
    }

    private void writeEmptyJar(String name) throws IOException {
        File f = new File(tempDir, name);
        new FileOutputStream(f).close();
    }

    private void writeFile(File f, String content) throws IOException {
        try (FileWriter w = new FileWriter(f)) { w.write(content); }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursively(c);
        }
        f.delete();
    }
}
