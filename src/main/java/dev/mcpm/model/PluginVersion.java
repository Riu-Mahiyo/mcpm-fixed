package dev.mcpm.model;

import java.util.List;

/**
 * A specific release version of a plugin.
 *
 * This is the unit of installation – when installing WorldEdit 7.3.0,
 * we work with a PluginVersion, not just a PluginEntry.
 */
public class PluginVersion {

    private final String pluginId;        // Parent plugin ID in the repo
    private final String pluginName;      // Display name (e.g. "Dominion") — may be null for repos that don't expose it
    private final String version;         // Semantic version string
    private final String downloadUrl;     // Direct .jar download link
    private final String checksum;        // SHA-256 hex of the .jar, or null
    private final long size;              // File size in bytes, -1 if unknown
    private final List<String> mcVersions;      // Compatible MC versions e.g. ["1.20", "1.21"]
    private final List<PluginPlatform> platforms; // Compatible server platforms
    private final List<Dependency> dependencies;  // Required/optional deps
    private final List<String> conflicts;         // Plugin IDs that conflict
    private final long publishedAt;       // Unix timestamp, 0 if unknown
    private final String changelog;       // Release notes, may be null

    public PluginVersion(
            String pluginId, String version, String downloadUrl,
            String checksum, long size,
            List<String> mcVersions, List<PluginPlatform> platforms,
            List<Dependency> dependencies, List<String> conflicts,
            long publishedAt, String changelog) {
        this(pluginId, null, version, downloadUrl, checksum, size,
                mcVersions, platforms, dependencies, conflicts, publishedAt, changelog);
    }

    /**
     * Full constructor: also takes the human-readable plugin name
     * (e.g. "Dominion") so downstream install records can store it
     * alongside the repo ID (e.g. "119514" on SpigotMC). This is
     * what the scanner uses to match a downloaded jar's plugin.yml
     * name back to the install record.
     */
    public PluginVersion(
            String pluginId, String pluginName, String version, String downloadUrl,
            String checksum, long size,
            List<String> mcVersions, List<PluginPlatform> platforms,
            List<Dependency> dependencies, List<String> conflicts,
            long publishedAt, String changelog) {
        this.pluginId     = pluginId;
        this.pluginName   = pluginName;
        this.version      = version;
        this.downloadUrl  = downloadUrl;
        this.checksum     = checksum;
        this.size         = size;
        this.mcVersions   = mcVersions != null ? List.copyOf(mcVersions) : List.of();
        this.platforms    = platforms  != null ? List.copyOf(platforms)  : List.of(PluginPlatform.ANY);
        this.dependencies = dependencies != null ? List.copyOf(dependencies) : List.of();
        this.conflicts    = conflicts   != null ? List.copyOf(conflicts)    : List.of();
        this.publishedAt  = publishedAt;
        this.changelog    = changelog;
    }

    // ── Getters ─────────────────────────────────────────────────────────────

    public String getPluginId()              { return pluginId; }
    public String getPluginName()            { return pluginName; }
    public String getVersion()               { return version; }
    public String getDownloadUrl()           { return downloadUrl; }
    public String getChecksum()              { return checksum; }
    public long   getSize()                  { return size; }
    public List<String> getMcVersions()      { return mcVersions; }
    public List<PluginPlatform> getPlatforms() { return platforms; }
    public List<Dependency> getDependencies(){ return dependencies; }
    public List<String> getConflicts()       { return conflicts; }
    public long   getPublishedAt()           { return publishedAt; }
    public String getChangelog()             { return changelog; }

    // ── Compatibility checks ─────────────────────────────────────────────────

    /**
     * Returns true if this version is compatible with the given server platform.
     *
     * A version with no platform declarations is assumed platform-agnostic (ANY).
     */
    public boolean isCompatibleWith(ServerPlatform server) {
        if (platforms.isEmpty() || platforms.contains(PluginPlatform.ANY)) return true;
        return server.compatiblePluginPlatforms().stream()
                .anyMatch(platforms::contains);
    }

    /**
     * Returns true if this version supports the given Minecraft version string.
     * If no MC versions are declared, we assume it's compatible.
     */
    public boolean supportsMcVersion(String mcVersion) {
        if (mcVersions.isEmpty()) return true;
        // Accept exact match or major.minor prefix match (e.g. "1.21" matches "1.21.4")
        for (String v : mcVersions) {
            if (mcVersion.startsWith(v) || v.startsWith(mcVersion)) return true;
        }
        return false;
    }

    /** Human-readable size string. */
    public String formatSize() {
        if (size <= 0) return "unknown size";
        if (size < 1024) return size + " B";
        if (size < 1024 * 1024) return String.format("%.1f KB", size / 1024.0);
        return String.format("%.1f MB", size / (1024.0 * 1024));
    }

    @Override
    public String toString() {
        return pluginId + "@" + version;
    }
}
