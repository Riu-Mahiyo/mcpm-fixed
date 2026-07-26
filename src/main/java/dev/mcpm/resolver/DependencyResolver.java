package dev.mcpm.resolver;

import dev.mcpm.model.Dependency;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.source.RepositoryManager;

import java.util.*;
import java.util.logging.Logger;

/**
 * Resolves transitive plugin dependencies using Kahn's algorithm
 * (topological sort on a directed acyclic graph).
 *
 * Example:
 *   Install EssentialsX
 *   → depends on: Vault
 *   → Vault depends on: (nothing)
 *   Install order: [Vault, EssentialsX]
 *
 * Handles:
 *   - Transitive dependencies (A → B → C)
 *   - Optional dependencies (skipped if not found)
 *   - Conflict detection (A conflicts with B)
 *   - Cycle detection (error on circular deps)
 *   - Already-installed plugins (skipped)
 */
public class DependencyResolver {

    private final RepositoryManager repos;
    private final Logger log;

    public DependencyResolver(RepositoryManager repos, Logger log) {
        this.repos = repos;
        this.log   = log;
    }

    /** Result of a dependency resolution. */
    public record ResolutionResult(
            /** Plugins to install in order (index 0 first). */
            List<PluginVersion> installOrder,
            /** Plugins that were skipped (already installed). */
            List<String> alreadyInstalled,
            /** Optional dependencies that could not be found. */
            List<String> missingOptional,
            /** Conflict pairs detected: (pluginA, conflictsWith). */
            List<String[]> conflicts
    ) {}

    /**
     * Resolve all dependencies for a target plugin version.
     *
     * @param target            The version the user wants to install
     * @param platform          The server platform for compatibility filtering
     * @param mcVersion         MC version for compatibility filtering
     * @param installedPlugins  Set of plugin IDs already installed (skip these)
     * @return Resolution result, or throws {@link ResolutionException} on failure
     */
    public ResolutionResult resolve(
            PluginVersion target,
            ServerPlatform platform,
            String mcVersion,
            Set<String> installedPlugins) throws ResolutionException {

        // node ID → PluginVersion
        Map<String, PluginVersion> graph = new LinkedHashMap<>();
        // node ID → set of dependency IDs (edges point to deps)
        Map<String, Set<String>> edges   = new LinkedHashMap<>();

        List<String> alreadyInstalled = new ArrayList<>();
        List<String> missingOptional  = new ArrayList<>();
        List<String[]> conflicts      = new ArrayList<>();

        // BFS to build the full dependency graph
        Queue<PluginVersion> queue = new ArrayDeque<>();
        queue.add(target);

        while (!queue.isEmpty()) {
            PluginVersion current = queue.poll();
            String nodeId = current.getPluginId();

            if (graph.containsKey(nodeId)) continue; // Already visited
            graph.put(nodeId, current);
            edges.put(nodeId, new LinkedHashSet<>());

            for (Dependency dep : current.getDependencies()) {
                String depId = dep.pluginId();

                // Skip already-installed deps
                if (installedPlugins.contains(depId.toLowerCase())) {
                    alreadyInstalled.add(depId);
                    continue;
                }

                // Resolve the dependency
                PluginVersion depVersion = repos.resolveLatest(depId, platform, mcVersion);

                if (depVersion == null) {
                    if (dep.required()) {
                        throw new ResolutionException(
                                "Required dependency not found: §e" + depId
                                + " §c(needed by §e" + nodeId + "§c)");
                    } else {
                        missingOptional.add(depId);
                        log.warning("[MCPM] Optional dependency not found: " + depId);
                        continue;
                    }
                }

                // Check conflicts
                for (String conflict : depVersion.getConflicts()) {
                    if (graph.containsKey(conflict) || installedPlugins.contains(conflict.toLowerCase())) {
                        conflicts.add(new String[]{depId, conflict});
                    }
                }

                edges.get(nodeId).add(depId);
                if (!graph.containsKey(depId)) queue.add(depVersion);
            }
        }

        // Topological sort (Kahn's algorithm)
        List<PluginVersion> installOrder = topologicalSort(graph, edges);

        return new ResolutionResult(installOrder, alreadyInstalled, missingOptional, conflicts);
    }

    /**
     * Kahn's algorithm for topological sort.
     * Returns nodes in dependency-first order (leaves before roots).
     */
    private List<PluginVersion> topologicalSort(
            Map<String, PluginVersion> graph,
            Map<String, Set<String>> edges) throws ResolutionException {

        // In-degree count for each node (how many nodes depend on it)
        Map<String, Integer> inDegree = new HashMap<>();
        for (String id : graph.keySet()) inDegree.put(id, 0);
        for (Set<String> deps : edges.values()) {
            for (String dep : deps) inDegree.merge(dep, 1, Integer::sum);
        }

        // Start with nodes that nothing depends on yet (in-degree 0 = no dependents)
        // Actually for install order: we want deps first, so we reverse:
        // Nodes with no outgoing edges (no deps) go first.
        Queue<String> ready = new ArrayDeque<>();
        for (Map.Entry<String, Set<String>> e : edges.entrySet()) {
            if (e.getValue().isEmpty()) ready.add(e.getKey());
        }

        List<PluginVersion> sorted = new ArrayList<>();
        Map<String, Set<String>> remaining = new HashMap<>();
        for (Map.Entry<String, Set<String>> e : edges.entrySet())
            remaining.put(e.getKey(), new HashSet<>(e.getValue()));

        // Track reverse edges (who depends on this node)
        Map<String, Set<String>> dependents = new HashMap<>();
        for (String id : graph.keySet()) dependents.put(id, new HashSet<>());
        for (Map.Entry<String, Set<String>> e : edges.entrySet()) {
            for (String dep : e.getValue()) dependents.get(dep).add(e.getKey());
        }

        while (!ready.isEmpty()) {
            String current = ready.poll();
            sorted.add(graph.get(current));

            // For each node that depends on current, remove current from their dep list
            for (String dependent : dependents.getOrDefault(current, Set.of())) {
                Set<String> deps = remaining.get(dependent);
                if (deps != null) {
                    deps.remove(current);
                    if (deps.isEmpty()) ready.add(dependent);
                }
            }
        }

        if (sorted.size() != graph.size()) {
            throw new ResolutionException(
                    "Circular dependency detected in plugin dependency graph!");
        }

        return sorted;
    }

    /** Checked exception for resolution failures. */
    public static class ResolutionException extends Exception {
        public ResolutionException(String message) { super(message); }
    }
}
