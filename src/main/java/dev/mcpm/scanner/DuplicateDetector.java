package dev.mcpm.scanner;

import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.util.PluginNameResolver;

import java.io.File;
import java.util.*;
import java.util.logging.Logger;

/**
 * Detects duplicate and near-duplicate plugin jars.
 *
 * TWO TIERS OF DETECTION
 * ──────────────────────
 *
 *  Tier 1 — Exact duplicate
 *    Multiple jars share the same stable ID (e.g. vault-3.1.jar + vault-3.2.jar
 *    both resolve to id="vault"). This is an ERROR-level problem.
 *    Sets: duplicate=true, activeInGroup (whichever Bukkit loaded), duplicateFiles.
 *
 *  Tier 2 — Family duplicate (near-duplicate)
 *    Different IDs but they refer to the same plugin ecosystem:
 *      a) Alias-table overlap: "essentials" and "essentialsx" both appear,
 *         and the alias table maps one to the other.
 *      b) Levenshtein distance ≤ FAMILY_LEVENSHTEIN_THRESHOLD between two IDs,
 *         and both have plugin.yml (to avoid false positives from short library names).
 *    This is a WARNING-level problem.
 *    Sets: familyDuplicate=true, familyDuplicateOf.
 */
public final class DuplicateDetector {

    /** Levenshtein distance threshold for family duplicate detection. */
    private static final int FAMILY_LEVENSHTEIN_THRESHOLD = 2;

    /**
     * Minimum id length before Levenshtein is applied.
     * Prevents "mc" and "mv" from being flagged as family duplicates.
     */
    private static final int LEVENSHTEIN_MIN_LENGTH = 6;

    private final PluginNameResolver nameResolver;
    private final Logger log;

    public DuplicateDetector(PluginNameResolver nameResolver, Logger log) {
        this.nameResolver = nameResolver;
        this.log          = log;
    }

    /**
     * Run both tiers of duplicate detection on the full scan result.
     * Modifies {@link ScannedPlugin} objects in-place.
     *
     * @param allPlugins Flat list of all scanned plugins (any order).
     * @param snapshot   Runtime snapshot for marking activeInGroup.
     * @return Number of exact-duplicate groups found.
     */
    public int detect(List<ScannedPlugin> allPlugins, RuntimeSnapshot snapshot) {
        int exactGroups = detectExact(allPlugins, snapshot);
        detectFamily(allPlugins);
        return exactGroups;
    }

    // ── Tier 1: Exact duplicate ───────────────────────────────────────────────

    private int detectExact(List<ScannedPlugin> plugins, RuntimeSnapshot snapshot) {
        Map<String, List<ScannedPlugin>> byId = new LinkedHashMap<>();
        for (ScannedPlugin sp : plugins)
            byId.computeIfAbsent(sp.getId(), k -> new ArrayList<>()).add(sp);

        int groups = 0;
        for (Map.Entry<String, List<ScannedPlugin>> entry : byId.entrySet()) {
            List<ScannedPlugin> group = entry.getValue();
            if (group.size() <= 1) continue;
            groups++;

            List<String> filenames = group.stream()
                    .map(sp -> new File(sp.getFilePath()).getName())
                    .toList();

            log.warning("[MCPM:Scanner] ⚠ Exact duplicate: '"
                    + entry.getKey() + "' → " + filenames);

            // Determine which one Bukkit actually loaded (activeInGroup)
            ScannedPlugin active = pickActive(group, snapshot);

            for (ScannedPlugin sp : group) {
                sp.setDuplicate(true);
                sp.setActiveInGroup(sp == active);

                List<String> siblings = filenames.stream()
                        .filter(f -> !f.equals(new File(sp.getFilePath()).getName()))
                        .toList();
                sp.setDuplicateFiles(siblings);
            }
        }
        return groups;
    }

    /**
     * In a duplicate group, pick the entry that Bukkit actually loaded.
     * Strategy: prefer the one matched by RuntimeSnapshot jar path;
     * fall back to the one matched by name; fall back to the first.
     */
    private ScannedPlugin pickActive(List<ScannedPlugin> group, RuntimeSnapshot snapshot) {
        // Try jar-path match first (most accurate)
        for (ScannedPlugin sp : group) {
            RuntimeSnapshot.RuntimeEntry re = snapshot.findByJarPath(sp.getFilePath());
            if (re != null && re.enabled()) return sp;
        }
        for (ScannedPlugin sp : group) {
            RuntimeSnapshot.RuntimeEntry re = snapshot.findByJarPath(sp.getFilePath());
            if (re != null) return sp;
        }
        // Try name match
        for (ScannedPlugin sp : group) {
            if (sp.isLoaded()) return sp;
        }
        // Fallback: first entry
        return group.get(0);
    }

