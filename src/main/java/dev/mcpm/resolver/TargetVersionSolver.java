package dev.mcpm.resolver;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.McVersion;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.source.PluginRepository;
import dev.mcpm.source.RepositoryManager;
import dev.mcpm.util.SemVer;

import java.util.*;
import java.util.logging.Logger;

/**
 * TargetVersionSolver — constraint analysis for explicit version transitions.
 *
 * Used by {@code /mcpm upgrade <version>} and {@code /mcpm demote <version>}.
 *
 * Unlike {@link VersionConstraintSolver} (which finds the *highest safe* version),
 * this solver takes a *fixed target* MC version and answers:
 *
 *   For each installed plugin:
 *     - Does it have a release compatible with the target MC version?
 *     - If upgrading:  what is the best release at/above the target?
 *     - If downgrading: what is the best release at/below the target?
 *     - If no compatible release exists → BLOCKING.
 *
 * Blocking plugin handling options (presented to the user):
 *   1. ABORT   — cancel the entire operation (default/safe)
 *   2. SKIP    — leave the blocking plugin at its current version (risk: may break)
 *   3. DISABLE — move the plugin jar to plugins/disabled/ for the new MC version
 *
 * The solver does NOT execute anything; execution is in the command class.
 */
public class TargetVersionSolver {

    private final RepositoryManager repos;
    private final Logger            log;
    private final McpmPlugin        plugin;

    public TargetVersionSolver(RepositoryManager repos, Logger log, McpmPlugin plugin) {
        this.repos  = repos;
        this.log    = log;
        this.plugin = plugin;
    }

    // ── Result types ──────────────────────────────────────────────────────────

    /** What to do with a blocking plugin. Set by the user after seeing the analysis. */
    public enum BlockingAction { ABORT, SKIP, DISABLE }

    /**
     * A plugin that can be transitioned to the target MC version.
     */
    public record PluginTransitionPlan(
            String          pluginName,
            String          currentVersion,
            String          newVersion,
            PluginVersion   pluginVersion,
            PluginRepository repo,
            /** True if the plugin version is identical (no download needed, just compatible). */
            boolean         versionUnchanged
    ) {}

    /**
     * A plugin that has no release compatible with the target MC version.
     */
    public record BlockingPlugin(
            String     pluginName,
            String     installedVersion,
            /** Highest MC version this plugin supports (for downgrade) */
            McVersion  maxSupportedMcVersion,
            /** Lowest MC version this plugin supports (for upgrade) */
            McVersion  minSupportedMcVersion,
            /** Latest plugin version string (regardless of MC compat) */
            String     latestPluginVersion
    ) {}

    /** Full analysis result. */
    public record TransitionAnalysis(
            McVersion                    targetMcVersion,
            boolean                      isDowngrade,
            /** Plugins that can be transitioned. */
            List<PluginTransitionPlan>   transitionable,
            /** Plugins that block the transition. */
            List<BlockingPlugin>         blocking,
            /** Plugins with no version metadata — assumed compatible. */
            List<String>                 unknown,
            /** Locked plugins — skipped. */
            List<String>                 locked,
            /** Whether the core itself needs to change (always true for up/demote). */
            boolean                      coreNeedsChange
    ) {}

    // ── Main analysis ─────────────────────────────────────────────────────────

