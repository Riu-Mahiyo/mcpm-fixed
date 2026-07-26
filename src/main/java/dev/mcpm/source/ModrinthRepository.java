package dev.mcpm.source;

import dev.mcpm.model.*;
import dev.mcpm.util.HttpClient;
import dev.mcpm.util.JsonUtil;

import java.io.File;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Modrinth repository source (official API v2).
 * https://docs.modrinth.com/api/
 *
 * Modrinth has a proper REST API, returns structured JSON, and provides
 * direct CDN download URLs without authentication.
 */
public class ModrinthRepository extends AbstractRepository {

    private static final String API  = "https://api.modrinth.com/v2";
    private static final String PAGE = "https://modrinth.com/plugin/";

    public ModrinthRepository(Logger log, HttpClient http, boolean trusted) {
        this(log, http, trusted, System.getenv("MRTOKEN"));
    }

    /**
     * Test-friendly constructor: takes an explicit token instead of reading
     * the {@code MRTOKEN} env var. {@code null} or blank disables auth.
     */
    public ModrinthRepository(Logger log, HttpClient http, boolean trusted, String explicitToken) {
        super(log, http, trusted);
        // Modrinth allows Personal Access Tokens (PAT) for authenticated
        // requests — they raise the public rate limit from ~300/min to a much
        // higher threshold. Users can set MRTOKEN in the server environment
        // and we'll attach it as a Bearer header. The token is never logged
        // or persisted; it only lives in the HttpClient's defaultHeaders.
        if (explicitToken != null && !explicitToken.isBlank()) {
            String value = explicitToken.startsWith("Bearer ") ? explicitToken : "Bearer " + explicitToken;
            http.addDefaultHeader("Authorization", value);
            log.fine("[MCPM:Modrinth] authenticated via token");
        }
    }

    @Override public String getId()          { return "modrinth"; }
    @Override public String getDisplayName() { return "Modrinth"; }
    @Override protected String pingUrl()     { return API + "/tag/game_version?limit=1"; }

    // ── search ────────────────────────────────────────────────────────────────

    @Override
    public List<PluginEntry> search(String keyword, ServerPlatform platform, int limit) {
        List<PluginEntry> results = new ArrayList<>();
        try {
            // Facets: only plugins (not mods/resource packs)
            String facets = "[[\"project_type:plugin\"]]";
            String url = API + "/search?query="
                    + URLEncoder.encode(keyword, StandardCharsets.UTF_8)
                    + "&limit=" + limit
                    + "&facets=" + URLEncoder.encode(facets, StandardCharsets.UTF_8)
                    + "&index=relevance";

            String json = http.get(url);
            String hitsArr = JsonUtil.getArray(json, "hits");
            if (hitsArr == null) return results;

            for (String obj : JsonUtil.splitObjects(hitsArr)) {
                PluginEntry entry = parseHit(obj);
                if (entry == null) continue;
                // Platform filter: check loaders field from search hit
                if (platform != null) {
                    String loaders = JsonUtil.getArray(obj, "display_categories");
                    if (loaders != null && isIncompatibleLoaders(loaders, platform)) continue;
                }
                results.add(entry);
                if (results.size() >= limit) break;
            }
        } catch (Exception e) {
            log.warning("[MCPM:Modrinth] search failed: " + e.getMessage());
        }
        return results;
    }

    // ── getPlugin ─────────────────────────────────────────────────────────────

    @Override
    public PluginEntry getPlugin(String id) {
        try {
            String json = http.get(API + "/project/" + id);
            return parseProject(json);
        } catch (Exception e) {
            log.warning("[MCPM:Modrinth] getPlugin(" + id + ") failed: " + e.getMessage());
            return null;
        }
    }

    // ── getVersions ───────────────────────────────────────────────────────────

    @Override
    public List<PluginVersion> getVersions(String pluginId, ServerPlatform platform, String mcVersion) {
        List<PluginVersion> results = new ArrayList<>();
        try {
            StringBuilder url = new StringBuilder(API + "/project/" + pluginId + "/version?");
            if (platform != null) {
                // Map server platform to Modrinth loader names
                List<String> loaders = platformToModrinthLoaders(platform);
                if (!loaders.isEmpty()) {
                    url.append("loaders=").append(URLEncoder.encode(
                            "[\"" + String.join("\",\"", loaders) + "\"]", StandardCharsets.UTF_8));
                    url.append("&");
                }
            }
            if (mcVersion != null) {
                url.append("game_versions=").append(URLEncoder.encode(
                        "[\"" + mcVersion + "\"]", StandardCharsets.UTF_8));
            }

            String json = http.get(url.toString());
            for (String obj : JsonUtil.splitObjects(json)) {
                PluginVersion v = parseVersion(pluginId, obj);
                if (v != null) results.add(v);
            }
        } catch (Exception e) {
            log.warning("[MCPM:Modrinth] getVersions(" + pluginId + ") failed: " + e.getMessage());
        }
        return results;
    }

    @Override
    public PluginVersion getLatestVersion(String pluginId, ServerPlatform platform, String mcVersion) {
        List<PluginVersion> versions = getVersions(pluginId, platform, mcVersion);
        return versions.isEmpty() ? null : versions.get(0);
    }

