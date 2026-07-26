package dev.mcpm.core;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.CoreRecord;
import dev.mcpm.model.McVersion;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.util.BackupManager;
import dev.mcpm.util.HttpClient;
import dev.mcpm.util.JsonUtil;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Logger;

/**
 * Manages server core updates.
 *
 * ── API migration note ───────────────────────────────────────────────────────
 * PaperMC migrated from api.papermc.io/v2 to fill.papermc.io/v3 (Dec 2025).
 * v2 still works but should be migrated. We use v3 here.
 *
 * Key v3 differences vs v2:
 *   - New base URL:  https://fill.papermc.io/v3
 *   - Versions list: GET /v3/projects/{project}
 *     → response.versions = { "group": ["1.21.11", "26.1", …], … }
 *   - Builds list:   GET /v3/projects/{project}/versions/{version}/builds
 *     → response is an array of build objects
 *     → each has .channel ("STABLE" | "EXPERIMENTAL") and .downloads."server:default".url
 *   - Always filter for channel == "STABLE" builds.
 *   - The download URL is a direct CDN URL (fill-data.papermc.io) with SHA-256.
 *
 * ── Supported cores ──────────────────────────────────────────────────────────
 *   Paper  / Folia  → fill.papermc.io/v3
 *   Purpur          → api.purpurmc.org/v2  (unchanged)
 *   Leaf            → GitHub: LeafIDE/Leaf
 *   Leaves          → GitHub: LeavesMC/Leaves
 *   Spigot          → BuildTools only; no auto-download
 */
public class CoreUpdater {

    // PaperMC has migrated to fill.papermc.io/v3 (Dec 2025)
    private static final String PAPER_V3   = "https://fill.papermc.io/v3";
    private static final String PURPUR_API = "https://api.purpurmc.org/v2";
    private static final String LEAVES_API = "https://api.leavesmc.org/v2";
    private static final String GH_API     = "https://api.github.com";

    private final McpmPlugin plugin;
    private final Logger     log;
    private final HttpClient http;
    private final ServerPlatform platform;
    private final StartScriptGenerator scriptGenerator;

    public CoreUpdater(McpmPlugin plugin, HttpClient http) {
        this.plugin          = plugin;
        this.log             = plugin.getLogger();
        this.http            = http;
        this.platform        = plugin.getServerPlatform();
        this.scriptGenerator = new StartScriptGenerator(log);
    }

    // ── Callbacks ─────────────────────────────────────────────────────────────

    public interface CoreUpdateCallback {
        void onProgress(String message);
        void onSuccess(String fileName);
        void onError(String message);
        /** Called after a start script is generated. Default: no-op. */
        default void onScriptGenerated(String scriptFileName) {}
        /**
         * Called when a new core has been downloaded into
         * {@code mcpm-backup/core/incoming/} (the staging flow used
         * by {@code /mcpm syu --core}). {@code currentCoreBackup} is
         * the path the previously-running core was moved to, or null
         * if no current core was found. The operator is expected to
         * manually move the staged jar into place and restart.
         */
        default void onStaged(String stagedFileName, String stagedPath,
                              String currentCoreBackup) {}
    }

    // ── Version discovery ─────────────────────────────────────────────────────

