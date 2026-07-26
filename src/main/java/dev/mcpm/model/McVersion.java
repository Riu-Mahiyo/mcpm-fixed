package dev.mcpm.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minecraft Java Edition version with correct comparison across TWO distinct epochs.
 *
 * ── Epoch 1 │ Legacy "1.x" format  (1.7 → 1.21.11) ─────────────────────────
 *   Format:   1.MINOR[.PATCH]
 *   Examples: 1.7,  1.8,  1.12.2,  1.20.4,  1.21,  1.21.11
 *
 *   The leading "1" is the epoch delimiter, NOT a major version component.
 *   Comparison: MINOR first, then PATCH.
 *   Fix for the classic bug: 1.10 (minor=10) > 1.9.9 (minor=9).
 *
 * ── Epoch 2 │ Year-based "YY.D[.H]" format  (26.1 → …) ──────────────────────
 *   Announced by Mojang, December 2025.  First release: 26.1 "Tiny Takeover" (2026-03-24).
 *   Format:   YY.DROP[.HOTFIX]
 *     YY     = last two digits of calendar year  (26 = 2026, 27 = 2027, …)
 *     DROP   = game-drop number within the year  (1 = first, 2 = second, …)
 *     HOTFIX = hotfix counter; absent on initial drops
 *   Examples: 26.1,  26.1.1,  26.2,  26.3,  27.1
 *
 * ── Cross-epoch ordering ──────────────────────────────────────────────────────
 *   Epoch 2  >  Epoch 1  always.
 *   Every year-based version (26.x, 27.x, …) is newer than every 1.x version.
 *
 * ── Snapshot / pre-release rejection ─────────────────────────────────────────
 *   Old weekly format: "25w41a", "12w30e"   → ZERO
 *   New snapshot:      "26.1-snapshot-3"     → ZERO
 *   Pre-releases:      "1.21-pre1", "1.20-rc2"
 *   Bukkit suffix:     "1.21.4-R0.1-SNAPSHOT" → stripped to "1.21.4" then parsed
 */
public final class McVersion implements Comparable<McVersion> {

    // ── Sentinel for "unknown / unparseable" ──────────────────────────────────
    public static final McVersion ZERO = new McVersion(0, 0, 0, 0, "0.0");

    // ── Patterns ──────────────────────────────────────────────────────────────
    /** Old-style weekly snapshot: "25w41a" */
    private static final Pattern OLD_WEEKLY = Pattern.compile("^\\d{2}w\\d{2}[a-zA-Z]$");
    /** Legacy: 1.MINOR[.PATCH] */
    private static final Pattern LEGACY     = Pattern.compile("^1\\.(\\d+)(?:\\.(\\d+))?$");
    /** Year-based: YY.DROP[.HOTFIX] — YY must be 2-digit and ≥ 26 */
    private static final Pattern YEAR_BASED = Pattern.compile("^(\\d{2})\\.(\\d+)(?:\\.(\\d+))?$");
    /**
     * Bukkit API version marker: "-R0.1-SNAPSHOT" (and similar).  When the
     * string ends with this marker it is NOT a pre-release / snapshot of
     * the game version — it is the API implementation version.
     * <p>
     * We must match this BEFORE the broader snapshot/pre/rc check below
     * (which would otherwise incorrectly reject the Bukkit API version
     * string).
     */
    private static final Pattern BUKKIT_API_SUFFIX = Pattern.compile("-[Rr]\\d+\\.\\d+-SNAPSHOT$");

    // ── Fields ────────────────────────────────────────────────────────────────
    /** 0 = ZERO sentinel; 1 = legacy 1.x epoch; 2 = year-based 26.x epoch. */
    private final int epoch;
    /** Epoch 1: MINOR  (21 → "1.21.x").   Epoch 2: YY   (26 → "26.x"). */
    private final int primary;
    /** Epoch 1: PATCH  (4  → "1.21.4").   Epoch 2: DROP (1  → "26.1"). */
    private final int secondary;
    /** Epoch 1: always 0.                 Epoch 2: HOTFIX (1 → "26.1.1"). */
    private final int tertiary;
    private final String raw;