    // ── Parsing helpers ───────────────────────────────────────────────────────

    private PluginEntry parseHit(String json) {
        String slug = JsonUtil.getString(json, "slug");
        String title = JsonUtil.getString(json, "title");
        if (slug == null || title == null) return null;

        return new PluginEntry(
                slug,
                title,
                nvl(JsonUtil.getString(json, "description"), ""),
                nvl(JsonUtil.getString(json, "author"), "Unknown"),
                PAGE + slug,
                PluginEntry.Source.MODRINTH,
                null,
                JsonUtil.getLong(json, "downloads", 0),
                JsonUtil.getDouble(json, "follows", 0)
        );
    }

    private PluginEntry parseProject(String json) {
        String slug = JsonUtil.getString(json, "slug");
        String title = JsonUtil.getString(json, "title");
        if (slug == null || title == null) return null;

        return new PluginEntry(
                slug,
                title,
                nvl(JsonUtil.getString(json, "description"), ""),
                nvl(JsonUtil.getString(json, "team"), "Unknown"),
                PAGE + slug,
                PluginEntry.Source.MODRINTH,
                JsonUtil.getString(json, "license"),
                JsonUtil.getLong(json, "downloads", 0),
                0
        );
    }

    private PluginVersion parseVersion(String pluginId, String json) {
        String versionNum = JsonUtil.getString(json, "version_number");
        if (versionNum == null) return null;

        // Download URL: first file in "files" array
        String downloadUrl = null;
        String checksum    = null;
        long   size        = -1;

        String filesArr = JsonUtil.getArray(json, "files");
        if (filesArr != null) {
            List<String> files = JsonUtil.splitObjects(filesArr);
            if (!files.isEmpty()) {
                String f = files.get(0);
                downloadUrl = JsonUtil.getString(f, "url");
                size        = JsonUtil.getLong(f, "size", -1);
                // Modrinth provides sha512 and sha1 in "hashes" object
                String hashes = JsonUtil.getObject(f, "hashes");
                if (hashes != null) {
                    // Use sha1 if sha256 not present (Modrinth doesn't do sha256 yet)
                    String sha1 = JsonUtil.getString(hashes, "sha1");
                    if (sha1 != null) checksum = "sha1:" + sha1;
                }
            }
        }

        // MC versions
        List<String> mcVersions = new ArrayList<>();
        String gvArr = JsonUtil.getArray(json, "game_versions");
        if (gvArr != null) mcVersions = JsonUtil.splitStringArray(gvArr);

        // Platforms from loaders
        List<PluginPlatform> platforms = new ArrayList<>();
        String loadersArr = JsonUtil.getArray(json, "loaders");
        if (loadersArr != null) {
            for (String loader : JsonUtil.splitStringArray(loadersArr)) {
                platforms.add(loaderToPlatform(loader));
            }
        }
        if (platforms.isEmpty()) platforms.add(PluginPlatform.ANY);

        // Dependencies
        List<Dependency> deps = new ArrayList<>();
        String depsArr = JsonUtil.getArray(json, "dependencies");
        if (depsArr != null) {
            for (String d : JsonUtil.splitObjects(depsArr)) {
                String depId = JsonUtil.getString(d, "project_id");
                String depType = nvl(JsonUtil.getString(d, "dependency_type"), "required");
                if (depId != null) deps.add(new Dependency(depId, null, depType.equals("required")));
            }
        }

        long publishedAt = 0;
        // Modrinth returns ISO date; skip parsing for now

        return new PluginVersion(
                pluginId, versionNum, downloadUrl,
                checksum, size,
                mcVersions, platforms,
                deps, List.of(),
                publishedAt, JsonUtil.getString(json, "changelog")
        );
    }

    // ── Utility ───────────────────────────────────────────────────────────────

    private PluginPlatform loaderToPlatform(String loader) {
        return switch (loader.toLowerCase()) {
            case "folia"  -> PluginPlatform.FOLIA;
            case "paper"  -> PluginPlatform.PAPER;
            case "spigot" -> PluginPlatform.SPIGOT;
            case "bukkit" -> PluginPlatform.BUKKIT;
            default       -> PluginPlatform.ANY;
        };
    }

    private List<String> platformToModrinthLoaders(ServerPlatform platform) {
        return switch (platform) {
            case FOLIA  -> List.of("folia");
            case PAPER, PURPUR, LEAF, LEAVES -> List.of("paper", "spigot", "bukkit");
            case SPIGOT -> List.of("spigot", "bukkit");
            case BUKKIT -> List.of("bukkit");
            default     -> List.of();
        };
    }

    private boolean isIncompatibleLoaders(String loadersJson, ServerPlatform platform) {
        List<String> loaders = JsonUtil.splitStringArray(loadersJson);
        if (loaders.isEmpty()) return false;
        // If the plugin is folia-only, it's incompatible with non-Folia servers
        boolean foliaOnly = loaders.contains("folia") &&
                !loaders.contains("paper") && !loaders.contains("spigot") && !loaders.contains("bukkit");
        return foliaOnly && platform != ServerPlatform.FOLIA;
    }

    private static String nvl(String v, String def) { return v != null ? v : def; }
}
