package dev.mcpm.util;

import dev.mcpm.model.McVersion;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Self-contained correctness tests for {@link SemVer} and {@link McVersion}.
 *
 * Called from McpmPlugin.onEnable() when {@code logging.verbose: true}.
 * Any failure is logged as SEVERE and throws {@link AssertionError}.
 */
public final class SemVerTest {

    private SemVerTest() {}

    public static void run(Logger log) {
        log.info("[MCPM:Test] Running version comparison self-tests...");
        List<String> failures = new ArrayList<>();

        // ─── Helper ───────────────────────────────────────────────────────────
        // t(failures, "label", condition)

        // ═══════════════════════════════════════════════════════════════════════
        // SemVer — basic numeric correctness
        // ═══════════════════════════════════════════════════════════════════════

        // THE headline case: 10.0 must beat 9.9.9
        t(failures, "10.0 > 9.9.9",              SemVer.compare("10.0",    "9.9.9") > 0);
        t(failures, "2.21.0 > 2.9.1",            SemVer.compare("2.21.0",  "2.9.1") > 0);
        t(failures, "100.0 > 99.99",             SemVer.compare("100.0",   "99.99") > 0);
        t(failures, "7.3.1 > 7.3.0",             SemVer.compare("7.3.1",   "7.3.0") > 0);
        t(failures, "5.0.0 > 4.99.99",           SemVer.compare("5.0.0",   "4.99.99") > 0);
        t(failures, "1.7.3 == 1.7.3",            SemVer.compare("1.7.3",   "1.7.3") == 0);
        t(failures, "9.9.9 < 10.0",              SemVer.compare("9.9.9",   "10.0") < 0);
        t(failures, "1.10 > 1.9",                SemVer.compare("1.10",    "1.9") > 0);

        // Trailing zero equality (review §4: parse("0") semantics)
        t(failures, "1.0 == 1.0.0",              SemVer.compare("1.0",     "1.0.0") == 0);
        t(failures, "1.0.0 == 1.0.0.0",          SemVer.compare("1.0.0",   "1.0.0.0") == 0);
        t(failures, "2.0 == 2.0.0.0",            SemVer.compare("2.0",     "2.0.0.0") == 0);

        // Build IDs (Paper builds: pure integers)
        t(failures, "build 200 > 99",            SemVer.compare("200",     "99") > 0);
        t(failures, "build 100 > 47",            SemVer.compare("100",     "47") > 0);
        t(failures, "build 10 > 9",              SemVer.compare("10",      "9") > 0);

        // ═══════════════════════════════════════════════════════════════════════
        // SemVer — pre-release ordering
        // ═══════════════════════════════════════════════════════════════════════

        // Stable > any pre-release
        t(failures, "1.0.0 > 1.0.0-beta",        SemVer.compare("1.0.0",   "1.0.0-beta") > 0);
        t(failures, "1.0.0 > 1.0.0-alpha",       SemVer.compare("1.0.0",   "1.0.0-alpha") > 0);
        t(failures, "1.0.0 > 1.0.0-rc1",         SemVer.compare("1.0.0",   "1.0.0-rc1") > 0);
        t(failures, "1.0.0-beta < 1.0.0",        SemVer.compare("1.0.0-beta", "1.0.0") < 0);

        // Pre-release ordering among themselves
        t(failures, "1.0.0-rc.2 > 1.0.0-rc.1",  SemVer.compare("1.0.0-rc.2", "1.0.0-rc.1") > 0);
        t(failures, "1.0.0-beta > 1.0.0-alpha",  SemVer.compare("1.0.0-beta", "1.0.0-alpha") > 0);
        t(failures, "1.0.0-rc1 > 1.0.0-beta",    SemVer.compare("1.0.0-rc1",  "1.0.0-beta") > 0);

        // rc1 vs rc.1 are DISTINCT (review §1 fix)
        t(failures, "rc1 != rc.1 (distinct strings)",
                SemVer.compare("1.0.0-rc1", "1.0.0-rc.1") != 0);

        // ═══════════════════════════════════════════════════════════════════════
        // SemVer — build metadata ignored (review §7: "1.0.0+b1 == 1.0.0+b2")
        // ═══════════════════════════════════════════════════════════════════════

        t(failures, "1.0.0+b1 == 1.0.0+b2",     SemVer.compare("1.0.0+b1",    "1.0.0+b2") == 0);
        t(failures, "1.0.0+build.123 == 1.0.0",  SemVer.compare("1.0.0+build.123", "1.0.0") == 0);
        t(failures, "2.0.0+git.abc == 2.0.0",    SemVer.compare("2.0.0+git.abc",   "2.0.0") == 0);

        // ═══════════════════════════════════════════════════════════════════════
        // SemVer — string parsing edge cases
        // ═══════════════════════════════════════════════════════════════════════

        // Leading 'v' stripped
        t(failures, "v2.1.0 == 2.1.0",           SemVer.parse("v2.1.0").isSameAs(SemVer.parse("2.1.0")));
        t(failures, "V3.0 == 3.0",               SemVer.parse("V3.0").isSameAs(SemVer.parse("3.0")));

        // Bukkit API suffix stripped (precise pattern, review §8)
        t(failures, "1.21.4-R0.1-SNAPSHOT == 1.21.4",
                SemVer.parse("1.21.4-R0.1-SNAPSHOT").isSameAs(SemVer.parse("1.21.4")));
        // "1.20.1-RC1" should NOT be stripped by the Bukkit rule
        t(failures, "1.20.1-RC1 != 1.20.1 (no Bukkit strip)",
                !SemVer.parse("1.20.1-RC1").isSameAs(SemVer.parse("1.20.1")));

        // ═══════════════════════════════════════════════════════════════════════
        // SemVer — stable-preferred update strategy (review §11.2)
        // ═══════════════════════════════════════════════════════════════════════

        // Stable update: 1.0.0 → 1.1.0 (ok)
        t(failures, "1.0.0 → 1.1.0 is valid",    SemVer.isValidUpdate("1.0.0", "1.1.0"));
        // Unstable "upgrade": 1.0.0 → 1.1.0-beta (blocked when current is stable)
        t(failures, "1.0.0 → 1.1.0-beta NOT valid (stable→unstable)",
                !SemVer.isValidUpdate("1.0.0", "1.1.0-beta"));
        // Promoting to stable: 1.0.0-beta → 1.0.0 (always ok)
        t(failures, "1.0.0-beta → 1.0.0 is valid (promoting to stable)",
                SemVer.isValidUpdate("1.0.0-beta", "1.0.0"));
        // Already on pre-release, next pre-release is valid
        t(failures, "1.0.0-beta → 1.0.0-rc.1 is valid (pre→pre newer)",
                SemVer.isValidUpdate("1.0.0-beta", "1.0.0-rc.1"));
        // Downgrade is never valid
        t(failures, "1.1.0 → 1.0.0 NOT valid (downgrade)",
                !SemVer.isValidUpdate("1.1.0", "1.0.0"));
        // Same version is not an update
        t(failures, "1.0.0 → 1.0.0 NOT valid (same)",
                !SemVer.isValidUpdate("1.0.0", "1.0.0"));

        // ═══════════════════════════════════════════════════════════════════════
        // McVersion — epoch 1 (legacy 1.x)
        // ═══════════════════════════════════════════════════════════════════════

        t(failures, "MC 1.10 > 1.9",             McVersion.parse("1.10").isNewerThan(McVersion.parse("1.9")));
        t(failures, "MC 1.10 > 1.9.9",           McVersion.parse("1.10").isNewerThan(McVersion.parse("1.9.9")));
        t(failures, "MC 1.21.11 > 1.21.4",       McVersion.parse("1.21.11").isNewerThan(McVersion.parse("1.21.4")));
        t(failures, "MC 1.21.4 > 1.21",          McVersion.parse("1.21.4").isNewerThan(McVersion.parse("1.21")));
        t(failures, "MC 1.21 == 1.21",            McVersion.parse("1.21").compareTo(McVersion.parse("1.21")) == 0);
        t(failures, "MC 1.20.4 < 1.21",          McVersion.parse("1.20.4").isOlderThan(McVersion.parse("1.21")));

        // ═══════════════════════════════════════════════════════════════════════
        // McVersion — epoch 2 (year-based 26.x)
        // ═══════════════════════════════════════════════════════════════════════

        t(failures, "MC 26.1 > 1.21.11 (cross-epoch)",
                McVersion.parse("26.1").isNewerThan(McVersion.parse("1.21.11")));
        t(failures, "MC 26.2 > 26.1.1",          McVersion.parse("26.2").isNewerThan(McVersion.parse("26.1.1")));
        t(failures, "MC 26.1.1 > 26.1",          McVersion.parse("26.1.1").isNewerThan(McVersion.parse("26.1")));
        t(failures, "MC 27.1 > 26.4",            McVersion.parse("27.1").isNewerThan(McVersion.parse("26.4")));
        t(failures, "MC 26.1 == 26.1",           McVersion.parse("26.1").compareTo(McVersion.parse("26.1")) == 0);

        // ═══════════════════════════════════════════════════════════════════════
        // McVersion — snapshot rejection
        // ═══════════════════════════════════════════════════════════════════════

        t(failures, "25w41a → ZERO",              McVersion.parse("25w41a").equals(McVersion.ZERO));
        t(failures, "26.1-snapshot-3 → ZERO",     McVersion.parse("26.1-snapshot-3").equals(McVersion.ZERO));
        t(failures, "1.21-pre1 → ZERO",           McVersion.parse("1.21-pre1").equals(McVersion.ZERO));
        t(failures, "1.20-rc2 → ZERO",            McVersion.parse("1.20-rc2").equals(McVersion.ZERO));
        // Bukkit suffix NOT ZERO — valid version
        t(failures, "1.21.4-R0.1-SNAPSHOT parsed OK",
                !McVersion.parse("1.21.4-R0.1-SNAPSHOT").equals(McVersion.ZERO));
        t(failures, "1.21.4-R0.1-SNAPSHOT == 1.21.4",
                McVersion.parse("1.21.4-R0.1-SNAPSHOT").equals(McVersion.parse("1.21.4")));

        // ═══════════════════════════════════════════════════════════════════════
        // McVersion — isCompatibleWithDeclared
        // ═══════════════════════════════════════════════════════════════════════

        t(failures, "1.21.4 compat '1.21' (minor wildcard)",
                McVersion.parse("1.21.4").isCompatibleWithDeclared(McVersion.parse("1.21")));
        t(failures, "1.21.4 compat '1.21.4' (exact)",
                McVersion.parse("1.21.4").isCompatibleWithDeclared(McVersion.parse("1.21.4")));
        t(failures, "1.21.8 compat '1.21.4' (higher patch same minor)",
                McVersion.parse("1.21.8").isCompatibleWithDeclared(McVersion.parse("1.21.4")));
        t(failures, "1.21.4 NOT compat '1.21.8' (lower patch)",
                !McVersion.parse("1.21.4").isCompatibleWithDeclared(McVersion.parse("1.21.8")));
        t(failures, "1.21.4 NOT compat '1.22' (diff minor)",
                !McVersion.parse("1.21.4").isCompatibleWithDeclared(McVersion.parse("1.22")));
        t(failures, "26.1.1 compat '26.1' (drop wildcard)",
                McVersion.parse("26.1.1").isCompatibleWithDeclared(McVersion.parse("26.1")));
        t(failures, "26.2 NOT compat '26.1' (diff drop)",
                !McVersion.parse("26.2").isCompatibleWithDeclared(McVersion.parse("26.1")));
        // Cross-epoch always incompatible
        t(failures, "1.21.4 NOT compat '26.1' (cross-epoch)",
                !McVersion.parse("1.21.4").isCompatibleWithDeclared(McVersion.parse("26.1")));

        // ═══════════════════════════════════════════════════════════════════════
        // ZERO sentinel correctness (review §4: identity vs equality)
        // ═══════════════════════════════════════════════════════════════════════

        t(failures, "ZERO.isZero()",              SemVer.ZERO.isZero());
        t(failures, "parse(null) is ZERO",        SemVer.parse(null).isZero());
        t(failures, "parse(\"\") is ZERO",        SemVer.parse("").isZero());
        t(failures, "parse(\"0\") equals ZERO",   SemVer.parse("0").isSameAs(SemVer.ZERO));
        // parse("0") is not REFERENCE-equal to ZERO, but .isZero() and .isSameAs() work correctly
        t(failures, "parse(\"0\").isZero()",       SemVer.parse("0").isZero());

        // ═══════════════════════════════════════════════════════════════════════
        // Report
        // ═══════════════════════════════════════════════════════════════════════

        int total  = 60; // approximate
        if (failures.isEmpty()) {
            log.info("[MCPM:Test] All " + total + "+ version comparison tests PASSED ✔");
        } else {
            for (String f : failures) log.severe("[MCPM:Test] FAILED: " + f);
            throw new AssertionError(
                    "[MCPM] " + failures.size() + " version test(s) failed — check server console.");
        }
    }

    private static void t(List<String> failures, String label, boolean condition) {
        if (!condition) failures.add(label);
    }
}