    /**
     * Returns all stable Minecraft versions the current server software supports,
     * sorted ascending.  Handles both Epoch 1 (1.x) and Epoch 2 (26.x) correctly.
     */
    public List<McVersion> getAvailableMcVersions() {
        try {
            return switch (platform) {
                case PAPER, FOLIA -> {
                    String project = platform == ServerPlatform.FOLIA ? "folia" : "paper";
                    // v3: GET /v3/projects/{project}
                    // Response: { "versions": { "1.21": ["1.21","1.21.1","1.21.4",...], "26": ["26.1",...] } }
                    String json = http.get(PAPER_V3 + "/projects/" + project);
                    yield parseV3Versions(json);
                }
                case PURPUR -> {
                    String json = http.get(PURPUR_API + "/purpur");
                    String arr  = JsonUtil.getArray(json, "versions");
                    List<String> raw = arr != null ? JsonUtil.splitStringArray(arr) : List.of();
                    List<McVersion> parsed = McVersion.parseAll(raw);
                    parsed.sort(Comparator.naturalOrder());
                    yield parsed;
                }
                case LEAF, LEAVES -> {
                    String project = platform == ServerPlatform.LEAF ? "leaf" : "leaves";
                    try {
                        String json = http.get(LEAVES_API + "/projects/" + project);
                        List<McVersion> parsed = parseLeavesVersions(json);
                        if (!parsed.isEmpty()) { yield parsed; }
                        log.warning("[MCPM:Core] Leaves API returned no versions, falling back to GitHub.");
                    } catch (Exception e) {
                        log.warning("[MCPM:Core] Leaves API failed (" + e.getMessage() + "), falling back to GitHub.");
                    }
                    // Fallback: GitHub releases
                    try {
                        String owner = platform == ServerPlatform.LEAF ? "LeafIDE" : "LeavesMC";
                        String repo  = platform == ServerPlatform.LEAF ? "Leaf"    : "Leaves";
                        String ghJson = http.get(GH_API + "/repos/" + owner + "/" + repo + "/releases?per_page=30");
                        List<String> tags = new ArrayList<>();
                        for (String obj : JsonUtil.splitObjects(ghJson)) {
                            String tag = JsonUtil.getString(obj, "tag_name");
                            if (tag != null) tags.add(tag);
                        }
                        List<McVersion> parsed = McVersion.parseAll(tags);
                        parsed.sort(Comparator.naturalOrder());
                        if (!parsed.isEmpty()) { yield parsed; }
                        log.warning("[MCPM:Core] GitHub releases also returned no parseable versions.");
                    } catch (Exception e) {
                        log.warning("[MCPM:Core] GitHub fallback failed (" + e.getMessage() + ").");
                    }
                    // Last resort: use current MC version
                    log.warning("[MCPM:Core] All version sources failed. Using current MC version only.");
                    yield List.of(McVersion.parse(getMcVersion()));
                }
                default -> List.of(McVersion.parse(getMcVersion()));
            };
        } catch (Exception e) {
            log.warning("[MCPM:Core] Could not fetch available MC versions: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
            return List.of(McVersion.parse(getMcVersion()));
        }
    }

    /**
     * Returns the latest stable build ID for a specific MC version, or null.
     */
    public String getLatestBuildFor(McVersion mcVersion) {
        try {
            return switch (platform) {
                case PAPER, FOLIA -> {
                    String project = platform == ServerPlatform.FOLIA ? "folia" : "paper";
                    // v3 builds endpoint returns an array
                    String json = http.get(PAPER_V3 + "/projects/" + project
                            + "/versions/" + mcVersion.canonical() + "/builds");
                    yield extractLatestStableBuildId(json);
                }
                case PURPUR -> {
                    String json = http.get(PURPUR_API + "/purpur/" + mcVersion.canonical());
                    yield JsonUtil.getString(json, "latest");
                }
                case LEAF, LEAVES -> {
                    String project = platform == ServerPlatform.LEAF ? "leaf" : "leaves";
                    try {
                        String json = http.get(LEAVES_API + "/projects/" + project
                                + "/versions/" + mcVersion.canonical() + "/builds");
                        List<String> objs = JsonUtil.splitObjects(json);
                        yield objs.isEmpty() ? null : JsonUtil.getString(objs.get(0), "id");
                    } catch (Exception e) {
                        yield null;
                    }
                }
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    // ── Status display ────────────────────────────────────────────────────────

    public String getStatusInfo() {
        String mcVersion = getMcVersion();
        // FIX #9: Show MCPM-tracked core info if available
        CoreRecord record = loadCoreRecord();
        String coreFileInfo = record != null
                ? "§7Tracked jar: §f" + record.getFileName() + "\n" : "";

        return switch (platform) {
            case PAPER  -> coreFileInfo + paperStatus("paper",  mcVersion);
            case FOLIA  -> coreFileInfo + paperStatus("folia",  mcVersion);
            case PURPUR -> coreFileInfo + purpurStatus(mcVersion);
            case LEAF   -> coreFileInfo + leavesStatus("leaf",   mcVersion);
            case LEAVES -> coreFileInfo + leavesStatus("leaves", mcVersion);
            case SPIGOT -> "§eSpigot §7detected.\n" +
                           "§7Auto-update requires §fBuildTools§7.\n" +
                           "§7See: §bhttps://www.spigotmc.org/wiki/buildtools/";
            default     -> "§cUnknown server: §e" + platform.name();
        };
    }

    // ── Download ──────────────────────────────────────────────────────────────

    /** Download the latest build for the currently running MC version. */
    public void downloadLatest(CoreUpdateCallback callback) {
        downloadForMcVersion(McVersion.parse(getMcVersion()), callback);
    }

    /**
     * Resolve a target core version (e.g. {@code "1.21.4"}, {@code "1.21"},
     * or {@code "--latest"}) to a concrete {@link McVersion} + build id.
     * Strict: an unknown version returns null and reports similar
     * candidates. This is the entry point used by the {@code --core
     * <version>} / {@code --core --latest} flags of {@code /mcpm syu}.
     *
     * @param versionOrLatest   free-form version string from the operator,
     *                          or {@code "latest"} (or null) for the most
     *                          recent stable build of the current MC version
     * @param currentMcVersion  the MC version of the running server;
     *                          used as the fallback when versionOrLatest
     *                          is "latest" / null
     * @return a {@link ResolvedTarget} on success, or null if the
     *         version is unknown. The callback's last progress message
     *         will be a "did you mean …" hint.
     */
    public ResolvedTarget resolveCoreTarget(String versionOrLatest,
                                            McVersion currentMcVersion,
                                            CoreUpdateCallback callback) {
        // null / blank / "latest" → use the running server's MC version
        if (versionOrLatest == null || versionOrLatest.isBlank()
                || "latest".equalsIgnoreCase(versionOrLatest)) {
            McVersion v = currentMcVersion != null
                    ? currentMcVersion
                    : McVersion.parse(getMcVersion());
            String build = getLatestBuildFor(v);
            if (build == null) {
                plugin.getServer().getScheduler().runTask(plugin, () ->
                        callback.onError("§cNo stable build found for MC "
                                + v + "."));
                return null;
            }
            return new ResolvedTarget(v, build);
        }

        // Explicit version — strict match.
        McVersion requested;
        try {
            requested = McVersion.parse(versionOrLatest);
        } catch (Exception e) {
            reportUnknownVersion(versionOrLatest, callback);
            return null;
        }
        String build = getLatestBuildFor(requested);
        if (build == null) {
            reportUnknownVersion(versionOrLatest, callback);
            return null;
        }
        return new ResolvedTarget(requested, build);
    }

    private void reportUnknownVersion(String requested, CoreUpdateCallback callback) {
        List<McVersion> available = getAvailableMcVersions();
        // Suggest up to 3 closest by canonical distance
        List<String> suggestions = available.stream()
                .map(McVersion::canonical)
                .filter(c -> c.startsWith(requested) || requested.startsWith(c))
                .limit(3)
                .toList();
        if (suggestions.isEmpty()) {
            suggestions = available.stream().map(McVersion::canonical).limit(3).toList();
        }
        final String hint = suggestions.isEmpty() ? "(no MC versions known)"
                : "did you mean: " + String.join(", ", suggestions);
        plugin.getServer().getScheduler().runTask(plugin, () ->
                callback.onError("§cUnknown MC version: §e" + requested + "§c. "
                        + hint));
    }

    /** Result of {@link #resolveCoreTarget}. */
    public record ResolvedTarget(McVersion mcVersion, String buildId) { }

    /**
     * Download a resolved core target into the user-facing
     * {@code mcpm-backup/core/incoming/} directory instead of replacing
     * the running server jar. Used by {@code /mcpm syu --core} to
     * honour the operator's "I'll do the swap myself" preference.
     *
     * <p>If a current core jar exists at the server root, it is moved
     * into {@code mcpm-backup/core/<timestamp>-<oldname>.jar} before
     * the download is initiated, so the operator can roll back by
     * moving the old one back.</p>
     */
    public void stageCoreUpdate(ResolvedTarget target, CoreUpdateCallback callback) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                String[] result = switch (platform) {
                    case PAPER  -> resolveStablePaper("paper", target.mcVersion());
                    case FOLIA  -> resolveStablePaper("folia", target.mcVersion());
                    case PURPUR -> resolvePurpur(target.mcVersion());
                    case LEAF   -> resolveLeaves("leaf",   target.mcVersion());
                    case LEAVES -> resolveLeaves("leaves", target.mcVersion());
                    default     -> throw new UnsupportedOperationException(
                            "§cCannot auto-update §e" + platform.name());
                };
                if (result == null) {
                    plugin.getServer().getScheduler().runTask(plugin, () ->
                            callback.onError("§cNo stable build found for MC "
                                    + target.mcVersion() + "."));
                    return;
                }
                String url = result[0], fileName = result[1];

                // Move the currently-running core (if any) into backup.
                File currentCore = findCurrentCoreFile(fileName);
                Path backupPath = null;
                if (currentCore != null && currentCore.exists()) {
                    BackupManager bm = new BackupManager(plugin);
                    backupPath = bm.backup(currentCore, BackupManager.Category.CORE, null);
                    callback.onProgress("§7Backed up current core → §e"
                            + (backupPath != null ? backupPath : "(failed)"));
                }

                // Download the new core to incoming/ (not the live root).
                BackupManager bm = new BackupManager(plugin);
                File staged = new File(bm.reserveIncomingPath(fileName,
                        BackupManager.Category.CORE).toString());
                callback.onProgress("§7Downloading §e" + fileName + "§7 → "
                        + "§fmcpm-backup/core/incoming/§7...");
                http.downloadToFile(url, staged);

                final Path finalBackup = backupPath;
                final String finalFile  = fileName;
                plugin.getServer().getScheduler().runTask(plugin, () ->
                        callback.onStaged(finalFile, staged.getAbsolutePath(),
                                finalBackup != null ? finalBackup.toString() : null));
            } catch (UnsupportedOperationException e) {
                plugin.getServer().getScheduler().runTask(plugin, () ->
                        callback.onError(e.getMessage()));
            } catch (Exception e) {
                plugin.getServer().getScheduler().runTask(plugin, () ->
                        callback.onError("§cCore stage failed: §e" + e.getMessage()));
            }
        });
    }

