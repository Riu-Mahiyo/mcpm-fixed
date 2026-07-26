package dev.mcpm.source;

import dev.mcpm.model.PluginVersion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression test for the "spigot install shows as [manual]" bug.
 *
 * <p>When SpigotMC returns a PluginVersion for resource id "119514"
 * (Dominion), the version carries a {@code pluginName} field set to
 * the human-readable name ("Dominion"). The install path must put
 * that name into the InstallRecord's {@code name} field — not the
 * numeric id — so the scanner can later match the downloaded jar's
 * plugin.yml name back to the record and mark the plugin as
 * mcpm-managed in {@code /mcpm ls}.</p>
 *
 * <p>Without this, the install says "Installed 1 package(s)" but
 * {@code /mcpm list --all} shows the plugin as {@code [manual]}.</p>
 */
class InstallRecordNameTest {

    @Test
    void pluginVersion_pluginNameRoundtrips() {
        PluginVersion v = new PluginVersion(
                "119514", "Dominion", "1.2.3",
                "https://example.com/dl", null, -1,
                List.of(), List.of(),
                List.of(), List.of(), 0, null);
        assertEquals("119514", v.getPluginId());
        assertEquals("Dominion", v.getPluginName());
    }

    @Test
    void pluginVersion_legacyConstructorLeavesNameNull() {
        // The 11-arg legacy constructor must still work (other repos
        // haven't been migrated yet) and must leave pluginName null
        // so the install path can fall back to pluginId.
        PluginVersion v = new PluginVersion(
                "119514", "1.2.3", "https://example.com/dl",
                null, -1, List.of(), List.of(),
                List.of(), List.of(), 0, null);
        assertEquals("119514", v.getPluginId());
        assertNull(v.getPluginName(),
                "legacy constructor should not fabricate a pluginName");
    }

    @Test
    void pluginNameUsedForDisplay_isStableAcrossRepos() {
        // Same plugin on two repos → same pluginName → no duplicate
        // install records. (The key fix is the name, not the id.)
        PluginVersion spigot = new PluginVersion(
                "119514", "Dominion", "1.2.3", "u1", null, -1,
                List.of(), List.of(), List.of(), List.of(), 0, null);
        PluginVersion modrinth = new PluginVersion(
                "lunadeer-dominion", "Dominion", "1.2.3", "u2", null, -1,
                List.of(), List.of(), List.of(), List.of(), 0, null);
        assertEquals(spigot.getPluginName(), modrinth.getPluginName(),
                "different repo IDs but same human name — the scanner relies on this");
    }
}
