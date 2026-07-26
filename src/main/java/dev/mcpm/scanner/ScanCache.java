package dev.mcpm.scanner;

import dev.mcpm.model.PackageType;
import dev.mcpm.model.ScannedPlugin;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.logging.Logger;

/**
 * Persistent cache for scan results, keyed by jar absolute path + lastModified timestamp.
 *
 * PURPOSE
 * ───────
 * Computing sha256 for 100+ plugin jars on every server startup is expensive.
 * This cache stores the previous scan result per jar. On a subsequent scan:
 *   - If jar.lastModified() is unchanged → reuse cached result (skip re-read).
 *   - If changed (or not in cache) → rescan from disk and update cache entry.
 *
 * STORAGE FORMAT
 * ──────────────
 * Written to {@code <dataFolder>/scan-cache.yml} using atomic .tmp→rename strategy.
 * Entries are stored as a flat YAML list under "entries:", avoiding Bukkit's
 * path-separator interpretation of '.' or '/' in jar filenames.
 *
 * <pre>
 * version: 1
 * saved-at: 1712345678
 * entries:
 *   - path: "/abs/path/to/vault-3.1.jar"
 *     last-modified: 1712000000000
 *     id: vault
 *     display-name: Vault
 *     version: "1.7.3"
 *     type: LIBRARY
 *     checksum: "sha256:abc..."
 *     size: 204800
 *     has-plugin-yml: true
 *     valid: true
 *     api-version: "1.19"
 *     hard-depends: []
 *     soft-depends: []
 *     load-before: []
 *     aliases: []
 * </pre>
 *
 * Note: runtime fields (loaded, enabled, duplicate, etc.) are NOT cached —
 * they are re-derived on every scan.
 */
public final class ScanCache {

    private static final String CACHE_FILE    = "scan-cache.yml";
    private static final String TMP_SUFFIX    = ".tmp";
    private static final int    CACHE_VERSION = 1;

    private final File   cacheFile;
    private final File   tmpFile;
    private final Logger log;

    /**
     * Static fields from a previous scan that can be reused without re-reading the jar.
     *
     * @param lastModified Jar file lastModified at cache time (ms).
     * @param plugin       Partially populated ScannedPlugin (no runtime fields).
     */
    public record CachedEntry(long lastModified, ScannedPlugin plugin) {}

    /** In-memory cache: canonical jar path → cached entry. */
    private final Map<String, CachedEntry> entries = new LinkedHashMap<>();

    public ScanCache(File dataFolder, Logger log) {
        this.cacheFile = new File(dataFolder, CACHE_FILE);
        this.tmpFile   = new File(dataFolder, CACHE_FILE + TMP_SUFFIX);
        this.log       = log;
    }

    // ── Load ──────────────────────────────────────────────────────────────────

    /**
     * Load cache from disk. Silent on missing file (first run).
     * Corrupt entries are skipped with a fine-level log.
     */
    public void load() {
        entries.clear();
        if (!cacheFile.exists()) return;

        YamlConfiguration yml = YamlConfiguration.loadConfiguration(cacheFile);
        int version = yml.getInt("version", 0);
        if (version != CACHE_VERSION) {
            log.fine("[MCPM:ScanCache] Version mismatch (" + version + " vs "
                    + CACHE_VERSION + "), discarding old cache.");
            return;
        }

        // Entries stored as a List<Map> to avoid Bukkit path-separator issues
        List<?> rawList = yml.getList("entries");
        if (rawList == null || rawList.isEmpty()) return;

        int loaded = 0, skipped = 0;
        for (Object raw : rawList) {
            if (!(raw instanceof Map<?, ?> map)) { skipped++; continue; }
            try {
                String path = (String) map.get("path");
                if (path == null || path.isBlank()) { skipped++; continue; }
                long lm = toLong(map.get("last-modified"), -1);
                if (lm < 0) { skipped++; continue; }

                ScannedPlugin sp = deserialize(map);
                sp.setFilePath(path);
                entries.put(canonicalize(path), new CachedEntry(lm, sp));
                loaded++;
            } catch (Exception ex) {
                log.fine("[MCPM:ScanCache] Skipping corrupt entry: " + ex.getMessage());
                skipped++;
            }
        }

        log.fine("[MCPM:ScanCache] Loaded " + loaded + " cache entries"
                + (skipped > 0 ? " (" + skipped + " skipped)" : "") + ".");
    }

    // ── Lookup ────────────────────────────────────────────────────────────────

    /**
     * Check if a jar's cache entry is still valid (file unchanged since last scan).
     *
     * @param jar The jar file.
     * @return Cached {@link ScannedPlugin} if still valid, or {@code null} if stale/missing.
     */
    public ScannedPlugin getIfValid(File jar) {
        CachedEntry entry = entries.get(canonicalize(jar));
        if (entry == null) return null;
        if (entry.lastModified() != jar.lastModified()) return null; // stale
        return entry.plugin();
    }

    // ── Update ────────────────────────────────────────────────────────────────

    /**
     * Add or replace a cache entry for a jar.
     * Only stored in memory until {@link #save()} is called.
     */
    public void put(File jar, ScannedPlugin sp) {
        entries.put(canonicalize(jar), new CachedEntry(jar.lastModified(), sp));
    }

