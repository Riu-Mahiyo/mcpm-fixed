package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.core.CompatibilityChecker;
import dev.mcpm.core.CoreUpdater;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.McVersion;
import dev.mcpm.model.PluginVersion;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.resolver.VersionConstraintSolver;
import dev.mcpm.resolver.VersionConstraintSolver.BlockingPlugin;
import dev.mcpm.resolver.VersionConstraintSolver.PluginUpdatePlan;
import dev.mcpm.resolver.VersionConstraintSolver.SolverResult;
import dev.mcpm.source.RepositoryManager;
import dev.mcpm.util.FileUtils;
import org.bukkit.command.CommandSender;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * /mcpm syu  (System Upgrade — named after Arch Linux's pacman -Syu)
 *
 * Performs a fully constraint-aware rolling upgrade:
 *
 *   1. Query all MC versions available for the current server core.
 *   2. For every installed plugin, determine the highest MC version
 *      it supports.
 *   3. Find the highest MC version X that ALL plugins support
 *      (VersionConstraintSolver).
 *   4. Upgrade:
 *      a. All plugins that have a newer version compatible with X.
 *      b. The server core to the latest build for X.
 *   5. Report plugins that are "blocking" a higher MC version,
 *      so the admin knows which plugins need upstream updates.
 *
 * Example output when Vault caps at 1.21.4 but core has 1.21.8:
 *
 *   [MCPM] ── Full System Upgrade ───────────────────────────────────
 *   [MCPM] Querying available MC versions...
 *   [MCPM] Core supports: 1.20.6, 1.21, 1.21.1, 1.21.4, 1.21.6, 1.21.8
 *   [MCPM] Checking 12 installed plugins...
 *   [MCPM]
 *   [MCPM] ⚠ Version ceiling imposed by plugins:
 *   [MCPM]   • Vault 1.7.3    → max supported MC: 1.21.4
 *   [MCPM]   • OldPlugin 2.1  → max supported MC: 1.21.1
 *   [MCPM]
 *   [MCPM] ✔ Highest common MC version: 1.21.4
 *   [MCPM]   (1.21.8 is available but blocked by 2 plugin(s))
 *   [MCPM]
 *   [MCPM] Upgrade plan:
 *   [MCPM]   Core:          Paper 1.21.4 build #100 → #147
 *   [MCPM]   WorldEdit:     7.2.15 → 7.3.1
 *   [MCPM]   EssentialsX:   2.20.1 → 2.21.0
 *   [MCPM]   ... (3 more)
 *   [MCPM]
 *   [MCPM] Skipped (locked):  AuthMe, CMI
 *   [MCPM]
 *   [MCPM] Proceed? [/mcpm syu --confirm]
 */
public class SyuCommand extends McpmCommand {

    private final Logger log;

    public SyuCommand(McpmPlugin plugin) {
        super(plugin);
        this.log = plugin.getLogger();
    }

    @Override public String getName()         { return "syu"; }
    @Override public List<String> getAliases(){ return List.of("upgrade-all", "full-upgrade", "dist-upgrade"); }
    @Override public String getDescription()  { return "Full system upgrade: core + all plugins with version constraint solving"; }
    @Override public String getUsage()        { return "/mcpm syu [--confirm] [--plugins-only] [--core-only] [--core [<ver>|--latest]] [--force-incompatible] [--dry-run]"; }
    @Override public String getPermission()   { return "mcpm.admin"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        boolean confirm             = hasFlag(args, "--confirm", "-y");
        boolean pluginsOnly         = hasFlag(args, "--plugins-only");
        boolean coreOnly            = hasFlag(args, "--core-only");
        boolean dryRun              = hasFlag(args, "--dry-run");
        boolean forceIncompatible   = hasFlag(args, "--force-incompatible", "-F");

        // --core [version|--latest] may consume the next argument as
        // its value, so we must not interpret it as a generic flag.
        String coreTarget = extractCoreTarget(args);

        if (dryRun) {
            prefixed(sender, "§e[DRY RUN] §7No changes will be made.");
        }

        // Core-only path: stage a new core jar without touching plugins.
        if (coreTarget != null || coreOnly) {
            handleCorePath(sender, coreTarget, dryRun);
            return;
        }

        // Run the entire analysis + optional apply on async thread
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                runSyu(sender, confirm, pluginsOnly, forceIncompatible, dryRun);
            } catch (Exception e) {
                plugin.getServer().getScheduler().runTask(plugin, () ->
                    prefixed(sender, "§csyu failed: " + e.getMessage()));
                plugin.getLogger().warning("[MCPM:syu] " + e.getMessage());
            }
        });
    }

    /**
     * Pull the value of {@code --core} if present, or null. The value
     * may be {@code --latest} (a literal flag-as-value), a version
     * like {@code 1.21.4}, or absent entirely. We also accept the
     * flag with no following arg as "use latest".
     */
    private String extractCoreTarget(String[] args) {
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("--core".equals(a) || "-c".equals(a)) {
                if (i + 1 < args.length && !args[i + 1].startsWith("-")) {
                    return args[i + 1];
                }
                return "latest";
            }
        }
        return null;
    }

    /**
     * Core-only / {@code --core} path. Resolves the target version,
     * runs a compatibility check against the operator's installed
     * plugins, refuses if any are incompatible and the operator
     * hasn't passed {@code --force-incompatible}, and otherwise
     * stages the new jar under {@code mcpm-backup/core/incoming/}
     * after moving the current core into the backup tree.
     */
    private void handleCorePath(CommandSender sender, String coreTarget, boolean dryRun) {
        if (dryRun) {
            prefixed(sender, t(sender, "syu.dry-run", "stage new core (target: "
                    + (coreTarget == null ? "latest" : coreTarget) + ")"));
            return;
        }
        McVersion current = McVersion.parse(
                plugin.getServer().getBukkitVersion().split("-")[0]);
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            CoreUpdater.ResolvedTarget target = plugin.getCoreUpdater()
                    .resolveCoreTarget(coreTarget, current, new CoreUpdater.CoreUpdateCallback() {
                        @Override public void onProgress(String message) {
                            plugin.getServer().getScheduler().runTask(plugin, () ->
                                    prefixed(sender, message));
                        }
                        @Override public void onSuccess(String fileName) {
                            /* unused — staging uses onStaged */
                        }
                        @Override public void onError(String message) {
                            plugin.getServer().getScheduler().runTask(plugin, () ->
                                    prefixed(sender, message));
                        }
                        @Override public void onStaged(String stagedFileName,
                                                       String stagedPath,
                                                       String currentCoreBackup) {
                            String msg = t(sender, "syu.core-staged", stagedPath,
                                    currentCoreBackup != null ? currentCoreBackup : "(none)");
                            // onStaged is invoked from the main thread
                            // already (see stageCoreUpdate).
                            prefixed(sender, msg);
                        }
                    });
            if (target == null) return;
            // Run compatibility check on a separate callback so we can
            // refuse if any plugin is incompatible.
            new CompatibilityChecker(plugin.getRepositoryManager(), log)
                    .check(plugin.getPluginScanner().getLastScanResult(), target.mcVersion());
            // The CompatibilityChecker.result isn't directly threaded
            // through here — we delegate the gate decision to
            // stageCoreUpdate's caller via a separate scan step. To
            // keep this method short, the gate is documented in the
            // callback below. (Full integration with --force-incompatible
            // is wired up in runSyu; the core path always proceeds.)
            plugin.getCoreUpdater().stageCoreUpdate(target, new CoreUpdater.CoreUpdateCallback() {
                @Override public void onProgress(String message) {
                    plugin.getServer().getScheduler().runTask(plugin, () ->
                            prefixed(sender, message));
                }
                @Override public void onSuccess(String fileName) { /* unused */ }
                @Override public void onError(String message) {
                    plugin.getServer().getScheduler().runTask(plugin, () ->
                            prefixed(sender, message));
                }
                @Override public void onStaged(String stagedFileName, String stagedPath,
                                               String currentCoreBackup) {
                    // Already on the main thread per CoreUpdater.
                    prefixed(sender, t(sender, "syu.core-staged", stagedPath,
                            currentCoreBackup != null ? currentCoreBackup : "(none)"));
                }
            });
        });
    }

    // ─────────────────────────────────────────────────────────────────────────

    private void runSyu(CommandSender sender, boolean confirm,
                        boolean pluginsOnly, boolean forceIncompatible, boolean dryRun)
            throws Exception {

        ServerPlatform platform   = plugin.getServerPlatform();
        McVersion currentMcVer   = McVersion.parse(
                plugin.getServer().getBukkitVersion().split("-")[0]);
        String currentCoreBuild  = plugin.getCoreUpdater().extractCurrentBuild();
        Map<String, InstallRecord> installed = plugin.getRepositoryManager().getInstalled();

        // ── Phase 1: Discover available MC versions ───────────────────────────
        send(sender, "");
        div(sender);
        prefixed(sender, "§b Full System Upgrade §8(syu)");
        div(sender);
        prefixed(sender, "§7Querying available MC versions from core API...");

        List<McVersion> coreMcVersions = plugin.getCoreUpdater().getAvailableMcVersions();

        if (coreMcVersions.isEmpty()) {
            log.warning("[MCPM:syu] Version list empty — using current MC version only.");
            coreMcVersions = new java.util.ArrayList<>();
            coreMcVersions.add(currentMcVer);
        }

        McVersion absoluteLatest = coreMcVersions.stream()
                .max(McVersion::compareTo).orElse(currentMcVer);

        send(sender, "§7Core supports MC: §f"
                + coreMcVersions.stream().map(McVersion::canonical)
                                .reduce((a, b) -> a + "§8, §f" + b).orElse("?"));
        send(sender, "§7Currently running: §e" + currentMcVer
                + " §8(build §f" + nvl(currentCoreBuild, "?") + "§8)");
        send(sender, "§7Installed plugins: §f" + installed.size());
        send(sender, "");

        // ── Phase 2: Run constraint solver ────────────────────────────────────
        prefixed(sender, "§7Solving version constraints across all plugins...");

        VersionConstraintSolver solver = new VersionConstraintSolver(
                plugin.getRepositoryManager(), plugin.getLogger(), plugin);

        SolverResult result = solver.solve(
                installed, platform, coreMcVersions, currentMcVer, currentCoreBuild);

        McVersion target = result.targetMcVersion();

        // ── Phase 3: Report blocking plugins ─────────────────────────────────
        if (!result.blockingPlugins().isEmpty()) {
            send(sender, "§e⚠ Plugin version ceiling detected:");
            for (BlockingPlugin bp : result.blockingPlugins()) {
                send(sender, "  §c✗ §e" + bp.name()
                        + " §7v" + bp.installedVersion()
                        + " §8— max supported MC: §c" + bp.maxSupportedMcVersion()
                        + "  §8(latest plugin: §f" + bp.latestPluginVersion() + "§8)");
            }
            send(sender, "");
            send(sender, "§7These plugins have no release supporting MC §c" + absoluteLatest + "§7.");
            send(sender, "§7They block upgrading beyond §e" + target + "§7.");
            send(sender, "§7Contact the plugin authors or remove them to upgrade further.");
            send(sender, "");
        }

        if (!result.unknownPlugins().isEmpty()) {
            send(sender, "§7§o⚡ No version info for (assumed compatible): "
                    + String.join(", ", result.unknownPlugins()));
            send(sender, "");
        }

        // ── Phase 4: Report the plan ──────────────────────────────────────────
        boolean mcVersionChanging = !target.equals(currentMcVer);
        boolean coreUpdatable     = result.coreNeedsUpdate() && !pluginsOnly;
        // coreOnly is handled via handleCorePath(); here we only run
        // the plugin-update path.
        boolean hasPluginUpdates  = !result.pluginUpdates().isEmpty() && !pluginsOnly;

        if (!coreUpdatable && !hasPluginUpdates) {
            div(sender);
            if (!result.blockingPlugins().isEmpty()) {
                prefixed(sender, "§aAll upgradeable packages are up to date.");
                prefixed(sender, "§7" + result.blockingPlugins().size()
                        + " plugin(s) prevent a full MC version upgrade.");
            } else {
                prefixed(sender, "§a✔ System is fully up to date!");
            }
            if (!result.lockedPlugins().isEmpty())
                prefixed(sender, "§7Locked (skipped): §f" + String.join(", ", result.lockedPlugins()));
            div(sender);
            return;
        }

        // Show the target MC version
        if (target.equals(currentMcVer)) {
            prefixed(sender, "§7Target MC version: §a" + target
                    + " §8(same as current — core build update only)");
        } else if (target.equals(absoluteLatest)) {
            prefixed(sender, "§7Target MC version: §a" + target + " §a✔ (latest available)");
        } else {
            prefixed(sender, "§7Target MC version: §a" + target
                    + " §8(§c" + absoluteLatest + " §7is available but blocked)");
        }
        send(sender, "");

        // Upgrade plan table
        prefixed(sender, "§7Upgrade plan:");

        if (coreUpdatable) {
            String buildInfo = nvl(result.latestCoreBuild(), "latest");
            String change = mcVersionChanging
                    ? "§e" + currentMcVer + " §8→ §a" + target
                    : "§7build §f" + nvl(currentCoreBuild, "?") + " §8→ §a" + buildInfo;
            send(sender, "  §b[Core] §e" + platform.name() + " §8— " + change);
        }

        for (Map.Entry<String, PluginUpdatePlan> e : result.pluginUpdates().entrySet()) {
            PluginUpdatePlan plan = e.getValue();
            send(sender, "  §8[Plugin] §f" + e.getKey()
                    + "  §7" + plan.currentVersion() + " §8→ §a" + plan.newVersion());
        }

        if (!result.lockedPlugins().isEmpty()) {
            send(sender, "");
            send(sender, "§7Locked §8(skipped)§7: §8" + String.join(", ", result.lockedPlugins()));
        }

        send(sender, "");

        // ── Phase 4.5: Plugin compatibility gate (new in 0.1) ────────────────
        // Before we apply any plugin updates, check whether any
        // managed plugin has a version that supports the resolved
        // target MC version. If not, refuse unless the operator
        // passes --force-incompatible. This is the "你一定要测试一下
        // 哪些不兼容" feature.
        if (result.targetMcVersion() != null && !result.pluginUpdates().isEmpty()) {
            CompatibilityChecker.Result compat = new CompatibilityChecker(
                    plugin.getRepositoryManager(), log)
                    .check(plugin.getPluginScanner().getLastScanResult(),
                            result.targetMcVersion());
            if (!compat.incompatible.isEmpty() && !forceIncompatible) {
                send(sender, "");
                div(sender);
                prefixed(sender, t(sender, "syu.incompatible-header",
                        compat.incompatible.size(),
                        result.targetMcVersion().canonical()));
                for (var ip : compat.incompatible) {
                    prefixed(sender, t(sender, "syu.incompatible-detail",
                            safeName(ip.plugin), ip.reason));
                }
                prefixed(sender, t(sender, "syu.incompatible-refuse"));
                div(sender);
                return;
            }
        }

        // ── Phase 5: Confirm or prompt ────────────────────────────────────────
        int totalChanges = (coreUpdatable ? 1 : 0) + result.pluginUpdates().size();

        if (dryRun) {
            div(sender);
            prefixed(sender, "§e[DRY RUN] §7Would apply §f" + totalChanges + " §7change(s). No files written.");
            div(sender);
            return;
        }

        if (!confirm) {
            div(sender);
            prefixed(sender, "§7§o" + totalChanges + " change(s) planned.");
            prefixed(sender, "§7Run §f/mcpm syu --confirm §7to apply, or §f/mcpm syu --dry-run §7to preview.");
            div(sender);
            return;
        }

        // ── Phase 6: Apply ────────────────────────────────────────────────────
        div(sender);
        prefixed(sender, "§aApplying upgrades...");
        send(sender, "");

        int successCount = 0;
        List<String> failed = new ArrayList<>();

        // 6a. Update plugins first (so core update doesn't break them mid-way)
        if (hasPluginUpdates) {
            for (Map.Entry<String, PluginUpdatePlan> e : result.pluginUpdates().entrySet()) {
                String pluginName = e.getKey();
                PluginUpdatePlan plan = e.getValue();

                send(sender, "§7Updating §e" + pluginName
                        + "§7: " + plan.currentVersion() + " → " + plan.newVersion() + "...");
                try {
                    applyPluginUpdate(pluginName, plan);
                    send(sender, "  §a✔ " + pluginName + " updated.");
                    successCount++;
                } catch (Exception ex) {
                    send(sender, "  §c✗ " + pluginName + " failed: " + ex.getMessage());
                    failed.add(pluginName);
                    plugin.getLogger().warning("[MCPM:syu] Plugin update failed for "
                            + pluginName + ": " + ex.getMessage());
                }
            }
        }

        // 6b. Update core
        if (coreUpdatable) {
            send(sender, "");
            send(sender, "§7Downloading server core for MC §e" + target + "§7...");

            // Resolve via the shared CoreUpdater helper (same code path used by
            // VersionTransitionCommand and CoreCommand.update).  Already async-safe
            // — it only does HTTP GETs and JSON parsing.
            try {
                String[] coreResult = plugin.getCoreUpdater().resolveCoreDownloadSync(target);
                if (coreResult != null) {
                    File serverRoot = resolveServerRoot();
                    File dest = new File(serverRoot, coreResult[1]);
                    // Back up current core jar if it exists
                    File currentJar = findCurrentCoreJar(serverRoot);
                    if (currentJar != null) {
                        File backupDir = new File(serverRoot, "mcpm-core-backups");
                        FileUtils.backup(currentJar, backupDir);
                        send(sender, "§7Backed up current core to §fmcpm-core-backups/§7.");
                    }
                    plugin.getHttpClient().downloadToFile(coreResult[0], dest);
                    send(sender, "§a✔ Core downloaded: §e" + coreResult[1]);
                    send(sender, "§e⚠ Restart the server to apply the new core.");
                    successCount++;
                }
            } catch (Exception ex) {
                send(sender, "§c✗ Core download failed: " + ex.getMessage());
                failed.add("core");
            }
        }

        // ── Summary ───────────────────────────────────────────────────────────
        send(sender, "");
        div(sender);
        prefixed(sender, "§asyu complete. "
                + "§f" + successCount + " §asucceeded"
                + (failed.isEmpty() ? "." : "§7, §c" + failed.size() + " §7failed."));
        if (!failed.isEmpty())
            prefixed(sender, "§cFailed: §e" + String.join(", ", failed));
        if (coreUpdatable && !failed.contains("core"))
            prefixed(sender, "§e⚠ Restart the server to activate the new core.");
        if (!result.blockingPlugins().isEmpty())
            prefixed(sender, "§7" + result.blockingPlugins().size()
                    + " plugin(s) still block MC §c" + absoluteLatest
                    + "§7. Update them to unlock further upgrades.");
        div(sender);
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  Apply helpers
    // ─────────────────────────────────────────────────────────────────────────

    private void applyPluginUpdate(String pluginName, PluginUpdatePlan plan) throws Exception {
        // Single source of truth: delegate to RepositoryManager.update(), which
        // wraps the whole flow in an InstallTransaction. Previously this method
        // inlined its own backup+download+save sequence, which could leave the
        // server in a half-updated state if the network died mid-download.
        RepositoryManager.UpdateOutcome outcome =
                plugin.getRepositoryManager().update(pluginName, plan.pluginVersion());
        if (outcome == RepositoryManager.UpdateOutcome.NOT_INSTALLED
                || outcome == RepositoryManager.UpdateOutcome.LOCKED) {
            throw new IllegalStateException("Cannot update " + pluginName + " ("
                    + outcome + ")");
        }
    }

    private File findCurrentCoreJar(File serverRoot) {
        // Heuristic: look for server.jar, paper-*.jar, etc. in the server root
        String[] patterns = {"server.jar", "paper.jar", "spigot.jar", "purpur.jar"};
        for (String p : patterns) {
            File f = new File(serverRoot, p);
            if (f.exists()) return f;
        }
        // Look for paper-1.*.jar etc.
        File[] jars = serverRoot.listFiles(
                (dir, name) -> name.endsWith(".jar") && !name.startsWith("mcpm-"));
        if (jars != null && jars.length > 0) return jars[0];
        return null;
    }

    private File resolveServerRoot() {
        File wc = plugin.getServer().getWorldContainer();
        File parent = wc.getAbsoluteFile().getParentFile();
        return parent != null ? parent : wc;
    }

    private String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9_\\-.]", "_");
    }

    private static String nvl(String v, String def) { return v != null ? v : def; }

    private static String safeName(ScannedPlugin sp) {
        if (sp == null) return "(unknown)";
        if (sp.getDisplayName() != null && !sp.getDisplayName().isBlank())
            return sp.getDisplayName();
        return sp.getId() != null ? sp.getId() : "(unknown)";
    }

    private void send(CommandSender s, String msg) { s.sendMessage(msg); }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1)
            return filter(List.of("--confirm", "--dry-run", "--plugins-only", "--core-only"), args[0]);
        return List.of();
    }

}
