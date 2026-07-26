package dev.mcpm.core;

import dev.mcpm.model.McVersion;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.source.PluginRepository;
import dev.mcpm.source.RepositoryManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link CompatibilityChecker}.
 *
 * <p>The checker asks each plugin's repo for a list of versions and
 * looks for at least one that supports the target MC version. We
 * exercise the three buckets (compatible / incompatible / unknown)
 * and the cross-repo dispatch.</p>
 */
class CompatibilityCheckerTest {

    private RepositoryManager repos;
    private CompatibilityChecker checker;
    private PluginRepository modrinth;
    private PluginRepository spigotmc;

    @BeforeEach
    void setUp() {
        repos = mock(RepositoryManager.class);
        modrinth = mock(PluginRepository.class);
        spigotmc = mock(PluginRepository.class);
        when(repos.get("modrinth")).thenReturn(Optional.of(modrinth));
        when(repos.get("spigotmc")).thenReturn(Optional.of(spigotmc));
        checker = new CompatibilityChecker(repos, Logger.getLogger("test"));
    }

    private ScannedPlugin scanned(String id, String source) {
        ScannedPlugin sp = new ScannedPlugin();
        sp.setId(id);
        sp.setDisplayName(id);
        sp.setSource(source);
        return sp;
    }

    private PluginVersion version(String mcVersions) {
        return new PluginVersion(
                "p", null, "1.0.0", "u", null, -1,
                List.of(mcVersions.split(",")), List.of(),
                List.of(), List.of(), 0, null);
    }

    @Test
    void pluginWithCompatibleVersion_isCompatible() {
        when(modrinth.getVersions(eq("vault"), any(), eq("1.21.4")))
                .thenReturn(List.of(version("1.21,1.21.4")));
        ScannedPlugin sp = scanned("vault", "modrinth");
        CompatibilityChecker.Result r = checker.check(List.of(sp), McVersion.parse("1.21.4"));
        assertEquals(1, r.compatible.size());
        assertTrue(r.incompatible.isEmpty());
        assertTrue(r.unknown.isEmpty());
    }

    @Test
    void pluginWithNoSupportingVersion_isIncompatible() {
        when(modrinth.getVersions(eq("legacy"), any(), eq("1.21.4")))
                .thenReturn(List.of(version("1.16,1.18")));
        ScannedPlugin sp = scanned("legacy", "modrinth");
        CompatibilityChecker.Result r = checker.check(List.of(sp), McVersion.parse("1.21.4"));
        assertEquals(0, r.compatible.size());
        assertEquals(1, r.incompatible.size());
        assertEquals("legacy", r.incompatible.get(0).plugin.getId());
        assertTrue(r.incompatible.get(0).reason.contains("modrinth"));
    }

    @Test
    void pluginWithNoVersions_isIncompatible() {
        when(modrinth.getVersions(any(), any(), any())).thenReturn(List.of());
        ScannedPlugin sp = scanned("ghost", "modrinth");
        CompatibilityChecker.Result r = checker.check(List.of(sp), McVersion.parse("1.21.4"));
        assertEquals(1, r.incompatible.size());
    }

    @Test
    void pluginWithoutSource_isUnknown() {
        ScannedPlugin sp = scanned("manual", "");   // no source
        CompatibilityChecker.Result r = checker.check(List.of(sp), McVersion.parse("1.21.4"));
        assertEquals(1, r.unknown.size());
        verify(modrinth, never()).getVersions(any(), any(), any());
    }

    @Test
    void pluginWithUnknownSource_isUnknown() {
        when(repos.get("github")).thenReturn(Optional.empty());
        ScannedPlugin sp = scanned("anything", "github");
        CompatibilityChecker.Result r = checker.check(List.of(sp), McVersion.parse("1.21.4"));
        assertEquals(1, r.unknown.size());
    }

    @Test
    void pluginWithoutId_isUnknown() {
        ScannedPlugin sp = scanned("anything", "modrinth");
        sp.setId(null);
        CompatibilityChecker.Result r = checker.check(List.of(sp), McVersion.parse("1.21.4"));
        assertEquals(1, r.unknown.size());
    }

    @Test
    void repoFailureIsTreatedAsUnknownNotCrash() {
        when(modrinth.getVersions(any(), any(), any()))
                .thenThrow(new RuntimeException("network down"));
        ScannedPlugin sp = scanned("vault", "modrinth");
        // Should NOT throw — the whole check has to keep going.
        CompatibilityChecker.Result r = checker.check(List.of(sp), McVersion.parse("1.21.4"));
        assertEquals(1, r.unknown.size());
    }

    @Test
    void mixedBatchPartitionsCorrectly() {
        when(modrinth.getVersions(eq("a"), any(), any()))
                .thenReturn(List.of(version("1.21.4")));
        when(spigotmc.getVersions(eq("b"), any(), any()))
                .thenReturn(List.of(version("1.16")));
        when(modrinth.getVersions(eq("c"), any(), any()))
                .thenThrow(new RuntimeException("oops"));

        ScannedPlugin a = scanned("a", "modrinth");
        ScannedPlugin b = scanned("b", "spigotmc");
        ScannedPlugin c = scanned("c", "modrinth");
        ScannedPlugin d = scanned("d", "");          // unknown

        CompatibilityChecker.Result r = checker.check(List.of(a, b, c, d),
                McVersion.parse("1.21.4"));
        assertEquals(1, r.compatible.size());
        assertEquals("a", r.compatible.get(0).getId());
        assertEquals(1, r.incompatible.size());
        assertEquals("b", r.incompatible.get(0).plugin.getId());
        assertEquals(2, r.unknown.size());
    }

    @Test
    void cacheHitsRepoOnceForRepeatedCheck() {
        when(modrinth.getVersions(eq("vault"), any(), eq("1.21.4")))
                .thenReturn(List.of(version("1.21,1.21.4")));
        ScannedPlugin sp = scanned("vault", "modrinth");

        // Two consecutive checks against the same target — the second
        // should hit the cache and NOT call the repo again.
        checker.check(List.of(sp), McVersion.parse("1.21.4"));
        checker.check(List.of(sp), McVersion.parse("1.21.4"));

        verify(modrinth, times(1)).getVersions(eq("vault"), any(), eq("1.21.4"));
    }

    @Test
    void differentTargetsAreSeparateCacheKeys() {
        when(modrinth.getVersions(eq("vault"), any(), eq("1.21.4")))
                .thenReturn(List.of(version("1.21,1.21.4")));
        when(modrinth.getVersions(eq("vault"), any(), eq("1.20")))
                .thenReturn(List.of(version("1.20")));

        ScannedPlugin sp = scanned("vault", "modrinth");
        checker.check(List.of(sp), McVersion.parse("1.21.4"));
        checker.check(List.of(sp), McVersion.parse("1.20"));

        // Two different targets → two repo calls; the cache only
        // dedupes on (pluginId, repoId, mcVersion).
        verify(modrinth, times(1)).getVersions(eq("vault"), any(), eq("1.21.4"));
        verify(modrinth, times(1)).getVersions(eq("vault"), any(), eq("1.20"));
    }

    @Test
    void clearCache_forcesReFetch() {
        when(modrinth.getVersions(eq("vault"), any(), any()))
                .thenReturn(List.of(version("1.21.4")));
        ScannedPlugin sp = scanned("vault", "modrinth");
        checker.check(List.of(sp), McVersion.parse("1.21.4"));
        checker.clearCache();
        checker.check(List.of(sp), McVersion.parse("1.21.4"));
        verify(modrinth, times(2)).getVersions(eq("vault"), any(), any());
    }
}
