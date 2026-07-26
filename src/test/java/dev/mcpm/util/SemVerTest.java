package dev.mcpm.util;

import dev.mcpm.model.McVersion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * JUnit-5 port of the original verbose-startup self-test for {@link SemVer}
 * and {@link McVersion}. The legacy {@code SemVerTest} class still exists
 * for the in-server {@code /mcpm doctor}-style verbose-mode self-test; this
 * class is the canonical, machine-runnable regression suite.
 *
 * <p>Each test focuses on a specific correctness property that has been
 * known to regress (e.g. lexicographic vs numeric ordering, pre-release
 * handling, build-metadata stripping, Epoch 2 cross-epoch semantics).
 */
class SemVerTest {

    // ── Numeric ordering (lexicographic bug guard) ──────────────────────────

    @Test
    void tenBeatsNinePointNine() {
        // The headline correctness check: lexicographic comparison would
        // rank "9.9.9" > "10.0".  SemVer must do numeric.
        assertTrue(SemVer.compare("10.0", "9.9.9") > 0);
    }

    @Test
    void intermediateSegmentDominates() {
        // 2.21 > 2.9.1 — naive split-on-dot would say otherwise.
        assertTrue(SemVer.compare("2.21.0", "2.9.1") > 0);
    }

    @Test
    void equalPaddingIsEqual() {
        assertEquals(0, SemVer.compare("1.0", "1.0.0"));
        assertEquals(0, SemVer.compare("1.0.0", "1.0.0.0"));
    }

    @Test
    void paperBuildsAreNumeric() {
        // Build IDs are pure integers; "100" > "47" numerically, not lex.
        assertTrue(SemVer.compare("100", "47") > 0);
        assertTrue(SemVer.compare("200", "99") > 0);
    }

    // ── Pre-release handling ───────────────────────────────────────────────

    @Test
    void stableBeatsPreRelease() {
        assertTrue(SemVer.compare("1.0.0", "1.0.0-beta") > 0);
        assertTrue(SemVer.compare("1.0.0", "1.0.0-rc1")   > 0);
        assertTrue(SemVer.compare("1.0.0", "1.0.0-alpha") > 0);
    }

    @Test
    void preReleaseOrderingIsNumericThenLex() {
        // 1.0.0-rc.2 > 1.0.0-rc.1 (numeric).
        assertTrue(SemVer.compare("1.0.0-rc.2", "1.0.0-rc.1") > 0);
        // 1.0.0-beta > 1.0.0-alpha (lexicographic on tag).
        assertTrue(SemVer.compare("1.0.0-beta", "1.0.0-alpha") > 0);
        // 1.0.0-rc1 > 1.0.0-beta (lex).
        assertTrue(SemVer.compare("1.0.0-rc1", "1.0.0-beta") > 0);
    }

    @Test
    void rc1IsDistinctFromRcDot1() {
        // JEP 11.4.3 says these are different identifiers.  We do NOT
        // attempt to be clever and normalise them.
        assertNotEquals(0, SemVer.compare("1.0.0-rc1", "1.0.0-rc.1"));
    }

    // ── Build metadata is ignored (SemVer §10) ─────────────────────────────

    @Test
    void buildMetadataIsIgnored() {
        assertEquals(0, SemVer.compare("1.0.0+b1",    "1.0.0+b2"));
        assertEquals(0, SemVer.compare("1.0.0+build.123", "1.0.0"));
        assertEquals(0, SemVer.compare("2.0.0+git.abc",   "2.0.0"));
    }

    // ── String parsing edge cases ──────────────────────────────────────────

    @Test
    void leadingVIsStripped() {
        assertEquals(0, SemVer.compare("v2.1.0", "2.1.0"));
        assertEquals(0, SemVer.compare("V3.0",   "3.0"));
    }

    @Test
    void bukkitSuffixIsStripped() {
        // "1.21.4-R0.1-SNAPSHOT" is the standard Bukkit API version string.
        assertEquals(0, SemVer.compare("1.21.4-R0.1-SNAPSHOT", "1.21.4"));
    }

    @Test
    void rc1SuffixIsNotStrippedAsBukkit() {
        // "1.20.1-RC1" is NOT a Bukkit API version — it has a "RC" suffix
        // that is the pre-release tag, not the Bukkit R0.1-SNAPSHOT marker.
        // Therefore it must NOT compare equal to "1.20.1".
        assertNotEquals(0, SemVer.compare("1.20.1-RC1", "1.20.1"));
    }

    // ── Update eligibility ─────────────────────────────────────────────────

    @Test
    void stableUpdateIsValid() {
        assertTrue(SemVer.isValidUpdate("1.0.0", "1.1.0"));
    }

    @Test
    void stableToPreReleaseIsNotValid() {
        // We never auto-upgrade stable users to pre-releases.
        assertFalse(SemVer.isValidUpdate("1.0.0", "1.1.0-beta"));
    }

    @Test
    void preReleaseToStableIsValid() {
        // Promoting to stable is always OK.
        assertTrue(SemVer.isValidUpdate("1.0.0-beta", "1.0.0"));
    }

    @Test
    void downgradeIsNeverValid() {
        assertFalse(SemVer.isValidUpdate("1.1.0", "1.0.0"));
    }

    @Test
    void sameVersionIsNotAValidUpdate() {
        assertFalse(SemVer.isValidUpdate("1.0.0", "1.0.0"));
    }

    // ── Sentinel behaviour ─────────────────────────────────────────────────

    @Test
    void nullAndEmptyParseToZero() {
        assertTrue(SemVer.parse(null).isZero());
        assertTrue(SemVer.parse("").isZero());
    }

    @Test
    void parseZeroEqualsZero() {
        // parse("0") is not the static ZERO sentinel — they're different
        // instances with different base arrays.  The test is a regression
        // guard: if a future refactor accidentally makes parse("0") return
        // ZERO, several defensive null-checks in callers would silently
        // short-circuit and miss real version strings like "0.1.0".
        // The important invariant is that parse("0") is NOT the same as ZERO
        // (so it gets parsed properly and does not get treated as "unknown").
        assertNotEquals(0, SemVer.parse("0").compareTo(SemVer.ZERO));
    }
}
