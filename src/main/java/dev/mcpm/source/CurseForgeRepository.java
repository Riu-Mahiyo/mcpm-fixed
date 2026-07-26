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
 * CurseForge repository via CurseForge Core API.
 * Requires an API key from https://console.curseforge.com/
 *
 * Minecraft game ID  : 432
 * Bukkit plugins class ID: 5
 */
public class CurseForgeRepository extends AbstractRepository {

    private static final String API          = "https://api.curseforge.com/v1";
    private static final int    GAME_ID      = 432;
    private static final int    CLASS_BUKKIT = 5;

    private final String apiKey;

    public CurseForgeRepository(Logger log, HttpClient http, boolean trusted, String apiKey) {
        super(log, http, trusted);
        this.apiKey = apiKey;
        // CurseForge requires the API key on every request
        http.addDefaultHeader("x-api-key", apiKey);
    }

    @Override public String getId()          { return "curseforge"; }
    @Override public String getDisplayName() { return "CurseForge"; }
    @Override protected String pingUrl()     { return API + "/games/" + GAME_ID; }

    // ── search ────────────────────────────────────────────────────────────────

    @Override
    public List<PluginEntry> search(String keyword, ServerPlatform platform, int limit) {
        List<PluginEntry> results = new ArrayList<>();
        try {
            String url = API + "/mods/search"
                    + "?gameId=" + GAME_ID
                    + "&classId=" + CLASS_BUKKIT
                    + "&searchFilter=" + URLEncoder.encode(keyword, StandardCharsets.UTF_8)
                    + "&pageSize=" + Math.min(limit, 20)
                    + "&sortField=6&sortOrder=desc"; // sort by downloads

            String json = http.get(url);
            String dataArr = JsonUtil.getArray(json, "data");
            if (dataArr == null) return results;

            for (String obj : JsonUtil.splitObjects(dataArr)) {
                PluginEntry entry = parseMod(obj);
                if (entry == null) continue;
                results.add(entry);
                if (results.size() >= limit) break;
            }
        } catch (Exception e) {
            log.warning("[MCPM:CurseForge] search failed: " + e.getMessage());
        }
        return results;
    }

    // ── getPlugin ─────────────────────────────────────────────────────────────

    @Override
    public PluginEntry getPlugin(String id) {
        try {
            String json = http.get(API + "/mods/" + id);
            String dataObj = JsonUtil.getObject(json, "data");
            return dataObj != null ? parseMod(dataObj) : null;
        } catch (Exception e) {
            log.warning("[MCPM:CurseForge] getPlugin(" + id + ") failed: " + e.getMessage());
            return null;
        }
    }

    // ── getVersions ───────────────────────────────────────────────────────────

    @Override
    public List<PluginVersion> getVersions(String pluginId, ServerPlatform platform, String mcVersion) {
        List<PluginVersion> results = new ArrayList<>();
        try {
            StringBuilder url = new StringBuilder(API + "/mods/" + pluginId + "/files?pageSize=10");
            if (mcVersion != null)
                url.append("&gameVersion=").append(URLEncoder.encode(mcVersion, StandardCharsets.UTF_8));

            String json = http.get(url.toString());
            String dataArr = JsonUtil.getArray(json, "data");
            if (dataArr == null) return results;

            for (String obj : JsonUtil.splitObjects(dataArr)) {
                PluginVersion v = parseFile(pluginId, obj);
                if (v != null) results.add(v);
            }
        } catch (Exception e) {
            log.warning("[MCPM:CurseForge] getVersions(" + pluginId + ") failed: " + e.getMessage());
        }
        return results;
    }

    @Override
    public PluginVersion getLatestVersion(String pluginId, ServerPlatform platform, String mcVersion) {
        List<PluginVersion> versions = getVersions(pluginId, platform, mcVersion);
        return versions.isEmpty() ? null : versions.get(0);
    }

    // ── Parsing ───────────────────────────────────────────────────────────────

    private PluginEntry parseMod(String json) {
        String id   = JsonUtil.getString(json, "id");
        String name = JsonUtil.getString(json, "name");
        if (id == null || name == null || name.isBlank()) return null;

        String summary = nvl(JsonUtil.getString(json, "summary"), "");
        String slug    = JsonUtil.getString(json, "slug");
        long   dlCount = (long) JsonUtil.getDouble(json, "downloadCount", 0);

        // Author: first entry in authors array
        String author = "Unknown";
        String authorsArr = JsonUtil.getArray(json, "authors");
        if (authorsArr != null) {
            List<String> authObjs = JsonUtil.splitObjects(authorsArr);
            if (!authObjs.isEmpty()) author = nvl(JsonUtil.getString(authObjs.get(0), "name"), "Unknown");
        }

        String page = "https://www.curseforge.com/minecraft/bukkit-plugins/" + nvl(slug, id);
        return new PluginEntry(id, name, summary, author, page,
                PluginEntry.Source.CURSEFORGE, null, dlCount, 0);
    }

    private PluginVersion parseFile(String pluginId, String json) {
        String fileId   = JsonUtil.getString(json, "id");
        String fileName = JsonUtil.getString(json, "fileName");
        if (fileId == null) return null;

        String dlUrl = JsonUtil.getString(json, "downloadUrl");
        // CurseForge sometimes returns null for downloadUrl (policy change)
        // Fall back to constructing the CDN URL if possible
        if (dlUrl == null && fileName != null) {
            // Not reliable without the full file ID formatting; leave null
        }

        long size = JsonUtil.getLong(json, "fileLength", -1);

        // Game versions
        List<String> mcVersions = new ArrayList<>();
        String gvArr = JsonUtil.getArray(json, "gameVersions");
        if (gvArr != null) mcVersions = JsonUtil.splitStringArray(gvArr);

        // Dependencies
        List<Dependency> deps = new ArrayList<>();
        String depsArr = JsonUtil.getArray(json, "dependencies");
        if (depsArr != null) {
            for (String d : JsonUtil.splitObjects(depsArr)) {
                String depId   = JsonUtil.getString(d, "modId");
                String depType = JsonUtil.getString(d, "relationType"); // 3 = required
                if (depId != null) deps.add(new Dependency(depId, null, "3".equals(depType)));
            }
        }

        long date = 0;
        String dateStr = JsonUtil.getString(json, "fileDate");
        // Skip ISO date parse for brevity

        return new PluginVersion(
                pluginId,
                nvl(JsonUtil.getString(json, "displayName"), nvl(fileName, fileId)),
                dlUrl, null, size,
                mcVersions,
                List.of(PluginPlatform.BUKKIT), // CurseForge Bukkit category
                deps, List.of(),
                date, null
        );
    }

    private static String nvl(String v, String def) { return v != null ? v : def; }
}
