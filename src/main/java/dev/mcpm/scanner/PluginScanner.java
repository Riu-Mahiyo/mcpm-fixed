package dev.mcpm.scanner;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.PackageType;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.util.ChecksumUtil;
import dev.mcpm.util.GlobalIdMap;
import dev.mcpm.util.PluginNameResolver;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Scans the server's plugins/ directory on startup, producing a pluginlist.yml
 * that serves as the authoritative local package database.
 *
 * ARCHITECTURE
 * ────────────
 * The scan runs in five phases:
 *
 *   Phase 0  Receive a {@link RuntimeSnapshot} captured on the main thread
 *            (Bukkit API calls are not async-safe).
 *
 *   Phase 1  Scan each jar on disk (incremental: skip jars whose lastModified
 *            is unchanged since last scan, reuse cached result).
 *
 *   Phase 2  Merge runtime state from the snapshot into each ScannedPlugin
 *            (loaded, enabled, runtimeName, fileExists).
 *
 *   Phase 3  Duplicate detection — both exact (same id) and family
 *            (near-duplicate via alias table / Levenshtein).
 *
 *   Phase 4  Write pluginlist.yml atomically (.tmp → rename).
 *            Update scan-cache.yml.
 *
 * INCREMENTAL SCAN
 * ────────────────
 * Each jar's lastModified timestamp is stored in scan-cache.yml.
 * On subsequent scans, a jar is re-read only if its timestamp changed.
 * SHA-256 checksums are cached alongside the jar metadata, so they do not
 * need to be recomputed unless the file actually changed.
 *
 * PLUGINLIST.YML SCHEMA
 * ─────────────────────
 * <pre>
 * schema-version: 2
 * scanned-at: 1712345678
 * count: 42
 * packages:
 *   - id: vault
 *     display-name: Vault
 *     version: "1.7.3"
 *     type: library
 *     file: /abs/path/vault-1.7.3.jar
 *     checksum: "sha256:abc..."
 *     size: 204800
 *     last-modified: 1712000000000
 *     has-plugin-yml: true
 *     valid: true
 *     loaded: true
 *     enabled: true
 *     file-exists: true
 *     runtime-name: Vault
 *     hard-depends: []
 *     soft-depends: [PlaceholderAPI]
 *     load-before: []
 *     api-version: "1.19"
 *     aliases: []
 *     source: spigotmc
 *     source-id: "18494"
 *     duplicate: false
 *     active-in-group: false
 *     duplicate-files: []
 *     family-duplicate: false
 * </pre>
 */
public class PluginScanner {

    private static final int SCHEMA_VERSION = 2;

    private final McpmPlugin plugin;
    private final Logger log;
    private final PluginNameResolver nameResolver;
    private final GlobalIdMap globalIdMap;
    private final ScanCache scanCache;
    private final DuplicateDetector duplicateDetector;

    /** Cached scan result for this session. Refreshed on /mcpm reload or restart. */
    private volatile List<ScannedPlugin> lastScanResult = List.of();

