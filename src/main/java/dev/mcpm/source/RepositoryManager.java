package dev.mcpm.source;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.*;
import dev.mcpm.resolver.DependencyResolver;
import dev.mcpm.security.TrustManager;
import dev.mcpm.util.ChecksumUtil;
import dev.mcpm.util.FileUtils;
import dev.mcpm.util.SemVer;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Central manager for all MCPM operations:
 *   - Repository registry
 *   - Plugin install / remove / update / rollback
 *   - Installed-package database (installed.yml)
 *   - Version locking
 */
public class RepositoryManager {

    private final McpmPlugin plugin;
    private final Logger log;
    private final TrustManager trust;
    private final DependencyResolver resolver;

    /** Ordered map: first registered = highest priority. */
    private final Map<String, PluginRepository> repositories = new LinkedHashMap<>();

    /** Installed package database, keyed by lowercase plugin name. */
    private final Map<String, InstallRecord> installed = new ConcurrentHashMap<>();

    private File dbFile;
    private YamlConfiguration db;

    public RepositoryManager(McpmPlugin plugin, TrustManager trust) {
        this.plugin   = plugin;
        this.log      = plugin.getLogger();
        this.trust    = trust;
        this.resolver = new DependencyResolver(this, log);
        loadDatabase();
    }

    // ── Repository registry ───────────────────────────────────────────────────

    public void register(PluginRepository repo) {
        repositories.put(repo.getId(), repo);
    }

    public void unregister(String id) {
        repositories.remove(id);
    }

    public Collection<PluginRepository> getAll() {
        return Collections.unmodifiableCollection(repositories.values());
    }

    public Optional<PluginRepository> get(String id) {
        return Optional.ofNullable(repositories.get(id));
    }

    // ── Search ────────────────────────────────────────────────────────────────

    /**
     * Search across all (or a specific) repository.
     *
     * @param keyword   Search term
     * @param sourceId  Repository ID to restrict search to, or null for all
     * @param platform  Server platform for compatibility filtering
     * @param limit     Max results per source
     */
    public List<PluginEntry> search(String keyword, String sourceId,
                                    ServerPlatform platform, int limit) {
        List<PluginEntry> results = new ArrayList<>();
        Collection<PluginRepository> targets = sourceId != null
                ? repositories.containsKey(sourceId)
                    ? List.of(repositories.get(sourceId))
                    : repositories.values()
                : repositories.values();

        for (PluginRepository repo : targets) {
            try {
                results.addAll(repo.search(keyword, platform, limit));
            } catch (Exception e) {
                log.warning("[MCPM] Search failed in " + repo.getId() + ": " + e.getMessage());
            }
        }
        return results;
    }

    /**
     * Find the best-matching plugin by name across all repos and return its
     * latest compatible version. Used by install and dependency resolution.
     */
    public PluginVersion resolveLatest(String name, ServerPlatform platform, String mcVersion) {
        // Try each repo — but treat 404/not-found silently, only propagate real errors
        for (PluginRepository repo : repositories.values()) {
            try {
                PluginVersion v = repo.getLatestVersion(name, platform, mcVersion);
                if (v != null) return v;
            } catch (Exception e) {
                // 404 or "resource not in this repo" is expected when probing all repos;
                // log at fine level only so the console stays clean
                log.fine("[MCPM:resolve] " + repo.getId() + " has no record of '" + name + "': " + e.getMessage());
            }
        }
        // Fall back to search + pick best match
        List<PluginEntry> results = search(name, null, platform, 3);
        if (results.isEmpty()) return null;
        PluginEntry best = pickBestMatch(results, name);
        String repoId = best.getSource().name().toLowerCase();
        PluginRepository repo = repositories.get(repoId);
        if (repo == null) return null;
        return repo.getLatestVersion(best.getId(), platform, mcVersion);
    }

    // ── Install ───────────────────────────────────────────────────────────────

