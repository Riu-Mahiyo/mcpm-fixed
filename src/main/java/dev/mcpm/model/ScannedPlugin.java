package dev.mcpm.model;

import java.util.List;

/**
 * Represents a plugin jar found during startup scan of the plugins/ directory,
 * merged with live runtime state from Bukkit's PluginManager.
 *
 * Produced by {@link dev.mcpm.scanner.PluginScanner}.
 * Written to pluginlist.yml and used as the authoritative local state for MCPM.
 *
 * ── Three-layer identity model ───────────────────────────────────────────────
 *
 *   id            Stable unique ID, always lowercase.
 *                 Derived from plugin.yml name (lowercased) or filename parse.
 *                 This is the primary key in pluginlist.yml and throughout MCPM.
 *
 *   displayName   Human-facing name exactly as declared in plugin.yml,
 *                 or filename-derived with casing preserved.
 *                 Used only for display; do not use as a key.
 *
 *   aliases       Known alternate names / abbreviations for this plugin
 *                 (e.g. "ess", "essx" for EssentialsX).
 *                 Used for fuzzy search and family duplicate detection.
 *
 * ── Runtime vs disk ──────────────────────────────────────────────────────────
 *
 *   loaded        Whether Bukkit's PluginManager has this plugin loaded.
 *   enabled       Whether the plugin is currently enabled (running).
 *   fileExists    Whether the jar file was present on disk during the last scan.
 *   runtimeName   The exact name Bukkit uses internally (Plugin#getName()).
 *   activeInGroup For duplicate groups: true on the instance Bukkit actually loaded.
 */
public class ScannedPlugin {

    // ── Stable identity ───────────────────────────────────────────────────────

    /**
     * Stable unique ID — always lowercase.
     * Derived from plugin.yml name (lowercased) or filename parsing.
     * Primary key used throughout MCPM (pluginlist.yml, installed.yml).
     */
    private String id;

    /**
     * Display name exactly as declared in plugin.yml, or filename-derived.
     * Preserved casing. Used only for human-facing output.
     */
    private String displayName;

    /**
     * Known alternate names/abbreviations (e.g. "ess", "essx" for EssentialsX).
     * Used for fuzzy matching and cross-family duplicate detection.
     */
    private List<String> aliases;

    /** Version string from plugin.yml, or "unknown". */
    private String version;

    /**
     * Whether the operator has confirmed (or the detector has inferred)
     * that this plugin is not on any public repository and is
     * therefore a custom / private / internal plugin. Surfaced in
     * {@code /mcpm ls --all} as the {@code [custom]} tag, and used by
     * {@code /mcpm custom list} for inventory.
     */
    private boolean custom;

    /** Package type (PLUGIN / LIBRARY / DATAPACK / RESOURCEPACK / UNKNOWN). */
    private PackageType packageType;

    // ── File ──────────────────────────────────────────────────────────────────

    /** Absolute path to the jar file. */
    private String filePath;

    /** SHA-256 checksum ("sha256:<hex>"), or null if not yet computed. */
    private String checksum;

    /** File size in bytes. */
    private long size;

    /**
     * Last-modified timestamp of the jar at scan time (ms since epoch).
     * Used for incremental scanning — if unchanged, skip re-reading the jar.
     */
    private long lastModified;

    // ── Metadata (from plugin.yml) ────────────────────────────────────────────

    /** Required dependencies (plugin.yml: depend). */
    private List<String> hardDepends;

    /** Optional dependencies (plugin.yml: softdepend). */
    private List<String> softDepends;

    /** Load-before hints (plugin.yml: loadbefore). */
    private List<String> loadBefore;

    /** Target API version from plugin.yml api-version field. */
    private String apiVersion;

    /** Whether a valid plugin.yml (or paper-plugin.yml) was found in the jar. */
    private boolean hasPluginYml;

    // ── Runtime state (merged from Bukkit PluginManager) ─────────────────────

    /**
     * Whether Bukkit's PluginManager reports this plugin as loaded.
     * Populated from a main-thread snapshot taken before the async scan.
     */
    private boolean loaded;

    /**
     * Whether the plugin is currently enabled and running.
     * Implies loaded=true.
     */
    private boolean enabled;

    /**
     * Whether the jar file existed on disk during the last scan.
     * Can be true for a running plugin whose jar was deleted mid-session.
     */
    private boolean fileExists;

    /**
     * The exact name Bukkit uses internally (from Plugin#getName()).
     * Normally equals displayName; may differ in rare edge cases.
     * Null if not runtime-loaded.
     */
    private String runtimeName;

    // ── Status flags ──────────────────────────────────────────────────────────

    /** Whether the jar passed integrity checks (non-empty, valid zip). */
    private boolean valid;

    /** Error message if valid=false. */
    private String validationError;

    /**
     * Whether another jar with the same id was found (exact duplicate).
     * Example: vault-3.1.jar + vault-3.2.jar → both flagged duplicate.
     */
    private boolean duplicate;

    /**
     * In a duplicate group: true on the jar that Bukkit actually loaded.
     * False on the shadow copies. Only meaningful when duplicate=true.
     */
    private boolean activeInGroup;

    /** Sibling filenames that also claim the same id. */
    private List<String> duplicateFiles;

    /**
     * Whether this plugin was flagged as a cross-family near-duplicate
     * (e.g. Essentials vs EssentialsX, detected via alias table or Levenshtein).
     * Lower severity than exact duplicate — worth a warning, not an error.
     */
    private boolean familyDuplicate;

    /** The other plugin id this is a near-duplicate of. Null if familyDuplicate=false. */
    private String familyDuplicateOf;

    // ── Source tracking (MCPM-managed plugins) ────────────────────────────────

