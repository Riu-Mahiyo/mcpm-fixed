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
 * GitHub repository source.
 *
 * Search: GitHub Search API (repos tagged with minecraft-plugin topics).
 * Versions: GitHub Releases API (each Release = one PluginVersion).
 * Download: browser_download_url of the first .jar asset in the Release.
 *
 * Rate limits (unauthenticated): 60 req/hr.
 * Set repositories.github-token in config.yml to raise to 5000 req/hr.
 */
public class GitHubRepository extends AbstractRepository {

    private static final String API = "https://api.github.com";

    // Topics that signal a Minecraft plugin repo
    private static final String PLUGIN_QUERY =
            " minecraft topic:minecraft-plugin OR topic:spigot-plugin OR topic:bukkit-plugin" +
            " OR topic:paper-plugin OR topic:folia-plugin";

    public GitHubRepository(Logger log, HttpClient http, boolean trusted) {
        super(log, http, trusted);
    }

    @Override public String getId()          { return "github"; }
    @Override public String getDisplayName() { return "GitHub Releases"; }
    @Override protected String pingUrl()     { return API + "/rate_limit"; }

    // ── search ────────────────────────────────────────────────────────────────

    @Override
    public List<PluginEntry> search(String keyword, ServerPlatform platform, int limit) {
        List<PluginEntry> results = new ArrayList<>();
        try {
            String q = keyword + PLUGIN_QUERY;
            String url = API + "/search/repositories?q="
                    + URLEncoder.encode(q, StandardCharsets.UTF_8)
                    + "&per_page=" + Math.min(limit, 10)
                    + "&sort=stars";

            String json = http.get(url);
            String itemsArr = JsonUtil.getArray(json, "items");
            if (itemsArr == null) return results;

            for (String obj : JsonUtil.splitObjects(itemsArr)) {
                PluginEntry entry = parseRepo(obj);
                if (entry == null) continue;
                // Filter Folia-only by topic
                if (platform == ServerPlatform.FOLIA) {
                    // Only include repos with folia-plugin topic
                    String topicsArr = JsonUtil.getArray(obj, "topics");
                    if (topicsArr == null || !topicsArr.contains("folia-plugin")) continue;
                } else if (platform != null && platform != ServerPlatform.UNKNOWN) {
                    // Exclude Folia-exclusive repos from non-Folia servers
                    String topicsArr = JsonUtil.getArray(obj, "topics");
                    if (topicsArr != null
                            && topicsArr.contains("folia-plugin")
                            && !topicsArr.contains("paper-plugin")
                            && !topicsArr.contains("spigot-plugin")
                            && !topicsArr.contains("bukkit-plugin")
                            && !topicsArr.contains("minecraft-plugin")) continue;
                }
                results.add(entry);
                if (results.size() >= limit) break;
            }
        } catch (Exception e) {
            log.warning("[MCPM:GitHub] search failed: " + e.getMessage());
        }
        return results;
    }

    // ── getPlugin ─────────────────────────────────────────────────────────────

    @Override
    public PluginEntry getPlugin(String id) {
        // id = "owner/repo"
        try {
            String json = http.get(API + "/repos/" + id);
            return parseRepo(json);
        } catch (Exception e) {
            log.warning("[MCPM:GitHub] getPlugin(" + id + ") failed: " + e.getMessage());
            return null;
        }
    }

    // ── getVersions ───────────────────────────────────────────────────────────

    @Override
    public List<PluginVersion> getVersions(String pluginId, ServerPlatform platform, String mcVersion) {
        List<PluginVersion> results = new ArrayList<>();
        try {
            String json = http.get(API + "/repos/" + pluginId + "/releases?per_page=10");
            for (String obj : JsonUtil.splitObjects(json)) {
                PluginVersion v = parseRelease(pluginId, obj, platform);
                if (v != null) results.add(v);
            }
        } catch (Exception e) {
            log.warning("[MCPM:GitHub] getVersions(" + pluginId + ") failed: " + e.getMessage());
        }
        return results;
    }

    @Override
    public PluginVersion getLatestVersion(String pluginId, ServerPlatform platform, String mcVersion) {
        try {
            String json = http.get(API + "/repos/" + pluginId + "/releases/latest");
            return parseRelease(pluginId, json, platform);
        } catch (Exception e) {
            log.warning("[MCPM:GitHub] getLatestVersion(" + pluginId + ") failed: " + e.getMessage());
            return null;
        }
    }

    // ── Parsing ───────────────────────────────────────────────────────────────

    private PluginEntry parseRepo(String json) {
        String fullName = JsonUtil.getString(json, "full_name");
        String name     = JsonUtil.getString(json, "name");
        if (fullName == null || name == null) return null;

        String description = nvl(JsonUtil.getString(json, "description"), "No description");
        String ownerObj    = JsonUtil.getObject(json, "owner");
        String owner       = ownerObj != null ? nvl(JsonUtil.getString(ownerObj, "login"), "Unknown") : "Unknown";
        long   stars       = JsonUtil.getLong(json, "stargazers_count", 0);
        String license     = null;
        String licenseObj  = JsonUtil.getObject(json, "license");
        if (licenseObj != null) license = JsonUtil.getString(licenseObj, "spdx_id");

        return new PluginEntry(
                fullName, name, description, owner,
                "https://github.com/" + fullName,
                PluginEntry.Source.GITHUB,
                license, stars, 0
        );
    }

    private PluginVersion parseRelease(String pluginId, String json, ServerPlatform platform) {
        String tag     = JsonUtil.getString(json, "tag_name");
        String body    = JsonUtil.getString(json, "body");
        boolean draft  = "true".equals(JsonUtil.getString(json, "draft"));
        boolean pre    = "true".equals(JsonUtil.getString(json, "prerelease"));
        if (tag == null || draft) return null;

        // Find first .jar asset
        String downloadUrl = null;
        long   size        = -1;
        String assetsArr   = JsonUtil.getArray(json, "assets");
        if (assetsArr != null) {
            for (String asset : JsonUtil.splitObjects(assetsArr)) {
                String assetName = JsonUtil.getString(asset, "name");
                String dlUrl     = JsonUtil.getString(asset, "browser_download_url");
                if (assetName != null && assetName.endsWith(".jar") && dlUrl != null) {
                    downloadUrl = dlUrl;
                    size        = JsonUtil.getLong(asset, "size", -1);
                    break;
                }
            }
        }
        if (downloadUrl == null) return null; // Release has no jar asset

        // Infer platform from topics (not available in release JSON, so use ANY)
        List<PluginPlatform> platforms = platform == ServerPlatform.FOLIA
                ? List.of(PluginPlatform.FOLIA) : List.of(PluginPlatform.ANY);

        return new PluginVersion(
                pluginId, tag, downloadUrl,
                null, size,
                List.of(), platforms,
                List.of(), List.of(),
                0, body
        );
    }

    private static String nvl(String v, String def) { return v != null ? v : def; }
}