    public PluginScanner(McpmPlugin plugin, PluginNameResolver nameResolver) {
        this.plugin            = plugin;
        this.log               = plugin.getLogger();
        this.nameResolver      = nameResolver;
        this.globalIdMap       = new GlobalIdMap(plugin.getConfig(), log);
        this.scanCache         = new ScanCache(plugin.getDataFolder(), log);
        this.duplicateDetector = new DuplicateDetector(nameResolver, log);

        // Load scan cache from previous session
        this.scanCache.load();
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Run a full scan of the plugins/ directory.
     * Called during onEnable() from an async task.
     *
     * @param pluginsDir       The server plugins directory.
     * @param installedRecords MCPM-managed plugin records from installed.yml.
     * @param snapshot         Runtime snapshot from Bukkit, captured on the main thread.
     * @return Immutable scan result list.
     */
    public List<ScannedPlugin> scan(File pluginsDir,
                                    Map<String, InstallRecord> installedRecords,
                                    RuntimeSnapshot snapshot) {
        log.info("[MCPM:Scanner] Scanning " + pluginsDir.getAbsolutePath() + " ...");
        long start = System.currentTimeMillis();

        File[] jars = pluginsDir.listFiles(
                (d, n) -> n.endsWith(".jar")
                        && !n.endsWith(".mcpm-download")
                        && !n.endsWith(".jar.old"));

        if (jars == null || jars.length == 0) {
            log.info("[MCPM:Scanner] No jar files found.");
            lastScanResult = List.of();
            writePluginList(lastScanResult);
            scanCache.save();
            return lastScanResult;
        }

        // ── Phase 1: scan each jar (incremental) ──────────────────────────────
        List<ScannedPlugin> rawPlugins = new ArrayList<>(jars.length);
        int cacheHits = 0, cacheMisses = 0;

        for (File jar : jars) {
            ScannedPlugin cached = scanCache.getIfValid(jar);
            if (cached != null) {
                // Cache hit: reuse static fields, reset runtime fields
                resetRuntimeFields(cached, jar);
                // Merge source tracking (may have changed via install)
                mergeSource(cached, installedRecords);
                rawPlugins.add(cached);
                cacheHits++;
            } else {
                // Cache miss: read jar from disk
                ScannedPlugin sp = scanJar(jar, installedRecords);
                scanCache.put(jar, sp);
                rawPlugins.add(sp);
                cacheMisses++;
            }
        }

        // ── Phase 2: merge runtime state from Bukkit snapshot ─────────────────
        mergeRuntimeState(rawPlugins, snapshot);

        // ── Phase 3: also flag plugins that Bukkit knows about but have no jar ─
        flagGhostPlugins(rawPlugins, snapshot);

        // ── Phase 4: duplicate detection ──────────────────────────────────────
        // Sort for stable grouping
        rawPlugins.sort(Comparator.comparing(ScannedPlugin::getId, String::compareToIgnoreCase));
        int dupGroups = duplicateDetector.detect(rawPlugins, snapshot);
        long familyDups = rawPlugins.stream().filter(ScannedPlugin::isFamilyDuplicate).count();

        // ── Phase 5: summary ──────────────────────────────────────────────────
        long elapsed = System.currentTimeMillis() - start;
        long invalid = rawPlugins.stream().filter(sp -> !sp.isValid()).count();
        log.info(String.format(
                "[MCPM:Scanner] Scanned %d jar(s) in %dms. " +
                "Cache hits: %d, misses: %d. " +
                "Exact duplicates: %d group(s), Family duplicates: %d, Invalid: %d.",
                rawPlugins.size(), elapsed, cacheHits, cacheMisses,
                dupGroups, familyDups, invalid));

        if (dupGroups > 0)
            log.warning("[MCPM:Scanner] ⚠ Remove duplicate jars to avoid unpredictable load order!");
        if (familyDups > 0)
            log.warning("[MCPM:Scanner] ⚠ Possible plugin family conflicts detected. Run /mcpm doctor.");

        // ── Phase 6: write output files ───────────────────────────────────────
        lastScanResult = Collections.unmodifiableList(rawPlugins);
        writePluginList(lastScanResult);
        scanCache.save();
        return lastScanResult;
    }

    /**
     * Returns the cached scan result without re-scanning disk.
     */
    public List<ScannedPlugin> getLastScanResult() { return lastScanResult; }

    /** Find a scanned plugin by id (case-insensitive). */
    public Optional<ScannedPlugin> findById(String id) {
        if (id == null) return Optional.empty();
        String lower = id.toLowerCase();
        return lastScanResult.stream()
                .filter(sp -> lower.equals(sp.getId()))
                .findFirst();
    }

    /** @deprecated Use {@link #findById(String)} instead. */
    @Deprecated
    public Optional<ScannedPlugin> findByName(String name) { return findById(name); }

    /** Returns all plugins flagged as exact duplicate. */
    public List<ScannedPlugin> getDuplicates() {
        return lastScanResult.stream().filter(ScannedPlugin::isDuplicate).toList();
    }

    /** Returns all plugins that failed integrity checks. */
    public List<ScannedPlugin> getInvalid() {
        return lastScanResult.stream().filter(sp -> !sp.isValid()).toList();
    }

    /** Returns all plugins flagged as family (near-) duplicate. */
    public List<ScannedPlugin> getFamilyDuplicates() {
        return lastScanResult.stream().filter(ScannedPlugin::isFamilyDuplicate).toList();
    }

    // ── Jar scanning ──────────────────────────────────────────────────────────

    private ScannedPlugin scanJar(File jar, Map<String, InstallRecord> installedRecords) {
        ScannedPlugin sp = new ScannedPlugin();
        sp.setFilePath(jar.getAbsolutePath());
        sp.setSize(jar.length());
        sp.setLastModified(jar.lastModified());
        sp.setFileExists(true);

        // ── Integrity: non-empty ──────────────────────────────────────────────
        if (!jar.exists() || jar.length() == 0) {
            sp.setValid(false);
            sp.setValidationError("Empty or missing jar file");
            String baseName = jar.getName().replace(".jar", "");
            sp.setId(baseName.toLowerCase());
            sp.setDisplayName(baseName);
            sp.setVersion("unknown");
            sp.setHasPluginYml(false);
            sp.setPackageType(PackageType.UNKNOWN);
            log.warning("[MCPM:Scanner] ⚠ Invalid (empty): " + jar.getName());
            mergeSource(sp, installedRecords);
            return sp;
        }

        // ── Read zip + detect plugin.yml ──────────────────────────────────────
        String jarBaseName = jar.getName().replace(".jar", "");
        YamlConfiguration pluginYml = null;

        try (ZipFile zip = new ZipFile(jar)) {
            // Compute checksum while zip is open (single file open)
            sp.setChecksum("sha256:" + ChecksumUtil.sha256Hex(jar));

            // Try plugin.yml, then paper-plugin.yml
            for (String entry : new String[]{"plugin.yml", "paper-plugin.yml"}) {
                ZipEntry ze = zip.getEntry(entry);
                if (ze == null) continue;
                try (InputStream in = zip.getInputStream(ze)) {
                    YamlConfiguration yml = new YamlConfiguration();
                    yml.load(new InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
                    String name = yml.getString("name");
                    if (name != null && !name.isBlank()) {
                        pluginYml = yml;
                        break;
                    }
                } catch (Exception e) {
                    // Issue #5: Record parse failure explicitly so users can diagnose it.
                    // Previously this was silently swallowed at log.fine level.
                    String errMsg = "Malformed " + entry + ": " + e.getMessage();
                    log.warning("[MCPM:Scanner] ⚠ " + jar.getName() + " — " + errMsg);
                    sp.setValid(false);
                    sp.setValidationError(errMsg);
                }
            }

            // Detect PackageType
            PackageType type = PackageTypeDetector.detect(zip, pluginYml != null, jarBaseName);
            sp.setPackageType(type);

        } catch (Exception e) {
            sp.setValid(false);
            sp.setValidationError("Cannot open as zip: " + e.getMessage());
            sp.setId(jarBaseName.toLowerCase());
            sp.setDisplayName(jarBaseName);
            sp.setVersion("unknown");
            sp.setHasPluginYml(false);
            sp.setPackageType(PackageType.UNKNOWN);
            log.warning("[MCPM:Scanner] ⚠ Corrupted jar: " + jar.getName()
                    + " — " + e.getMessage());
            mergeSource(sp, installedRecords);
            return sp;
        }

        sp.setValid(true);

        // ── Populate identity from plugin.yml (authoritative) ─────────────────
        if (pluginYml != null) {
            sp.setHasPluginYml(true);
            String displayName = pluginYml.getString("name");
            String version     = pluginYml.getString("version", "unknown");
            sp.setDisplayName(displayName);
            // FIX #1: Normalize through GlobalIdMap so "Essentials" and "EssentialsX"
            // both resolve to the same canonical ID "essentialsx".
            sp.setId(globalIdMap.canonical(displayName));
            sp.setVersion(version);
            sp.setApiVersion(pluginYml.getString("api-version"));

            List<String> hard = pluginYml.getStringList("depend");
            sp.setHardDepends(hard);
            List<String> soft = pluginYml.getStringList("softdepend");
            sp.setSoftDepends(soft);
            List<String> before = pluginYml.getStringList("loadbefore");
            sp.setLoadBefore(before);

            // Populate aliases from GlobalIdMap (authoritative) + resolver fallback
            List<String> mapAliases = globalIdMap.aliasesFor(sp.getId());
            sp.setAliases(!mapAliases.isEmpty() ? mapAliases : buildAliasesFor(sp.getId()));

        } else {
            // Fallback: filename parsing
            sp.setHasPluginYml(false);
            PluginNameResolver.PluginIdentity id = nameResolver.parseFilename(jar.getName());
            if (id != null) {
                sp.setDisplayName(id.name());
                // FIX #1: Normalize filename-derived names too
                sp.setId(globalIdMap.canonical(id.name()));
                sp.setVersion(id.version());
            } else {
                sp.setDisplayName(jarBaseName);
                sp.setId(globalIdMap.canonical(jarBaseName));
                sp.setVersion("unknown");
            }

            if (!jar.getName().endsWith("-data.jar")) {
                String typeLabel = sp.getPackageType().label();
                log.warning("[MCPM:Scanner] ⚠ No plugin.yml in: " + jar.getName()
                        + " (detected as: " + typeLabel + ")");
            }
        }

        mergeSource(sp, installedRecords);
        return sp;
    }

    // ── Runtime state merge ───────────────────────────────────────────────────

    /**
     * Merge runtime state (loaded/enabled/runtimeName) from the snapshot
     * into each scanned plugin.
     *
     * Matching strategy:
     *   1. By jar file path (canonical) — most accurate.
     *   2. By id (lowercase plugin name) — fallback for cases where jar path
     *      is not exposed (rare) or the runtime name differs from the file name.
     */
    private void mergeRuntimeState(List<ScannedPlugin> plugins, RuntimeSnapshot snapshot) {
        for (ScannedPlugin sp : plugins) {
            // Try path-based match first
            RuntimeSnapshot.RuntimeEntry re = snapshot.findByJarPath(sp.getFilePath());

            // Fall back to name-based match
            if (re == null) re = snapshot.findByName(sp.getId());
            if (re == null && sp.getDisplayName() != null)
                re = snapshot.findByName(sp.getDisplayName());

            if (re != null) {
                sp.setLoaded(true);
                sp.setEnabled(re.enabled());
                sp.setRuntimeName(re.name());
            } else {
                sp.setLoaded(false);
                sp.setEnabled(false);
            }
        }
    }

    /**
     * For plugins Bukkit knows about but have no corresponding jar on disk,
     * synthesise a ghost ScannedPlugin entry marked fileExists=false.
     * This can happen if a jar was deleted while the server is running.
     */
    private void flagGhostPlugins(List<ScannedPlugin> plugins, RuntimeSnapshot snapshot) {
        Set<String> loadedNames = snapshot.loadedNames();
        Set<String> knownIds = new HashSet<>();
        for (ScannedPlugin sp : plugins) {
            knownIds.add(sp.getId());
            if (sp.getRuntimeName() != null) knownIds.add(sp.getRuntimeName().toLowerCase());
        }

        for (String loaded : loadedNames) {
            if (!knownIds.contains(loaded)) {
                RuntimeSnapshot.RuntimeEntry re = snapshot.findByName(loaded);
                if (re == null) continue;

                // Check if the jar file exists somewhere
                boolean jarOnDisk = re.jarFile() != null && re.jarFile().exists();
                if (jarOnDisk) continue; // It exists, just wasn't scanned (e.g. nested jar)

                ScannedPlugin ghost = new ScannedPlugin();
                ghost.setId(loaded);
                ghost.setDisplayName(re.name());
                ghost.setVersion("unknown");
                ghost.setPackageType(PackageType.PLUGIN);
                ghost.setLoaded(true);
                ghost.setEnabled(re.enabled());
                ghost.setRuntimeName(re.name());
                ghost.setFileExists(false);
                ghost.setValid(false);
                ghost.setValidationError("Jar file not found on disk (deleted while running?)");
                plugins.add(ghost);

                log.warning("[MCPM:Scanner] ⚠ Ghost plugin: '" + re.name()
                        + "' is loaded by Bukkit but its jar was not found on disk.");
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Reset runtime fields on a cache-hit entry before merging fresh data. */
    private void resetRuntimeFields(ScannedPlugin sp, File jar) {
        sp.setFilePath(jar.getAbsolutePath());
        sp.setSize(jar.length());
        sp.setLastModified(jar.lastModified());
        sp.setFileExists(jar.exists());
        sp.setLoaded(false);
        sp.setEnabled(false);
        sp.setRuntimeName(null);
        sp.setDuplicate(false);
        sp.setActiveInGroup(false);
        sp.setDuplicateFiles(List.of());
        sp.setFamilyDuplicate(false);
        sp.setFamilyDuplicateOf(null);
    }

    /** Merge MCPM source tracking from installed.yml. */
    private void mergeSource(ScannedPlugin sp, Map<String, InstallRecord> installedRecords) {
        if (sp.getId() == null) return;

        // Primary: exact key match (e.g. "lunadeer-dominion")
        InstallRecord record = installedRecords.get(sp.getId());

        // Secondary: scan all records and match by pluginId or name
        // (e.g. sp.getId()="dominion" but record key="lunadeer-dominion")
        if (record == null) {
            String spIdLower = sp.getId().toLowerCase();
            String spNameLower = sp.getRuntimeName() != null ? sp.getRuntimeName().toLowerCase() : spIdLower;
            for (InstallRecord r : installedRecords.values()) {
                if (r.getPluginId().equalsIgnoreCase(spIdLower)
                        || r.getPluginId().equalsIgnoreCase(spNameLower)
                        || (r.getName() != null && r.getName().equalsIgnoreCase(spIdLower))
                        || (r.getName() != null && r.getName().equalsIgnoreCase(spNameLower))) {
                    record = r;
                    break;
                }
            }
        }

        if (record != null) {
            sp.setSource(record.getSource());
            sp.setSourceId(record.getPluginId());
        }
    }

    /**
     * Build the list of known aliases for a given plugin id by reverse-looking
     * up the resolver's alias table.
     */
    private List<String> buildAliasesFor(String pluginId) {
        if (pluginId == null) return List.of();
        // The PluginNameResolver doesn't expose its alias map directly;
        // we probe by parsing each known abbreviation and checking if it resolves to this id.
        // This is intentionally lightweight — we only check common abbreviations.
        List<String> result = new ArrayList<>();
        for (String abbr : COMMON_ABBREVIATIONS) {
            PluginNameResolver.PluginIdentity resolved = nameResolver.parseFilename(abbr + ".jar");
            if (resolved != null
                    && resolved.source() == PluginNameResolver.PluginIdentity.Source.FUZZY_MATCH
                    && resolved.name().equalsIgnoreCase(pluginId)) {
                result.add(abbr);
            }
        }
        return result.isEmpty() ? List.of() : Collections.unmodifiableList(result);
    }

    /** The set of abbreviations we probe for alias reverse-lookup. Must match PluginNameResolver. */
    private static final List<String> COMMON_ABBREVIATIONS = List.of(
            "v","va","we","wg","ess","essx","ex","plib","pl","proto","fawe","cmi",
            "lp","luck","perms","gp","mvc","mv","vp","vb","cr","holo","hd",
            "npc","cit","sk","auth","res","shop"
    );

    // ── pluginlist.yml (atomic write) ─────────────────────────────────────────

    private void writePluginList(List<ScannedPlugin> plugins) {
        File dataDir = plugin.getDataFolder();
        dataDir.mkdirs();
        File outFile = new File(dataDir, "pluginlist.yml");
        File tmpFile = new File(dataDir, "pluginlist.yml.tmp");

        YamlConfiguration yml = new YamlConfiguration();
        yml.set("schema-version", SCHEMA_VERSION);
        yml.set("scanned-at",     System.currentTimeMillis() / 1000L);
        yml.set("count",          plugins.size());

        List<Map<String, Object>> list = new ArrayList<>(plugins.size());
        for (ScannedPlugin sp : plugins) {
            Map<String, Object> m = new LinkedHashMap<>();
            // ── Identity ──────────────────────────────────────────────────────
            m.put("id",               sp.getId());
            m.put("display-name",     sp.getDisplayName());
            m.put("version",          sp.getVersion());
            m.put("type",             sp.getPackageType() != null ? sp.getPackageType().label() : "unknown");
            if (!sp.getAliases().isEmpty())
                m.put("aliases",      sp.getAliases());
            // ── File ──────────────────────────────────────────────────────────
            m.put("file",             sp.getFilePath());
            m.put("checksum",         sp.getChecksum() != null ? sp.getChecksum() : "");
            m.put("size",             sp.getSize());
            m.put("last-modified",    sp.getLastModified());
            // ── Metadata ──────────────────────────────────────────────────────
            m.put("has-plugin-yml",   sp.isHasPluginYml());
            m.put("valid",            sp.isValid());
            if (sp.getValidationError() != null)
                m.put("validation-error", sp.getValidationError());
            m.put("hard-depends",     sp.getHardDepends());
            m.put("soft-depends",     sp.getSoftDepends());
            m.put("load-before",      sp.getLoadBefore());
            if (sp.getApiVersion() != null)
                m.put("api-version",  sp.getApiVersion());
            // ── Runtime state ─────────────────────────────────────────────────
            m.put("loaded",           sp.isLoaded());
            m.put("enabled",          sp.isEnabled());
            m.put("file-exists",      sp.isFileExists());
            if (sp.getRuntimeName() != null)
                m.put("runtime-name", sp.getRuntimeName());
            // ── Source tracking ───────────────────────────────────────────────
            if (sp.getSource() != null)   m.put("source",    sp.getSource());
            if (sp.getSourceId() != null) m.put("source-id", sp.getSourceId());
            // ── Duplicate flags ───────────────────────────────────────────────
            m.put("duplicate",        sp.isDuplicate());
            if (sp.isDuplicate()) {
                m.put("active-in-group",   sp.isActiveInGroup());
                m.put("duplicate-files",   sp.getDuplicateFiles());
            }
            if (sp.isFamilyDuplicate()) {
                m.put("family-duplicate",    true);
                m.put("family-duplicate-of", sp.getFamilyDuplicateOf());
            }
            list.add(m);
        }
        yml.set("packages", list);

        // Atomic write: write to .tmp then rename
        try {
            yml.save(tmpFile);
            try {
                Files.move(tmpFile.toPath(), outFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                // ATOMIC_MOVE may not be supported (cross-filesystem); fall back
                Files.move(tmpFile.toPath(), outFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            log.fine("[MCPM:Scanner] Wrote pluginlist.yml (" + plugins.size() + " packages).");
        } catch (IOException e) {
            log.warning("[MCPM:Scanner] Failed to write pluginlist.yml: " + e.getMessage());
            tmpFile.delete(); // clean up stale .tmp
        }
    }

    // ── Incremental update API (post-install / post-remove) ───────────────────

    /**
     * Re-scan a single jar and update the in-memory cache + pluginlist.yml.
     *
     * FIX #7 — full reconcile, not just a jar update.
     * After any install/update/remove, we must:
     *   1. Re-run duplicate detection on the full set (the new jar may resolve
     *      or introduce a duplicate).
     *   2. Re-merge DB source info for all plugins (not just the touched one).
     *
     * FIX #2 — Scanner is truth source, DB is metadata.
     * The scanner result (disk state) is authoritative.  The DB (installed.yml)
     * contributes source/source-id metadata that is merged IN, never overriding
     * disk-observed fields like version, checksum, or file path.
     *
     * Called after /mcpm install, /mcpm update, or /mcpm rollback completes.
     */
    public void refreshJar(File jar, Map<String, InstallRecord> installedRecords) {
        // Re-scan the changed jar
        ScannedPlugin sp = scanJar(jar, installedRecords);
        scanCache.put(jar, sp);

        // Rebuild the full list: replace the old entry for this jar (if any)
        List<ScannedPlugin> mutable = new ArrayList<>(lastScanResult);
        mutable.removeIf(existing ->
                existing.getFilePath().equalsIgnoreCase(jar.getAbsolutePath()));
        mutable.add(sp);

        // FIX #2: Re-merge DB source info across ALL plugins, not just the new one.
        for (ScannedPlugin p : mutable) {
            mergeSource(p, installedRecords);
        }

        // FIX #7: Re-run duplicate detection on the full updated set.
        mutable.sort(Comparator.comparing(ScannedPlugin::getId, String::compareToIgnoreCase));
        // Reset duplicate flags before re-running detection
        for (ScannedPlugin p : mutable) {
            p.setDuplicate(false);
            p.setActiveInGroup(false);
            p.setDuplicateFiles(List.of());
            p.setFamilyDuplicate(false);
            p.setFamilyDuplicateOf(null);
        }
        // Run with an empty snapshot (runtime state is refreshed on next full startup)
        RuntimeSnapshot emptySnapshot = RuntimeSnapshot.empty();
        duplicateDetector.detect(mutable, emptySnapshot);

        lastScanResult = Collections.unmodifiableList(mutable);
        writePluginList(lastScanResult);
        scanCache.save();
    }

    /**
     * Remove a jar from the in-memory cache and update pluginlist.yml.
     * Called after /mcpm remove completes.
     */
    public void removeJar(File jar) {
        scanCache.remove(jar);
        List<ScannedPlugin> mutable = new ArrayList<>(lastScanResult);
        mutable.removeIf(sp -> sp.getFilePath().equalsIgnoreCase(jar.getAbsolutePath()));
        lastScanResult = Collections.unmodifiableList(mutable);
        writePluginList(lastScanResult);
        scanCache.save();
    }
}
