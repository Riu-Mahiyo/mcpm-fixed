package dev.mcpm.scanner;

import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.source.PluginRepository;
import dev.mcpm.source.RepositoryManager;
import dev.mcpm.util.JsonUtil;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Heuristic detector for "custom" plugins — plugins that don't appear
 * on any public repository (SpigotMC, Modrinth, GitHub, CurseForge).
 *
 * <h2>Why this exists</h2>
 * <p>Operators often have private / internal plugins on their server
 * that they wrote themselves or that come from a private fork. These
 * plugins aren't on SpigotMC or Modrinth, so {@code /mcpm syu}
 * can't decide whether they're compatible with a new core version.
 * The detector flags them so the operator can either:</p>
 * <ul>
 *   <li>Mark them as custom explicitly via {@code /mcpm custom mark}
 *       (persisted to {@code config.yml}); or</li>
 *   <li>Wait for the auto-detector to label them as custom by
 *       querying public repos and finding no exact-name match.</li>
 * </ul>
 *
 * <h2>Heuristic</h2>
 * <p>For each scanned plugin with a non-blank display name, we query
 * SpigotMC and Modrinth with a top-3 search. A plugin is "custom"
 * (i.e. definitely private) if:</p>
 * <ol>
 *   <li>Neither repo returns a result whose {@code name} matches the
 *       scanned plugin's display name case-insensitively; AND</li>
 *   <li>The operator has not previously marked it as not-custom
 *       (a config override is checked first).</li>
 * </ol>
 * <p>The detector is intentionally conservative: false positives
 * (labelling a public plugin as custom) are a minor annoyance; false
 * negatives (labelling a custom plugin as public) would mislead the
 * operator into expecting compatibility-check results that never
 * arrive.</p>
 */
public final class CustomPluginDetector {

    private final RepositoryManager repos;
    private final Logger log;
    /** Plugin ids (lowercase) the operator has confirmed as public. */
    private final Set<String> notCustomOverrides = new HashSet<>();

    public CustomPluginDetector(RepositoryManager repos, Logger log) {
        this.repos = repos;
        this.log = log;
    }

    /** Manually mark a plugin as NOT custom (e.g. after a false positive). */
    public void markNotCustom(String pluginId) {
        if (pluginId != null) notCustomOverrides.add(pluginId.toLowerCase(Locale.ROOT));
    }
    public void unmarkNotCustom(String pluginId) {
        if (pluginId != null) notCustomOverrides.remove(pluginId.toLowerCase(Locale.ROOT));
    }
    public Set<String> getNotCustomOverrides() { return Set.copyOf(notCustomOverrides); }

    /**
     * Manually-confirmed custom plugin ids. A plugin in this set will
     * always be evaluated as custom, even if the live detector would
     * otherwise find a public-repo match. The operator uses this when
     * they know the plugin is private even though a same-name public
     * plugin exists.
     */
    private final Set<String> isCustomOverrides = new HashSet<>();

    public void markCustom(String pluginId) {
        if (pluginId != null) isCustomOverrides.add(pluginId.toLowerCase(Locale.ROOT));
    }
    public void unmarkCustom(String pluginId) {
        if (pluginId != null) isCustomOverrides.remove(pluginId.toLowerCase(Locale.ROOT));
    }
    public Set<String> getCustomOverrides() { return Set.copyOf(isCustomOverrides); }

    /**
     * Decide whether a single plugin is custom. The result is
     * returned alongside a short human-readable reason so the caller
     * can show it in {@code /mcpm custom list}.
     */
    public Decision evaluate(ScannedPlugin sp) {
        if (sp == null) return new Decision(false, "null plugin");
        if (sp.getId() != null && isCustomOverrides.contains(
                sp.getId().toLowerCase(Locale.ROOT))) {
            return new Decision(true, "operator-marked as custom");
        }
        if (sp.getId() != null && notCustomOverrides.contains(
                sp.getId().toLowerCase(Locale.ROOT))) {
            return new Decision(false, "operator-marked as public");
        }
        if (sp.getDisplayName() == null || sp.getDisplayName().isBlank()) {
            return new Decision(false, "no display name");
        }
        // Plugins that are already mcpm-managed are presumed public
        // — they came from a repo.
        if (sp.isMcpmManaged()) {
            return new Decision(false, "mcpm-managed (from "
                    + sp.getSource() + ")");
        }

        String needle = sp.getDisplayName();
        for (String repoId : new String[]{"spigotmc", "modrinth"}) {
            PluginRepository repo = repos.get(repoId).orElse(null);
            if (repo == null) continue;
            try {
                List<PluginEntry> hits = repo.search(needle, ServerPlatform.PAPER, 3);
                if (hits == null) continue;
                for (PluginEntry e : hits) {
                    if (e.getName() != null
                            && e.getName().equalsIgnoreCase(needle)) {
                        return new Decision(false, "matched " + e.getName()
                                + " on " + repoId);
                    }
                }
            } catch (Exception e) {
                log.fine("[MCPM:CustomDetector] " + repoId + " search failed: "
                        + e.getMessage());
            }
        }
        return new Decision(true, "no exact-name match on spigotmc/modrinth");
    }

    /** Result of a single detection. */
    public record Decision(boolean isCustom, String reason) { }
}