    private McVersion(int epoch, int primary, int secondary, int tertiary, String raw) {
        this.epoch     = epoch;
        this.primary   = primary;
        this.secondary = secondary;
        this.tertiary  = tertiary;
        this.raw       = raw;
    }

    // ── Parsing ───────────────────────────────────────────────────────────────

    /**
     * Parse a version string.
     * Returns {@link #ZERO} for null, blank, snapshot, pre-release, or unrecognised strings.
     */
    public static McVersion parse(String s) {
        if (s == null || s.isBlank()) return ZERO;

        // Strip Bukkit API suffixes: "1.21.4-R0.1-SNAPSHOT" → "1.21.4"
        // But keep the raw original for display.
        String clean = s.split("-")[0].trim();

        // Reject old weekly snapshots ("25w41a") — checked on the un-split
        // string so the matcher has the trailing letter to anchor on.
        if (OLD_WEEKLY.matcher(s.trim()).matches()) return ZERO;

        // Reject pre/rc/snapshot markers, but FIRST allow the canonical
        // Bukkit API suffix "-R0.1-SNAPSHOT" through (otherwise the very
        // string Bukkit itself reports, e.g. "1.21.4-R0.1-SNAPSHOT", would
        // be rejected as a "snapshot").
        //
        // We check the ORIGINAL string, not `clean`, because `clean` already
        // had everything after the first '-' stripped (e.g. "1.21-pre1"
        // became "1.21", losing the "-pre" marker we want to detect).
        // This is a real bug that caused pre-release versions to silently
        // parse as their base number.
        String lo = s.toLowerCase();
        if (!BUKKIT_API_SUFFIX.matcher(s).find()
                && (lo.contains("snapshot") || lo.contains("-pre") || lo.contains("-rc"))) {
            return ZERO;
        }

        // ── Epoch 1: 1.MINOR[.PATCH] ─────────────────────────────────────────
        Matcher m1 = LEGACY.matcher(clean);
        if (m1.matches()) {
            int minor = Integer.parseInt(m1.group(1));
            int patch = m1.group(2) != null ? Integer.parseInt(m1.group(2)) : 0;
            return new McVersion(1, minor, patch, 0, s);
        }

        // ── Epoch 2: YY.DROP[.HOTFIX] ────────────────────────────────────────
        Matcher m2 = YEAR_BASED.matcher(clean);
        if (m2.matches()) {
            int yy     = Integer.parseInt(m2.group(1));
            int drop   = Integer.parseInt(m2.group(2));
            int hotfix = m2.group(3) != null ? Integer.parseInt(m2.group(3)) : 0;
            if (yy >= 26) { // Guard against accidentally parsing "2.1" as year-based
                return new McVersion(2, yy, drop, hotfix, s);
            }
        }

        return ZERO;
    }

    /**
     * Parse a list of raw strings, discarding snapshots and duplicates.
     * Returns a new mutable list.
     */
    public static List<McVersion> parseAll(List<String> strings) {
        List<McVersion> result = new ArrayList<>();
        for (String s : strings) {
            McVersion v = parse(s);
            if (!v.equals(ZERO) && !result.contains(v)) result.add(v);
        }
        return result;
    }

    // ── Comparison ────────────────────────────────────────────────────────────

    /**
     * Total ordering:  Epoch 2 > Epoch 1 > ZERO.
     * Within each epoch, fields are compared numerically (no lexicographic surprises).
     *
     * Correct examples:
     *   1.10 > 1.9.9   (primary 10 > 9)
     *   1.9  > 1.8.9   (primary 9  > 8)
     *   26.1 > 1.21.11 (epoch   2  > 1)
     *   26.2 > 26.1.1  (secondary 2 > 1)
     */
    @Override
    public int compareTo(McVersion o) {
        if (this.epoch     != o.epoch)     return Integer.compare(this.epoch,     o.epoch);
        if (this.primary   != o.primary)   return Integer.compare(this.primary,   o.primary);
        if (this.secondary != o.secondary) return Integer.compare(this.secondary, o.secondary);
        return                                    Integer.compare(this.tertiary,  o.tertiary);
    }