    /**
     * Find the running server jar by file name. We look in the
     * server root for any file matching the expected core naming
     * pattern ({@code paper-<ver>-<build>.jar}, {@code purpur-<ver>-<build>.jar},
     * etc.) — the one most recently modified wins, since the operator
     * may have renamed it.
     */
    private File findCurrentCoreFile(String expectedName) {
        File root = resolveServerRoot();
        // Primary: exact name match.
        File exact = new File(root, expectedName);
        if (exact.exists()) return exact;
        // Fallback: any jar in the root whose name starts with the
        // platform family (paper, folia, purpur, leaf, leaves).
        String[] familyPrefixes = switch (platform) {
            case PAPER, FOLIA -> new String[]{"paper", "folia"};
            case PURPUR       -> new String[]{"purpur"};
            case LEAF, LEAVES -> new String[]{"leaf", "leaves"};
            default           -> new String[0];
        };
        File best = null;
        long bestMtime = 0;
        File[] jars = root.listFiles((f) -> f.isFile() && f.getName().endsWith(".jar"));
        if (jars == null) return null;
        for (File j : jars) {
            String n = j.getName().toLowerCase();
            for (String pfx : familyPrefixes) {
                if (n.startsWith(pfx) && j.lastModified() > bestMtime) {
                    best = j; bestMtime = j.lastModified();
                }
            }
        }
        return best;
    }

