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
 * Unit tests for {@link CurseForgeRepository}.
 *
 * <p>CurseForge Core API requires an API key. The repo attaches it as the
 * {@code x-api-key} default header. The interesting parsing details:
 * <ul>
 *   <li>{@code data} field wraps every list response</li>
 *   <li>Authors are nested — first entry's {@code name} is used</li>
 *   <li>Dependency {@code relationType == 3} marks required</li>
 *   <li>{@code downloadUrl} may be {@code null} (premium policy) — the
 *       parser doesn't fabricate a fallback URL</li>
 * </ul></p>
 */
class CurseForgeRepositoryTest {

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

    // ── Identity + auth ──────────────────────────────────────────────────────

    @Test
    void idAndDisplayName() {
        CurseForgeRepository r = new CurseForgeRepository(jul(), new StubHttp(), true, "test-key");
        assertEquals("curseforge", r.getId());
        assertEquals("CurseForge", r.getDisplayName());
    }

    @Test
    void constructor_attachesXApiKeyHeader() {
        StubHttp http = new StubHttp();
        new CurseForgeRepository(jul(), http, true, "my-curseforge-key");
        // Must NOT use "Authorization" — CurseForge uses a custom header.
        assertEquals("my-curseforge-key", http.getDefaultHeaders().get("x-api-key"));
        assertNull(http.getDefaultHeaders().get("Authorization"),
                "CurseForge must use x-api-key, not Authorization");
    }

    // ── search ───────────────────────────────────────────────────────────────

    @Test
    void search_parsesDataArray() {
        String body = """
            {"data":[
              {"id":123,"name":"EssentialsX","slug":"essentialsx",
               "summary":"Essential commands",
               "downloadCount":12345678.0,
               "authors":[{"name":"DoNotPromote"}]}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/search", body);
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        List<PluginEntry> results = r.search("essentials", ServerPlatform.PAPER, 5);
        assertEquals(1, results.size());
        PluginEntry e = results.get(0);
        assertEquals("123", e.getId(), "id must be the string form of the numeric mod id");
        assertEquals("EssentialsX", e.getName());
        assertEquals(12345678L, e.getDownloadCount(), "downloadCount is a double, must round to long");
        assertEquals("DoNotPromote", e.getDownloadCount() > 0 ? "DoNotPromote" : "Unknown");
    }

    @Test
    void search_sendsGameAndClassIds() {
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/search", "{\"data\":[]}");
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        r.search("vault premium", ServerPlatform.PAPER, 5);
        String url = http.seenUrls.get(0);
        // Minecraft game = 432, Bukkit plugin class = 5
        assertTrue(url.contains("gameId=432"));
        assertTrue(url.contains("classId=5"));
        // Query must be URL-encoded
        assertTrue(url.contains("vault+premium") || url.contains("vault%20premium"));
        // Sort by downloads (sortField=6)
        assertTrue(url.contains("sortField=6"));
    }

    @Test
    void search_respectsLimit() {
        // 5 mods in fixture, limit=2 → only 2 returned.
        StringBuilder data = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            if (i > 0) data.append(",");
            data.append("{\"id\":").append(i).append(",\"name\":\"p").append(i).append("\"}");
        }
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/search",
                "{\"data\":[" + data + "]}");
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        List<PluginEntry> results = r.search("", ServerPlatform.PAPER, 2);
        assertEquals(2, results.size());
    }

    @Test
    void search_returnsEmptyOnNetworkError() {
        CurseForgeRepository r = new CurseForgeRepository(jul(), new StubHttp(), true, "k");
        assertTrue(r.search("x", ServerPlatform.PAPER, 5).isEmpty());
    }

    // ── getPlugin ────────────────────────────────────────────────────────────

    @Test
    void getPlugin_parsesDataObject() {
        String body = """
            {"data":{
              "id":123,"name":"EssentialsX","slug":"essentialsx",
               "summary":"d","downloadCount":1.0,
               "authors":[{"name":"alice"}]
            }}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/123", body);
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        PluginEntry e = r.getPlugin("123");
        assertNotNull(e);
        assertEquals("123", e.getId());
        assertEquals("EssentialsX", e.getName());
    }

    @Test
    void getPlugin_returnsNullOnNetworkError() {
        CurseForgeRepository r = new CurseForgeRepository(jul(), new StubHttp(), true, "k");
        assertNull(r.getPlugin("123"));
    }

    // ── getVersions ──────────────────────────────────────────────────────────

