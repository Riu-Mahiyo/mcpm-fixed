package dev.mcpm.resolver;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.McVersion;
import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.source.PluginRepository;
import dev.mcpm.source.RepositoryManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link TargetVersionSolver}.
 *
 * <p>Unlike {@link VersionConstraintSolver} (which picks a target MC version
 * automatically), this solver takes a fixed target and produces a per-plugin
 * transition plan. The cases that matter:</p>
 * <ul>
 *   <li>All plugins have a compatible release at the target → all transitionable</li>
 *   <li>Some plugins cap below the target → those become blocking</li>
 *   <li>Plugins with no version info → treated as compatible (unknown list)</li>
 *   <li>Locked plugins → excluded (recorded in locked list)</li>
 *   <li>Same version for plugin and target → recorded as "unchanged"</li>
 * </ul>
 */
class TargetVersionSolverTest {

    private RepositoryManager repos;
    private McpmPlugin plugin;
    private TargetVersionSolver solver;

    /** Same stub as VersionConstraintSolverTest: in-memory, deterministic. */
    private static class StubRepo implements PluginRepository {
        private final String id;
        private final Map<String, List<PluginVersion>> versionsByPlugin = new LinkedHashMap<>();
        StubRepo(String id) { this.id = id; }
        StubRepo withVersions(String pluginId, List<PluginVersion> vs) {
            versionsByPlugin.put(pluginId, vs);
            return this;
        }

        @Override public String  getId() { return id; }
        @Override public String  getDisplayName() { return id; }
        @Override public boolean isTrusted() { return true; }
        @Override public boolean isAvailable() { return true; }
        @Override public PluginEntry getPlugin(String id) { return null; }
        @Override
        public List<PluginEntry> search(String k, ServerPlatform p, int l) { return List.of(); }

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
            List<PluginVersion> all = versionsByPlugin.get(pluginId);
            if (all == null || all.isEmpty()) return null;
            return all.get(0);
        }

