package dev.mcpm.source;

import dev.mcpm.model.*;
import dev.mcpm.util.HttpClient;
import dev.mcpm.util.JsonUtil;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * User-defined custom repository implementing the MCPM Repo Protocol v1.
 *
 * A conforming repository must expose:
 *
 *   GET {baseUrl}/index.json          → full plugin index
 *   GET {baseUrl}/search?q=X&limit=N  → filtered results (optional)
 *
 * See {@link dev.mcpm.model.RepoIndex} for the full JSON schema.
 *
 * Loaded from config.yml:
 *
 *   repositories:
 *     custom:
 *       mynetwork:
 *         url: "https://plugins.mynetwork.com"
 *         name: "MyNetwork Plugins"
 *         auth-header: "Bearer secret"
 *         trusted: true
 */
public class CustomRepository extends AbstractRepository {

    private final String id;
    private final String displayName;
    private final String baseUrl;

    /** Cached index (null = not yet fetched). Refreshed via /mcpm repo update. */
    private List<PluginEntry> indexCache = null;

    public CustomRepository(Logger log, HttpClient http, boolean trusted,
                            String id, String displayName, String baseUrl,
                            String authHeader) {
        super(log, http, trusted);
        this.id          = id;
        this.displayName = displayName;
        this.baseUrl     = baseUrl.replaceAll("/$", "");
        if (authHeader != null && !authHeader.isBlank())
            http.addDefaultHeader("Authorization", authHeader);
    }

    @Override public String getId()          { return id; }
    @Override public String getDisplayName() { return displayName; }
    @Override protected String pingUrl()     { return baseUrl + "/index.json"; }

    // ── Index management ──────────────────────────────────────────────────────

    /** Fetch (or return cached) full plugin index. */
    public List<PluginEntry> fetchIndex() {
        if (indexCache != null) return indexCache;
        try {
            String json = http.get(baseUrl + "/index.json");
            indexCache = parseIndex(json);
            log.info("[MCPM:Custom:" + id + "] Loaded " + indexCache.size() + " plugins from index.");
        } catch (Exception e) {
            log.warning("[MCPM:Custom:" + id + "] Failed to fetch index: " + e.getMessage());
            indexCache = List.of();
        }
        return indexCache;
    }

    /** Invalidate cached index (called by /mcpm repo update). */
    public void invalidateIndex() { indexCache = null; }

    // ── search ────────────────────────────────────────────────────────────────

    @Override
    public List<PluginEntry> search(String keyword, ServerPlatform platform, int limit) {
        // Try remote search endpoint first
        try {
            String url = baseUrl + "/search?q="
                    + URLEncoder.encode(keyword, StandardCharsets.UTF_8)
                    + "&limit=" + limit;
            String json = http.get(url);
            List<PluginEntry> results = parseIndex(json);
            if (!results.isEmpty()) return filterByPlatform(results, platform, limit);
        } catch (Exception ignored) {
            // Fall through to local index search
        }

        // Local index search
        String lk = keyword.toLowerCase();
        List<PluginEntry> results = new ArrayList<>();
        for (PluginEntry e : fetchIndex()) {
            if (results.size() >= limit) break;
            if (e.getName().toLowerCase().contains(lk)
                    || e.getDescription().toLowerCase().contains(lk)) {
                results.add(e);
            }
        }
        return filterByPlatform(results, platform, limit);
    }

    // ── getPlugin ─────────────────────────────────────────────────────────────

    @Override
    public PluginEntry getPlugin(String pluginId) {
        // Try /plugin/{id} endpoint
        try {
            String json = http.get(baseUrl + "/plugin/" + pluginId);
            List<PluginEntry> entries = parseIndex("[" + json + "]");
            if (!entries.isEmpty()) return entries.get(0);
        } catch (Exception ignored) {}

        // Fall back to searching the local index
        return fetchIndex().stream()
                .filter(e -> e.getId().equalsIgnoreCase(pluginId))
                .findFirst().orElse(null);
    }

    // ── getVersions ───────────────────────────────────────────────────────────

    @Override
    public List<PluginVersion> getVersions(String pluginId, ServerPlatform platform, String mcVersion) {
        PluginEntry entry = getPlugin(pluginId);
        if (entry == null) return List.of();

        List<PluginVersion> versions = entry.getVersions();
        if (platform != null) {
            versions = versions.stream()
                    .filter(v -> v.isCompatibleWith(platform))
                    .toList();
        }
        if (mcVersion != null) {
            versions = versions.stream()
                    .filter(v -> v.supportsMcVersion(mcVersion))
                    .toList();
        }
        return versions;
    }

    @Override
    public PluginVersion getLatestVersion(String pluginId, ServerPlatform platform, String mcVersion) {
        List<PluginVersion> versions = getVersions(pluginId, platform, mcVersion);
        return versions.isEmpty() ? null : versions.get(0);
    }

    // ── Parsing – MCPM Repo Protocol v1 ──────────────────────────────────────