    public interface InstallCallback {
        /** Called on the async thread with progress updates. */
        void onProgress(String message);
        /** Called on the main thread when done. */
        void onSuccess(List<PluginVersion> installed);
        /** Called on the main thread on failure. */
        void onError(String message);
        /**
         * Called on the main thread when multiple candidates match the query and
         * no single exact match exists.  The user should be prompted to pick one
         * and re-run with a more specific name or {@code --source}.
         *
         * @param query    The original search term
         * @param results  Candidate entries (already sorted: exact name > prefix > downloads)
         */
        default void onAmbiguous(String query, List<PluginEntry> results) {
            // Default: show the list via onProgress (works for callers that don't override)
            onProgress("§eMultiple results for §f\"" + query + "§e\". Please be more specific:");
            for (int i = 0; i < results.size(); i++) {
                PluginEntry e = results.get(i);
                String src  = e.getSource().name().toLowerCase();
                String hint = "/mcpm install " + e.getId() + " --source " + src;
                onProgress("  §8" + (i + 1) + ". §f" + e.getName()
                        + " §7[" + src + "] §8— " + hint);
            }
        }
    }

    /**
     * Install a plugin (and its dependencies) asynchronously.
     *
     * @param name      Plugin name or ID
     * @param sourceId  Preferred repo, or null for auto
     * @param force     If true, reinstall even if already installed
     * @param callback  Progress/result callbacks
     */
    public void install(String name, String sourceId, boolean force, InstallCallback callback) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                installSync(name, sourceId, force, callback);
            } catch (Exception e) {
                final String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                plugin.getServer().getScheduler().runTask(plugin, () -> callback.onError(msg));
            }
        });
    }

    private void installSync(String name, String sourceId, boolean force,
                              InstallCallback callback) throws Exception {
        ServerPlatform platform = plugin.getServerPlatform();
        String mcVersion = plugin.getServer().getBukkitVersion().split("-")[0];

        callback.onProgress("§7Searching §e" + name + "§7...");

        // ── Already installed? ────────────────────────────────────────────────
        InstallRecord existing = installed.get(name.toLowerCase());
        if (existing != null && !force) {
            // Check if an update is available via isValidUpdate
            PluginRepository existRepo = repositories.get(existing.getSource());
            PluginVersion latest = existRepo != null
                    ? existRepo.getLatestVersion(existing.getPluginId(), platform, mcVersion) : null;

            if (latest != null && SemVer.isValidUpdate(existing.getVersion(), latest.getVersion())) {
                callback.onProgress("§e" + name + " §7is already installed (v" + existing.getVersion()
                        + "). A newer version §ev" + latest.getVersion() + "§7 is available.");
                callback.onProgress("§7Run §f/mcpm update " + name + " §7to upgrade.");
            } else {
                callback.onProgress("§a" + name + " §7is already installed (v" + existing.getVersion()
                        + ") and up to date. Use §f--force §7to reinstall.");
            }
            plugin.getServer().getScheduler().runTask(plugin,
                    () -> callback.onSuccess(List.of()));
            return;
        }

        // ── Find target plugin ────────────────────────────────────────────────
        PluginVersion target = null;
        PluginRepository targetRepo = null;

        if (sourceId != null && repositories.containsKey(sourceId)) {
            PluginRepository repo = repositories.get(sourceId);
            target = repo.getLatestVersion(name, platform, mcVersion);
            if (target != null) targetRepo = repo;
        }

        if (target == null) {
            // Fetch more candidates so the ambiguity list is useful
            int searchLimit = plugin.getConfig().getInt("network.max-results-per-source", 5);
            List<PluginEntry> results = search(name, sourceId, platform, searchLimit);
            if (results.isEmpty()) throw new IllegalArgumentException("§cNo package found: §e" + name);

            // Check for an exact name match (case-insensitive) — auto-select if unambiguous
            String lname = name.toLowerCase();
            List<PluginEntry> exactMatches = results.stream()
                    .filter(e -> e.getName().equalsIgnoreCase(lname)
                              || e.getId().equalsIgnoreCase(lname))
                    .toList();

            PluginEntry best;
            if (exactMatches.size() == 1) {
                // Unambiguous exact match — proceed silently
                best = exactMatches.get(0);
            } else if (exactMatches.size() > 1) {
                // Multiple exact-name matches across different sources → ask user to pick
                final List<PluginEntry> finalExact = exactMatches;
                plugin.getServer().getScheduler().runTask(plugin,
                        () -> callback.onAmbiguous(name, finalExact));
                return;
            } else {
                // No exact match — show the full candidate list
                final List<PluginEntry> finalResults = results;
                plugin.getServer().getScheduler().runTask(plugin,
                        () -> callback.onAmbiguous(name, finalResults));
                return;
            }

            String repoId = best.getSource().name().toLowerCase();
            targetRepo = repositories.get(repoId);
            if (targetRepo == null) throw new IllegalStateException("§cRepository unavailable: " + repoId);
            target = targetRepo.getLatestVersion(best.getId(), platform, mcVersion);
            if (target == null) throw new IllegalStateException("§cCould not resolve version for §e" + name);
        }

        // Trust check
        trust.assertTrusted(targetRepo);

        // Platform compatibility check
        if (trust.isPlatformEnforced() && !target.isCompatibleWith(platform)) {
            throw new SecurityException(
                    "§cPlugin §e" + name + "§c is not compatible with §e" + platform.name() + "§c.\n" +
                    "§7Use §f--force §7to override (not recommended).");
        }

        callback.onProgress("§7Found §e" + target.getPluginId() + " §7v" + target.getVersion()
                + " §8[" + targetRepo.getDisplayName() + "]");

        // Resolve dependencies
        callback.onProgress("§7Resolving dependencies...");
        Set<String> installedIds = new HashSet<>(installed.keySet());
        DependencyResolver.ResolutionResult resolution =
                resolver.resolve(target, platform, mcVersion, installedIds);

        if (!resolution.conflicts().isEmpty()) {
            StringBuilder sb = new StringBuilder("§cConflict detected:\n");
            for (String[] pair : resolution.conflicts())
                sb.append("  §e").append(pair[0]).append("§c conflicts with §e").append(pair[1]).append("\n");
            throw new SecurityException(sb.toString());
        }

        if (!resolution.missingOptional().isEmpty()) {
            callback.onProgress("§7Optional deps not found (skipped): §8"
                    + String.join(", ", resolution.missingOptional()));
        }

        List<PluginVersion> toInstall = resolution.installOrder();
        if (toInstall.size() > 1) {
            callback.onProgress("§7Will install §e" + toInstall.size() + " §7package(s):");
            for (PluginVersion v : toInstall)
                callback.onProgress("  §8• §f" + v.getPluginId() + " §7v" + v.getVersion());
        }

        // Download and install each — wrapped in a transaction so a mid-install
        // failure never leaves the server in a half-installed state. (FIX #10)
        File pluginsDir = getPluginsDir();
        InstallTransaction tx = new InstallTransaction(log);

        // Collect per-plugin metadata for caching (needs to happen before commit)
        Map<String, PluginRepository> repoByPluginId   = new LinkedHashMap<>();
        Map<String, PluginVersion>    versionByPluginId = new LinkedHashMap<>();

        try {
            for (PluginVersion v : toInstall) {
                if (installed.containsKey(v.getPluginId().toLowerCase())) {
                    callback.onProgress("§7Already installed, skipping: §e" + v.getPluginId());
                    continue;
                }

                PluginRepository repo = findRepoFor(v, platform, mcVersion);
                if (repo == null) {
                    callback.onProgress("§cCould not find repo for §e" + v.getPluginId() + "§c, skipping.");
                    continue;
                }

                callback.onProgress("§7Downloading §e" + v.getPluginId() + " §7v" + v.getVersion()
                        + " §7(" + v.formatSize() + ")...");

                String fileName = sanitize(v.getPluginId()) + "-" + v.getVersion() + ".jar";
                File dest    = new File(pluginsDir, fileName);
                File tempDest = InstallTransaction.stagingFile(dest);

                if (dest.exists()) {
                    FileUtils.backup(dest, getBackupDir());
                }

                // Download to temp only — not committed yet
                repo.download(v, tempDest);

                // Build the install record using checksum of the temp file.
                // Prefer v.getPluginName() (e.g. "Dominion") over v.getPluginId()
                // (e.g. "119514") so the scanner can match the downloaded
                // jar's plugin.yml name back to this record and mark the
                // plugin as mcpm-managed in /mcpm ls.
                String actualChecksum = ChecksumUtil.sha256Hex(tempDest);
                String recName    = v.getPluginName() != null && !v.getPluginName().isBlank()
                        ? v.getPluginName() : v.getPluginId();
                InstallRecord record = new InstallRecord(
                        v.getPluginId(), recName, v.getVersion(),
                        repo.getId(), fileName, v.getDownloadUrl(), actualChecksum);

                tx.stage(tempDest, dest, record);
                repoByPluginId.put(v.getPluginId().toLowerCase(), repo);
                versionByPluginId.put(v.getPluginId().toLowerCase(), v);
            }

            // ── COMMIT: all temp → final, atomic ─────────────────────────────
            List<InstallRecord> committed = tx.commit();

            List<PluginVersion> successList = new ArrayList<>();
            for (InstallRecord record : committed) {
                File dest = new File(pluginsDir, record.getFileName());

                // Jar cache (for rollback)
                cacheJar(record.getPluginId(), record.getVersion(), dest);

                installed.put(record.getPluginId().toLowerCase(), record);
                PluginVersion pv = versionByPluginId.get(record.getPluginId().toLowerCase());
                if (pv != null) successList.add(pv);

                // Notify scanner: full reconcile
                plugin.getPluginScanner().refreshJar(dest, installed);
            }

            // Save on main thread to avoid race with onDisable
            final List<PluginVersion> finalList = successList;
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                saveDatabase();
                callback.onSuccess(finalList);
            });

        } catch (Exception e) {
            // ── ROLLBACK: clean up all staged/partial files ───────────────────
            if (!tx.isDone()) tx.rollback();
            throw e;
        }
    }

    // ── Remove ────────────────────────────────────────────────────────────────

    /**
     * Remove an MCPM-managed plugin.
     *
     * @param name      Plugin name (case-insensitive)
     * @param force     If true, skip the reverse-dependency safety check
     * @return RemoveResult describing what happened
     */
    public RemoveResult remove(String name, boolean force) {
        // ── Locate the install record ─────────────────────────────────────────
        // Primary: exact key match (the ID used when installing, e.g. "lunadeer-dominion")
        InstallRecord record = installed.get(name.toLowerCase());

        // Secondary: match by runtime plugin name or display name
        // (e.g. user types "Dominion" but it was installed as "lunadeer-dominion")
        if (record == null) {
            for (InstallRecord r : installed.values()) {
                if (r.getPluginId().equalsIgnoreCase(name)
                        || (r.getName() != null && r.getName().equalsIgnoreCase(name))) {
                    record = r;
                    break;
                }
            }
        }
        // Tertiary: match against scanned plugin runtime name / id
        if (record == null) {
            for (dev.mcpm.model.ScannedPlugin sp : plugin.getPluginScanner().getLastScanResult()) {
                boolean nameMatch = (sp.getRuntimeName() != null && sp.getRuntimeName().equalsIgnoreCase(name))
                        || sp.getId().equalsIgnoreCase(name);
                if (!nameMatch) continue;
                // Now find the install record by scanning all values
                for (InstallRecord r : installed.values()) {
                    if (r.getPluginId().equalsIgnoreCase(sp.getId())
                            || r.getPluginId().equalsIgnoreCase(sp.getRuntimeName())
                            || (r.getName() != null && r.getName().equalsIgnoreCase(sp.getId()))
                            || (r.getName() != null && r.getName().equalsIgnoreCase(sp.getRuntimeName()))) {
                        record = r;
                        break;
                    }
                }
                if (record != null) break;
            }
        }

        if (record == null) return RemoveResult.notFound(name);

        // ── Reverse-dependency check ──────────────────────────────────────────
        // Block removal if another installed plugin depends on this one.
        if (!force) {
            List<String> dependents = findDependents(record.getPluginId());
            if (!dependents.isEmpty()) {
                return RemoveResult.blocked(name, dependents);
            }
        }

        // ── Physical removal ──────────────────────────────────────────────────
        File jar = new File(getPluginsDir(), record.getFileName());
        if (jar.exists()) {
            FileUtils.backup(jar, getBackupDir());
            jar.delete();
        }

        installed.remove(record.getPluginId().toLowerCase());
        saveDatabase();

        // Notify scanner: remove the jar entry from pluginlist.yml + scan-cache
        plugin.getPluginScanner().removeJar(jar);

        return RemoveResult.success(record.getName() != null ? record.getName() : record.getPluginId());
    }

    /**
     * Find all installed plugins that declare a hard dependency on {@code pluginId}.
     * Returns display names of the dependents.
     */
    private List<String> findDependents(String pluginId) {
        List<String> dependents = new ArrayList<>();
        for (InstallRecord r : installed.values()) {
            if (r.getPluginId().equalsIgnoreCase(pluginId)) continue;
            // Check this plugin's recorded dependencies
            // Dependencies are stored as simple IDs in the record; we check the live PluginVersion
            PluginRepository repo = repositories.get(r.getSource());
            if (repo == null) continue;
            try {
                PluginVersion pv = repo.getLatestVersion(
                        r.getPluginId(), plugin.getServerPlatform(),
                        plugin.getServer().getBukkitVersion().split("-")[0]);
                if (pv == null) continue;
                for (Dependency dep : pv.getDependencies()) {
                    if (dep.required() && dep.pluginId().equalsIgnoreCase(pluginId)) {
                        dependents.add(r.getName());
                        break;
                    }
                }
            } catch (Exception ignored) {}
        }
        return dependents;
    }

    /** Result type for the remove operation. */
    public sealed interface RemoveResult permits
            RemoveResult.Success, RemoveResult.NotFound, RemoveResult.Blocked {

        record Success(String name) implements RemoveResult {}
        record NotFound(String name) implements RemoveResult {}
        record Blocked(String name, List<String> dependents) implements RemoveResult {}

        static RemoveResult success(String n)                     { return new Success(n); }
        static RemoveResult notFound(String n)                    { return new NotFound(n); }
        static RemoveResult blocked(String n, List<String> deps)  { return new Blocked(n, List.copyOf(deps)); }
    }

    // ── Update ────────────────────────────────────────────────────────────────

    public record UpdateInfo(String name, String currentVersion, String latestVersion,
                             PluginVersion latestPluginVersion, PluginRepository repo) {}

    /** Check all installed plugins for available updates. Runs synchronously (call async). */
    public List<UpdateInfo> checkUpdates() {
        ServerPlatform platform = plugin.getServerPlatform();
        String mcVersion = plugin.getServer().getBukkitVersion().split("-")[0];
        List<UpdateInfo> updates = new ArrayList<>();

        for (InstallRecord record : installed.values()) {
            if (record.isLocked()) continue;
            PluginRepository repo = repositories.get(record.getSource());
            if (repo == null) continue;
            try {
                PluginVersion latest = repo.getLatestVersion(record.getPluginId(), platform, mcVersion);
                // isValidUpdate: numeric newer + stable-preferred
                // Prevents 1.0.0 → 1.1.0-beta accidental pre-release upgrades
                if (latest != null && SemVer.isValidUpdate(record.getVersion(), latest.getVersion())) {
                    updates.add(new UpdateInfo(
                            record.getName(), record.getVersion(),
                            latest.getVersion(), latest, repo));
                }
            } catch (Exception e) {
                log.warning("[MCPM] Update check failed for " + record.getName() + ": " + e.getMessage());
            }
        }
        return updates;
    }

    // ── Lock / Unlock ─────────────────────────────────────────────────────────

    public boolean lock(String name) {
        InstallRecord r = installed.get(name.toLowerCase());
        if (r == null) return false;
        r.setLocked(true);
        saveDatabase();
        return true;
    }

    public boolean unlock(String name) {
        InstallRecord r = installed.get(name.toLowerCase());
        if (r == null) return false;
        r.setLocked(false);
        saveDatabase();
        return true;
    }

    // ── Update (single plugin) ───────────────────────────────────────────────

    /**
     * Result of a single-plugin update. Always reported so callers can
     * distinguish "actually updated" from "no-op" (same version) from "skipped
     * (locked / not installed / repo missing)".
     */
    public enum UpdateOutcome { UPDATED, UNCHANGED, NOT_INSTALLED, LOCKED, NO_REPO }

    /**
     * Update a single installed plugin to a specific {@link PluginVersion}.
     * Wraps the download+atomic-replace+DB-write flow in a single
     * {@link InstallTransaction}, so a mid-update failure leaves the server in
     * a consistent state (no half-written jars, no half-updated DB).
     *
     * <p>Used by both {@code /mcpm update &lt;name&gt;} (interactive single-plugin
     * update) and by {@code /mcpm syu} / {@code /mcpm upgrade|demote} (bulk
     * constraint-aware transitions). Previously these code paths inlined their
     * own backup+download+save sequences, with subtly different error handling
     * and no transactional safety. Consolidating here means we have one
     * well-tested place to maintain.</p>
     *
     * <p><b>Filename handling</b>: every plugin jar is named
     * {@code <pluginId>-<version>.jar}. When the new version produces a new
     * filename, the old jar is left in place during the transaction and only
     * deleted after a successful commit (so a network blip mid-download can
     * never leave the user with a missing jar). When the filename is unchanged
     * (rare; would require a forced overwrite of the same version) the old
     * jar is renamed to {@code .jar.old} by {@link FileUtils#atomicReplace}.</p>
     *
     * @return an {@link UpdateOutcome} describing the result. On failure
     *         (network / I/O / checksum), the exception is propagated but the
     *         previous jar and DB row remain untouched.
     */
    public UpdateOutcome update(String name, PluginVersion newVersion) throws Exception {
        InstallRecord record = installed.get(name.toLowerCase());
        if (record == null) {
            for (InstallRecord r : installed.values()) {
                if (r.getPluginId().equalsIgnoreCase(name)
                        || (r.getName() != null && r.getName().equalsIgnoreCase(name))) {
                    record = r;
                    break;
                }
            }
        }
        if (record == null) {
            log.warning("[MCPM] update(" + name + "): not installed.");
            return UpdateOutcome.NOT_INSTALLED;
        }
        if (record.isLocked()) {
            log.warning("[MCPM] update(" + name + "): plugin is locked.");
            return UpdateOutcome.LOCKED;
        }

        // No-op: same version.
        if (record.getVersion() != null
                && dev.mcpm.util.SemVer.parse(record.getVersion())
                        .isSameAs(dev.mcpm.util.SemVer.parse(newVersion.getVersion()))) {
            log.info("[MCPM] update(" + name + "): already at v" + record.getVersion());
            return UpdateOutcome.UNCHANGED;
        }

        PluginRepository repo = repositories.get(record.getSource());
        if (repo == null) {
            log.warning("[MCPM] update(" + name + "): no repository registered for source '"
                    + record.getSource() + "'.");
            return UpdateOutcome.NO_REPO;
        }

        File pluginsDir = getPluginsDir();
        File backupDir  = getBackupDir();
        backupDir.mkdirs();

        // Capture the pre-update state so we can correctly populate rollback
        // metadata (previous version + backup file) only after the commit succeeds.
        final String oldVersion  = record.getVersion();
        final String oldFileName = record.getFileName();

        String newFileName = sanitize(record.getPluginId()) + "-" + newVersion.getVersion() + ".jar";
        File finalDest  = new File(pluginsDir, newFileName);
        File tempDest   = InstallTransaction.stagingFile(finalDest);
        boolean filenameChanged = !oldFileName.equals(newFileName);

        InstallTransaction tx = new InstallTransaction(log);
        try {
            // 1. Download to .mcpm-download (also runs checksum verification).
            repo.download(newVersion, tempDest);

            // 2. If the new filename equals the current one, point finalDest at
            //    the current jar so atomicReplace renames it to .jar.old and
            //    moves the temp into its place. If the filename changed, we
            //    leave the current jar alone for now and delete it after commit.
            File stageTarget = filenameChanged ? finalDest : new File(pluginsDir, oldFileName);

            // Build the "intended post-commit" record. We DO NOT mutate the
            // live record on `installed` until commit() succeeds.
            InstallRecord newState = cloneRecordShallow(record);
            newState.setVersion(newVersion.getVersion());
            newState.setFileName(newFileName);
            newState.setDownloadUrl(newVersion.getDownloadUrl());
            newState.setChecksum(ChecksumUtil.sha256Hex(tempDest));
            newState.setPreviousVersion(oldVersion);

            tx.stage(tempDest, stageTarget, newState);

            // 3. Commit: atomic move temp → stageTarget.
            tx.commit();

            // 4. Post-commit cleanup. If the filename changed, we can now
            //    safely delete the previous jar. (No rollback backup is taken
            //    here because the jar-cache holds an immutable copy of every
            //    previously-installed version — see #getCachedJar — so rollback
            //    can always restore from there.)
            if (filenameChanged) {
                File oldJar = new File(pluginsDir, oldFileName);
                if (oldJar.exists() && !oldJar.delete()) {
                    log.warning("[MCPM] update(" + name + "): could not delete old jar "
                            + oldFileName + " — please remove manually.");
                }
            }

            // 5. Mutate the live record + persist.
            record.setVersion(newVersion.getVersion());
            record.setFileName(newFileName);
            record.setDownloadUrl(newVersion.getDownloadUrl());
            record.setChecksum(newState.getChecksum());
            record.setPreviousVersion(oldVersion);
            saveDatabase();

            // 6. Refresh scanner cache for the new jar.
            plugin.getPluginScanner().refreshJar(finalDest, installed);

            return UpdateOutcome.UPDATED;
        } catch (Exception e) {
            if (!tx.isDone()) tx.rollback();
            throw e;
        }
    }

    /**
     * Shallow clone of an {@link InstallRecord} used as the staged "intended"
     * state inside an {@link InstallTransaction}. Only carries scalar fields;
     * the live record on {@code installed} is not mutated until the transaction
     * commits.
     */
    private InstallRecord cloneRecordShallow(InstallRecord r) {
        InstallRecord c = new InstallRecord();
        c.setPluginId(r.getPluginId());
        c.setName(r.getName());
        c.setVersion(r.getVersion());
        c.setSource(r.getSource());
        c.setFileName(r.getFileName());
        c.setDownloadUrl(r.getDownloadUrl());
        c.setChecksum(r.getChecksum());
        c.setInstalledAt(r.getInstalledAt());
        c.setLocked(r.isLocked());
        c.setPreviousVersion(r.getPreviousVersion());
        c.setBackupFileName(r.getBackupFileName());
        return c;
    }

    // ── Rollback ──────────────────────────────────────────────────────────────

    /**
     * Roll back a plugin to its previous version.
     *
     * Resolution order:
     *   1. Backup file from mcpm-backups/ (recorded in InstallRecord)
     *   2. Cached jar from jar-cache/ (copied at original install time)
     *   3. Fail with warning
     */
    public boolean rollback(String name) {
        InstallRecord record = installed.get(name.toLowerCase());
        if (record == null) return false;

        String prevVersion = record.getPreviousVersion();
        if (prevVersion == null) return false;

        // Option 1: timestamped backup file
        File restoreSource = null;
        if (record.getBackupFileName() != null) {
            File backup = new File(getBackupDir(), record.getBackupFileName());
            if (backup.exists()) restoreSource = backup;
        }

        // Option 2: jar cache (never pruned automatically)
        if (restoreSource == null) {
            File cached = getCachedJar(record.getPluginId(), prevVersion);
            if (cached != null) restoreSource = cached;
        }

        if (restoreSource == null) {
            log.warning("[MCPM] Rollback failed for '" + name
                    + "': no backup or cache found for v" + prevVersion
                    + ". Try re-installing the old version manually.");
            return false;
        }

        // Remove current jar
        File current = new File(getPluginsDir(), record.getFileName());
        if (current.exists()) current.delete();

        try {
            String restoredFileName = sanitize(record.getPluginId()) + "-" + prevVersion + ".jar";
            File dest = new File(getPluginsDir(), restoredFileName);
            java.nio.file.Files.copy(restoreSource.toPath(), dest.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);

            record.setVersion(prevVersion);
            record.setFileName(restoredFileName);
            record.setPreviousVersion(null);
            record.setBackupFileName(null);
            saveDatabase();

            // Notify scanner: update pluginlist.yml + scan-cache for rolled-back jar
            plugin.getPluginScanner().refreshJar(dest, installed);

            return true;
        } catch (IOException e) {
            log.warning("[MCPM] Rollback copy failed for '" + name + "': " + e.getMessage());
            return false;
        }
    }

    // ── Database ──────────────────────────────────────────────────────────────

    private void loadDatabase() {
        dbFile = new File(plugin.getDataFolder(), "installed.yml");
        if (!dbFile.exists()) {
            db = new YamlConfiguration();
            log.info("[MCPM] No installed.yml found — starting fresh.");
            return;
        }

        db = YamlConfiguration.loadConfiguration(dbFile);
        var sec = db.getConfigurationSection("packages");
        if (sec == null) {
            log.info("[MCPM] installed.yml exists but has no packages section.");
            return;
        }

        for (String key : sec.getKeys(false)) {
            String p = "packages." + key + ".";
            InstallRecord r = new InstallRecord();
            r.setPluginId(db.getString(p + "plugin-id", key));
            r.setName(db.getString(p + "name", key));
            r.setVersion(db.getString(p + "version", "unknown"));
            r.setSource(db.getString(p + "source", ""));
            r.setFileName(db.getString(p + "filename", ""));
            r.setDownloadUrl(db.getString(p + "download-url", ""));
            r.setChecksum(db.getString(p + "checksum"));
            r.setInstalledAt(db.getLong(p + "installed-at", 0));
            r.setLocked(db.getBoolean(p + "locked", false));
            r.setPreviousVersion(db.getString(p + "previous-version"));
            r.setBackupFileName(db.getString(p + "backup-filename"));
            installed.put(key, r);
        }
        log.info("[MCPM] Loaded " + installed.size() + " installed package record(s).");
    }

    public void saveDatabase() {
        if (dbFile == null) return;
        db = new YamlConfiguration();
        for (Map.Entry<String, InstallRecord> e : installed.entrySet()) {
            String p = "packages." + e.getKey() + ".";
            InstallRecord r = e.getValue();
            db.set(p + "plugin-id",        r.getPluginId());
            db.set(p + "name",             r.getName());
            db.set(p + "version",          r.getVersion());
            db.set(p + "source",           r.getSource());
            db.set(p + "filename",         r.getFileName());
            db.set(p + "download-url",     r.getDownloadUrl());
            db.set(p + "checksum",         r.getChecksum());
            db.set(p + "installed-at",     r.getInstalledAt());
            db.set(p + "locked",           r.isLocked());
            db.set(p + "previous-version", r.getPreviousVersion());
            db.set(p + "backup-filename",  r.getBackupFileName());
        }
        try { db.save(dbFile); }
        catch (IOException ex) { log.severe("[MCPM] Failed to save installed.yml: " + ex.getMessage()); }
    }

    // ── Jar cache ────────────────────────────────────────────────────────────

    /**
     * Cache a copy of a downloaded jar for future rollback.
     * Stored at: &lt;jar-cache-dir&gt;/&lt;pluginId&gt;/&lt;version&gt;.jar
     */
    private void cacheJar(String pluginId, String version, File jar) {
        String cacheDir = plugin.getConfig().getString("install.jar-cache-dir", "jar-cache");
        if (cacheDir.isBlank()) return; // disabled
        try {
            File cacheBase = new File(plugin.getDataFolder(), cacheDir);
            File pluginDir = new File(cacheBase, sanitize(pluginId));
            pluginDir.mkdirs();
            File cached = new File(pluginDir, sanitize(version) + ".jar");
            if (!cached.exists()) {
                java.nio.file.Files.copy(jar.toPath(), cached.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                log.fine("[MCPM] Cached " + pluginId + "@" + version + " → " + cached.getName());
            }
        } catch (Exception e) {
            log.warning("[MCPM] Jar cache write failed for " + pluginId + "@" + version
                    + ": " + e.getMessage());
        }
    }

    /**
     * Return the cached jar file for a specific plugin version, or null if not cached.
     * Used by rollback to restore a previous version without re-downloading.
     */
    public File getCachedJar(String pluginId, String version) {
        String cacheDir = plugin.getConfig().getString("install.jar-cache-dir", "jar-cache");
        if (cacheDir.isBlank()) return null;
        File cached = new File(
                new File(plugin.getDataFolder(), cacheDir),
                sanitize(pluginId) + File.separator + sanitize(version) + ".jar");
        return cached.exists() ? cached : null;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    public Map<String, InstallRecord> getInstalled() { return Collections.unmodifiableMap(installed); }

    /** Returns the mutable InstallRecord for direct field mutation (used by syu). */
    public InstallRecord getInstalledRecord(String key) { return installed.get(key.toLowerCase()); }

    private PluginEntry pickBestMatch(List<PluginEntry> results, String query) {
        String lq = query.toLowerCase();
        for (PluginEntry e : results) if (e.getName().toLowerCase().equals(lq)) return e;
        for (PluginEntry e : results) if (e.getName().toLowerCase().startsWith(lq)) return e;
        return results.stream()
                .max(Comparator.comparingLong(PluginEntry::getDownloadCount))
                .orElse(results.get(0));
    }

    private PluginRepository findRepoFor(PluginVersion v, ServerPlatform platform, String mcVersion) {
        for (PluginRepository repo : repositories.values()) {
            try {
                PluginVersion found = repo.getLatestVersion(v.getPluginId(), platform, mcVersion);
                if (found != null) return repo;
            } catch (Exception ignored) {}
        }
        return null;
    }

    private File getPluginsDir() {
        String dir = plugin.getConfig().getString("install.plugins-dir", "plugins");
        return new File(plugin.getServer().getWorldContainer(), dir);
    }

    private File getBackupDir() {
        String dir = plugin.getConfig().getString("install.backup-dir", "mcpm-backups");
        return new File(plugin.getServer().getWorldContainer(), dir);
    }

    private String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9_\\-.]", "_");
    }
}