        @Override
        public java.io.File download(PluginVersion v, java.io.File dest) { return dest; }
    }

    @BeforeEach
    void setUp() {
        plugin = mock(McpmPlugin.class);
        repos  = mock(RepositoryManager.class);
        when(repos.getAll()).thenReturn((Collection) List.of());
        // The solver doesn't reach into plugin.getCoreUpdater() so we don't
        // need to mock that here.
        solver = new TargetVersionSolver(repos, java.util.logging.Logger.getLogger("test"), plugin);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static InstallRecord record(String id, String version, boolean locked) {
        InstallRecord r = new InstallRecord(id, id, version, "test", id + ".jar",
                "https://example/" + id, "sha256:deadbeef");
        r.setLocked(locked);
        return r;
    }

    private static PluginVersion pv(String id, String version, String... mcVersions) {
        return new PluginVersion(id, version, "https://example/" + id + "-" + version + ".jar",
                "sha256:abc", 1024, List.of(mcVersions), List.of(),
                List.of(), List.of(), 0, null);
    }

    private static Map<String, InstallRecord> mapOf(InstallRecord... rs) {
        Map<String, InstallRecord> m = new LinkedHashMap<>();
        for (InstallRecord r : rs) m.put(r.getPluginId().toLowerCase(), r);
        return m;
    }

    // ── Tests ───────────────────────────────────────────────────────────────

    @Test
    void allPluginsTransitionableAtTarget() {
        InstallRecord vault   = record("vault",   "1.7.3", false);
        InstallRecord worldEd = record("worldedit", "7.3.1", false);
        Map<String, InstallRecord> installed = mapOf(vault, worldEd);

        StubRepo repo = new StubRepo("test")
                .withVersions("vault",    List.of(pv("vault", "1.7.3", "1.21.4"),
                                                    pv("vault", "1.8.0", "1.21.4")))
                .withVersions("worldedit", List.of(pv("worldedit", "7.3.1", "1.21.4"),
                                                    pv("worldedit", "7.4.0", "1.21.4")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));

        TargetVersionSolver.TransitionAnalysis a = solver.analyse(
                installed, ServerPlatform.PAPER,
                McVersion.parse("1.21.4"),
                McVersion.parse("1.21"));

        assertEquals(2, a.transitionable().size());
        assertTrue(a.blocking().isEmpty());
        // Both plugins get the highest available version that supports 1.21.4.
        assertTrue(a.transitionable().stream().anyMatch(p -> "vault".equals(p.pluginName()) && "1.8.0".equals(p.newVersion())));
        assertTrue(a.transitionable().stream().anyMatch(p -> "worldedit".equals(p.pluginName()) && "7.4.0".equals(p.newVersion())));
    }

    @Test
    void blockingPluginsAreSeparated() {
        // legacyVault only supports 1.21 (no patches). When we ask for 1.21.4
        // it has no compatible release — the cap is at 1.21 (no patch), but
        // a different minor is needed.  Setting the declared cap to "1.20"
        // forces a true blocking scenario: 1.21.4 is in a different minor
        // from 1.20, so the plugin does NOT support 1.21.4.
        InstallRecord legacy = record("legacyvault", "1.0", false);
        Map<String, InstallRecord> installed = mapOf(legacy);

        StubRepo repo = new StubRepo("test")
                .withVersions("legacyvault",
                        List.of(pv("legacyvault", "1.0", "1.20")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));

        TargetVersionSolver.TransitionAnalysis a = solver.analyse(
                installed, ServerPlatform.PAPER,
                McVersion.parse("1.21.4"),
                McVersion.parse("1.20.6"));

        assertTrue(a.transitionable().isEmpty());
        assertEquals(1, a.blocking().size());
        assertEquals("legacyvault", a.blocking().get(0).pluginName());
        assertEquals(McVersion.parse("1.20"), a.blocking().get(0).maxSupportedMcVersion());
    }

    @Test
    void lockedPluginsAreExcluded() {
        InstallRecord locked = record("locked", "1.0", true);
        Map<String, InstallRecord> installed = mapOf(locked);

        StubRepo repo = new StubRepo("test")
                .withVersions("locked", List.of(pv("locked", "1.0", "1.21.4")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));

        TargetVersionSolver.TransitionAnalysis a = solver.analyse(
                installed, ServerPlatform.PAPER,
                McVersion.parse("1.21.4"),
                McVersion.parse("1.21"));

        assertTrue(a.transitionable().isEmpty());
        assertTrue(a.blocking().isEmpty());
        assertEquals(List.of("locked"), a.locked());
    }

    @Test
    void unknownVersionInfoIsTreatedAsCompatible() {
        // No versions published at all → plugin ends up in "unknown", not
        // "blocking". Solver assumes compatibility.
        InstallRecord mystery = record("mystery", "1.0", false);
        Map<String, InstallRecord> installed = mapOf(mystery);

        StubRepo repo = new StubRepo("test");
        // Note: NOT calling withVersions() → getVersions() returns empty.
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));

        TargetVersionSolver.TransitionAnalysis a = solver.analyse(
                installed, ServerPlatform.PAPER,
                McVersion.parse("1.21.4"),
                McVersion.parse("1.21"));

        assertTrue(a.transitionable().isEmpty());
        assertTrue(a.blocking().isEmpty());
        assertEquals(List.of("mystery"), a.unknown());
    }

    @Test
    void sameVersionIsMarkedUnchanged() {
        // Plugin is already at the right version for the target MC. The
        // plan should still include it (so the caller can re-write records
        // consistently) but flag it as "unchanged" so the user sees a
        // "(no change)" line in the output.
        InstallRecord current = record("current", "2.0.0", false);
        Map<String, InstallRecord> installed = mapOf(current);

        StubRepo repo = new StubRepo("test")
                .withVersions("current", List.of(pv("current", "2.0.0", "1.21.4")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));

        TargetVersionSolver.TransitionAnalysis a = solver.analyse(
                installed, ServerPlatform.PAPER,
                McVersion.parse("1.21.4"),
                McVersion.parse("1.21"));

        assertEquals(1, a.transitionable().size());
        assertTrue(a.transitionable().get(0).versionUnchanged());
        assertEquals("2.0.0", a.transitionable().get(0).newVersion());
    }

    @Test
    void mixedCompatibleAndBlocking() {
        // vault is fine at 1.21.8; legacy only supports 1.20.x so it cannot
        // transition to 1.21.8.
        InstallRecord vault   = record("vault",   "1.7.3", false);
        InstallRecord legacy  = record("legacy",   "1.0",   false);
        Map<String, InstallRecord> installed = mapOf(vault, legacy);

        StubRepo repo = new StubRepo("test")
                .withVersions("vault",  List.of(pv("vault", "1.8.0", "1.21.8")))
                .withVersions("legacy", List.of(pv("legacy", "1.0",   "1.20")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));

        TargetVersionSolver.TransitionAnalysis a = solver.analyse(
                installed, ServerPlatform.PAPER,
                McVersion.parse("1.21.8"),
                McVersion.parse("1.20.6"));

        assertEquals(1, a.transitionable().size());
        assertEquals("vault", a.transitionable().get(0).pluginName());
        assertEquals(1, a.blocking().size());
        assertEquals("legacy", a.blocking().get(0).pluginName());
    }

    @Test
    void downgradeDirectionIsFlagged() {
        // When target < current, the analysis must report isDowngrade = true
        // so the caller can render the right heading.
        InstallRecord v = record("vault", "1.8.0", false);
        Map<String, InstallRecord> installed = mapOf(v);

        StubRepo repo = new StubRepo("test")
                .withVersions("vault", List.of(pv("vault", "1.7.3", "1.21.4")));
        when(repos.getAll()).thenReturn((Collection) List.of(repo));
        when(repos.get("test")).thenReturn(Optional.of(repo));

        TargetVersionSolver.TransitionAnalysis a = solver.analyse(
                installed, ServerPlatform.PAPER,
                McVersion.parse("1.21.4"),
                McVersion.parse("1.21.8"));

        assertTrue(a.isDowngrade());
        assertEquals(1, a.transitionable().size());
        assertEquals("1.7.3", a.transitionable().get(0).newVersion());
    }
}