    private List<PluginEntry> parseIndex(String json) {
        List<PluginEntry> results = new ArrayList<>();
        // The index may be an array directly, or wrapped in {"plugins": [...]}
        String pluginsArr = JsonUtil.getArray(json, "plugins");
        List<String> objects = pluginsArr != null
                ? JsonUtil.splitObjects(pluginsArr)
                : JsonUtil.splitObjects(json);  // bare array

        for (String obj : objects) {
            PluginEntry entry = parsePlugin(obj);
            if (entry != null) results.add(entry);
        }
        return results;
    }

    private PluginEntry parsePlugin(String json) {
        String pluginId   = JsonUtil.getString(json, "id");
        String name       = JsonUtil.getString(json, "name");
        if (pluginId == null || name == null || name.isBlank()) return null;

        String desc     = nvl(JsonUtil.getString(json, "description"), "");
        String author   = nvl(JsonUtil.getString(json, "author"), "Unknown");
        String homepage = nvl(JsonUtil.getString(json, "homepage"), baseUrl);
        String license  = JsonUtil.getString(json, "license");

        PluginEntry entry = new PluginEntry(
                pluginId, name, desc, author, homepage,
                PluginEntry.Source.CUSTOM, license, 0, 0
        );

        // Parse versions array
        String versionsArr = JsonUtil.getArray(json, "versions");
        if (versionsArr != null) {
            List<PluginVersion> versions = new ArrayList<>();
            for (String vObj : JsonUtil.splitObjects(versionsArr)) {
                PluginVersion v = parseVersion(pluginId, vObj);
                if (v != null) versions.add(v);
            }
            entry.setVersions(versions);
        }
        return entry;
    }

    private PluginVersion parseVersion(String pluginId, String json) {
        String version     = JsonUtil.getString(json, "version");
        String downloadUrl = JsonUtil.getString(json, "download_url");
        if (version == null || downloadUrl == null) return null;

        // Checksum: "sha256:abc123..." or bare hex
        String checksum = JsonUtil.getString(json, "checksum");

        long size = JsonUtil.getLong(json, "size", -1);

        List<String> mcVersions = new ArrayList<>();
        String mcArr = JsonUtil.getArray(json, "mc_versions");
        if (mcArr != null) mcVersions = JsonUtil.splitStringArray(mcArr);

        List<PluginPlatform> platforms = new ArrayList<>();
        String platArr = JsonUtil.getArray(json, "platforms");
        if (platArr != null) {
            for (String p : JsonUtil.splitStringArray(platArr))
                platforms.add(PluginPlatform.fromString(p));
        }
        if (platforms.isEmpty()) platforms.add(PluginPlatform.ANY);

        List<Dependency> deps = new ArrayList<>();
        String depsArr = JsonUtil.getArray(json, "dependencies");
        if (depsArr != null) {
            for (String d : JsonUtil.splitStringArray(depsArr))
                deps.add(Dependency.parse(d));
        }

        List<String> conflicts = new ArrayList<>();
        String conflArr = JsonUtil.getArray(json, "conflicts");
        if (conflArr != null) conflicts = JsonUtil.splitStringArray(conflArr);

        long publishedAt = JsonUtil.getLong(json, "published_at", 0);
        String changelog = JsonUtil.getString(json, "changelog");

        return new PluginVersion(
                pluginId, version, downloadUrl,
                checksum, size,
                mcVersions, platforms,
                deps, conflicts,
                publishedAt, changelog
        );
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private List<PluginEntry> filterByPlatform(List<PluginEntry> entries,
                                               ServerPlatform platform, int limit) {
        if (platform == null) return entries.stream().limit(limit).toList();
        return entries.stream()
                .filter(e -> {
                    PluginVersion latest = e.getLatestVersion();
                    return latest == null || latest.isCompatibleWith(platform);
                })
                .limit(limit)
                .toList();
    }

    private static String nvl(String v, String def) { return v != null ? v : def; }

    // ── Factory ───────────────────────────────────────────────────────────────

    /** Load all custom repositories from config.yml. */
    public static List<CustomRepository> loadFromConfig(
            org.bukkit.configuration.file.FileConfiguration cfg,
            Logger log, HttpClient http) {

        List<CustomRepository> repos = new ArrayList<>();
        var section = cfg.getConfigurationSection("repositories.custom");
        if (section == null) return repos;

        for (String id : section.getKeys(false)) {
            String url      = cfg.getString("repositories.custom." + id + ".url");
            String name     = cfg.getString("repositories.custom." + id + ".name", id);
            String authHdr  = cfg.getString("repositories.custom." + id + ".auth-header", "");
            boolean trusted = cfg.getBoolean("repositories.custom." + id + ".trusted", false);

            if (url == null || url.isBlank()) {
                log.warning("[MCPM] Custom repo '" + id + "' has no url, skipping.");
                continue;
            }
            repos.add(new CustomRepository(log, http, trusted, id, name, url, authHdr));
            log.info("[MCPM] Registered custom repo: " + id + " → " + url);
        }
        return repos;
    }
}