    /** Download the core for a specific MC version (used by /mcpm syu). */
    public void downloadForMcVersion(McVersion mcVersion, CoreUpdateCallback callback) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                callback.onProgress("§7Fetching build info for MC §e" + mcVersion + "§7...");
                String[] result = switch (platform) {
                    case PAPER  -> resolveStablePaper("paper", mcVersion);
                    case FOLIA  -> resolveStablePaper("folia", mcVersion);
                    case PURPUR -> resolvePurpur(mcVersion);
                    case LEAF   -> resolveLeaves("leaf",   mcVersion);
                    case LEAVES -> resolveLeaves("leaves", mcVersion);
                    default     -> throw new UnsupportedOperationException(
                            "§cCannot auto-update §e" + platform.name());
                };

                if (result == null) {
                    plugin.getServer().getScheduler().runTask(plugin, () ->
                            callback.onError("§cNo stable build found for MC " + mcVersion + "."));
                    return;
                }

                String url = result[0], fileName = result[1];
                callback.onProgress("§7Downloading §e" + fileName + "§7...");
                File dest = new File(resolveServerRoot(), fileName);

                // FIX #3: On Windows the running server.jar is held by the JVM.
                // Detect the lock before downloading to avoid a confusing failure.
                if (dest.exists() && isFileLocked(dest)) {
                    plugin.getServer().getScheduler().runTask(plugin, () ->
                        callback.onError("§cCannot replace §e" + dest.getName()
                            + "§c — file is locked by a running Java process.\\n"
                            + "§7Stop the server first, then run §f/mcpm core update §7again."));
                    return;
                }