    /** Remove a cache entry (called after a jar is deleted). */
    public void remove(File jar) {
        entries.remove(canonicalize(jar));
    }

    // ── Save (atomic) ─────────────────────────────────────────────────────────

    /**
     * Persist the in-memory cache to disk using atomic .tmp→rename strategy.
     * Crash-safe: a partial write to the .tmp file does not corrupt the live cache.
     */
    public void save() {
        if (cacheFile.getParentFile() != null) cacheFile.getParentFile().mkdirs();

        YamlConfiguration yml = new YamlConfiguration();
        yml.set("version",  CACHE_VERSION);
        yml.set("saved-at", System.currentTimeMillis() / 1000L);

        List<Map<String, Object>> list = new ArrayList<>(entries.size());
        for (Map.Entry<String, CachedEntry> e : entries.entrySet()) {
            Map<String, Object> m = serialize(e.getValue());
            m.put("path", e.getValue().plugin().getFilePath()); // original path (not canonicalized)
            list.add(m);
        }
        yml.set("entries", list);

        try {
            yml.save(tmpFile);
            try {
                Files.move(tmpFile.toPath(), cacheFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                // ATOMIC_MOVE may not be supported cross-filesystem; fall back
                Files.move(tmpFile.toPath(), cacheFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            log.fine("[MCPM:ScanCache] Saved " + entries.size() + " cache entries.");
        } catch (IOException ex) {
            log.warning("[MCPM:ScanCache] Failed to save cache: " + ex.getMessage());
            tmpFile.delete();
        }
    }

    // ── Serialization ─────────────────────────────────────────────────────────

    private Map<String, Object> serialize(CachedEntry ce) {
        ScannedPlugin sp = ce.plugin();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("last-modified",  ce.lastModified());
        m.put("id",             sp.getId());
        m.put("display-name",   sp.getDisplayName());
        m.put("version",        sp.getVersion() != null ? sp.getVersion() : "unknown");
        m.put("type",           sp.getPackageType() != null ? sp.getPackageType().name() : PackageType.UNKNOWN.name());
        m.put("checksum",       sp.getChecksum() != null ? sp.getChecksum() : "");
        m.put("size",           sp.getSize());
        m.put("has-plugin-yml", sp.isHasPluginYml());
        m.put("valid",          sp.isValid());
        if (sp.getValidationError() != null) m.put("validation-error", sp.getValidationError());
        if (sp.getApiVersion()     != null) m.put("api-version", sp.getApiVersion());
        m.put("hard-depends",   sp.getHardDepends());
        m.put("soft-depends",   sp.getSoftDepends());
        m.put("load-before",    sp.getLoadBefore());
        m.put("aliases",        sp.getAliases());
        return m;
    }

    private ScannedPlugin deserialize(Map<?, ?> m) {
        ScannedPlugin sp = new ScannedPlugin();
        sp.setId(str(m, "id"));
        sp.setDisplayName(str(m, "display-name"));
        sp.setVersion(strOrDefault(m, "version", "unknown"));
        String typeName = strOrDefault(m, "type", PackageType.UNKNOWN.name());
        try { sp.setPackageType(PackageType.valueOf(typeName)); }
        catch (IllegalArgumentException ex) { sp.setPackageType(PackageType.UNKNOWN); }
        String checksum = strOrDefault(m, "checksum", "");
        sp.setChecksum(checksum.isBlank() ? null : checksum);
        sp.setSize(toLong(m.get("size"), 0));
        sp.setHasPluginYml(toBool(m.get("has-plugin-yml")));
        sp.setValid(toBool(m.get("valid")));
        sp.setValidationError(str(m, "validation-error"));
        sp.setApiVersion(str(m, "api-version"));
        sp.setHardDepends(toStringList(m.get("hard-depends")));
        sp.setSoftDepends(toStringList(m.get("soft-depends")));
        sp.setLoadBefore(toStringList(m.get("load-before")));
        sp.setAliases(toStringList(m.get("aliases")));
        return sp;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private String canonicalize(File f) {
        try { return f.getCanonicalPath(); }
        catch (IOException e) { return f.getAbsolutePath(); }
    }

    private String canonicalize(String path) {
        return canonicalize(new File(path));
    }

    private static String str(Map<?, ?> m, String key) {
        Object v = m.get(key);
        return v instanceof String s ? s : null;
    }

    private static String strOrDefault(Map<?, ?> m, String key, String def) {
        String v = str(m, key);
        return v != null ? v : def;
    }

    private static long toLong(Object v, long def) {
        if (v instanceof Number n) return n.longValue();
        return def;
    }

    private static boolean toBool(Object v) {
        if (v instanceof Boolean b) return b;
        return false;
    }

    @SuppressWarnings("unchecked")
    private static List<String> toStringList(Object v) {
        if (v instanceof List<?> list) {
            List<String> result = new ArrayList<>(list.size());
            for (Object item : list) if (item instanceof String s) result.add(s);
            return result.isEmpty() ? List.of() : Collections.unmodifiableList(result);
        }
        return List.of();
    }
}
