package dev.mcpm.source;

import dev.mcpm.model.McVersion;
import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.util.HttpClient;
import dev.mcpm.util.JsonUtil;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for {@link ModrinthRepository}.
 *
 * <p>These tests verify that the Gson-backed {@link JsonUtil} correctly drives
 * the repository's parsing pipeline. We use a stub {@link HttpClient} that
 * returns canned JSON fixtures so the test suite has no network dependency.</p>
 *
 * <p>The stub matches URLs by prefix so we don't have to encode query
 * parameters exactly the same way the production code does.</p>
 */
class ModrinthRepositoryTest {

    /** Stub HTTP client that returns fixture JSON per URL prefix. */
    private static class StubHttp extends HttpClient {
        final Map<String, String> fixtures = new ConcurrentHashMap<>();
        final List<String> seenUrls = new CopyOnWriteArrayList<>();
        StubHttp() { super(1000, "test-ua"); }
        StubHttp respondTo(String urlPrefix, String body) { fixtures.put(urlPrefix, body); return this; }

        @Override public String get(String url) throws IOException {
            seenUrls.add(url);
            for (Map.Entry<String, String> e : fixtures.entrySet()) {
                if (url.startsWith(e.getKey())) return e.getValue();
            }
            throw new IOException("No fixture for URL: " + url);
        }
        @Override public void downloadToFile(String url, File dest) {
            throw new UnsupportedOperationException("not used in this test");
        }
    }

    @Test
    void search_parsesHitsWithRequiredFields() {
        String searchResponse = """
            {
              "hits": [
                {
                  "slug": "essentialsx",
                  "title": "EssentialsX",
                  "description": "Essential server commands",
                  "author": "DoNotPromote",
                  "downloads": 5000000,
                  "follows": 12000,
                  "display_categories": ["bukkit","paper"]
                },
                {
                  "slug": "vault",
                  "title": "Vault",
                  "description": "Permissions plugin",
                  "author": "MilkBowl",
                  "downloads": 12000000,
                  "follows": 4000,
                  "display_categories": ["bukkit","paper"]
                }
              ]
            }
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/search", searchResponse);

        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginEntry> results = repo.search("essentials", ServerPlatform.PAPER, 10);
        assertEquals(2, results.size());
        assertEquals("essentialsx", results.get(0).getId());
        assertEquals("EssentialsX", results.get(0).getName());
        assertEquals(5000000L, results.get(0).getDownloadCount());
        assertEquals(PluginEntry.Source.MODRINTH, results.get(0).getSource());
    }

    @Test
    void getVersions_parsesFilesHashesDepsAndLoaders() {
        String versionsJson = """
            [
              {
                "id": "abc123",
                "version_number": "2.21.0",
                "files": [
                  {
                    "url": "https://cdn.modrinth.com/data/abc/EssentialsX-2.21.0.jar",
                    "size": 4096000,
                    "hashes": {
                      "sha1": "abcdef1234567890abcdef1234567890abcdef12"
                    }
                  }
                ],
                "game_versions": ["1.21", "1.21.4"],
                "loaders": ["paper","spigot","bukkit"],
                "dependencies": [
                  {"project_id": "vault", "dependency_type": "required"}
                ]
              }
            ]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/project/essentialsx/version", versionsJson);

        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginVersion> vs = repo.getVersions("essentialsx", ServerPlatform.PAPER, "1.21.4");
        assertEquals(1, vs.size());

        PluginVersion v = vs.get(0);
        assertEquals("essentialsx", v.getPluginId());
        assertEquals("2.21.0", v.getVersion());
        assertEquals(4096000L, v.getSize());
        assertEquals("sha1:abcdef1234567890abcdef1234567890abcdef12", v.getChecksum());

        // game_versions
        assertEquals(List.of("1.21", "1.21.4"), v.getMcVersions());

        // dependencies
        assertEquals(1, v.getDependencies().size());
        assertEquals("vault", v.getDependencies().get(0).pluginId());
        assertTrue(v.getDependencies().get(0).required());
    }

    @Test
    void getVersions_returnsEmptyOnNetworkError() {
        // No fixture registered — get() throws → repo swallows and returns empty.
        StubHttp http = new StubHttp();
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginVersion> vs = repo.getVersions("missing", ServerPlatform.PAPER, "1.21.4");
        assertTrue(vs.isEmpty());
    }

    // ── search — additional coverage ─────────────────────────────────────────

    @Test
    void search_returnsEmptyWhenHitsFieldMissing() {
        // 200 OK but no "hits" key — must return empty list, not NPE.
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/search", "{\"total_hits\":0}");
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginEntry> results = repo.search("anything", ServerPlatform.PAPER, 10);
        assertTrue(results.isEmpty());
    }

