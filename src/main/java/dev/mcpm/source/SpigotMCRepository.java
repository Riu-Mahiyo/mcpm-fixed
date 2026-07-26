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
 * SpigotMC repository via the Spiget API (https://spiget.org).
 *
 * Spiget mirrors SpigotMC resource data and provides structured JSON +
 * direct download for externally-hosted (non-premium) plugins.
 * Premium plugins are linked to their page only.
 */
public class SpigotMCRepository extends AbstractRepository {

    private static final String SPIGET = "https://api.spiget.org/v2";
    private static final String PAGE   = "https://www.spigotmc.org/resources/";

    public SpigotMCRepository(Logger log, HttpClient http, boolean trusted) {
        super(log, http, trusted);
    }

    @Override public String getId()          { return "spigotmc"; }
    @Override public String getDisplayName() { return "SpigotMC (Spiget)"; }
    @Override protected String pingUrl()     { return SPIGET + "/status"; }

    // ── search ────────────────────────────────────────────────────────────────

    @Override
    public List<PluginEntry> search(String keyword, ServerPlatform platform, int limit) {
        List<PluginEntry> results = new ArrayList<>();
        try {
            // Ask for more results than needed so we can filter out premium/external after
            int fetchSize = Math.min(limit * 3, 30);
            String url = SPIGET + "/search/resources/"
                    + URLEncoder.encode(keyword, StandardCharsets.UTF_8)
                    + "?size=" + fetchSize
                    + "&sort=-downloads"
                    + "&fields=id,name,tag,author,version,downloads,rating,file,premium,testedVersions,links";

            String json = http.get(url);
            for (String obj : JsonUtil.splitObjects(json)) {
                // Skip premium resources (no direct download)
                if ("true".equals(JsonUtil.getString(obj, "premium"))) continue;
                // Skip external-hosted resources (file.type == "external")
                String fileObj  = JsonUtil.getObject(obj, "file");
                String fileType = fileObj != null ? JsonUtil.getString(fileObj, "type") : null;
                if ("external".equals(fileType)) continue;

                PluginEntry entry = parseResource(obj);
                if (entry == null) continue;
                // SpigotMC doesn't tag Folia support explicitly; skip Folia servers unless unknown
                if (platform == ServerPlatform.FOLIA) continue; // conservative: no Folia guarantee
                results.add(entry);
                if (results.size() >= limit) break;
            }
        } catch (Exception e) {
            log.warning("[MCPM:SpigotMC] search failed: " + e.getMessage());
        }
        return results;
    }

    // ── getPlugin ─────────────────────────────────────────────────────────────

    @Override
    public PluginEntry getPlugin(String id) {
        if (!id.matches("\\d+")) return null;
        try {
            String json = http.get(SPIGET + "/resources/" + id
                    + "?fields=id,name,tag,author,version,downloads,rating,file,premium,testedVersions");
            return parseResource(json);
        } catch (Exception e) {
            log.warning("[MCPM:SpigotMC] getPlugin(" + id + ") failed: " + e.getMessage());
            return null;
        }
    }

    // ── getVersions ───────────────────────────────────────────────────────────

    @Override
    public List<PluginVersion> getVersions(String pluginId, ServerPlatform platform, String mcVersion) {
        List<PluginVersion> results = new ArrayList<>();
        try {
            String json = http.get(SPIGET + "/resources/" + pluginId + "/versions"
                    + "?size=10&sort=-releaseDate&fields=id,name,releaseDate");
            for (String obj : JsonUtil.splitObjects(json)) {
                String verId   = JsonUtil.getString(obj, "id");
                String verName = JsonUtil.getString(obj, "name");
                long   date    = JsonUtil.getLong(obj, "releaseDate", 0);
                if (verId == null || verName == null) continue;

                // Spiget version download URL
                String dlUrl = SPIGET + "/resources/" + pluginId + "/versions/" + verId + "/download";

                results.add(new PluginVersion(
                        pluginId, verName, dlUrl,
                        null, -1,
                        List.of(), List.of(PluginPlatform.SPIGOT, PluginPlatform.BUKKIT),
                        List.of(), List.of(),
                        date, null
                ));
            }
        } catch (Exception e) {
            log.warning("[MCPM:SpigotMC] getVersions(" + pluginId + ") failed: " + e.getMessage());
        }
        return results;
    }

    @Override
    public PluginVersion getLatestVersion(String pluginId, ServerPlatform platform, String mcVersion) {
        // Spiget resource IDs are always numeric. Non-numeric IDs (e.g. Modrinth slugs)
        // are not valid here — skip immediately to avoid 404 noise.
        if (!pluginId.matches("\\d+")) return null;
        try {
            String resJson = http.get(SPIGET + "/resources/" + pluginId
                    + "?fields=id,name,version,file,premium");

            // Refuse premium resources
            if ("true".equals(JsonUtil.getString(resJson, "premium"))) {
                log.warning("[MCPM:SpigotMC] Resource " + pluginId + " is premium — cannot auto-download.");
                return null;
            }
            // Refuse externally-hosted resources (no direct download available via Spiget)
            String fileObj  = JsonUtil.getObject(resJson, "file");
            String fileType = fileObj != null ? JsonUtil.getString(fileObj, "type") : null;
            if ("external".equals(fileType)) {
                log.warning("[MCPM:SpigotMC] Resource " + pluginId + " is externally hosted — cannot auto-download.");
                return null;
            }

            // version.name  = human-readable string, e.g. "3.2.1"  ← use this
            // version.id    = Spiget internal numeric ID             ← never expose as version
            String versionObj  = JsonUtil.getObject(resJson, "version");
            String versionName = versionObj != null ? JsonUtil.getString(versionObj, "name") : null;
            if (versionName == null || versionName.isBlank()) versionName = "latest";

            // Plugin human-readable name (e.g. "Dominion") — needed so the
            // scanner can match the downloaded jar's plugin.yml name back
            // to this install record. Without it, mcpm list shows the
            // plugin as [manual] even though it was installed via mcpm.
            String pluginName = JsonUtil.getString(resJson, "name");

            String dlUrl = SPIGET + "/resources/" + pluginId + "/download";

            return new PluginVersion(
                    pluginId, pluginName, versionName,
                    dlUrl,
                    null, -1,
                    List.of(),
                    List.of(PluginPlatform.SPIGOT, PluginPlatform.BUKKIT),
                    List.of(), List.of(),
                    0, null
            );
        } catch (Exception e) {
            log.warning("[MCPM:SpigotMC] getLatestVersion(" + pluginId + ") failed: " + e.getMessage());
            return null;
        }
    }

    // ── Parsing ───────────────────────────────────────────────────────────────

    private PluginEntry parseResource(String json) {
        String id   = JsonUtil.getString(json, "id");
        String name = JsonUtil.getString(json, "name");
        if (id == null || name == null || name.isBlank()) return null;

        String tag          = nvl(JsonUtil.getString(json, "tag"), "");
        String authorObj    = JsonUtil.getObject(json, "author");
        String authorId     = authorObj != null ? JsonUtil.getString(authorObj, "id") : null;
        long   downloads    = JsonUtil.getLong(json, "downloads", 0);
        String ratingObj    = JsonUtil.getObject(json, "rating");
        double rating       = ratingObj != null ? JsonUtil.getDouble(ratingObj, "average", 0) : 0;
        String versionObj   = JsonUtil.getObject(json, "version");
        // version.name = human-readable (e.g. "3.2.1"); version.id = Spiget numeric — never show as version string
        String versionName  = versionObj != null ? JsonUtil.getString(versionObj, "name") : null;
        String versionNumId = versionObj != null ? JsonUtil.getString(versionObj, "id")   : null;

        PluginEntry entry = new PluginEntry(
                id, name, tag,
                authorId != null ? "author#" + authorId : "Unknown",
                PAGE + id + "/",
                PluginEntry.Source.SPIGOTMC,
                null,
                downloads,
                rating
        );

        // Populate a single synthetic PluginVersion for display purposes
        if (versionName != null) {
            String dlUrl = SPIGET + "/resources/" + id + "/download";
            entry.setVersions(List.of(new PluginVersion(
                    id, versionName, dlUrl,
                    null, -1,
                    List.of(),
                    List.of(PluginPlatform.SPIGOT, PluginPlatform.BUKKIT),
                    List.of(), List.of(), 0, null
            )));
        }
        return entry;
    }

    private static String nvl(String v, String def) { return v != null ? v : def; }
}
