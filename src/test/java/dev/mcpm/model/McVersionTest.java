package dev.mcpm.util;

import dev.mcpm.model.McVersion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * JUnit-5 unit tests for {@link McVersion}.
 *
 * <p>Two Epochs must sort correctly relative to each other (Epoch 2 wins
 * always) and within each Epoch the version-segment ordering must be
 * purely numeric — never lexicographic.</p>
 */
class McVersionTest {

    // ── Epoch 1 (legacy 1.x) ───────────────────────────────────────────────

    @Test
    void onePointTenBeatsOnePointNine() {
        assertTrue(McVersion.parse("1.10").isNewerThan(McVersion.parse("1.9")));
        assertTrue(McVersion.parse("1.10").isNewerThan(McVersion.parse("1.9.9")));
    }

    @Test
    void patchBeatsMinorLowerInSameMinor() {
        // 1.21.4 > 1.21.3, 1.21.10 > 1.21.9
        assertTrue(McVersion.parse("1.21.4").isNewerThan(McVersion.parse("1.21.3")));
        assertTrue(McVersion.parse("1.21.11").isNewerThan(McVersion.parse("1.21.4")));
    }

    @Test
    void bukkitApiVersionIsRecognised() {
        // "1.21.4-R0.1-SNAPSHOT" is the canonical Paper/Bukkit API version
        // string.  It must parse to 1.21.4, not ZERO.
        McVersion v = McVersion.parse("1.21.4-R0.1-SNAPSHOT");
        assertFalse(v.equals(McVersion.ZERO));
        assertEquals(0, v.compareTo(McVersion.parse("1.21.4")));
    }

    // ── Epoch 2 (year-based 26.x) ──────────────────────────────────────────

    @Test
    void yearBasedDrops() {
        // 26.1 < 26.2, 26.1 < 26.1.1 (hotfix newer than drop), 27.1 > 26.4
        assertTrue(McVersion.parse("26.1.1").isNewerThan(McVersion.parse("26.1")));
        assertTrue(McVersion.parse("26.2").isNewerThan(McVersion.parse("26.1.1")));
        assertTrue(McVersion.parse("27.1").isNewerThan(McVersion.parse("26.4")));
    }

    // ── Cross-epoch ────────────────────────────────────────────────────────

    @Test
    void epochTwoAlwaysBeatsEpochOne() {
        // Every year-based version is newer than every 1.x version.
        assertTrue(McVersion.parse("26.1").isNewerThan(McVersion.parse("1.21.11")));
        assertTrue(McVersion.parse("26.1").isNewerThan(McVersion.parse("9.9.9")));
    }

    @Test
    void crossEpochIsNotCompatible() {
        // A plugin declaring "26.1" support is NOT considered compatible
        // with a 1.21.x server (cross-epoch is always a hard break).
        assertFalse(McVersion.parse("1.21.4").isCompatibleWithDeclared(McVersion.parse("26.1")));
        assertFalse(McVersion.parse("26.1").isCompatibleWithDeclared(McVersion.parse("1.21.4")));
    }

    // ── Snapshot / pre-release rejection ───────────────────────────────────

    @Test
    void snapshotsParseToZero() {
        // Old weekly snapshots and new (epoch 2) snapshot markers must be
        // rejected so they don't pollute the version set.
        assertTrue(McVersion.parse("25w41a").equals(McVersion.ZERO));
        assertTrue(McVersion.parse("26.1-snapshot-3").equals(McVersion.ZERO));
        assertTrue(McVersion.parse("1.21-pre1").equals(McVersion.ZERO));
        assertTrue(McVersion.parse("1.20-rc2").equals(McVersion.ZERO));
    }

    // ── isCompatibleWithDeclared semantics ─────────────────────────────────

    @Test
    void minorWildcardCoversAllPatches() {
        // "1.21" as a declaration means "any 1.21.x".
        assertTrue(McVersion.parse("1.21.4").isCompatibleWithDeclared(McVersion.parse("1.21")));
        assertTrue(McVersion.parse("1.21.99").isCompatibleWithDeclared(McVersion.parse("1.21")));
    }

    @Test
    void exactPatchIsExactMatch() {
        // "1.21.4" declared means "1.21.4 and above within 1.21.x".
        assertTrue(McVersion.parse("1.21.4").isCompatibleWithDeclared(McVersion.parse("1.21.4")));
        assertTrue(McVersion.parse("1.21.8").isCompatibleWithDeclared(McVersion.parse("1.21.4")));
        // But not older patch in the same minor.
        assertFalse(McVersion.parse("1.21.3").isCompatibleWithDeclared(McVersion.parse("1.21.4")));
    }

    @Test
    void differentMinorIsNotCompatible() {
        // Declaring "1.21" support does not cover 1.22.x.
        assertFalse(McVersion.parse("1.22").isCompatibleWithDeclared(McVersion.parse("1.21")));
    }

    @Test
    void dropWildcardCoversAllHotfixes() {
        // "26.1" declared means any 26.1.x hotfix.
        assertTrue(McVersion.parse("26.1.1").isCompatibleWithDeclared(McVersion.parse("26.1")));
        assertTrue(McVersion.parse("26.1.99").isCompatibleWithDeclared(McVersion.parse("26.1")));
    }

    // ── Canonical formatting ───────────────────────────────────────────────

    @Test
    void canonicalDropsTrailingZeroPatch() {
        // 1.21 → "1.21" (not "1.21.0"), 1.21.4 → "1.21.4".
        assertEquals("1.21",  McVersion.parse("1.21").canonical());
        assertEquals("1.21.4", McVersion.parse("1.21.4").canonical());
    }

    @Test
    void canonicalPreservesHotfix() {
        // 26.1.1 must keep the .1.
        assertEquals("26.1.1", McVersion.parse("26.1.1").canonical());
    }
}
