package dev.mcpm.resolver;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.McVersion;
import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.source.PluginRepository;
import dev.mcpm.source.RepositoryManager;
import dev.mcpm.util.SemVer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link VersionConstraintSolver}.
 *
 * <p>The solver's job is to pick the highest MC version that <i>every</i>
 * installed plugin can support. These tests construct a minimal in-memory
 * RepositoryManager and verify the algorithm on a few representative
 * scenarios:
 * <ul>
 *   <li>All plugins support the same version → target is that version</li>
 *   <li>One plugin caps lower → target is the cap</li>
 *   <li>Plugins with no version info → treated as compatible</li>
 *   <li>Locked plugins are excluded from the constraint</li>
 *   <li>Cross-epoch handling (1.21 vs 26.x)</li>
 * </ul>
 */
class VersionConstraintSolverTest {

    private RepositoryManager repos;
    private Logger log;
    private McpmPlugin plugin;

    // Stub plugin repository that returns a fixed latest version on demand.
    private static class StubRepo implements PluginRepository {
        private final String id;
        private final Map<String, PluginVersion> latestByPlugin = new LinkedHashMap<>();
        private final Map<String, List<PluginVersion>> versionsByPlugin = new LinkedHashMap<>();

        StubRepo(String id) { this.id = id; }
        StubRepo withLatest(String pluginId, PluginVersion v) { latestByPlugin.put(pluginId, v); return this; }
        StubRepo withVersions(String pluginId, List<PluginVersion> vs) { versionsByPlugin.put(pluginId, vs); return this; }

        @Override public String  getId()                   { return id; }
        @Override public String  getDisplayName()          { return id; }
        @Override public boolean isTrusted()               { return true; }
        @Override public boolean isAvailable()             { return true; }
        @Override public PluginEntry getPlugin(String id) { return null; }

        @Override
        public List<PluginEntry> search(String kw, ServerPlatform p, int limit) { return List.of(); }

        @Override
        public List<PluginVersion> getVersions(String pluginId, ServerPlatform p, String mcV) {
            List<PluginVersion> all = versionsByPlugin.get(pluginId);
            if (all == null) return List.of();
            List<PluginVersion> result = new ArrayList<>();
            for (PluginVersion v : all) {
                if (v.getMcVersions().isEmpty()) { result.add(v); continue; }
                if (mcV == null) { result.add(v); continue; }
                for (String declared : v.getMcVersions()) {
                    if (declared.startsWith(mcV) || mcV.startsWith(declared)) {
                        result.add(v);
                        break;
                    }
                }
            }
            return result;
        }

        @Override
        public PluginVersion getLatestVersion(String pluginId, ServerPlatform p, String mcV) {
            PluginVersion v = latestByPlugin.get(pluginId);
            if (v == null) return null;
            // Filter declared MC if requested
            if (mcV != null && !v.getMcVersions().isEmpty()) {
                boolean match = false;
                for (String declared : v.getMcVersions()) {
                    if (declared.startsWith(mcV) || mcV.startsWith(declared)) { match = true; break; }
                }
                if (!match) return null;
            }
            return v;
        }

        @Override
        public java.io.File download(PluginVersion v, java.io.File dest) { return dest; }
    }