                http.downloadToFile(url, dest);

                // FIX #9: Record which core we just installed so /mcpm core status
                // always knows the current file, version, and build.
                final String latestBuild = getLatestBuildFor(mcVersion);
                CoreRecord cr = new CoreRecord(
                        fileName,
                        mcVersion.canonical(),
                        platform.name().toLowerCase(),
                        latestBuild != null ? latestBuild : "");
                cr.save(plugin.getDataFolder(), log);

                // FIX #4 + #8: Generate a timestamped start script.
                // Falls back to a safe default template if the existing script uses
                // shell variables or sourcing that cannot be statically parsed.
                File scriptFile = scriptGenerator.generate(
                        resolveServerRoot(), fileName, mcVersion.canonical());

                final String fn = fileName;
                final String scriptName = scriptFile != null ? scriptFile.getName() : null;
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    callback.onSuccess(fn);
                    if (scriptName != null) callback.onScriptGenerated(scriptName);
                });

            } catch (UnsupportedOperationException e) {
                plugin.getServer().getScheduler().runTask(plugin,
                        () -> callback.onError(e.getMessage()));
            } catch (Exception e) {
                final String msg = "§cCore download failed: " + e.getMessage();
                plugin.getServer().getScheduler().runTask(plugin,
                        () -> callback.onError(msg));
                log.warning("[MCPM:Core] " + e.getMessage());
            }
        });
    }

    // ── Paper / Folia (v3 API) ────────────────────────────────────────────────

    private String paperStatus(String project, String mcVersion) {
        try {
            String buildsJson = http.get(PAPER_V3 + "/projects/" + project
                    + "/versions/" + mcVersion + "/builds");
            String latestBuild   = extractLatestStableBuildId(buildsJson);
            String currentBuild  = extractCurrentBuild();

            return "§6Core: §e" + cap(project) + "\n" +
                   "§7MC:   §f" + mcVersion + "\n" +
                   "§7Latest stable build: §a" + (latestBuild != null ? latestBuild : "?") + "\n" +
                   (currentBuild != null
                       ? (latestBuild != null && !latestBuild.equals(currentBuild)
                           ? "§7Your build: §c" + currentBuild + "  §a← update available"
                           : "§7Your build: §a" + currentBuild + " ✔")
                       : "§7Run §f/mcpm core update §7to install latest.");
        } catch (Exception e) {
            return "§cFailed to check " + project + " status: " + e.getMessage();
        }
    }

    /**
     * Resolve stable Paper/Folia download using v3 API.
     * Returns [url, filename] or null if no stable build exists.
     */
    private String[] resolveStablePaper(String project, McVersion mcVersion) throws Exception {
        String buildsJson = http.get(PAPER_V3 + "/projects/" + project
                + "/versions/" + mcVersion.canonical() + "/builds");

        // v3 builds: array of { id, channel, downloads: { "server:default": { url, name, sha256 } } }
        for (String obj : JsonUtil.splitObjects(buildsJson)) {
            String channel = JsonUtil.getString(obj, "channel");
            if (!"STABLE".equalsIgnoreCase(channel)) continue;

            // Extract download info
            String downloadsObj = JsonUtil.getObject(obj, "downloads");
            if (downloadsObj == null) continue;

            // Key is "server:default" — need manual extraction since it contains a colon
            String url  = extractColonKeyImpl(downloadsObj, "server:default", "url");
            String name = extractColonKeyImpl(downloadsObj, "server:default", "name");
            String sha  = extractColonKeyImpl(downloadsObj, "server:default", "sha256");

            if (url == null || name == null) continue;

            // Return [url, filename, sha256(optional)]
            return new String[]{url, name, sha != null ? sha : ""};
        }
        return null; // No stable build
    }

    /** Extract the latest stable build ID from a v3 builds JSON array. */
    private String extractLatestStableBuildId(String json) {
        // v3 returns builds newest-first with channel filtering needed
        String firstStableId = null;
        for (String obj : JsonUtil.splitObjects(json)) {
            String channel = JsonUtil.getString(obj, "channel");
            if ("STABLE".equalsIgnoreCase(channel)) {
                firstStableId = JsonUtil.getString(obj, "id");
                break; // first stable in list = latest
            }
        }
        return firstStableId;
    }

    /**
     * Parse Leaves/Leaf project versions response.
     * Handles both PaperMC v3 style { "versions": { "group": [...] } }
     * and flat array style { "versions": ["1.21.1", "1.21.4", ...] }.
     */
    private List<McVersion> parseLeavesVersions(String json) {
        List<McVersion> result = new ArrayList<>();

        // Try flat array first: "versions": ["1.21.1", ...]
        String versionsRaw = JsonUtil.getArray(json, "versions");
        if (versionsRaw != null) {
            List<String> raw = JsonUtil.splitStringArray(versionsRaw);
            if (!raw.isEmpty()) {
                List<McVersion> parsed = McVersion.parseAll(raw);
                parsed.sort(Comparator.naturalOrder());
                return parsed;
            }
        }

        // Try v3 object style: "versions": { "group": [...] }
        return parseV3Versions(json);
    }

    /**
     * Parse v3 versions response:
     * { "versions": { "group1": ["1.21","1.21.1",...], "group2": ["26.1",...] } }
     */
    private List<McVersion> parseV3Versions(String json) {
        List<McVersion> result = new ArrayList<>();
        // The "versions" field is an object (map), not an array.
        // We extract its value and scan for quoted strings inside.
        String versionsObj = JsonUtil.getObject(json, "versions");
        if (versionsObj == null) return result;

        // Extract all quoted strings from the object (these are the version strings)
        // They appear in arrays like: "1.21": ["1.21","1.21.1","1.21.4"]
        // We just collect all quoted strings and let McVersion.parse() filter noise.
        List<String> candidates = extractAllStrings(versionsObj);
        for (String s : candidates) {
            McVersion v = McVersion.parse(s);
            if (!v.equals(McVersion.ZERO) && !result.contains(v)) result.add(v);
        }
        result.sort(Comparator.naturalOrder());
        return result;
    }

    /** Extract all JSON string values from anywhere within a JSON fragment. */
    private List<String> extractAllStrings(String json) {
        List<String> result = new ArrayList<>();
        int i = 0;
        while (i < json.length()) {
            if (json.charAt(i) == '"') {
                int start = i + 1;
                int end   = start;
                boolean esc = false;
                while (end < json.length()) {
                    char c = json.charAt(end);
                    if (esc) { esc = false; end++; continue; }
                    if (c == '\\') { esc = true; end++; continue; }
                    if (c == '"') break;
                    end++;
                }
                result.add(json.substring(start, end));
                i = end + 1;
            } else {
                i++;
            }
        }
        return result;
    }

    // ── Purpur ────────────────────────────────────────────────────────────────

    private String purpurStatus(String mcVersion) {
        try {
            String json  = http.get(PURPUR_API + "/purpur/" + mcVersion);
            String latest = JsonUtil.getString(json, "latest");
            return "§6Core: §ePurpur\n" +
                   "§7MC: §f" + mcVersion + "\n" +
                   "§7Latest build: §a" + (latest != null ? latest : "?") + "\n" +
                   "§7Run §f/mcpm core update §7to download.";
        } catch (Exception e) {
            return "§cFailed to check Purpur: " + e.getMessage();
        }
    }

    private String[] resolvePurpur(McVersion mcVersion) throws Exception {
        String json  = http.get(PURPUR_API + "/purpur/" + mcVersion.canonical());
        String latest = JsonUtil.getString(json, "latest");
        if (latest == null) return null;
        String url  = PURPUR_API + "/purpur/" + mcVersion.canonical() + "/" + latest + "/download";
        String name = "purpur-" + mcVersion.canonical() + "-" + latest + ".jar";
        return new String[]{url, name, ""};
    }

    // ── GitHub (Leaf / Leaves) ────────────────────────────────────────────────

    private String githubStatus(String owner, String repo) {
        try {
            String json = http.get(GH_API + "/repos/" + owner + "/" + repo + "/releases/latest");
            String tag  = JsonUtil.getString(json, "tag_name");
            return "§6Core: §e" + repo + "\n" +
                   "§7Latest: §a" + (tag != null ? tag : "?") + "\n" +
                   "§7Run §f/mcpm core update §7to download.";
        } catch (Exception e) {
            return "§cFailed to check " + repo + ": " + e.getMessage();
        }
    }

    private String[] resolveGitHub(String owner, String repo) throws Exception {
        String json      = http.get(GH_API + "/repos/" + owner + "/" + repo + "/releases/latest");
        String assetsArr = JsonUtil.getArray(json, "assets");
        if (assetsArr == null) return null;
        for (String asset : JsonUtil.splitObjects(assetsArr)) {
            String name  = JsonUtil.getString(asset, "name");
            String dlUrl = JsonUtil.getString(asset, "browser_download_url");
            if (name != null && name.endsWith(".jar") && dlUrl != null)
                return new String[]{dlUrl, name, ""};
        }
        return null;
    }

    // ── Leaves / Leaf (leavesmc.org API — same format as PaperMC v3) ──────────

    /**
     * Resolve Leaves/Leaf download using the leavesmc.org v2 API (PaperMC-compatible format).
     * Returns [url, filename, sha256] or null if no build exists for the given MC version.
     */
    private String[] resolveLeaves(String project, McVersion mcVersion) throws Exception {
        try {
            String buildsJson = http.get(LEAVES_API + "/projects/" + project
                    + "/versions/" + mcVersion.canonical() + "/builds");
            List<String> objs = JsonUtil.splitObjects(buildsJson);
            if (!objs.isEmpty()) {
                String latest = objs.get(0);
                String downloadsObj = JsonUtil.getObject(latest, "downloads");
                if (downloadsObj != null) {
                    String url  = extractColonKeyImpl(downloadsObj, "server:default", "url");
                    String name = extractColonKeyImpl(downloadsObj, "server:default", "name");
                    String sha  = extractColonKeyImpl(downloadsObj, "server:default", "sha256");
                    if (url != null && name != null)
                        return new String[]{url, name, sha != null ? sha : ""};
                }
            }
            log.warning("[MCPM:Core] Leaves API returned no builds for " + mcVersion.canonical() + ", falling back to GitHub.");
        } catch (Exception e) {
            log.warning("[MCPM:Core] Leaves API failed (" + e.getMessage() + "), falling back to GitHub.");
        }
        // Fallback: GitHub latest release
        String owner = project.equalsIgnoreCase("leaf") ? "LeafIDE" : "LeavesMC";
        String repo  = project.equalsIgnoreCase("leaf") ? "Leaf"    : "Leaves";
        return resolveGitHub(owner, repo);
    }

    private String leavesStatus(String project, String mcVersion) {
        String cap = project.substring(0, 1).toUpperCase() + project.substring(1);
        String latestBuild = null;

        try {
            String buildsJson = http.get(LEAVES_API + "/projects/" + project
                    + "/versions/" + mcVersion + "/builds");
            List<String> objs = JsonUtil.splitObjects(buildsJson);
            if (!objs.isEmpty()) {
                String obj = objs.get(0);
                // Leaves API may use "build" or "id" for the build number
                latestBuild = JsonUtil.getString(obj, "build");
                if (latestBuild == null) latestBuild = JsonUtil.getString(obj, "id");
            }
        } catch (Exception e) {
            log.fine("[MCPM:Core] leavesStatus API failed: " + e.getMessage());
        }

        String currentBuild = extractCurrentBuild();
        return "§6Core: §e" + cap + "\n" +
               "§7MC:   §f" + mcVersion + "\n" +
               "§7Latest build: " + (latestBuild != null ? "§a" + latestBuild : "§8unknown (API unavailable)") + "\n" +
               (currentBuild != null
                   ? (latestBuild != null && !latestBuild.equals(currentBuild)
                       ? "§7Your build: §c" + currentBuild + "  §a← update available"
                       : "§7Your build: §a" + currentBuild
                           + (latestBuild != null ? " ✔" : " §8(cannot verify)"))
                   : "§7Run §f/mcpm core update §7to install latest.");
    }

    // ── Utilities ─────────────────────────────────────────────────────────────

    public String getMcVersion() {
        return plugin.getServer().getBukkitVersion().split("-")[0];
    }

    /**
     * Read the build ID out of the running server's version string.
     * Patterns matched: "git-Paper-100 (MC: 1.21.4)", "git-Folia-50 …" etc.
     * Returns {@code null} when no build marker is found.
     */
    public String extractCurrentBuild() {
        try {
            String v = plugin.getServer().getVersion();
            // Patterns: "git-Paper-100 (MC: 1.21.4)", "git-Folia-50 ..."
            for (String marker : new String[]{"-Paper-", "-Folia-", "-Purpur-", "-Leaf-", "-Leaves-"}) {
                int idx = v.indexOf(marker);
                if (idx >= 0) {
                    String after = v.substring(idx + marker.length());
                    int end = after.indexOf(' ');
                    return end > 0 ? after.substring(0, end) : after.replaceAll("\\D.*", "");
                }
            }
            return null;
        } catch (Exception e) { return null; }
    }

    // ── Public core resolution (used by SyuCommand and VersionTransitionCommand) ──

    /**
     * Result of resolving a core download for a specific MC version.
     *   [0] = direct download URL
     *   [1] = target filename (e.g. paper-1.21.4-100.jar)
     *   [2] = SHA-256 hex of the jar if known, empty string otherwise
     * <p>Returns {@code null} if no stable build can be found for the running platform
     * at the requested MC version (caller should report this to the user).
     */
    public String[] resolveCoreDownloadSync(McVersion mcVersion) {
        try {
            return switch (platform) {
                case PAPER, FOLIA -> resolveStablePaper(
                        platform == ServerPlatform.FOLIA ? "folia" : "paper",
                        mcVersion);
                case PURPUR -> resolvePurpur(mcVersion);
                case LEAF, LEAVES -> resolveLeaves(
                        platform == ServerPlatform.LEAF ? "leaf" : "leaves",
                        mcVersion);
                default -> null;
            };
        } catch (Exception e) {
            log.warning("[MCPM:Core] resolveCoreDownloadSync(" + mcVersion + ") failed: " + e.getMessage());
            return null;
        }
    }

    /**
     * @deprecated Kept as a thin shim for legacy callers. New code should
     *             handle JSON via {@link dev.mcpm.util.JsonUtil} (Gson-based).
     *             This method may be removed in a future release.
     */
    @Deprecated
    public String extractColonKey(String json, String colonKey, String field) {
        return extractColonKeyImpl(json, colonKey, field);
    }

    /**
     * Extract a value from a nested object whose key contains a colon, e.g.:
     *   {"server:default": {"url": "...", "name": "..."}}
     * Standard JsonUtil.getObject() doesn't handle colon keys.
     */
    private String extractColonKeyImpl(String json, String colonKey, String field) {
        // Find "server:default" as a literal string key
        String searchKey = "\"" + colonKey + "\"";
        int idx = json.indexOf(searchKey);
        if (idx < 0) return null;
        int objStart = json.indexOf('{', idx + searchKey.length());
        if (objStart < 0) return null;
        // Extract the nested object
        int depth = 0, i = objStart;
        boolean inStr = false, esc = false;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (esc) { esc = false; i++; continue; }
            if (c == '\\') { esc = true; i++; continue; }
            if (c == '"') { inStr = !inStr; i++; continue; }
            if (!inStr) {
                if (c == '{') depth++;
                else if (c == '}') { if (--depth == 0) { i++; break; } }
            }
            i++;
        }
        String nested = json.substring(objStart, i);
        return JsonUtil.getString(nested, "\"" + field + "\"");
    }

    private File resolveServerRoot() {
        File wc     = plugin.getServer().getWorldContainer();
        File parent = wc.getAbsoluteFile().getParentFile();
        return parent != null ? parent : wc;
    }

    /**
     * FIX #3 — Windows file-lock detection.
     *
     * On Windows, a running JVM holds an exclusive lock on its own jar.
     * We detect this by attempting a rename-to-self trick: if the file cannot be
     * renamed even to a temp name in the same directory, it is locked.
     * On Linux/macOS files can always be deleted while open, so we short-circuit.
     */
    private boolean isFileLocked(File f) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return false;
        File tmp = new File(f.getParentFile(), f.getName() + ".mcpm-lock-test");
        try {
            if (!f.renameTo(tmp)) {
                return true; // Could not rename — file is locked
            }
            // Rename back — restore original name
            if (!tmp.renameTo(f)) {
                log.warning("[MCPM:Core] Lock-test rename-back failed for " + f.getName()
                        + " — manual recovery may be needed.");
            }
            return false;
        } catch (Exception e) {
            return true; // Any exception during rename = assume locked
        }
    }

    /**
     * Returns the CoreRecord persisted by the last MCPM-managed core update,
     * or null if MCPM has never updated the core on this server.
     */
    public CoreRecord loadCoreRecord() {
        return CoreRecord.load(plugin.getDataFolder(), log);
    }

    private String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
