package dev.mcpm.model;

import java.util.List;

/**
 * Rich metadata for a plugin as listed in a repository.
 *
 * A PluginEntry describes the plugin as a whole; individual releases
 * are represented by {@link PluginVersion}.
 */
public class PluginEntry {

    public enum Source {
        SPIGOTMC, MODRINTH, CURSEFORGE, GITHUB, CUSTOM;

        public String colorTag() {
            return switch (this) {
                case SPIGOTMC  -> "§6[SpigotMC]";
                case MODRINTH  -> "§2[Modrinth]";
                case CURSEFORGE-> "§5[CurseForge]";
                case GITHUB    -> "§f[GitHub]";
                case CUSTOM    -> "§b[Custom]";
            };
        }
    }

    // ── Identity ─────────────────────────────────────────────────────────────
    private final String  id;           // Stable identifier in the source repo
    private final String  name;
    private final String  description;
    private final String  author;
    private final String  homepage;
    private final Source  source;

    // ── Rich metadata ─────────────────────────────────────────────────────────
    private final String  license;      // SPDX identifier or null
    private final long    downloadCount;
    private final double  rating;       // 0-5

    // ── Versions ─────────────────────────────────────────────────────────────
    /**
     * Cached version list – populated lazily by the repository.
     * May be empty if the repository only returned summary data.
     */
    private List<PluginVersion> versions;

    public PluginEntry(
            String id, String name, String description, String author,
            String homepage, Source source,
            String license, long downloadCount, double rating) {
        this.id            = id;
        this.name          = name;
        this.description   = description;
        this.author        = author;
        this.homepage      = homepage;
        this.source        = source;
        this.license       = license;
        this.downloadCount = downloadCount;
        this.rating        = rating;
        this.versions      = List.of();
    }

    // ── Getters ──────────────────────────────────────────────────────────────

    public String  getId()            { return id; }
    public String  getName()          { return name; }
    public String  getDescription()   { return description; }
    public String  getAuthor()        { return author; }
    public String  getHomepage()      { return homepage; }
    public Source  getSource()        { return source; }
    public String  getLicense()       { return license; }
    public long    getDownloadCount() { return downloadCount; }
    public double  getRating()        { return rating; }

    public List<PluginVersion> getVersions() { return versions; }
    public void setVersions(List<PluginVersion> v) { this.versions = v != null ? List.copyOf(v) : List.of(); }

    /** Returns the latest version, or null if no versions are loaded. */
    public PluginVersion getLatestVersion() {
        return versions.isEmpty() ? null : versions.get(0);
    }

    /** Short display string for search results. */
    public String toSearchLine(ServerPlatform serverPlatform) {
        PluginVersion latest = getLatestVersion();
        String ver = latest != null ? latest.getVersion() : "?";
        String compat = (latest != null && !latest.isCompatibleWith(serverPlatform))
                ? " §c[INCOMPATIBLE]" : "";
        String dl = downloadCount > 0 ? " §7(§f" + formatCount(downloadCount) + "§7↓)" : "";
        return source.colorTag() + " §e" + name + " §7v" + ver + dl + compat;
    }

    private String formatCount(long n) {
        if (n >= 1_000_000) return String.format("%.1fM", n / 1_000_000.0);
        if (n >= 1_000)     return String.format("%.1fK", n / 1_000.0);
        return String.valueOf(n);
    }

    @Override
    public String toString() {
        return "PluginEntry{id='" + id + "', name='" + name + "', source=" + source + "}";
    }
}
