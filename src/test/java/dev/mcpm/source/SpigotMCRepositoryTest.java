package dev.mcpm.source;

import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.util.HttpClient;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link SpigotMCRepository} (Spiget API).
 *
 * <p>Spiget returns very different JSON shape from Modrinth:
 * <ul>
 *   <li>Numeric IDs (not slugs)</li>
 *   <li>{@code premium} flag (skip if true)</li>
 *   <li>{@code file.type: "external"} (skip — no direct download)</li>
 *   <li>{@code version.id} (numeric) vs {@code version.name} (display) —
 *       production code uses {@code name}, never the id-as-version bug</li>
 *   <li>Folia filter is conservative: skipped entirely (not just warned)</li>
 * </ul>
 * </p>
 */
class SpigotMCRepositoryTest {

    /** Same style as the Modrinth stub: prefix-matched JSON fixtures. */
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

    private static java.util.logging.Logger jul() { return java.util.logging.Logger.getLogger("test"); }

    // ── search ────────────────────────────────────────────────────────────────

    @Test
    void search_parsesResourcesAndAttachesVersion() {
        String body = """
            [{
              "id":"12345",
              "name":"Vault",
              "tag":"Permissions plugin",
              "author":{"id":"milkbowl","name":"MilkBowl"},
              "downloads":100000,
              "rating":{"average":4.8,"count":50},
              "version":{"id":"999","name":"2.0.0"},
              "file":{"type":"internal","size":12345},
              "premium":false
            }]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/search/resources/", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);

        List<PluginEntry> results = repo.search("vault", ServerPlatform.PAPER, 10);
        assertEquals(1, results.size());
        PluginEntry e = results.get(0);
        assertEquals("12345", e.getId(), "id must be Spiget numeric ID");
        assertEquals("Vault", e.getName());
        assertEquals(100000L, e.getDownloadCount());
        // version.name (display) is what populates the synthetic version entry,
        // NOT version.id (the numeric internal id).
        assertEquals(1, e.getVersions().size());
        assertEquals("2.0.0", e.getVersions().get(0).getVersion(),
                "version.name must be used, not version.id");
    }

    @Test
    void search_skipsPremiumResources() {
        // premium:true resources cannot be auto-downloaded — repo must skip them.
        String body = """
            [
              {"id":"1","name":"Free","tag":"","author":{"id":"a","name":"A"},"downloads":1,"rating":{"average":0},"version":{"id":"1","name":"1.0"},"file":{"type":"internal"},"premium":false},
              {"id":"2","name":"Paid","tag":"","author":{"id":"b","name":"B"},"downloads":1,"rating":{"average":0},"version":{"id":"2","name":"1.0"},"file":{"type":"internal"},"premium":true}
            ]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/search/resources/", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);

        List<PluginEntry> results = repo.search("", ServerPlatform.PAPER, 10);
        assertEquals(1, results.size());
        assertEquals("Free", results.get(0).getName());
    }

    @Test
    void search_skipsExternallyHostedResources() {
        // file.type:"external" means the jar lives outside Spiget, no direct
        // download URL via Spiget. Repo must skip.
        String body = """
            [
              {"id":"1","name":"Hosted","tag":"","author":{"id":"a","name":"A"},"downloads":1,"rating":{"average":0},"version":{"id":"1","name":"1.0"},"file":{"type":"external"},"premium":false},
              {"id":"2","name":"Spiget","tag":"","author":{"id":"a","name":"A"},"downloads":1,"rating":{"average":0},"version":{"id":"2","name":"1.0"},"file":{"type":"internal"},"premium":false}
            ]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/search/resources/", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);

        List<PluginEntry> results = repo.search("", ServerPlatform.PAPER, 10);
        assertEquals(1, results.size());
        assertEquals("Spiget", results.get(0).getName());
    }

    @Test
    void search_alwaysEmptyForFoliaServer() {
        // Production code is conservative: SpigotMC doesn't tag Folia support,
        // so the search returns empty rather than risk shipping an incompatible
        // plugin.
        String body = """
            [{"id":"1","name":"P","tag":"","author":{"id":"a","name":"A"},"downloads":1,"rating":{"average":0},"version":{"id":"1","name":"1.0"},"file":{"type":"internal"},"premium":false}]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/search/resources/", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);

        assertTrue(repo.search("anything", ServerPlatform.FOLIA, 10).isEmpty());
    }

    @Test
    void search_sendsUrlEncodedQueryWithSize() {
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/search/resources/", "[]");
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);

        repo.search("vault premium", ServerPlatform.PAPER, 10);

