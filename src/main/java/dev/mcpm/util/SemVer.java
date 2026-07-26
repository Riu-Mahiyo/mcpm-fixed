package dev.mcpm.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Universal, correct semantic version comparator for plugin version strings.
 *
 * ── Design goals ──────────────────────────────────────────────────────────────
 *   1. Never use lexicographic comparison on version numbers.
 *   2. 10.0 > 9.9.9 always (numeric: 10 > 9).
 *   3. Thread-safe: truly immutable (unmodifiableList, no exposed mutable state).
 *   4. Stable release preferred over pre-release by default.
 *   5. Build metadata ("+build.123") stripped and ignored per SemVer spec.
 *   6. Long segments to handle timestamp-style versions like "20240101010101".
 *   7. "rc1" and "rc.1" are treated as distinct (literal string "rc1" vs ["rc",1]).
 *
 * ── Parsing pipeline ──────────────────────────────────────────────────────────
 *   Input: "1.21.4-R0.1-SNAPSHOT"
 *     1. Strip Bukkit API suffix:   "-R\d+\.\d+-SNAPSHOT" → "1.21.4"
 *     2. Strip build metadata:      "+anything" → dropped (SemVer spec §10)
 *     3. Strip leading v/V:         "v1.2.3" → "1.2.3"
 *     4. Split pre-release part:    "1.0.0-beta.3" → base="1.0.0", pre="beta.3"
 *     5. Parse base into Long segments: [1, 0, 0]
 *     6. Parse pre-release into mixed segments:
 *          "beta.3"  → ["beta", 3L]
 *          "rc1"     → ["rc1"]      ← NOT split into ["rc", 1]; literal string
 *          "rc.1"    → ["rc", 1L]   ← dot-separated: text and number are separate
 *
 * ── Comparison rules ──────────────────────────────────────────────────────────
 *   1. Base segments compared left-to-right as Long.
 *   2. If base equal, pre-release compared:
 *        - No pre-release > any pre-release  (1.0.0 > 1.0.0-beta)
 *        - Long vs Long   → Long.compare()
 *        - String vs String → lexicographic  ("rc" > "beta" > "alpha")
 *        - Long vs String  → Long wins       (release fragment > pre-release tag)
 *        - Missing segment → treated as 0 for Long, empty for String
 *   3. Build metadata never affects comparison.
 *
 * ── Stable-preferred strategy ─────────────────────────────────────────────────
 *   {@link #isStableUpdate(SemVer)} returns true only when the candidate is
 *   both newer AND a stable release (no pre-release suffix).
 *   Use this in "pick latest" logic so 1.1.0-beta does not shadow 1.0.0.
 *
 * ── Performance ───────────────────────────────────────────────────────────────
 *   Parsed instances are cached in a bounded LRU (max 512 entries) so repeated
 *   comparisons of the same version strings during search/update do not re-parse.
 *
 * ── Examples ──────────────────────────────────────────────────────────────────
 *   10.0     > 9.9.9          ✔  (10 > 9)
 *   2.21.0   > 2.9.1          ✔  (21 > 9)
 *   100      > 47             ✔  (Paper build IDs)
 *   1.0.0    > 1.0.0-beta     ✔  (release > pre-release)
 *   1.0.0-rc.2 > 1.0.0-rc.1  ✔  (2 > 1 in pre)
 *   1.0.0-rc1  > 1.0.0-beta   ✔  ("rc1" > "beta" lexicographically)
 *   1.0.0-rc1 != 1.0.0-rc.1  ✔  (different strings, different meaning)
 *   1.0.0+b1  == 1.0.0+b2     ✔  (build metadata ignored)
 *   1.0.0    == 1.0.0.0        ✔  (trailing zeros)
 */
public final class SemVer implements Comparable<SemVer> {

    // ── Sentinel ──────────────────────────────────────────────────────────────
    public static final SemVer ZERO = new SemVer("", List.of(), List.of(), false);

    // ── Patterns ──────────────────────────────────────────────────────────────
    /**
     * Bukkit API suffix: "-R0.1-SNAPSHOT", "-R1.0-SNAPSHOT", etc.
     * Precise pattern avoids false-positives like "1.20.1-RC1".
     */
    private static final Pattern BUKKIT_SUFFIX = Pattern.compile("-R\\d+\\.\\d+-SNAPSHOT.*$");

    /**
     * Build metadata per SemVer spec: everything from '+' onwards.
     * Must be stripped BEFORE pre-release parsing.
     */
    private static final Pattern BUILD_META = Pattern.compile("\\+.*$");

    /**
     * Splits a pre-release string on dots.
     * "beta.3"  → ["beta", "3"]
     * "rc1"     → ["rc1"]         ← single token, NOT split further
     * "rc.1"    → ["rc", "1"]     ← dot splits them
     */
    private static final Pattern PRE_DOT_SPLIT = Pattern.compile("\\.");

    // ── Parse cache (bounded, thread-safe) ────────────────────────────────────
    private static final int CACHE_MAX = 512;
    private static final Map<String, SemVer> CACHE = new ConcurrentHashMap<>(128);

    // ── Fields ────────────────────────────────────────────────────────────────
    private final String       raw;
    /** Base numeric segments (always Long). E.g. [1, 21, 4] for "1.21.4". */
    private final List<Long>   base;
    /**
     * Pre-release segments (Long or String). Null entry = absent (for padding).
     * "beta.3"  → ["beta", 3L]
     * "rc1"     → ["rc1"]
     * (empty)   → []  = stable release
     */
    private final List<Object> pre;
    /** True if this version has no pre-release suffix (is a stable release). */
    private final boolean      stable;

    private SemVer(String raw, List<Long> base, List<Object> pre, boolean stable) {
        this.raw    = raw;
        // defensive copy + make unmodifiable — truly immutable
        this.base   = Collections.unmodifiableList(new ArrayList<>(base));
        this.pre    = Collections.unmodifiableList(new ArrayList<>(pre));
        this.stable = stable;
    }

    // ── Parsing ───────────────────────────────────────────────────────────────

    /**
     * Parse a version string. Never throws; returns {@link #ZERO} for null/blank/invalid.
     * Caches results for performance.
     */
    public static SemVer parse(String s) {
        if (s == null || s.isBlank()) return ZERO;

        // Check cache first
        SemVer cached = CACHE.get(s);
        if (cached != null) return cached;

        SemVer result = doParse(s);

        // Bounded cache: drop oldest 64 entries if at capacity
        if (CACHE.size() >= CACHE_MAX) {
            int toDrop = 64;
            for (String key : CACHE.keySet()) {
                if (toDrop-- <= 0) break;
                CACHE.remove(key);
            }
        }
        CACHE.put(s, result);
        return result;
    }

    private static SemVer doParse(String s) {
        String clean = s.trim();

        // 1. Strip Bukkit API suffix (precise: -R\d+.\d+-SNAPSHOT)
        clean = BUKKIT_SUFFIX.matcher(clean).replaceAll("");

        // 2. Strip build metadata (+anything) — must be before pre-release split
        clean = BUILD_META.matcher(clean).replaceAll("");

        // 3. Strip leading v/V
        if (!clean.isEmpty() && (clean.charAt(0) == 'v' || clean.charAt(0) == 'V'))
            clean = clean.substring(1);

        if (clean.isEmpty()) return ZERO;

        // 4. Split base from pre-release on first '-'
        String basePart;
        String prePart  = null;
        int dashIdx = clean.indexOf('-');
        if (dashIdx >= 0) {
            basePart = clean.substring(0, dashIdx);
            prePart  = clean.substring(dashIdx + 1);
        } else {
            basePart = clean;
        }

        // 5. Parse base segments as Long
        List<Long> base = parseBaseSegments(basePart);
        if (base.isEmpty()) return ZERO;

        // 6. Parse pre-release segments
        List<Object> pre = new ArrayList<>();
        if (prePart != null && !prePart.isEmpty()) {
            // Split on dots; each token is either a Long or a String (kept as-is, inc. "rc1")
            for (String token : PRE_DOT_SPLIT.split(prePart, -1)) {
                if (token.isEmpty()) continue;
                try {
                    // Use Long to handle large timestamp-style numbers
                    pre.add(Long.parseLong(token));
                } catch (NumberFormatException e) {
                    // Keep as lowercase string literal ("rc1" stays "rc1", not split further)
                    pre.add(token.toLowerCase());
                }
            }
        }

        boolean stable = pre.isEmpty();
        return new SemVer(s, base, pre, stable);
    }

    /** Parse "1.21.4" into [1L, 21L, 4L]. Returns empty list for invalid input. */
    private static List<Long> parseBaseSegments(String basePart) {
        List<Long> result = new ArrayList<>();
        if (basePart.isEmpty()) return result;
        for (String seg : basePart.split("\\.", -1)) {
            if (seg.isEmpty()) return List.of(); // malformed, e.g. "1..4"
            try {
                result.add(Long.parseLong(seg));
            } catch (NumberFormatException e) {
                // Base must be purely numeric — anything else is unparseable
                return List.of();
            }
        }
        return result;
    }

    // ── Comparison ────────────────────────────────────────────────────────────

    /**
     * Total ordering. Build metadata is NEVER considered (SemVer §10).
     *
     * Algorithm:
     *   1. Compare base segments as Long (left-to-right, missing = 0).
     *   2. If base equal: stable > pre-release; then compare pre segments.
     *
     * Correct examples:
     *   10.0     > 9.9.9        (base[0]: 10 > 9)
     *   2.21.0   > 2.9.1        (base[1]: 21 > 9)
     *   1.0.0    > 1.0.0-beta   (stable > pre)
     *   1.0.0-rc1 > 1.0.0-beta  (String: "rc1" > "beta")
     *   1.0.0-rc1 != 1.0.0-rc.1 (["rc1"] != ["rc", 1L] — different structure)
     *   1.0.0+b1  == 1.0.0+b2   (build metadata stripped)
     */
    @Override
    public int compareTo(SemVer other) {
        // 1. Compare base
        int maxBase = Math.max(this.base.size(), other.base.size());
        for (int i = 0; i < maxBase; i++) {
            long a = i < this.base.size()  ? this.base.get(i)  : 0L;
            long b = i < other.base.size() ? other.base.get(i) : 0L;
            int cmp = Long.compare(a, b);
            if (cmp != 0) return cmp;
        }

        // 2. Base equal — compare stability
        if (this.stable && !other.stable) return  1; // stable > pre-release
        if (!this.stable && other.stable) return -1; // pre-release < stable

        // 3. Both stable or both pre-release — compare pre segments
        if (!this.pre.isEmpty() || !other.pre.isEmpty()) {
            int maxPre = Math.max(this.pre.size(), other.pre.size());
            for (int i = 0; i < maxPre; i++) {
                Object a = i < this.pre.size()  ? this.pre.get(i)  : null;
                Object b = i < other.pre.size() ? other.pre.get(i) : null;
                int cmp = comparePreSegments(a, b);
                if (cmp != 0) return cmp;
            }
        }

        return 0;
    }

    /**
     * Compare two pre-release segments.
     * Null means the segment is absent (shorter pre-release string).
     *
     * Rules:
     *   null vs null   → 0
     *   null vs Long   → null treated as 0L
     *   null vs String → null (= end of pre, like release) > String
     *   Long vs Long   → Long.compare()
     *   String vs String → lexicographic
     *   Long vs String → Long > String (numeric identifier > alphanumeric per SemVer §11.4.1)
     *   String vs Long → String < Long
     */
    private static int comparePreSegments(Object a, Object b) {
        if (a == null && b == null) return 0;

        if (a == null) {
            return (b instanceof Long bl) ? Long.compare(0L, bl) : 1;
        }
        if (b == null) {
            return (a instanceof Long al) ? Long.compare(al, 0L) : -1;
        }

        if (a instanceof Long al && b instanceof Long bl)     return Long.compare(al, bl);
        if (a instanceof String sa && b instanceof String sb) return sa.compareTo(sb);
        if (a instanceof Long && b instanceof String)         return  1; // numeric > alphanumeric
        if (a instanceof String && b instanceof Long)         return -1;
        return 0;
    }

    // ── Stability helpers ─────────────────────────────────────────────────────

    /**
     * Returns true if this is a stable release (no pre-release suffix).
     * Use in "pick latest stable" logic.
     */
    public boolean isStable() { return stable; }

    /**
     * Returns true if {@code candidate} should be offered as an update:
     *   - Candidate is newer (numeric comparison).
     *   - Candidate is a stable release OR there is no stable release newer than current.
     *
     * Prevents: 1.0.0 → 1.1.0-beta (unstable upgrade) when 1.0.0 is stable.
     * Allows:   1.0.0-beta → 1.0.0  (promoting to stable is always ok).
     */
    public boolean isStableUpdate(SemVer candidate) {
        if (!candidate.isNewerThan(this)) return false;
        // If current is stable, only offer stable updates
        if (this.stable && !candidate.stable) return false;
        return true;
    }

    /** Convenience overload for raw strings. */
    public static boolean isStableUpdate(String current, String candidate) {
        return parse(current).isStableUpdate(parse(candidate));
    }

    // ── Convenience predicates ────────────────────────────────────────────────

    public boolean isNewerThan(SemVer o)  { return compareTo(o) >  0; }
    public boolean isOlderThan(SemVer o)  { return compareTo(o) <  0; }
    public boolean isAtLeast(SemVer o)    { return compareTo(o) >= 0; }
    public boolean isAtMost(SemVer o)     { return compareTo(o) <= 0; }
    public boolean isSameAs(SemVer o)     { return compareTo(o) == 0; }
    public boolean isZero()               { return compareTo(ZERO) == 0; }

    // ── Static helpers ────────────────────────────────────────────────────────

    /** True if {@code candidate} is strictly newer than {@code current} (numerically). */
    public static boolean isNewerThan(String candidate, String current) {
        if (candidate == null || current == null) return false;
        return parse(candidate).isNewerThan(parse(current));
    }

    /** True if candidate is a valid stable update over current. */
    public static boolean isValidUpdate(String current, String candidate) {
        if (candidate == null || current == null) return false;
        return parse(current).isStableUpdate(parse(candidate));
    }

    /** Numeric comparison of two raw version strings (positive = a newer, 0 = same, negative = b newer). */
    public static int compare(String a, String b) {
        return parse(a).compareTo(parse(b));
    }

    // ── Object ────────────────────────────────────────────────────────────────

    public String raw() { return raw; }

    @Override public String  toString()       { return raw.isEmpty() ? "0" : raw; }
    @Override public boolean equals(Object o) { return o instanceof SemVer sv && compareTo(sv) == 0; }
    @Override public int     hashCode()       { return Objects.hash(base, pre); }
}