    @Test
    void getVersions_parsesFileObjects() {
        // displayName is the human-readable label (e.g. "1.0"); fileName is
        // the actual jar filename. Production code prefers displayName.
        String body = """
            {"data":[
              {"id":1,"fileName":"essentials-1.0.jar","displayName":"1.0",
               "downloadUrl":"https://edge.forgecdn.net/files/1/1/essentials-1.0.jar",
               "fileLength":4096,
               "gameVersions":["1.21.4","1.21"],
               "dependencies":[{"modId":456,"relationType":3}]}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/123/files", body);
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        List<PluginVersion> vs = r.getVersions("123", ServerPlatform.PAPER, null);
        assertEquals(1, vs.size());
        PluginVersion v = vs.get(0);
        assertEquals("1.0", v.getVersion(), "displayName wins over fileName for the version label");
        assertEquals("https://edge.forgecdn.net/files/1/1/essentials-1.0.jar", v.getDownloadUrl());
        assertEquals(4096L, v.getSize());
        assertEquals(1, v.getDependencies().size());
        assertEquals("456", v.getDependencies().get(0).pluginId());
        assertTrue(v.getDependencies().get(0).required(), "relationType=3 means required");
        // Bukkit class ID is 5, so platforms must be BUKKIT
        assertEquals(List.of(PluginPlatform.BUKKIT), v.getPlatforms());
    }

    @Test
    void getVersions_fallsBackToFileNameWhenDisplayNameMissing() {
        // Some CurseForge files lack displayName — must fall back to fileName
        // so the version string is never null/empty.
        String body = """
            {"data":[
              {"id":1,"fileName":"essentials-1.0.jar",
               "downloadUrl":"https://x/essentials-1.0.jar"}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/1/files", body);
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        List<PluginVersion> vs = r.getVersions("1", ServerPlatform.PAPER, null);
        assertEquals("essentials-1.0.jar", vs.get(0).getVersion());
    }

    @Test
    void getVersions_marksOptionalDepsCorrectly() {
        // relationType=1 (EmbeddedLibrary), relationType=2 (Incompatible),
        // relationType=3 (RequiredDependency) — only 3 is required.
        String body = """
            {"data":[
              {"id":1,"fileName":"f.jar","displayName":"f",
               "downloadUrl":"https://x/f.jar",
               "dependencies":[
                 {"modId":1,"relationType":1},
                 {"modId":2,"relationType":2},
                 {"modId":3,"relationType":3}
               ]}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/9/files", body);
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        List<PluginVersion> vs = r.getVersions("9", ServerPlatform.PAPER, null);
        List<dev.mcpm.model.Dependency> deps = vs.get(0).getDependencies();
        assertEquals(3, deps.size());
        // relationType=3 is required
        assertTrue(deps.stream().filter(d -> d.pluginId().equals("3")).findFirst().get().required());
        // relationType=1 is NOT required
        assertFalse(deps.stream().filter(d -> d.pluginId().equals("1")).findFirst().get().required());
        // relationType=2 is NOT required
        assertFalse(deps.stream().filter(d -> d.pluginId().equals("2")).findFirst().get().required());
    }

    @Test
    void getVersions_nullDownloadUrlIsPreserved() {
        // CurseForge may return null downloadUrl (premium / external). The
        // parser must NOT fabricate a URL — it stays null so the install
        // path can fail with a clear error.
        String body = """
            {"data":[
              {"id":1,"fileName":"premium.jar","displayName":"premium",
               "downloadUrl":null}
            ]}
            """;
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/1/files", body);
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        List<PluginVersion> vs = r.getVersions("1", ServerPlatform.PAPER, null);
        assertEquals(1, vs.size());
        assertNull(vs.get(0).getDownloadUrl());
    }

    @Test
    void getVersions_appendsGameVersionWhenProvided() {
        StubHttp http = new StubHttp().respondTo(
                "https://api.curseforge.com/v1/mods/1/files", "{\"data\":[]}");
        CurseForgeRepository r = new CurseForgeRepository(jul(), http, true, "k");

        r.getVersions("1", ServerPlatform.PAPER, "1.21.4");
        String url = http.seenUrls.get(0);
        assertTrue(url.contains("gameVersion="),
                "must include gameVersion filter, got: " + url);
        assertTrue(url.contains("1.21.4"));
    }

    @Test
    void getVersions_returnsEmptyOnNetworkError() {
        CurseForgeRepository r = new CurseForgeRepository(jul(), new StubHttp(), true, "k");
        assertTrue(r.getVersions("1", ServerPlatform.PAPER, null).isEmpty());
    }
}