    // ── Tier 2: Family duplicate ──────────────────────────────────────────────

    private void detectFamily(List<ScannedPlugin> plugins) {
        // Build reverse alias map: resolved-id → set of ids that alias to it
        // e.g. "essentialsx" → {"ess", "essx", "essentialsx"}
        // We use this to detect when two different installed plugins share an alias target.

        // Also do pairwise Levenshtein on ids with plugin.yml for extra safety.

        List<ScannedPlugin> withYml = plugins.stream()
                .filter(ScannedPlugin::isHasPluginYml)
                .filter(ScannedPlugin::isValid)
                .toList();

        // Only check plugins with plugin.yml to reduce false positives
        for (int i = 0; i < withYml.size(); i++) {
            ScannedPlugin a = withYml.get(i);
            if (a.isDuplicate()) continue; // already flagged exact

            for (int j = i + 1; j < withYml.size(); j++) {
                ScannedPlugin b = withYml.get(j);
                if (b.isDuplicate()) continue;
                if (b.isFamilyDuplicate() && b.getFamilyDuplicateOf() != null
                        && b.getFamilyDuplicateOf().equals(a.getId())) continue;

                // a) Alias-table overlap: does nameResolver resolve either ID to the other?
                if (aliasesOverlap(a.getId(), b.getId())) {
                    markFamilyDup(a, b);
                    log.warning("[MCPM:Scanner] ⚠ Family duplicate (alias): '"
                            + a.getId() + "' ↔ '" + b.getId() + "'");
                    continue;
                }

                // b) Levenshtein distance
                if (a.getId().length() >= LEVENSHTEIN_MIN_LENGTH
                        && b.getId().length() >= LEVENSHTEIN_MIN_LENGTH) {
                    int dist = levenshtein(a.getId(), b.getId());
                    if (dist > 0 && dist <= FAMILY_LEVENSHTEIN_THRESHOLD) {
                        markFamilyDup(a, b);
                        log.warning("[MCPM:Scanner] ⚠ Family duplicate (Levenshtein=" + dist + "): '"
                                + a.getId() + "' ↔ '" + b.getId() + "'");
                    }
                }
            }
        }
    }

    /** Returns true if either id is an alias for the other in the resolver's alias table. */
    private boolean aliasesOverlap(String idA, String idB) {
        // Check: does alias(A) == B  or  alias(B) == A  or  alias(A) == alias(B) (and both non-null)?
        PluginNameResolver.PluginIdentity resolvedA = nameResolver.parseFilename(idA + ".jar");
        PluginNameResolver.PluginIdentity resolvedB = nameResolver.parseFilename(idB + ".jar");

        if (resolvedA == null || resolvedB == null) return false;

        // If both resolve to the same canonical via alias table, they're family
        if (resolvedA.source() == PluginNameResolver.PluginIdentity.Source.FUZZY_MATCH
                && resolvedB.source() == PluginNameResolver.PluginIdentity.Source.FUZZY_MATCH
                && resolvedA.name().equals(resolvedB.name())) {
            return true;
        }
        // One is the alias, the other is the target
        if (resolvedA.source() == PluginNameResolver.PluginIdentity.Source.FUZZY_MATCH
                && resolvedA.name().equals(idB)) {
            return true;
        }
        if (resolvedB.source() == PluginNameResolver.PluginIdentity.Source.FUZZY_MATCH
                && resolvedB.name().equals(idA)) {
            return true;
        }
        return false;
    }

    private void markFamilyDup(ScannedPlugin a, ScannedPlugin b) {
        if (!a.isFamilyDuplicate()) {
            a.setFamilyDuplicate(true);
            a.setFamilyDuplicateOf(b.getId());
        }
        if (!b.isFamilyDuplicate()) {
            b.setFamilyDuplicate(true);
            b.setFamilyDuplicateOf(a.getId());
        }
    }

    // ── Levenshtein distance (iterative, O(n*m) time, O(min(n,m)) space) ─────

    static int levenshtein(String a, String b) {
        int la = a.length(), lb = b.length();
        if (la == 0) return lb;
        if (lb == 0) return la;
        if (la < lb) { String tmp = a; a = b; b = tmp; int t = la; la = lb; lb = t; }

        int[] prev = new int[lb + 1];
        for (int j = 0; j <= lb; j++) prev[j] = j;

        for (int i = 1; i <= la; i++) {
            int[] curr = new int[lb + 1];
            curr[0] = i;
            for (int j = 1; j <= lb; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            prev = curr;
        }
        return prev[lb];
    }
}