    /** Repository this plugin was installed from (e.g. "spigotmc"). Null = manually installed. */
    private String source;

    /** Repository-specific plugin ID. */
    private String sourceId;

    // ── Constructor ───────────────────────────────────────────────────────────

    public ScannedPlugin() {
        this.fileExists   = true;
        this.aliases      = List.of();
        this.hardDepends  = List.of();
        this.softDepends  = List.of();
        this.loadBefore   = List.of();
        this.duplicateFiles = List.of();
        this.packageType  = PackageType.UNKNOWN;
    }

    // ── Getters / Setters ─────────────────────────────────────────────────────

    public String getId()               { return id; }
    public void   setId(String v)       { this.id = v != null ? v.toLowerCase() : null; }

    public String getDisplayName()             { return displayName; }
    public void   setDisplayName(String v)     { this.displayName = v; }

    public List<String> getAliases()           { return aliases; }
    public void         setAliases(List<String> v) { this.aliases = v != null ? v : List.of(); }

    public String getVersion()                 { return version; }
    public void   setVersion(String v)         { this.version = v; }

    public PackageType getPackageType()              { return packageType; }
    public void        setPackageType(PackageType v) { this.packageType = v != null ? v : PackageType.UNKNOWN; }

    public String getFilePath()                { return filePath; }
    public void   setFilePath(String v)        { this.filePath = v; }

    public String getChecksum()                { return checksum; }
    public void   setChecksum(String v)        { this.checksum = v; }

    public long   getSize()                    { return size; }
    public void   setSize(long v)              { this.size = v; }

    public long   getLastModified()            { return lastModified; }
    public void   setLastModified(long v)      { this.lastModified = v; }

    public List<String> getHardDepends()       { return hardDepends; }
    public void         setHardDepends(List<String> v) { this.hardDepends = v != null ? v : List.of(); }

    public List<String> getSoftDepends()       { return softDepends; }
    public void         setSoftDepends(List<String> v) { this.softDepends = v != null ? v : List.of(); }

    public List<String> getLoadBefore()        { return loadBefore; }
    public void         setLoadBefore(List<String> v) { this.loadBefore = v != null ? v : List.of(); }

    public String getApiVersion()              { return apiVersion; }
    public void   setApiVersion(String v)      { this.apiVersion = v; }

    public boolean isHasPluginYml()            { return hasPluginYml; }
    public void    setHasPluginYml(boolean v)  { this.hasPluginYml = v; }

    public boolean isLoaded()                  { return loaded; }
    public void    setLoaded(boolean v)        { this.loaded = v; }

    public boolean isEnabled()                 { return enabled; }
    public void    setEnabled(boolean v)       { this.enabled = v; }

    public boolean isFileExists()              { return fileExists; }
    public void    setFileExists(boolean v)    { this.fileExists = v; }

    public String  getRuntimeName()            { return runtimeName; }
    public void    setRuntimeName(String v)    { this.runtimeName = v; }

    public boolean isValid()                   { return valid; }
    public void    setValid(boolean v)         { this.valid = v; }

    public String  getValidationError()        { return validationError; }
    public void    setValidationError(String v){ this.validationError = v; }

    public boolean isDuplicate()               { return duplicate; }
    public void    setDuplicate(boolean v)     { this.duplicate = v; }

    public boolean isActiveInGroup()           { return activeInGroup; }
    public void    setActiveInGroup(boolean v) { this.activeInGroup = v; }

    public List<String> getDuplicateFiles()    { return duplicateFiles; }
    public void         setDuplicateFiles(List<String> v) { this.duplicateFiles = v != null ? v : List.of(); }

    public boolean isFamilyDuplicate()          { return familyDuplicate; }
    public void    setFamilyDuplicate(boolean v){ this.familyDuplicate = v; }

    public String  getFamilyDuplicateOf()       { return familyDuplicateOf; }
    public void    setFamilyDuplicateOf(String v){ this.familyDuplicateOf = v; }

    public String getSource()                  { return source; }
    public void   setSource(String v)          { this.source = v; }

    public String getSourceId()                { return sourceId; }
    public void   setSourceId(String v)        { this.sourceId = v; }

    // ── Derived convenience ───────────────────────────────────────────────────

    /** Whether this plugin is MCPM-managed (was installed via MCPM). */
    public boolean isMcpmManaged() { return source != null && !source.isBlank(); }

    /** Whether this plugin is custom (not on any public repo). */
    public boolean isCustom()       { return custom; }
    public void    setCustom(boolean v) { this.custom = v; }

    /** Whether this plugin has any issue worth surfacing to the operator. */
    public boolean hasIssue()      { return !valid || duplicate || familyDuplicate; }

    /** Human-readable file size. */
    public String formatSize() {
        if (size <= 0) return "?";
        if (size < 1_048_576) return String.format("%.0f KB", size / 1024.0);
        return String.format("%.1f MB", size / 1_048_576.0);
    }

    @Override public String toString() {
        return "ScannedPlugin{id='" + id
                + "', version='" + version
                + "', type=" + (packageType != null ? packageType.label() : "?")
                + ", loaded=" + loaded
                + ", enabled=" + enabled
                + ", valid=" + valid
                + ", duplicate=" + duplicate
                + "}";
    }

    // ── Legacy compatibility shims ────────────────────────────────────────────
    // Existing commands reference getCanonicalName(). Forward until migrated.

    /** @deprecated Use {@link #getId()} instead. */
    @Deprecated
    public String getCanonicalName() { return id; }

    /** @deprecated Use {@link #setId(String)} instead. */
    @Deprecated
    public void setCanonicalName(String v) { setId(v); }
}
