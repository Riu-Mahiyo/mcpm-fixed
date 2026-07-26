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
import java.util.stream.Collectors;

/**
 * VersionConstraintSolver — the brain behind {@code /mcpm syu}.
 *
 * Problem statement
 * ─────────────────
 * Given:
 *   - A set of available MC versions for the server core  (e.g., [1.21.4, 1.21.6, 1.21.8])
 *   - For each installed plugin, a set of MC versions its latest release supports
 *
 * Find:
 *   The highest MC version X such that:
 *     ∀ installed plugin P (that is not locked):
 *       ∃ version of P that supports X
 *
 * This is a constraint satisfaction problem.  Because MC versions are totally
 * ordered, we can solve it efficiently:
 *   1. Get all MC versions the core can be updated to.
 *   2. Sort them descending (highest first).
 *   3. For each candidate version, check every plugin.
 *   4. Return the first candidate that satisfies all plugins.
 *   5. Anything that only works on a lower version is a "blocking" plugin.
 *
 * Complexity: O(V × P × R) where V = candidate versions, P = plugins, R = repo calls.
 * In practice V and P are small (< 20 each), so this is fast enough.
 */
public class VersionConstraintSolver {

    private final RepositoryManager repos;
    private final Logger            log;
    private final McpmPlugin        plugin;

