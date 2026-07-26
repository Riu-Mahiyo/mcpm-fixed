package dev.mcpm.core;

import dev.mcpm.model.McVersion;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.source.PluginRepository;
import dev.mcpm.source.RepositoryManager;
import org.bukkit.command.CommandSender;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Cross-repository compatibility check between a target MC version
 * and a set of installed plugins.
 *
 * <h2>Why this exists</h2>
 * <p>{@code /mcpm syu --core 1.21.4} is a destructive action: the
 * operator wants to know "if I bump the server, will anything
 * <em>break</em>?" The answer requires looking up, for each
 * installed plugin, whether the repository (SpigotMC, Modrinth,
 * GitHub, CurseForge) has any version that supports the target MC
 * version. If yes, the plugin is "compatible" and can be upgraded.
 * If no, the plugin is "incompatible" and the operator should be
 * told so they can decide whether to keep using it on the new core
 * anyway (with {@code --force-incompatible}).</p>
 *
 * <h2>Heuristic</h2>
 * <p>For each installed plugin we ask its associated repository
 * (resolved via {@link RepositoryManager}) for a list of versions.
 * A plugin is "compatible" if at least one version reports
 * {@link PluginVersion#supportsMcVersion(String)} as true. We don't
 * require the same version to also be available right now — the
 * point is "could you upgrade to it", not "is it the latest".</p>
 */
public final class CompatibilityChecker {

    private final RepositoryManager repos;
    private final Logger log;
    /**
     * Per-checker cache of repo lookups, keyed by
     * {@code <pluginId>|<repoId>|<targetMcVersion>}. We hold entries
     * for {@link #CACHE_TTL} to avoid hammering public APIs on every
     * {@code /mcpm syu} invocation. Cleared whenever a new
     * {@code CompatibilityChecker} is constructed.
     */
    private final Map<String, CachedVersionLookup> cache = new HashMap<>();
    private static final Duration CACHE_TTL = Duration.ofHours(1);

    public CompatibilityChecker(RepositoryManager repos, Logger log) {
        this.repos = repos;
        this.log = log;
    }

    /** Test seam: drop all cached entries. */
    void clearCache() { cache.clear(); }

    /** Result for a single plugin. */
    public static final class IncompatiblePlugin {
        public final ScannedPlugin plugin;
        public final String reason;       // human-readable: "no version found supporting 1.21.4 on modrinth"
        public IncompatiblePlugin(ScannedPlugin plugin, String reason) {
            this.plugin = plugin;
            this.reason = reason;
        }
    }

    public static final class Result {
        public final List<ScannedPlugin> compatible;
        public final List<IncompatiblePlugin> incompatible;
        public final List<ScannedPlugin> unknown;   // repo lookup failed; treat as compatible with warning
        public Result(List<ScannedPlugin> c, List<IncompatiblePlugin> i, List<ScannedPlugin> u) {
            this.compatible = c;
            this.incompatible = i;
            this.unknown = u;
        }
    }

    /**
     * Check each scanned plugin against {@code target}. Plugins that
     * aren't managed by mcpm (no InstallRecord) are passed as
     * "unknown" — we don't query the repos for them, since the
     * operator installed them manually and we have no canonical id.
     */
    public Result check(List<ScannedPlugin> scanned, McVersion target) {
        List<ScannedPlugin> compatible = new ArrayList<>();
        List<IncompatiblePlugin> incompatible = new ArrayList<>();
        List<ScannedPlugin> unknown = new ArrayList<>();
        String targetStr = target.toString();

        for (ScannedPlugin sp : scanned) {
            // Skip plugins without a runtime name — we can't query a
            // repo for them. The operator can /mcpm custom mark them
            // if they want explicit treatment.
            String id = sp.getId();
            if (id == null || id.isBlank() || "unknown".equals(id)) {
                unknown.add(sp);
                continue;
            }

            // We rely on the caller to pre-filter managed plugins.
            // If a scanned plugin has no source, we can't tie it to a
            // repo, so mark unknown.
            String source = sp.getSource();
            if (source == null || source.isBlank()) {
                unknown.add(sp);
                continue;
            }

            PluginRepository repo = repos.get(source).orElse(null);
            if (repo == null) {
                unknown.add(sp);
                continue;
            }

            try {
                List<PluginVersion> versions = lookupVersionsCached(repo, id, targetStr);
                if (versions == null || versions.isEmpty()) {
                    incompatible.add(new IncompatiblePlugin(sp,
                            "no versions listed for " + targetStr + " on " + source));
                    continue;
                }
                boolean anySupports = false;
                for (PluginVersion v : versions) {
                    if (v.supportsMcVersion(targetStr)) { anySupports = true; break; }
                }
                if (anySupports) compatible.add(sp);
                else incompatible.add(new IncompatiblePlugin(sp,
                        "no version on " + source + " supports " + targetStr
                                + " (latest " + versions.get(0).getVersion() + " doesn't either)"));
            } catch (Exception e) {
                // Don't fail the whole check on one bad repo call.
                log.fine("[MCPM:Compat] " + id + " repo lookup failed: " + e.getMessage());
                unknown.add(sp);
            }
        }
        return new Result(compatible, incompatible, unknown);
    }

    /**
     * Look up versions with a TTL cache. The cache key is
     * {@code <pluginId>|<repoId>|<targetMcVersion>}; entries are dropped
     * after {@link #CACHE_TTL}. Exceptions are NOT cached — a transient
     * network failure should be retried on the next call.
     */
    private List<PluginVersion> lookupVersionsCached(PluginRepository repo,
                                                    String pluginId,
                                                    String targetMc) {
        String key = pluginId + "|" + repo.getId() + "|" + targetMc;
        CachedVersionLookup cached = cache.get(key);
        Instant now = Instant.now();
        if (cached != null && cached.expiresAt.isAfter(now)) {
            return cached.versions;
        }
        List<PluginVersion> fresh = repo.getVersions(pluginId,
                dev.mcpm.model.ServerPlatform.PAPER, targetMc);
        cache.put(key, new CachedVersionLookup(fresh, now.plus(CACHE_TTL)));
        return fresh;
    }

    private record CachedVersionLookup(List<PluginVersion> versions, Instant expiresAt) { }
}