    @Test
    void search_skipsHitsMissingSlugOrTitle() {
        // First hit is malformed (no slug), second has no title — both should
        // be skipped silently. Third is valid.
        String body = """
            {"hits":[
              {"description":"no slug here"},
              {"slug":"onlyslug"},
              {"title":"onlytitle"}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/search", body);
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginEntry> results = repo.search("x", ServerPlatform.PAPER, 10);
        assertTrue(results.isEmpty(), "all hits lack required fields");
    }

    @Test
    void search_filtersFoliaOnlyPluginForPaperServer() {
        // Plugin is folia-only: loaders=["folia"] and no other bukkit-family
        // loader. When searching on PAPER, must be filtered out.
        String body = """
            {"hits":[{
              "slug":"foliaplugin",
              "title":"FoliaPlugin",
              "description":"",
              "author":"x",
              "downloads":0,
              "follows":0,
              "display_categories":["folia"]
            }]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/search", body);
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginEntry> results = repo.search("folia", ServerPlatform.PAPER, 10);
        assertTrue(results.isEmpty());
    }

    @Test
    void search_keepsFoliaPluginForFoliaServer() {
        // Same folia-only plugin, but searched for FOLIA — must be kept.
        String body = """
            {"hits":[{
              "slug":"foliaplugin",
              "title":"FoliaPlugin",
              "description":"",
              "author":"x",
              "downloads":42,
              "follows":3,
              "display_categories":["folia"]
            }]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/search", body);
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginEntry> results = repo.search("folia", ServerPlatform.FOLIA, 10);
        assertEquals(1, results.size());
        assertEquals("foliaplugin", results.get(0).getId());
    }

    @Test
    void search_respectsLimit() {
        // Fixture returns 5 hits but limit=2 — must stop at 2.
        StringBuilder hits = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            if (i > 0) hits.append(",");
            hits.append("{\"slug\":\"p").append(i).append("\",\"title\":\"P").append(i)
                .append("\",\"description\":\"\",\"author\":\"a\",\"downloads\":0,\"follows\":0,\"display_categories\":[\"paper\"]}");
        }
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/search", "{\"hits\":[" + hits + "]}");
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginEntry> results = repo.search("p", ServerPlatform.PAPER, 2);
        assertEquals(2, results.size());
        assertEquals("p0", results.get(0).getId());
        assertEquals("p1", results.get(1).getId());
    }

    @Test
    void search_sendsCorrectQueryString() {
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/search", "{\"hits\":[]}");
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        repo.search("vault premium", ServerPlatform.PAPER, 25);

        assertEquals(1, http.seenUrls.size());
        String url = http.seenUrls.get(0);
        // query must be URL-encoded
        assertTrue(url.contains("query=vault+premium") || url.contains("query=vault%20premium"),
                "query should be URL-encoded, got: " + url);
        assertTrue(url.contains("limit=25"));
        // facets must contain project_type:plugin
        assertTrue(url.contains("project_type") && url.contains("plugin"),
                "facets must pin project_type=plugin, got: " + url);
        // index=relevance for keyword search
        assertTrue(url.contains("index=relevance"));
    }

    // ── getPlugin ─────────────────────────────────────────────────────────────

    @Test
    void getPlugin_parsesProjectJson() {
        String body = """
            {
              "slug":"essentialsx",
              "title":"EssentialsX",
              "description":"Essential commands",
              "team":"DoNotPromote",
              "license":"MIT",
              "downloads":5000000
            }
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/project/essentialsx", body);
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        PluginEntry e = repo.getPlugin("essentialsx");
        assertNotNull(e);
        assertEquals("essentialsx", e.getId());
        assertEquals("EssentialsX", e.getName());
        assertEquals("MIT", e.getLicense());
        assertEquals(5000000L, e.getDownloadCount());
        assertEquals(PluginEntry.Source.MODRINTH, e.getSource());
    }

    @Test
    void getPlugin_returnsNullOnNetworkError() {
        // No fixture — get() throws → getPlugin() must catch and return null.
        StubHttp http = new StubHttp();
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);
        assertNull(repo.getPlugin("ghost"));
    }

    // ── getVersions — additional coverage ─────────────────────────────────────

    @Test
    void getVersions_omitsPlatformAndMcQueryWhenBothNull() {
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/project/x/version", "[]");
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginVersion> vs = repo.getVersions("x", null, null);
        assertTrue(vs.isEmpty());
        String url = http.seenUrls.get(0);
        assertFalse(url.contains("loaders="), "no loaders query when platform=null: " + url);
        assertFalse(url.contains("game_versions="), "no game_versions query when mcVersion=null: " + url);
    }