        assertEquals(1, http.seenUrls.size());
        String url = http.seenUrls.get(0);
        // query must be URL-encoded (space → + or %20)
        assertTrue(url.contains("vault+premium") || url.contains("vault%20premium"),
                "query should be URL-encoded, got: " + url);
        // size is limit*3 capped at 30, with sort=-downloads
        assertTrue(url.contains("sort=-downloads"));
        assertTrue(url.contains("size="));
    }

    // ── getPlugin ─────────────────────────────────────────────────────────────

    @Test
    void getPlugin_rejectsNonNumericId() {
        // Spiget only accepts numeric resource IDs; non-numeric must short-
        // circuit to null without any HTTP call.
        StubHttp http = new StubHttp();
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);
        assertNull(repo.getPlugin("essentialsx")); // slug, not numeric
        assertTrue(http.seenUrls.isEmpty(), "must not make a request for non-numeric id");
    }

    @Test
    void getPlugin_returnsNullOnNetworkError() {
        StubHttp http = new StubHttp(); // no fixtures
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);
        assertNull(repo.getPlugin("12345"));
    }

    // ── getLatestVersion ──────────────────────────────────────────────────────

    @Test
    void getLatestVersion_usesVersionNameNotVersionId() {
        // The classic Spiget pitfall: version.id is a Spiget-internal numeric
        // id like "999", version.name is the actual "2.0.0". Production must
        // expose name as the plugin version, not id.
        String body = """
            {
              "id":"12345",
              "name":"Vault",
              "downloads":1,
              "version":{"id":"999","name":"2.0.0"},
              "file":{"type":"internal"},
              "premium":false
            }
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/resources/12345", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);

        PluginVersion v = repo.getLatestVersion("12345", ServerPlatform.PAPER, null);
        assertNotNull(v);
        assertEquals("2.0.0", v.getVersion(), "must use version.name, not version.id (999)");
    }

    @Test
    void getLatestVersion_returnsNullForPremium() {
        String body = """
            {"id":"1","version":{"id":"1","name":"1.0"},"file":{"type":"internal"},"premium":true}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/resources/1", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);
        assertNull(repo.getLatestVersion("1", ServerPlatform.PAPER, null));
    }

    @Test
    void getLatestVersion_returnsNullForExternal() {
        String body = """
            {"id":"1","version":{"id":"1","name":"1.0"},"file":{"type":"external"},"premium":false}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/resources/1", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);
        assertNull(repo.getLatestVersion("1", ServerPlatform.PAPER, null));
    }

    @Test
    void getLatestVersion_fallsBackToLatestWhenNameMissing() {
        // Edge case: Spiget has version object but name is blank/null —
        // must fall back to "latest" so the user gets *something*.
        String body = """
            {"id":"1","version":{"id":"1","name":""},"file":{"type":"internal"},"premium":false}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/resources/1", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);
        PluginVersion v = repo.getLatestVersion("1", ServerPlatform.PAPER, null);
        assertNotNull(v);
        assertEquals("latest", v.getVersion());
    }

    // ── getVersions ───────────────────────────────────────────────────────────

    @Test
    void getVersions_constructsDownloadUrlForEach() {
        // Each version gets a per-version download URL of the form
        // /resources/{id}/versions/{versionId}/download
        String body = """
            [
              {"id":"v1","name":"1.0","releaseDate":1700000000},
              {"id":"v2","name":"2.0","releaseDate":1710000000}
            ]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.spiget.org/v2/resources/42/versions", body);
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);

        List<PluginVersion> vs = repo.getVersions("42", ServerPlatform.SPIGOT, null);
        assertEquals(2, vs.size());
        assertEquals(1700000000L, vs.get(0).getPublishedAt());
        assertTrue(vs.get(0).getDownloadUrl().endsWith("/resources/42/versions/v1/download"));
        assertTrue(vs.get(1).getDownloadUrl().endsWith("/resources/42/versions/v2/download"));
        // No checksum available on Spiget — must be null
        assertNull(vs.get(0).getChecksum());
    }

    @Test
    void getVersions_returnsEmptyOnNetworkError() {
        StubHttp http = new StubHttp();
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);
        assertTrue(repo.getVersions("42", ServerPlatform.PAPER, null).isEmpty());
    }

    // ── Identity ──────────────────────────────────────────────────────────────

    @Test
    void idAndDisplayName() {
        StubHttp http = new StubHttp();
        SpigotMCRepository repo = new SpigotMCRepository(jul(), http, true);
        assertEquals("spigotmc", repo.getId());
        assertEquals("SpigotMC (Spiget)", repo.getDisplayName());
    }
}
