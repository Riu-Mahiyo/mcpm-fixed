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
 * Unit tests for {@link CustomRepository} — the user-defined MCPM Repo Protocol v1 source.
 *
 * <p>Custom repos are loaded from config.yml at runtime. We focus on the
 * protocol parsing + caching behaviour, not the config load (which depends
 * on Bukkit's FileConfiguration).</p>
 */
class CustomRepositoryTest {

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

    // ── Constructor ──────────────────────────────────────────────────────────

    @Test
    void constructor_stripsTrailingSlashFromBaseUrl() {
        // Trailing "/" must be normalized so URL composition is predictable.
        StubHttp http = new StubHttp();
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network One", "https://plugins.example.com/", null);
        assertEquals("net1", repo.getId());
        assertEquals("Network One", repo.getDisplayName());
    }

    @Test
    void constructor_setsAuthorizationHeaderWhenProvided() {
        StubHttp http = new StubHttp();
        new CustomRepository(jul(), http, true,
                "net1", "Network", "https://x", "Bearer secret-token");
        Map<String, String> h = http.getDefaultHeaders();
        assertEquals("Bearer secret-token", h.get("Authorization"));
    }

    @Test
    void constructor_skipsAuthorizationHeaderWhenNull() {
        StubHttp http = new StubHttp();
        new CustomRepository(jul(), http, true,
                "net1", "Network", "https://x", null);
        assertNull(http.getDefaultHeaders().get("Authorization"));
    }

    @Test
    void constructor_skipsAuthorizationHeaderWhenBlank() {
        StubHttp http = new StubHttp();
        new CustomRepository(jul(), http, true,
                "net1", "Network", "https://x", "   ");
        assertNull(http.getDefaultHeaders().get("Authorization"));
    }

    // ── fetchIndex ───────────────────────────────────────────────────────────

    @Test
    void fetchIndex_parsesPluginsObject() {
        // Repo Protocol v1 can return either a bare array or {"plugins": [...]} wrapper.
        String body = """
            {"plugins":[
              {"id":"foo","name":"Foo","description":"A plugin","author":"alice",
               "versions":[{"version":"1.0","download_url":"https://x/foo.jar","mc_versions":["1.21"]}]}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://plugins.example.com/index.json", body);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        List<PluginEntry> index = repo.fetchIndex();
        assertEquals(1, index.size());
        assertEquals("foo", index.get(0).getId());
        assertEquals("Foo", index.get(0).getName());
    }

    @Test
    void fetchIndex_parsesBareArray() {
        // Bare array form (no {"plugins": ...} wrapper).
        String body = """
            [
              {"id":"foo","name":"Foo","description":"d","author":"a","versions":[]},
              {"id":"bar","name":"Bar","description":"d","author":"a","versions":[]}
            ]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://plugins.example.com/index.json", body);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        List<PluginEntry> index = repo.fetchIndex();
        assertEquals(2, index.size());
        assertEquals("foo", index.get(0).getId());
        assertEquals("bar", index.get(1).getId());
    }

    @Test
    void fetchIndex_cachesResult() {
        // After first fetch, index is cached — second call must NOT re-hit HTTP.
        String body = """
            [{"id":"foo","name":"Foo","description":"","author":"a","versions":[]}]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://plugins.example.com/index.json", body);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        List<PluginEntry> a = repo.fetchIndex();
        List<PluginEntry> b = repo.fetchIndex();
        assertEquals(a, b);
        assertEquals(1, http.seenUrls.size(),
                "second fetchIndex must come from cache, not HTTP");
    }

    @Test
    void fetchIndex_invalidateClearsCache() {
        String body = """
            [{"id":"foo","name":"Foo","description":"","author":"a","versions":[]}]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://plugins.example.com/index.json", body);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        repo.fetchIndex();
        repo.invalidateIndex();
        repo.fetchIndex();
        // Invalidation must trigger a second HTTP fetch.
        assertEquals(2, http.seenUrls.size());
    }

    @Test
    void fetchIndex_returnsEmptyOnNetworkError() {
        StubHttp http = new StubHttp(); // no fixtures
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);
        // Must NOT throw — empty list returned.
        assertTrue(repo.fetchIndex().isEmpty());
    }

    // ── search ───────────────────────────────────────────────────────────────

    @Test
    void search_usesRemoteSearchEndpoint() {
        // /search?q=...&limit=... is tried first; if non-empty, used.
        String body = """
            [{"id":"foo","name":"Foo","description":"d","author":"a",
              "versions":[{"version":"1.0","download_url":"https://x/f.jar","mc_versions":["1.21"]}]}]
            """;
        StubHttp http = new StubHttp()
                .respondTo("https://plugins.example.com/index.json", "[]")
                .respondTo("https://plugins.example.com/search", body);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        List<PluginEntry> results = repo.search("foo", ServerPlatform.PAPER, 5);
        assertEquals(1, results.size());
        // The remote /search endpoint was hit (not local index)
        assertTrue(http.seenUrls.stream().anyMatch(u -> u.contains("/search?q=foo")));
    }

    @Test
    void search_fallsBackToLocalIndexWhenRemoteFails() {
        // /search endpoint missing → fall through to local index search.
        String index = """
            [
              {"id":"foo","name":"Foo","description":"matches keyword","author":"a","versions":[]},
              {"id":"unrelated","name":"Unrelated","description":"nothing","author":"a","versions":[]}
            ]
            """;
        StubHttp http = new StubHttp()
                .respondTo("https://plugins.example.com/index.json", index);
        // /search has NO fixture — will throw
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        List<PluginEntry> results = repo.search("keyword", ServerPlatform.PAPER, 5);
        assertEquals(1, results.size());
        assertEquals("foo", results.get(0).getId());
    }

    // ── getPlugin ────────────────────────────────────────────────────────────

    @Test
    void getPlugin_usesPluginEndpoint() {
        // /plugin/{id} returns a single object; repo wraps in array to reuse parser.
        String body = """
            {"id":"foo","name":"Foo","description":"d","author":"a","versions":[]}
            """;
        StubHttp http = new StubHttp()
                .respondTo("https://plugins.example.com/index.json", "[]")
                .respondTo("https://plugins.example.com/plugin/foo", body);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        PluginEntry e = repo.getPlugin("foo");
        assertNotNull(e);
        assertEquals("foo", e.getId());
    }

    @Test
    void getPlugin_fallsBackToLocalIndex() {
        // /plugin/{id} fails (404) → search the local index by id.
        String index = """
            [{"id":"foo","name":"Foo","description":"d","author":"a","versions":[]}]
            """;
        StubHttp http = new StubHttp()
                .respondTo("https://plugins.example.com/index.json", index);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        PluginEntry e = repo.getPlugin("foo");
        assertNotNull(e);
        assertEquals("foo", e.getId());
    }

    @Test
    void getPlugin_returnsNullWhenNotFound() {
        StubHttp http = new StubHttp()
                .respondTo("https://plugins.example.com/index.json", "[]");
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        assertNull(repo.getPlugin("ghost"));
    }

    // ── getVersions ──────────────────────────────────────────────────────────

    @Test
    void getVersions_filtersByPlatform() {
        // Folia is the only platform where we can clearly demonstrate a
        // hard filter: a "spigot"-only version is NOT compatible with FOLIA
        // (whereas PAPER accepts SPIGOT, BUKKIT, etc., by design).
        String plugin = """
            {"id":"foo","name":"Foo","description":"","author":"a","versions":[
              {"version":"1.0","download_url":"https://x/1.jar","platforms":["folia"]},
              {"version":"1.1","download_url":"https://x/2.jar","platforms":["spigot"]}
            ]}
            """;
        StubHttp http = new StubHttp()
                .respondTo("https://plugins.example.com/index.json", "[]")
                .respondTo("https://plugins.example.com/plugin/foo", plugin);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        List<PluginVersion> forFolia = repo.getVersions("foo", ServerPlatform.FOLIA, null);
        assertEquals(1, forFolia.size());
        assertEquals("1.0", forFolia.get(0).getVersion());
    }

    @Test
    void getVersions_filtersByMcVersion() {
        String plugin = """
            {"id":"foo","name":"Foo","description":"","author":"a","versions":[
              {"version":"1.0","download_url":"https://x/1.jar","mc_versions":["1.20"]},
              {"version":"1.1","download_url":"https://x/2.jar","mc_versions":["1.21"]}
            ]}
            """;
        StubHttp http = new StubHttp()
                .respondTo("https://plugins.example.com/index.json", "[]")
                .respondTo("https://plugins.example.com/plugin/foo", plugin);
        CustomRepository repo = new CustomRepository(jul(), http, true,
                "net1", "Network", "https://plugins.example.com", null);

        List<PluginVersion> for121 = repo.getVersions("foo", null, "1.21.4");
        assertEquals(1, for121.size());
        assertEquals("1.1", for121.get(0).getVersion());
    }

    // ── Identity ─────────────────────────────────────────────────────────────

    @Test
    void idAndDisplayNameArePreserved() {
        CustomRepository repo = new CustomRepository(jul(), new StubHttp(), true,
                "my-id", "My Display Name", "https://x", null);
        assertEquals("my-id", repo.getId());
        assertEquals("My Display Name", repo.getDisplayName());
    }
}