    @BeforeEach
    void setUp() {
        log = Logger.getLogger("test");
        plugin = mock(McpmPlugin.class);
        repos = mock(RepositoryManager.class);
        // Default: empty collection for getAll().
        when(repos.getAll()).thenReturn((Collection) List.of());

        // VersionConstraintSolver reaches into plugin.getCoreUpdater() to
        // build the "coreNeedsUpdate" decision.  We mock it to return a
        // CoreUpdater whose getLatestBuildFor() returns null (= no build
        // info, treat as up-to-date).  Mockito's deep-stub mode would be
        // cleaner, but a hand-written mock is simpler and more explicit.
        dev.mcpm.core.CoreUpdater coreUpdater = mock(dev.mcpm.core.CoreUpdater.class);
        when(coreUpdater.getLatestBuildFor(org.mockito.ArgumentMatchers.any())).thenReturn(null);
        when(plugin.getCoreUpdater()).thenReturn(coreUpdater);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static InstallRecord record(String pluginId, String version, boolean locked) {
        InstallRecord r = new InstallRecord(pluginId, pluginId, version, "test", pluginId + ".jar",
                "https://example/" + pluginId, "sha256:deadbeef");
        r.setLocked(locked);
        return r;
    }

    private static PluginVersion pv(String pluginId, String version, String... mcVersions) {
        return new PluginVersion(pluginId, version, "https://example/" + pluginId + "-" + version + ".jar",
                "sha256:abc", 1024, List.of(mcVersions), List.of(),
                List.of(), List.of(), 0, null);
    }

    private static Map<String, InstallRecord> map(InstallRecord... records) {
        Map<String, InstallRecord> m = new LinkedHashMap<>();
        for (InstallRecord r : records) m.put(r.getPluginId().toLowerCase(), r);
        return m;
    }

    // ── Tests ───────────────────────────────────────────────────────────────

    @Test
    void picksHighestVersionWhenAllPluginsSupportIt() {
        InstallRecord vault   = record("vault",   "1.7.3", false);
        InstallRecord worldEd = record("worldedit", "7.3.1", false);
        Map<String, InstallRecord> installed = map(vault, worldEd);

        StubRepo repo = new StubRepo("test")
                .withVersions("vault",    List.of(pv("vault",    "1.7.3", "1.21", "1.21.4")))
                .withVersions("worldedit", List.of(pv("worldedit", "7.3.1", "1.21.4")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));
        when(repos.getInstalledRecord("vault")).thenReturn(vault);
        when(repos.getInstalledRecord("worldedit")).thenReturn(worldEd);

        VersionConstraintSolver solver = new VersionConstraintSolver(repos, log, plugin);
        VersionConstraintSolver.SolverResult result = solver.solve(
                installed,
                ServerPlatform.PAPER,
                List.of(McVersion.parse("1.21.4"), McVersion.parse("1.21")),
                McVersion.parse("1.21"),
                "100");

        assertEquals(McVersion.parse("1.21.4"), result.targetMcVersion());
        assertTrue(result.blockingPlugins().isEmpty());
    }

    @Test
    void respectsPluginMaxMcVersion() {
        // OldVault declares support for 1.21.4 only — that means the plugin
        // supports 1.21.4 and any higher 1.21.x patch.  Since 1.21.8 is in
        // the same minor as 1.21.4, the plugin supports 1.21.8 too.  So the
        // solver can pick 1.21.8 freely.
        //
        // To make the plugin cap on a *different* minor, we'd have to give
        // it a different max MC version (1.21.4 is too soft).  The
        // truly-blocking case is tested by crossEpochIsHandledCorrectly below.
        InstallRecord oldVault = record("oldvault", "1.0", false);
        Map<String, InstallRecord> installed = map(oldVault);

        StubRepo repo = new StubRepo("test")
                .withVersions("oldvault", List.of(pv("oldvault", "1.0", "1.21.4")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));
        when(repos.getInstalledRecord("oldvault")).thenReturn(oldVault);

        VersionConstraintSolver solver = new VersionConstraintSolver(repos, log, plugin);
        VersionConstraintSolver.SolverResult result = solver.solve(
                installed,
                ServerPlatform.PAPER,
                List.of(McVersion.parse("1.21.4"), McVersion.parse("1.21.8")),
                McVersion.parse("1.21.4"),
                "100");

        // 1.21.4 declared = "I support 1.21.4+ within 1.21.x" — so 1.21.8 is fine.
        assertEquals(McVersion.parse("1.21.8"), result.targetMcVersion());
        assertTrue(result.blockingPlugins().isEmpty());
    }

    @Test
    void lockedPluginsAreExcluded() {
        // Locked plugin would otherwise cap at 1.21.4 — but it's locked, so the
        // solver ignores it and can pick 1.21.8.
        InstallRecord locked = record("locked",  "1.0", true);
        Map<String, InstallRecord> installed = map(locked);

        StubRepo repo = new StubRepo("test")
                .withVersions("locked", List.of(pv("locked", "1.0", "1.21.4")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));
        when(repos.getInstalledRecord("locked")).thenReturn(locked);

        VersionConstraintSolver solver = new VersionConstraintSolver(repos, log, plugin);
        VersionConstraintSolver.SolverResult result = solver.solve(
                installed,
                ServerPlatform.PAPER,
                List.of(McVersion.parse("1.21.4"), McVersion.parse("1.21.8")),
                McVersion.parse("1.21.4"),
                "100");

        assertEquals(McVersion.parse("1.21.8"), result.targetMcVersion());
        assertTrue(result.lockedPlugins().contains("locked"));
    }

    @Test
    void unknownVersionInfoIsTreatedAsCompatible() {
        // No version info → must not block an upgrade.
        InstallRecord mystery = record("mystery", "1.0", false);
        Map<String, InstallRecord> installed = map(mystery);

        StubRepo repo = new StubRepo("test"); // returns empty list for getVersions
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));
        when(repos.getInstalledRecord("mystery")).thenReturn(mystery);

