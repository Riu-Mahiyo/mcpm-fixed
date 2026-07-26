package dev.mcpm.model;

import java.time.Instant;

/**
 * Tracks a plugin managed by MCPM on this server.
 * Persisted to installed.yml between restarts.
 */
public class InstallRecord {

    private String pluginId;        // Canonical ID in source repo
    private String name;            // Display name
    private String version;         // Installed version
    private String source;          // Repository ID (e.g., "spigotmc")
    private String fileName;        // Actual .jar filename on disk
    private String downloadUrl;     // URL used to download
    private String checksum;        // SHA-256 of the installed jar
    private long   installedAt;     // Unix timestamp

    /**
     * When true, /mcpm update will skip this plugin.
     * Set via /mcpm lock <plugin>.
     */
    private boolean locked;

    /** Previous version before the last update (enables /mcpm rollback). */
    private String previousVersion;

    /** Backup jar file path for rollback (relative to backup dir). */
    private String backupFileName;

    public InstallRecord() {}

    public InstallRecord(String pluginId, String name, String version,
                         String source, String fileName,
                         String downloadUrl, String checksum) {
        this.pluginId    = pluginId;
        this.name        = name;
        this.version     = version;
        this.source      = source;
        this.fileName    = fileName;
        this.downloadUrl = downloadUrl;
        this.checksum    = checksum;
        this.installedAt = Instant.now().getEpochSecond();
        this.locked      = false;
    }

    // ── Getters / Setters ────────────────────────────────────────────────────

    public String  getPluginId()         { return pluginId; }
    public void    setPluginId(String v) { this.pluginId = v; }

    public String  getName()             { return name; }
    public void    setName(String v)     { this.name = v; }

    public String  getVersion()          { return version; }
    public void    setVersion(String v)  { this.version = v; }

    public String  getSource()           { return source; }
    public void    setSource(String v)   { this.source = v; }

    public String  getFileName()         { return fileName; }
    public void    setFileName(String v) { this.fileName = v; }

    public String  getDownloadUrl()           { return downloadUrl; }
    public void    setDownloadUrl(String v)   { this.downloadUrl = v; }

    public String  getChecksum()              { return checksum; }
    public void    setChecksum(String v)      { this.checksum = v; }

    public long    getInstalledAt()           { return installedAt; }
    public void    setInstalledAt(long v)     { this.installedAt = v; }

    public boolean isLocked()                 { return locked; }
    public void    setLocked(boolean v)       { this.locked = v; }

    public String  getPreviousVersion()       { return previousVersion; }
    public void    setPreviousVersion(String v){ this.previousVersion = v; }

    public String  getBackupFileName()        { return backupFileName; }
    public void    setBackupFileName(String v){ this.backupFileName = v; }

    /** Human-readable install date. */
    public String formattedDate() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm")
                .format(new java.util.Date(installedAt * 1000L));
    }
}