    public boolean isAtLeast(McVersion o)  { return compareTo(o) >= 0; }
    public boolean isAtMost(McVersion o)   { return compareTo(o) <= 0; }
    public boolean isNewerThan(McVersion o){ return compareTo(o) >  0; }
    public boolean isOlderThan(McVersion o){ return compareTo(o) <  0; }

    /**
     * Returns true if a plugin declaring support for {@code declared}
     * is considered compatible with {@code this} (the server) version.
     *
     * Cross-epoch is always false: a plugin declaring "26.1" support
     * is NOT assumed compatible with 1.21.x, and vice-versa.
     *
     * ─ Epoch 1 (Legacy 1.x) ──────────────────────────────────────────────────
     *   "1.21"   → covers all of 1.21.x  (any patch)
     *   "1.21.4" → covers 1.21.4 and above within 1.21.x
     *   "1.20"   → does NOT cover 1.21.x (different minor)
     *
     * ─ Epoch 2 (Year-based) ───────────────────────────────────────────────────
     *   "26.1"   → covers all of 26.1.x  (any hotfix)
     *   "26.1.1" → covers 26.1.1 and above within the 26.1 drop
     *   "26.2"   → does NOT cover 26.1.x (different drop)
     */
    public boolean isCompatibleWithDeclared(McVersion declared) {
        if (this.epoch != declared.epoch) return false; // cross-epoch = incompatible

        return switch (this.epoch) {
            case 1 -> {
                // Must be same minor
                if (this.primary != declared.primary) yield false;
                // "1.21" (secondary=0) covers all 1.21.x
                if (declared.secondary == 0) yield true;
                // "1.21.4" covers this if our patch >= declared patch
                yield this.secondary >= declared.secondary;
            }
            case 2 -> {
                // Must be same YY
                if (this.primary   != declared.primary)   yield false;
                // Must be same DROP
                if (this.secondary != declared.secondary) yield false;
                // "26.1" (tertiary=0) covers all 26.1.x hotfixes
                if (declared.tertiary == 0) yield true;
                // "26.1.1" covers this if our hotfix >= declared hotfix
                yield this.tertiary >= declared.tertiary;
            }
            default -> false;
        };
    }

    // ── Formatting ────────────────────────────────────────────────────────────

    /**
     * Canonical form (no trailing .0):
     *   Epoch 1: "1.21" or "1.21.4"
     *   Epoch 2: "26.1" or "26.1.1"
     */
    public String canonical() {
        return switch (epoch) {
            case 1 -> secondary > 0 ? "1."       + primary + "." + secondary
                                    : "1."       + primary;
            case 2 -> tertiary  > 0 ? primary    + "."      + secondary + "." + tertiary
                                    : primary    + "."      + secondary;
            default -> raw;
        };
    }

    public String raw()        { return raw; }
    public int    getEpoch()   { return epoch; }

    // ── Convenience getters (named semantically per epoch) ────────────────────

    /** Epoch 1: MINOR (e.g. 21).   Epoch 2: YY (e.g. 26). */
    public int getPrimary()   { return primary; }
    /** Epoch 1: PATCH (e.g. 4).    Epoch 2: DROP (e.g. 1). */
    public int getSecondary() { return secondary; }
    /** Epoch 1: always 0.          Epoch 2: HOTFIX (e.g. 1). */
    public int getTertiary()  { return tertiary; }

    // ── Object ────────────────────────────────────────────────────────────────

    @Override public String  toString()         { return canonical(); }
    @Override public boolean equals(Object o)   { return o instanceof McVersion v && compareTo(v) == 0; }
    @Override public int     hashCode()         { return Objects.hash(epoch, primary, secondary, tertiary); }
}
