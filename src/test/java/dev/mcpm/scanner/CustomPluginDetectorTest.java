package dev.mcpm.scanner;

import dev.mcpm.model.PluginEntry;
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
 * Unit tests for {@link CustomPluginDetector}.
 *
 * <p>The detector is conservative: a plugin is "custom" only when
 * both SpigotMC and Modrinth return no exact-name match. Operator
 * overrides (markNotCustom) take precedence over the heuristic.</p>
 */
class CustomPluginDetectorTest {

    private RepositoryManager repos;
    private PluginRepository spigotmc;
    private PluginRepository modrinth;
    private CustomPluginDetector det;

    @BeforeEach
    void setUp() {
        repos = mock(RepositoryManager.class);
        spigotmc = mock(PluginRepository.class);
        modrinth = mock(PluginRepository.class);
        when(repos.get("spigotmc")).thenReturn(Optional.of(spigotmc));
        when(repos.get("modrinth")).thenReturn(Optional.of(modrinth));
        det = new CustomPluginDetector(repos, Logger.getLogger("test"));
    }

    private ScannedPlugin scanned(String id, String name) {
        ScannedPlugin sp = new ScannedPlugin();
        sp.setId(id);
        sp.setDisplayName(name);
        return sp;
    }

    private PluginEntry entry(String name) {
        PluginEntry e = mock(PluginEntry.class);
        when(e.getName()).thenReturn(name);
        return e;
    }

    @Test
    void exactMatchOnSpigotmc_isNotCustom() {
        // Pre-build mock entries so stub args don't reference them
        // mid-stubbing (Mockito doesn't allow nested stubbing).
        PluginEntry match = entry("Vault");
        PluginEntry other = entry("Vault++");
        when(spigotmc.search(eq("Vault"), any(), anyInt()))
                .thenReturn(List.of(match, other));
        ScannedPlugin sp = scanned("vault", "Vault");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        assertFalse(d.isCustom());
        assertTrue(d.reason().contains("spigotmc"));
    }

    @Test
    void exactMatchOnModrinth_isNotCustom() {
        when(spigotmc.search(any(), any(), anyInt())).thenReturn(List.of());
        PluginEntry match = entry("Vault");
        when(modrinth.search(eq("Vault"), any(), anyInt()))
                .thenReturn(List.of(match));
        ScannedPlugin sp = scanned("vault", "Vault");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        assertFalse(d.isCustom());
        assertTrue(d.reason().contains("modrinth"));
    }

    @Test
    void noMatchOnEitherRepo_isCustom() {
        when(spigotmc.search(any(), any(), anyInt())).thenReturn(List.of());
        when(modrinth.search(any(), any(), anyInt())).thenReturn(List.of());
        ScannedPlugin sp = scanned("myplugin", "MyAwesomePlugin");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        assertTrue(d.isCustom());
        assertTrue(d.reason().contains("no exact-name match"));
    }

    @Test
    void partialMatchDoesNotCount_isCustom() {
        PluginEntry near1 = entry("Dominion++");
        PluginEntry near2 = entry("Dominion Pro");
        when(spigotmc.search(eq("Dominion"), any(), anyInt()))
                .thenReturn(List.of(near1, near2));
        when(modrinth.search(eq("Dominion"), any(), anyInt())).thenReturn(List.of());
        ScannedPlugin sp = scanned("dominion", "Dominion");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        // The detector only accepts exact-name match; near-misses
        // are not enough to call it public.
        assertTrue(d.isCustom(),
                "partial matches should not defeat the 'custom' verdict");
    }

    @Test
    void mcpmManaged_isNotCustom() {
        ScannedPlugin sp = scanned("vault", "Vault");
        sp.setSource("modrinth");
        // We don't even need to call the repos for mcpm-managed plugins.
        CustomPluginDetector.Decision d = det.evaluate(sp);
        assertFalse(d.isCustom());
        assertTrue(d.reason().contains("mcpm-managed"));
        verifyNoInteractions(spigotmc, modrinth);
    }

    @Test
    void notCustomOverrideBeatsHeuristic() {
        // Heuristic would say "custom" (no match), but the operator
        // marked it as public, so the override wins.
        when(spigotmc.search(any(), any(), anyInt())).thenReturn(List.of());
        when(modrinth.search(any(), any(), anyInt())).thenReturn(List.of());
        ScannedPlugin sp = scanned("internal", "Internal");
        det.markNotCustom("internal");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        assertFalse(d.isCustom());
        assertTrue(d.reason().contains("operator-marked"));
    }

    @Test
    void notCustomOverrideCanBeUndone() {
        when(spigotmc.search(any(), any(), anyInt())).thenReturn(List.of());
        when(modrinth.search(any(), any(), anyInt())).thenReturn(List.of());
        ScannedPlugin sp = scanned("internal", "Internal");
        det.markNotCustom("internal");
        det.unmarkNotCustom("internal");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        assertTrue(d.isCustom());
    }

    @Test
    void blankDisplayName_isNotCustom() {
        ScannedPlugin sp = scanned("id", "");
        assertFalse(det.evaluate(sp).isCustom());
    }

    @Test
    void repoFailureTreatedAsNoMatch() {
        when(spigotmc.search(any(), any(), anyInt()))
                .thenThrow(new RuntimeException("network down"));
        when(modrinth.search(any(), any(), anyInt())).thenReturn(List.of());
        ScannedPlugin sp = scanned("x", "XPlugin");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        // Even with one repo failing, the other repo decides. Both
        // empty here → custom.
        assertTrue(d.isCustom());
    }

    @Test
    void markCustomOverridesHeuristic() {
        // A plugin whose name DOES match on SpigotMC — the heuristic
        // would call it public, but the operator knows it's a private
        // fork and overrides the verdict.
        PluginEntry match = entry("Vault");
        when(spigotmc.search(eq("Vault"), any(), anyInt()))
                .thenReturn(List.of(match));
        ScannedPlugin sp = scanned("vault", "Vault");
        det.markCustom("vault");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        assertTrue(d.isCustom());
        assertTrue(d.reason().contains("operator-marked as custom"));
    }

    @Test
    void unmarkCustomRestoresHeuristic() {
        PluginEntry match = entry("Vault");
        when(spigotmc.search(eq("Vault"), any(), anyInt()))
                .thenReturn(List.of(match));
        ScannedPlugin sp = scanned("vault", "Vault");
        det.markCustom("vault");
        det.unmarkCustom("vault");
        CustomPluginDetector.Decision d = det.evaluate(sp);
        // Without the custom mark, the heuristic sees the public match.
        assertFalse(d.isCustom());
    }
}