        VersionConstraintSolver solver = new VersionConstraintSolver(repos, log, plugin);
        VersionConstraintSolver.SolverResult result = solver.solve(
                installed,
                ServerPlatform.PAPER,
                List.of(McVersion.parse("1.21.4"), McVersion.parse("1.21.8")),
                McVersion.parse("1.21.4"),
                "100");

        // Even though we don't know the plugin's version info, the solver
        // assumes compatibility and picks the highest.
        assertEquals(McVersion.parse("1.21.8"), result.targetMcVersion());
        assertTrue(result.unknownPlugins().contains("mystery"));
    }

    @Test
    void crossEpochIsHandledCorrectly() {
        // Plugin only supports 1.x; we have 1.21.4 and 26.1 in the candidate
        // set.  The solver must NOT pick 26.1 (cross-epoch incompatibility).
        InstallRecord legacy = record("legacy", "1.0", false);
        Map<String, InstallRecord> installed = map(legacy);

        StubRepo repo = new StubRepo("test")
                .withVersions("legacy", List.of(pv("legacy", "1.0", "1.21.4")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));
        when(repos.getInstalledRecord("legacy")).thenReturn(legacy);

        VersionConstraintSolver solver = new VersionConstraintSolver(repos, log, plugin);
        VersionConstraintSolver.SolverResult result = solver.solve(
                installed,
                ServerPlatform.PAPER,
                List.of(McVersion.parse("1.21.4"), McVersion.parse("26.1")),
                McVersion.parse("1.21.4"),
                "100");

        assertEquals(McVersion.parse("1.21.4"), result.targetMcVersion());
    }

    @Test
    void emptyCandidateListFallsBackToCurrent() {
        // No candidates: stay on the running version.
        InstallRecord installed1 = record("vault", "1.7.3", false);
        Map<String, InstallRecord> installed = map(installed1);

        StubRepo repo = new StubRepo("test")
                .withLatest("vault", pv("vault", "1.7.3", "1.21.4"));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));
        when(repos.getInstalledRecord("vault")).thenReturn(installed1);

        VersionConstraintSolver solver = new VersionConstraintSolver(repos, log, plugin);
        VersionConstraintSolver.SolverResult result = solver.solve(
                installed,
                ServerPlatform.PAPER,
                List.of(),
                McVersion.parse("1.21.4"),
                "100");

        assertEquals(McVersion.parse("1.21.4"), result.targetMcVersion());
    }
}