    @Test
    void getVersions_parsesMultipleFilesAndLoaders() {
        // Two files in the array (server picks the first), sha512 preferred
        // over sha1, multiple loaders mapped to platforms.
        String body = """
            [{
              "id":"vid",
              "version_number":"3.0.0",
              "files":[
                {"url":"https://cdn/primary.jar","size":100,"hashes":{"sha1":"aa","sha512":"bb"}},
                {"url":"https://cdn/secondary.jar","size":50,"hashes":{"sha1":"cc"}}
              ],
              "game_versions":["1.21.4"],
              "loaders":["paper","spigot","bukkit","folia"]
            }]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/project/multi/version", body);
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginVersion> vs = repo.getVersions("multi", ServerPlatform.PAPER, "1.21.4");
        assertEquals(1, vs.size());
        PluginVersion v = vs.get(0);
        // First file wins
        assertEquals("https://cdn/primary.jar", v.getDownloadUrl());
        // sha1 used (sha256 not provided by Modrinth)
        assertEquals("sha1:aa", v.getChecksum());
        // 4 loaders → 4 platforms
        assertEquals(4, v.getPlatforms().size());
        assertTrue(v.getPlatforms().contains(dev.mcpm.model.PluginPlatform.PAPER));
        assertTrue(v.getPlatforms().contains(dev.mcpm.model.PluginPlatform.SPIGOT));
        assertTrue(v.getPlatforms().contains(dev.mcpm.model.PluginPlatform.BUKKIT));
        assertTrue(v.getPlatforms().contains(dev.mcpm.model.PluginPlatform.FOLIA));
    }

    @Test
    void getVersions_marksOptionalDepsAsNotRequired() {
        // One required, one optional, one with missing dependency_type
        // (must default to required per production code).
        String body = """
            [{
              "id":"vid",
              "version_number":"1.0",
              "files":[],
              "game_versions":["1.21.4"],
              "loaders":["paper"],
              "dependencies":[
                {"project_id":"a","dependency_type":"required"},
                {"project_id":"b","dependency_type":"optional"},
                {"project_id":"c"}
              ]
            }]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/project/dep/version", body);
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginVersion> vs = repo.getVersions("dep", ServerPlatform.PAPER, "1.21.4");
        assertEquals(1, vs.size());
        List<dev.mcpm.model.Dependency> deps = vs.get(0).getDependencies();
        assertEquals(3, deps.size());
        // a: required
        assertTrue(deps.stream().filter(d -> d.pluginId().equals("a")).findFirst().get().required());
        // b: optional
        assertFalse(deps.stream().filter(d -> d.pluginId().equals("b")).findFirst().get().required());
        // c: missing type defaults to required
        assertTrue(deps.stream().filter(d -> d.pluginId().equals("c")).findFirst().get().required());
    }

    @Test
    void getVersions_returnsEmptyOnMalformedJson() {
        // Not JSON at all → JsonUtil throws → repo swallows and returns empty.
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/project/x/version", "<<< not json >>>");
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        List<PluginVersion> vs = repo.getVersions("x", ServerPlatform.PAPER, "1.21.4");
        assertTrue(vs.isEmpty());
    }

    // ── getLatestVersion ─────────────────────────────────────────────────────

    @Test
    void getLatestVersion_returnsFirstVersion() {
        // Modrinth returns versions newest-first; getLatestVersion must
        // surface the first one.
        String body = """
            [
              {"id":"v1","version_number":"2.0.0","files":[{"url":"u1","size":1,"hashes":{"sha1":"a"}}],"game_versions":["1.21.4"],"loaders":["paper"]},
              {"id":"v2","version_number":"1.0.0","files":[{"url":"u2","size":1,"hashes":{"sha1":"b"}}],"game_versions":["1.21.4"],"loaders":["paper"]}
            ]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/project/anything/version", body);
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);

        PluginVersion v = repo.getLatestVersion("anything", ServerPlatform.PAPER, "1.21.4");
        assertNotNull(v);
        assertEquals("2.0.0", v.getVersion());
    }

    @Test
    void getLatestVersion_returnsNullWhenNoVersions() {
        StubHttp http = new StubHttp().respondTo(
                "https://api.modrinth.com/v2/project/empty/version", "[]");
        ModrinthRepository repo = new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"), http, true);
        assertNull(repo.getLatestVersion("empty", ServerPlatform.PAPER, "1.21.4"));
    }

    // ── Auth header (MRTOKEN) ────────────────────────────────────────────────

    @Test
    void constructor_setsAuthorizationHeaderWhenTokenProvided() {
        StubHttp http = new StubHttp();
        // Use the explicit-token constructor (avoids touching System.getenv).
        new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"),
                http, true, "mrp_at_abc123");
        Map<String, String> headers = http.getDefaultHeaders();
        assertEquals("Bearer mrp_at_abc123", headers.get("Authorization"));
    }

    @Test
    void constructor_doesNotDoublePrefixBearer() {
        // If the user already prepended "Bearer " in the env var, don't add
        // a second one.
        StubHttp http = new StubHttp();
        new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"),
                http, true, "Bearer abc123");
        assertEquals("Bearer abc123", http.getDefaultHeaders().get("Authorization"));
    }

    @Test
    void constructor_omitsAuthorizationWhenTokenBlank() {
        StubHttp http = new StubHttp();
        new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"),
                http, true, "");
        assertNull(http.getDefaultHeaders().get("Authorization"));
    }

    @Test
    void constructor_omitsAuthorizationWhenTokenNull() {
        StubHttp http = new StubHttp();
        new ModrinthRepository(
                java.util.logging.Logger.getLogger("test"),
                http, true, null);
        assertNull(http.getDefaultHeaders().get("Authorization"));
    }
}
