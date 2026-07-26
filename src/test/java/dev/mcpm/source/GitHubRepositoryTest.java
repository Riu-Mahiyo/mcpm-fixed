package dev.mcpm.source;

import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.PluginPlatform;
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
 * Unit tests for {@link GitHubRepository}.
 *
 * <p>GitHub search returns repos with topic facets; releases are the
 * version source. We exercise the most finicky bits: filtering by Folia
 * topic, the {@code /releases/latest} endpoint, and the rule that a release
 * without a {@code .jar} asset cannot be installed.</p>
 */
class GitHubRepositoryTest {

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

    // ── Identity ──────────────────────────────────────────────────────────────

    @Test
    void idAndDisplayName() {
        GitHubRepository r = new GitHubRepository(jul(), new StubHttp(), true);
        assertEquals("github", r.getId());
        assertEquals("GitHub Releases", r.getDisplayName());
    }

    // ── search ───────────────────────────────────────────────────────────────

    @Test
    void search_parsesItems() {
        String body = """
            {"items":[
              {"full_name":"octocat/Hello-World","name":"Hello-World",
               "description":"demo","stargazers_count":1234,
               "license":{"spdx_id":"MIT"},
               "owner":{"login":"octocat"},
               "topics":["minecraft-plugin","paper-plugin"]}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/search/repositories", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        List<PluginEntry> results = r.search("hello", ServerPlatform.PAPER, 5);
        assertEquals(1, results.size());
        PluginEntry e = results.get(0);
        assertEquals("octocat/Hello-World", e.getId(), "id must be full_name, used to fetch releases");
        assertEquals("Hello-World", e.getName());
        assertEquals(1234L, e.getDownloadCount(), "GitHub uses stars as the popularity metric");
        assertEquals("MIT", e.getLicense());
        assertEquals(PluginEntry.Source.GITHUB, e.getSource());
    }

    @Test
    void search_sendsPluginTopicFacets() {
        // The query must append minecraft-plugin topic facets so we don't
        // get unrelated repositories in results.
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/search/repositories", "{\"items\":[]}");
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        r.search("vault", ServerPlatform.PAPER, 5);
        String url = http.seenUrls.get(0);
        assertTrue(url.contains("topic%3Aminecraft-plugin") || url.contains("topic:minecraft-plugin"),
                "query should include minecraft-plugin topic facet, got: " + url);
        assertTrue(url.contains("sort=stars"));
    }

    @Test
    void search_filtersFoliaOnlyReposForNonFoliaServer() {
        // Repo tagged folia-plugin but NOT tagged any other plugin topic —
        // must be excluded when searching for PAPER, SPIGOT, etc.
        String body = """
            {"items":[
              {"full_name":"x/foliaonly","name":"foliaonly",
               "description":"d","owner":{"login":"x"},
               "topics":["folia-plugin"]},
              {"full_name":"y/multiloader","name":"multi",
               "description":"d","owner":{"login":"y"},
               "topics":["folia-plugin","paper-plugin"]}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/search/repositories", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        List<PluginEntry> results = r.search("", ServerPlatform.PAPER, 10);
        assertEquals(1, results.size(), "folia-only repo must be filtered out for PAPER");
        assertEquals("y/multiloader", results.get(0).getId());
    }

    @Test
    void search_keepsFoliaReposForFoliaServer() {
        // Same fixture, but searching for FOLIA — folia-only repo should
        // survive the filter.
        String body = """
            {"items":[
              {"full_name":"x/foliaonly","name":"foliaonly",
               "description":"d","owner":{"login":"x"},
               "topics":["folia-plugin"]}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/search/repositories", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        List<PluginEntry> results = r.search("", ServerPlatform.FOLIA, 10);
        assertEquals(1, results.size());
    }

    @Test
    void search_returnsEmptyOnNetworkError() {
        GitHubRepository r = new GitHubRepository(jul(), new StubHttp(), true);
        assertTrue(r.search("x", ServerPlatform.PAPER, 5).isEmpty());
    }

    // ── getPlugin ────────────────────────────────────────────────────────────

    @Test
    void getPlugin_usesOwnerRepoPath() {
        String body = """
            {"full_name":"octocat/Hello","name":"Hello","description":"d",
             "stargazers_count":42,"license":{"spdx_id":"MIT"},
             "owner":{"login":"octocat"}}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/repos/octocat/Hello", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        PluginEntry e = r.getPlugin("octocat/Hello");
        assertNotNull(e);
        assertEquals("octocat/Hello", e.getId());
        assertEquals("Hello", e.getName());
    }

    @Test
    void getPlugin_returnsNullOnNetworkError() {
        GitHubRepository r = new GitHubRepository(jul(), new StubHttp(), true);
        assertNull(r.getPlugin("nope/nope"));
    }

    // ── getVersions ──────────────────────────────────────────────────────────

    @Test
    void getVersions_picksFirstJarAsset() {
        // Multiple assets: must pick the first .jar (in array order).
        // The text asset must be skipped.
        String body = """
            [{
              "tag_name":"v1.0.0",
              "body":"changelog",
              "draft":false,
              "prerelease":false,
              "assets":[
                {"name":"README.md","browser_download_url":"https://x/README","size":100},
                {"name":"plugin-1.0.0.jar","browser_download_url":"https://x/plugin.jar","size":4096},
                {"name":"plugin-1.0.0-sources.jar","browser_download_url":"https://x/s.jar","size":8192}
              ]
            }]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/repos/o/r/releases", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        List<PluginVersion> vs = r.getVersions("o/r", ServerPlatform.PAPER, null);
        assertEquals(1, vs.size());
        PluginVersion v = vs.get(0);
        assertEquals("v1.0.0", v.getVersion());
        assertEquals("https://x/plugin.jar", v.getDownloadUrl());
        assertEquals(4096L, v.getSize());
        assertEquals("changelog", v.getChangelog());
    }

    @Test
    void getVersions_skipsDrafts() {
        String body = """
            [
              {"tag_name":"v1.0.0","draft":true,"prerelease":false,
               "assets":[{"name":"a.jar","browser_download_url":"https://x/a.jar","size":1}]},
              {"tag_name":"v0.9.0","draft":false,"prerelease":false,
               "assets":[{"name":"b.jar","browser_download_url":"https://x/b.jar","size":1}]}
            ]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/repos/o/r/releases", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        List<PluginVersion> vs = r.getVersions("o/r", ServerPlatform.PAPER, null);
        assertEquals(1, vs.size());
        assertEquals("v0.9.0", vs.get(0).getVersion());
    }

    @Test
    void getVersions_skipsReleasesWithoutJarAsset() {
        // A release with no .jar asset cannot be installed. Even a zip or
        // tar.gz is not enough — MCPM requires .jar.
        String body = """
            [
              {"tag_name":"v1.0","draft":false,"prerelease":false,
               "assets":[{"name":"source.zip","browser_download_url":"https://x/zip","size":1}]},
              {"tag_name":"v0.5","draft":false,"prerelease":false,
               "assets":[{"name":"p.jar","browser_download_url":"https://x/p.jar","size":1}]}
            ]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/repos/o/r/releases", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        List<PluginVersion> vs = r.getVersions("o/r", ServerPlatform.PAPER, null);
        assertEquals(1, vs.size());
        assertEquals("v0.5", vs.get(0).getVersion());
    }

    @Test
    void getVersions_setsFoliaPlatformWhenFoliaSearch() {
        // The release JSON doesn't carry topic info; the parser infers
        // platform from the search-time argument.
        String body = """
            [{"tag_name":"v1.0","draft":false,"prerelease":false,
              "assets":[{"name":"p.jar","browser_download_url":"https://x/p.jar","size":1}]}]
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/repos/o/r/releases", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        List<PluginVersion> forFolia = r.getVersions("o/r", ServerPlatform.FOLIA, null);
        assertEquals(1, forFolia.size());
        assertTrue(forFolia.get(0).getPlatforms().contains(PluginPlatform.FOLIA));
    }

    @Test
    void getVersions_returnsEmptyOnNetworkError() {
        GitHubRepository r = new GitHubRepository(jul(), new StubHttp(), true);
        assertTrue(r.getVersions("o/r", ServerPlatform.PAPER, null).isEmpty());
    }

    // ── getLatestVersion ─────────────────────────────────────────────────────

    @Test
    void getLatestVersion_usesLatestEndpoint() {
        String body = """
            {"tag_name":"v2.0.0","draft":false,"prerelease":false,
             "assets":[{"name":"p.jar","browser_download_url":"https://x/p.jar","size":1}]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.github.com/repos/o/r/releases/latest", body);
        GitHubRepository r = new GitHubRepository(jul(), http, true);

        PluginVersion v = r.getLatestVersion("o/r", ServerPlatform.PAPER, null);
        assertNotNull(v);
        assertEquals("v2.0.0", v.getVersion());
        // Verify it actually used /releases/latest (singular), not /releases
        assertTrue(http.seenUrls.get(0).endsWith("/releases/latest"),
                "must use the /releases/latest endpoint, got: " + http.seenUrls.get(0));
    }

    @Test
    void getLatestVersion_returnsNullOnNetworkError() {
        GitHubRepository r = new GitHubRepository(jul(), new StubHttp(), true);
        assertNull(r.getLatestVersion("o/r", ServerPlatform.PAPER, null));
    }
}