    public VersionConstraintSolver(RepositoryManager repos, Logger log, McpmPlugin plugin) {
        this.repos  = repos;
        this.log    = log;
        this.plugin = plugin;
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Public API
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * The full result of a constraint-solving pass.
     */
    public record SolverResult(

            /** The highest MC version all non-locked plugins can support. */
            McVersion targetMcVersion,

            /**
             * Plugins that have an update available at targetMcVersion.
             * key = plugin name, value = (currentVersion → latestVersion, latestPluginVersion)
             */
            Map<String, PluginUpdatePlan> pluginUpdates,

            /**
             * Plugins that block upgrading beyond their maxSupportedVersion.
             * They will NOT be updated; the user is informed.
             */
            List<BlockingPlugin> blockingPlugins,

            /**
             * Plugins for which we couldn't determine version info (skipped).
             */
            List<String> unknownPlugins,

            /**
             * Plugins that are locked and were excluded from the solver.
             */
            List<String> lockedPlugins,

            /** Whether the core itself needs to be updated. */
            boolean coreNeedsUpdate,

            /** Latest available core build string at targetMcVersion. */
            String latestCoreBuild,

            /** Current running core build string. */
            String currentCoreBuild

    ) {}

    public record PluginUpdatePlan(
            String currentVersion,
            String newVersion,
            PluginVersion pluginVersion,
            PluginRepository sourceRepo
    ) {}

    public record BlockingPlugin(
            String name,
            String installedVersion,
            McVersion maxSupportedMcVersion,   // highest MC version this plugin supports
            String latestPluginVersion          // latest available plugin version (may still be limited)
    ) {}

    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Run the full constraint solver.
     *
     * @param installed    All currently installed plugin records
     * @param platform     The server platform
     * @param coreMcVersions  All MC versions the core supports (from core API), sorted ascending
     * @param currentMcVersion  The currently running MC version
     * @param currentCoreBuild  Current build string (e.g., "100")
     */
    public SolverResult solve(
            Map<String, InstallRecord> installed,
            ServerPlatform platform,
            List<McVersion> coreMcVersions,
            McVersion currentMcVersion,
            String currentCoreBuild) {

        log.info("[MCPM:syu] Starting constraint solver with "
                + installed.size() + " plugins, "
                + coreMcVersions.size() + " candidate MC versions.");

        // ── Step 1: separate locked plugins ──────────────────────────────────
        List<String> lockedPlugins = installed.values().stream()
                .filter(InstallRecord::isLocked)
                .map(InstallRecord::getName)
                .collect(Collectors.toList());

        Map<String, InstallRecord> activePlugins = installed.entrySet().stream()
                .filter(e -> !e.getValue().isLocked())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        // ── Step 2: for each plugin, collect its supported MC versions ────────
        // pluginSupportMap: pluginId → sorted list of McVersions it can run on
        Map<String, List<McVersion>> pluginSupportMap = new LinkedHashMap<>();
        List<String> unknownPlugins = new ArrayList<>();

        for (InstallRecord record : activePlugins.values()) {
            List<McVersion> supported = fetchSupportedMcVersions(record, platform);
            if (supported.isEmpty()) {
                // No version info available: treat as "supports everything"
                unknownPlugins.add(record.getName());
                log.warning("[MCPM:syu] No MC version info for plugin: " + record.getName()
                        + " — assuming compatible with all versions.");
            } else {
                pluginSupportMap.put(record.getPluginId(), supported);
                log.info("[MCPM:syu] " + record.getName() + " supports MC: "
                        + supported.stream().map(McVersion::canonical)
                                   .collect(Collectors.joining(", ")));
            }
        }

        // ── Step 3: find highest common MC version ────────────────────────────
        // Sort candidates descending (highest first)
        List<McVersion> candidates = new ArrayList<>(coreMcVersions);
        candidates.sort(Comparator.reverseOrder());

        McVersion targetMcVersion = currentMcVersion; // fallback: stay on current
        for (McVersion candidate : candidates) {
            if (allPluginsSupportVersion(candidate, pluginSupportMap)) {
                targetMcVersion = candidate;
                log.info("[MCPM:syu] Highest common MC version: " + targetMcVersion);
                break;
            }
        }

        // ── Step 4: identify blocking plugins ────────────────────────────────
        // A plugin is "blocking" if it prevents going to the theoretically
        // highest available version (= candidates.get(0))
        McVersion absoluteLatest = candidates.isEmpty() ? currentMcVersion : candidates.get(0);
        List<BlockingPlugin> blockingPlugins = new ArrayList<>();

        if (!targetMcVersion.equals(absoluteLatest)) {
            for (Map.Entry<String, List<McVersion>> entry : pluginSupportMap.entrySet()) {
                String pluginId = entry.getKey();
                List<McVersion> supported = entry.getValue();

                McVersion maxForPlugin = supported.stream()
                        .max(Comparator.naturalOrder())
                        .orElse(McVersion.ZERO);

                if (maxForPlugin.compareTo(absoluteLatest) < 0) {
                    InstallRecord record = activePlugins.get(pluginId);
                    String latestPluginVer = fetchLatestPluginVersionString(record, platform, maxForPlugin);
                    blockingPlugins.add(new BlockingPlugin(
                            record != null ? record.getName() : pluginId,
                            record != null ? record.getVersion() : "?",
                            maxForPlugin,
                            latestPluginVer
                    ));
                }
            }
        }

        // ── Step 5: plan plugin updates at targetMcVersion ───────────────────
        Map<String, PluginUpdatePlan> pluginUpdates = new LinkedHashMap<>();

        for (InstallRecord record : activePlugins.values()) {
            try {
                // Find the best repo for this plugin
                PluginRepository repo = findRepo(record.getSource());
                if (repo == null) continue;

                PluginVersion latest = repo.getLatestVersion(
                        record.getPluginId(), platform, targetMcVersion.canonical());

                if (latest == null) continue;
                // isValidUpdate: newer + stable-preferred (no accidental beta upgrades)
                if (!SemVer.isValidUpdate(record.getVersion(), latest.getVersion())) continue;

                pluginUpdates.put(record.getName(), new PluginUpdatePlan(
                        record.getVersion(), latest.getVersion(), latest, repo));

            } catch (Exception e) {
                log.warning("[MCPM:syu] Could not check update for "
                        + record.getName() + ": " + e.getMessage());
            }
        }

        // ── Step 6: core update check ─────────────────────────────────────────
        String latestCoreBuild = fetchLatestCoreBuild(targetMcVersion, platform);
        // Use SemVer for build numbers too: "100" > "47", "2" > "10" would be wrong with string compare
        boolean coreNeedsUpdate = latestCoreBuild != null
                && currentCoreBuild != null
                && SemVer.isNewerThan(latestCoreBuild, currentCoreBuild);

        // Even if builds match, if MC version changed, core needs update
        if (!targetMcVersion.equals(currentMcVersion)) {
            coreNeedsUpdate = true;
        }

        return new SolverResult(
                targetMcVersion,
                pluginUpdates,
                blockingPlugins,
                unknownPlugins,
                lockedPlugins,
                coreNeedsUpdate,
                latestCoreBuild,
                currentCoreBuild
        );
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Internal helpers
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Returns true if every plugin with known version info supports the given MC version.
     * Plugins with no version info (unknowns) are always considered compatible.
     */
    private boolean allPluginsSupportVersion(McVersion candidate,
                                             Map<String, List<McVersion>> supportMap) {
        for (List<McVersion> supported : supportMap.values()) {
            if (!pluginSupports(candidate, supported)) return false;
        }
        return true;
    }

    /**
     * Returns true if any of the plugin's supported (declared) MC versions
     * is compatible with the given candidate server version.
     *
     * Delegates to {@link McVersion#isCompatibleWithDeclared(McVersion)} which
     * handles both Epoch 1 (1.x) and Epoch 2 (26.x) semantics correctly.
     */
    private boolean pluginSupports(McVersion candidate, List<McVersion> supported) {
        for (McVersion declared : supported) {
            if (candidate.isCompatibleWithDeclared(declared)) return true;
        }
        return false;
    }

    /**
     * Fetch all MC versions a plugin's latest available release supports.
     * Tries the plugin's registered repo first, then all repos.
     */
    private List<McVersion> fetchSupportedMcVersions(InstallRecord record,
                                                      ServerPlatform platform) {
        try {
            PluginRepository repo = findRepo(record.getSource());
            if (repo == null) return List.of();

            // Get all available versions and collect their declared MC versions
            List<PluginVersion> versions = repo.getVersions(record.getPluginId(), platform, null);

            Set<McVersion> allSupported = new LinkedHashSet<>();
            for (PluginVersion pv : versions) {
                List<McVersion> parsed = McVersion.parseAll(pv.getMcVersions());
                allSupported.addAll(parsed);
            }
            return new ArrayList<>(allSupported);

        } catch (Exception e) {
            log.fine("[MCPM:syu] fetchSupportedMcVersions failed for "
                    + record.getName() + ": " + e.getMessage());
            return List.of();
        }
    }

    /**
     * Fetch the latest plugin version string that runs on at most {@code maxMcVersion}.
     */
    private String fetchLatestPluginVersionString(InstallRecord record,
                                                   ServerPlatform platform,
                                                   McVersion maxMcVersion) {
        try {
            PluginRepository repo = findRepo(record.getSource());
            if (repo == null) return "?";
            PluginVersion v = repo.getLatestVersion(
                    record.getPluginId(), platform, maxMcVersion.canonical());
            return v != null ? v.getVersion() : "?";
        } catch (Exception e) {
            return "?";
        }
    }

    /** Fetch the latest build string for the given MC version from the core API. */
    private String fetchLatestCoreBuild(McVersion mcVersion, ServerPlatform platform) {
        // Delegate to CoreUpdater which now uses the v3 API with STABLE channel filtering.
        // CoreUpdater can be null in unit tests where the plugin is mocked; we treat
        // that as "no core build info available" and return null so the caller
        // (coreNeedsUpdate) falls back to a no-op.
        return plugin.getCoreUpdater() != null
                ? plugin.getCoreUpdater().getLatestBuildFor(mcVersion)
                : null;
    }

    private PluginRepository findRepo(String repoId) {
        return repos.get(repoId).orElseGet(() -> {
            // Fallback: try all repos
            return repos.getAll().stream().findFirst().orElse(null);
        });
    }
}