    /**
     * Analyse all installed plugins for a transition to {@code targetMcVersion}.
     *
     * @param installed        All installed plugin records
     * @param platform         Server platform
     * @param targetMcVersion  The version to move to (may be higher or lower than current)
     * @param currentMcVersion The currently running MC version
     */
    public TransitionAnalysis analyse(
            Map<String, InstallRecord> installed,
            ServerPlatform platform,
            McVersion targetMcVersion,
            McVersion currentMcVersion) {

        boolean isDowngrade = targetMcVersion.compareTo(currentMcVersion) < 0;
        String direction    = isDowngrade ? "downgrade" : "upgrade";

        log.info("[MCPM:target] Analysing " + direction + " to MC " + targetMcVersion
                + " for " + installed.size() + " plugins.");

        List<PluginTransitionPlan> transitionable = new ArrayList<>();
        List<BlockingPlugin>        blocking       = new ArrayList<>();
        List<String>                unknown        = new ArrayList<>();
        List<String>                locked         = new ArrayList<>();

        for (InstallRecord record : installed.values()) {
            // ── Skip locked ────────────────────────────────────────────────
            if (record.isLocked()) {
                locked.add(record.getName());
                continue;
            }

            // ── Find repo ──────────────────────────────────────────────────
            PluginRepository repo = findRepo(record.getSource());
            if (repo == null) {
                unknown.add(record.getName());
                log.warning("[MCPM:target] No repo found for '" + record.getName()
                        + "' (source=" + record.getSource() + ") — skipping.");
                continue;
            }

            // ── Fetch all versions ─────────────────────────────────────────
            List<PluginVersion> allVersions;
            try {
                allVersions = repo.getVersions(record.getPluginId(), platform, null);
            } catch (Exception e) {
                unknown.add(record.getName());
                log.warning("[MCPM:target] Could not fetch versions for "
                        + record.getName() + ": " + e.getMessage());
                continue;
            }

            if (allVersions.isEmpty()) {
                // No metadata available: assume compatible
                unknown.add(record.getName());
                continue;
            }

            // ── Find best version for target MC ────────────────────────────
            PluginVersion best = findBestForTarget(allVersions, targetMcVersion, platform);

            if (best != null) {
                // "unchanged" means numerically equal versions — use SemVer, not string equals
                // so "10.0" ≠ "9.9.9" is caught correctly
                boolean unchanged = SemVer.parse(best.getVersion())
                        .isSameAs(SemVer.parse(record.getVersion()));
                transitionable.add(new PluginTransitionPlan(
                        record.getName(), record.getVersion(),
                        best.getVersion(), best, repo, unchanged));

            } else {
                // No compatible version exists — blocking
                McVersion maxMc = findMaxSupportedMcVersion(allVersions);
                McVersion minMc = findMinSupportedMcVersion(allVersions);
                String latestVer = allVersions.isEmpty() ? "?"
                        : allVersions.get(0).getVersion();

                blocking.add(new BlockingPlugin(
                        record.getName(), record.getVersion(),
                        maxMc, minMc, latestVer));

                log.info("[MCPM:target] BLOCKING: " + record.getName()
                        + " supports MC up to " + maxMc
                        + " and down to " + minMc
                        + " — cannot satisfy " + targetMcVersion);
            }
        }

        return new TransitionAnalysis(
                targetMcVersion, isDowngrade,
                transitionable, blocking, unknown, locked,
                true // core always changes in up/demote
        );
    }

    // ── Version selection logic ───────────────────────────────────────────────

    /**
     * Find the best plugin version for the target MC version:
     *   - Must be compatible with targetMcVersion
     *   - Sort candidates by SemVer descending (highest plugin version first)
     *     so "10.0" beats "9.9.9" regardless of API return order
     */
    private PluginVersion findBestForTarget(List<PluginVersion> versions,
                                             McVersion targetMcVersion,
                                             ServerPlatform platform) {
        // Sort descending by plugin version (numerically via SemVer)
        List<PluginVersion> sorted = new ArrayList<>(versions);
        sorted.sort((a, b) -> SemVer.compare(b.getVersion(), a.getVersion())); // newest first

        for (PluginVersion pv : sorted) {
            if (!pv.isCompatibleWith(platform)) continue;
            if (isMcCompatible(pv, targetMcVersion)) return pv;
        }
        return null;
    }

    /**
     * Returns true if the plugin version's declared MC versions include targetMcVersion.
     * Empty declaration = assume compatible (conservative: no info = allow).
     */
    private boolean isMcCompatible(PluginVersion pv, McVersion target) {
        List<String> declared = pv.getMcVersions();
        if (declared == null || declared.isEmpty()) return true; // no info = assume ok

        for (String raw : declared) {
            McVersion dec = McVersion.parse(raw);
            if (dec.equals(McVersion.ZERO)) continue;
            if (target.isCompatibleWithDeclared(dec)) return true;
        }
        return false;
    }

    /**
     * Find the highest MC version across all releases of this plugin.
     * Used to report "this plugin supports up to X" in blocking messages.
     */
    private McVersion findMaxSupportedMcVersion(List<PluginVersion> versions) {
        McVersion max = McVersion.ZERO;
        for (PluginVersion pv : versions) {
            for (String raw : pv.getMcVersions()) {
                McVersion v = McVersion.parse(raw);
                if (v.isNewerThan(max)) max = v;
            }
        }
        return max;
    }

    /**
     * Find the lowest MC version across all releases of this plugin.
     * Used to report "this plugin requires at least X" in blocking messages.
     */
    private McVersion findMinSupportedMcVersion(List<PluginVersion> versions) {
        McVersion min = null;
        for (PluginVersion pv : versions) {
            for (String raw : pv.getMcVersions()) {
                McVersion v = McVersion.parse(raw);
                if (v.equals(McVersion.ZERO)) continue;
                if (min == null || v.compareTo(min) < 0) min = v;
            }
        }
        return min != null ? min : McVersion.ZERO;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private PluginRepository findRepo(String repoId) {
        return repos.get(repoId).orElseGet(() ->
                repos.getAll().stream().findFirst().orElse(null));
    }
}
