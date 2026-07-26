package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.McVersion;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.resolver.TargetVersionSolver;
import dev.mcpm.resolver.TargetVersionSolver.BlockingPlugin;
import dev.mcpm.resolver.TargetVersionSolver.PluginTransitionPlan;
import dev.mcpm.resolver.TargetVersionSolver.TransitionAnalysis;
import dev.mcpm.source.RepositoryManager;
import dev.mcpm.util.ChecksumUtil;
import dev.mcpm.util.FileUtils;
import org.bukkit.command.CommandSender;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shared execution engine for {@link UpgradeCommand} and {@link DemoteCommand}.
 *
 * Both commands follow the same 6-phase flow:
 *   1. Parse & validate target MC version
 *   2. Run TargetVersionSolver analysis (async)
 *   3. Display plan (blocking plugins, transition plan, etc.)
 *   4. If blocking plugins exist and no --skip-blocked/--disable-blocked flag:
 *      show options and require re-run with explicit flag
 *   5. --confirm to execute
 *   6. Execute: download new core + re-install compatible plugin versions
 *
 * Blocking plugin options:
 *   --skip-blocked    Leave blocking plugins at current version (may break on new MC)
 *   --disable-blocked Move blocking plugin jars to plugins/disabled/ folder
 *   (default: abort if any blocking plugins exist)
 */
public abstract class VersionTransitionCommand extends McpmCommand {

    protected VersionTransitionCommand(McpmPlugin plugin) { super(plugin); }

    // ── Subclass hooks ────────────────────────────────────────────────────────

    /** Human-readable direction label: "upgrade" or "downgrade". */
    protected abstract String direction();

    /** Verb for display: "Upgrading" or "Downgrading". */
    protected abstract String directionVerb();

    /** Colour code for the direction: §a for upgrade, §c for demote. */
    protected abstract String directionColor();

    // ── execute ───────────────────────────────────────────────────────────────

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) {
            prefixed(sender, "§cUsage: §f" + getUsage());
            return;
        }

        // Parse target version
        McVersion target = McVersion.parse(args[0]);
        if (target.equals(McVersion.ZERO)) {
            prefixed(sender, "§cInvalid MC version: §e" + args[0]);
            prefixed(sender, "§7Examples: §f1.21.4§7, §f26.1§7, §f26.2");
            return;
        }

        boolean confirm      = hasFlag(args, "--confirm", "-y");
        boolean skipBlocked  = hasFlag(args, "--skip-blocked");
        boolean disableBlocked = hasFlag(args, "--disable-blocked");
        boolean dryRun       = hasFlag(args, "--dry-run");
        // --all: "global" — process every plugin (the default for
        // DowngradeCommand, but explicit for DemoteCommand). The flag
        // is a no-op for now; it exists so operators can write
        // /mcpm demote --all 1.20.1 and make their intent obvious.
        boolean allFlag      = hasFlag(args, "--all");
        // --force: bypass the blocking-plugin gate. We ATTEMPT to
        // downgrade every plugin regardless of compatibility. The
        // repository manager will fail to find a compatible release
        // and we'll report those as failures, but the operator
        // explicitly accepted that risk.
        boolean force        = hasFlag(args, "--force");
        if (force) {
            // --force implies --skip-blocked (otherwise we'd abort
            // on the first blocking plugin, defeating the point).
            skipBlocked = true;
        }

        McVersion current = McVersion.parse(
                plugin.getServer().getBukkitVersion().split("-")[0]);

        // Guard: same version
        if (target.equals(current)) {
            prefixed(sender, "§eAlready running MC §f" + target + "§e. Nothing to do.");
            return;
        }

        // Guard: upgrade command cannot downgrade, and vice versa
        boolean targetIsHigher = target.isNewerThan(current);
        if (this instanceof UpgradeCommand && !targetIsHigher) {
            prefixed(sender, "§cTarget §e" + target + "§c is lower than current §e" + current + "§c.");
            prefixed(sender, "§7Use §f/mcpm demote " + target + "§7 to downgrade.");
            return;
        }
        if (this instanceof DemoteCommand && targetIsHigher) {
            prefixed(sender, "§cTarget §e" + target + "§c is higher than current §e" + current + "§c.");
            prefixed(sender, "§7Use §f/mcpm upgrade " + target + "§7 to upgrade.");
            return;
        }

        if (dryRun) prefixed(sender, "§e[DRY RUN] §7No changes will be made.");
        if (force) prefixed(sender, "§c⚠ --force: attempting downgrade of EVERY plugin; "
                + "incompatible ones will fail to find a release and stay at their current version.");

        // Capture for the async lambda; must be effectively final.
        final boolean skipBlockedF     = skipBlocked;
        final boolean disableBlockedF  = disableBlocked;
        final boolean dryRunF          = dryRun;
        final boolean forceF           = force;
        final boolean confirmF         = confirm;
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                runTransition(sender, target, current, confirmF,
                        skipBlockedF, disableBlockedF, dryRunF, forceF);
            } catch (Exception e) {
                plugin.getServer().getScheduler().runTask(plugin, () ->
                        prefixed(sender, "§c" + direction() + " failed: " + e.getMessage()));
                plugin.getLogger().warning("[MCPM:" + direction() + "] " + e.getMessage());
            }
        });
    }

    // ── Main transition logic ─────────────────────────────────────────────────

    private void runTransition(CommandSender sender,
                               McVersion target, McVersion current,
                               boolean confirm, boolean skipBlocked,
                               boolean disableBlocked, boolean dryRun,
                               boolean force) throws Exception {

        ServerPlatform platform = plugin.getServerPlatform();
        Map<String, InstallRecord> installed = plugin.getRepositoryManager().getInstalled();

        // ── Phase 1: Header ───────────────────────────────────────────────────
        send(sender, "");
        div(sender);
        prefixed(sender, directionColor() + directionVerb()
                + " §7to MC §e" + target + "§7  (from §f" + current + "§7)");
        div(sender);
        prefixed(sender, "§7Analysing §e" + installed.size() + "§7 installed plugin(s)...");

        // ── Phase 2: Analyse ──────────────────────────────────────────────────
        TargetVersionSolver solver = new TargetVersionSolver(
                plugin.getRepositoryManager(), plugin.getLogger(), plugin);
        TransitionAnalysis analysis = solver.analyse(installed, platform, target, current);

        // ── Phase 3: Display results ──────────────────────────────────────────
        send(sender, "");

        // Blocking plugins
        if (!analysis.blocking().isEmpty()) {
            prefixed(sender, "§c⚠ Blocking plugin(s) — no release for MC §e" + target + "§c:");
            for (BlockingPlugin bp : analysis.blocking()) {
                String range = buildRangeString(bp, analysis.isDowngrade());
                send(sender, "  §c✗ §e" + bp.pluginName()
                        + " §7v" + bp.installedVersion()
                        + "  §8(" + range + ")");
            }
            send(sender, "");

            if (!skipBlocked && !disableBlocked) {
                // Show options; require explicit flag to proceed
                prefixed(sender, "§7Options for blocking plugins:");
                send(sender, "  §f--skip-blocked    §7Leave at current version (§cMAY BREAK§7 on MC " + target + ")");
                send(sender, "  §f--disable-blocked §7Move to §bplugins/disabled/§7 (safe but unavailable)");
                send(sender, "");
                prefixed(sender, "§7Add one of the above flags to proceed, or update/remove the blocking plugins.");
                div(sender);
                return;
            }
        }

        // Transition plan
        boolean hasChanges = !analysis.transitionable().isEmpty();

        if (!analysis.transitionable().isEmpty()) {
            prefixed(sender, "§7" + directionVerb() + " plan:");
            send(sender, "  §b[Core]  §e" + platform.name()
                    + "  §7" + current.canonical() + " §8→ §a" + target.canonical());
            for (PluginTransitionPlan plan : analysis.transitionable()) {
                if (plan.versionUnchanged()) {
                    send(sender, "  §8[Plugin] §f" + plan.pluginName()
                            + " §7v" + plan.currentVersion() + " §8(compatible, no change)");
                } else {
                    send(sender, "  §8[Plugin] §f" + plan.pluginName()
                            + "  §7" + plan.currentVersion() + " §8→ §a" + plan.newVersion());
                }
            }
        }

        if (!analysis.unknown().isEmpty()) {
            send(sender, "  §7§oNo version info (assumed compatible): "
                    + String.join(", ", analysis.unknown()));
        }

        if (!analysis.locked().isEmpty()) {
            send(sender, "  §7Locked §8(skipped)§7: §8" + String.join(", ", analysis.locked()));
        }

        if (skipBlocked && !analysis.blocking().isEmpty()) {
            send(sender, "");
            send(sender, "  §e⚡ Skipping §c" + analysis.blocking().size()
                    + "§e blocking plugin(s) — they will remain at current version.");
        }

        if (disableBlocked && !analysis.blocking().isEmpty()) {
            send(sender, "");
            send(sender, "  §b⚡ Disabling §c" + analysis.blocking().size()
                    + "§b blocking plugin(s) — jars will be moved to §fplugins/disabled/");
        }

        send(sender, "");

        if (!hasChanges && analysis.blocking().isEmpty()) {
            div(sender);
            prefixed(sender, "§aAll plugins are already compatible with MC §e" + target + "§a.");
            prefixed(sender, "§7Only the core needs to be downloaded.");
            div(sender);
        }

        // ── Phase 4: dry-run exit ─────────────────────────────────────────────
        if (dryRun) {
            div(sender);
            prefixed(sender, "§e[DRY RUN] §7No changes made. Re-run with §f--confirm §7to apply.");
            div(sender);
            return;
        }

        // ── Phase 5: confirm gate ─────────────────────────────────────────────
        if (!confirm) {
            div(sender);
            prefixed(sender, "§7Run §f/mcpm " + getName() + " " + target.canonical()
                    + " " + (skipBlocked ? "--skip-blocked " : disableBlocked ? "--disable-blocked " : "")
                    + "--confirm §7to apply.");
            div(sender);
            return;
        }

        // ── Phase 6: apply ────────────────────────────────────────────────────
        div(sender);
        prefixed(sender, "§aApplying " + direction() + "...");
        send(sender, "");

        int success = 0;
        List<String> failed = new ArrayList<>();
        File pluginsDir = getPluginsDir();
        File backupDir  = getBackupDir();
        File disabledDir = new File(pluginsDir, "disabled");

        // Handle blocking plugins
        if (!analysis.blocking().isEmpty()) {
            if (disableBlocked) {
                disabledDir.mkdirs();
                for (BlockingPlugin bp : analysis.blocking()) {
                    InstallRecord rec = plugin.getRepositoryManager().getInstalledRecord(bp.pluginName());
                    if (rec == null) continue;
                    File jar = new File(pluginsDir, rec.getFileName());
                    if (jar.exists()) {
                        try {
                            File dst = new File(disabledDir, rec.getFileName());
                            Files.move(jar.toPath(), dst.toPath(),
                                    StandardCopyOption.REPLACE_EXISTING);
                            send(sender, "§b  Disabled: §e" + bp.pluginName());
                        } catch (Exception e) {
                            send(sender, "§c  Failed to disable " + bp.pluginName() + ": " + e.getMessage());
                        }
                    }
                }
            } else {
                // --skip-blocked: nothing to do, they stay as-is
                for (BlockingPlugin bp : analysis.blocking()) {
                    send(sender, "§e  Skipped (incompatible): §f" + bp.pluginName());
                }
            }
        }

        // Transition compatible plugins
        for (PluginTransitionPlan plan : analysis.transitionable()) {
            if (plan.versionUnchanged()) {
                // No download needed; just log
                send(sender, "§8  (unchanged) §7" + plan.pluginName() + " v" + plan.currentVersion());
                success++;
                continue;
            }
            send(sender, "§7  Updating §e" + plan.pluginName()
                    + "§7: " + plan.currentVersion() + " → " + plan.newVersion() + "...");
            try {
                applyPluginTransition(plan, pluginsDir, backupDir);
                send(sender, "§a  ✔ " + plan.pluginName() + " v" + plan.newVersion());
                success++;
            } catch (Exception e) {
                send(sender, "§c  ✗ " + plan.pluginName() + " failed: " + e.getMessage());
                failed.add(plan.pluginName());
            }
        }

        // Download core
        send(sender, "");
        send(sender, "§7Downloading core for MC §e" + target + "§7...");
        String[] coreResult = null;
        try {
            coreResult = resolveCoreSync(target);
        } catch (Exception e) {
            send(sender, "§c  Core resolve failed: " + e.getMessage());
            failed.add("core");
        }

        if (coreResult != null) {
            try {
                File serverRoot = resolveServerRoot();
                File dest = new File(serverRoot, coreResult[1]);
                // Backup current core
                File currentCore = findCurrentCoreJar(serverRoot);
                if (currentCore != null) {
                    File coreBak = new File(serverRoot, "mcpm-core-backups");
                    FileUtils.backup(currentCore, coreBak);
                }
                plugin.getHttpClient().downloadToFile(coreResult[0], dest);
                // If v3 API gave us a sha256, verify it
                if (coreResult.length > 2 && !coreResult[2].isEmpty()) {
                    String actual = ChecksumUtil.sha256Hex(dest);
                    if (!coreResult[2].equalsIgnoreCase(actual)) {
                        dest.delete();
                        throw new SecurityException("Core SHA-256 mismatch!");
                    }
                }
                send(sender, "§a  ✔ Core downloaded: §e" + coreResult[1]);
                success++;
            } catch (Exception e) {
                send(sender, "§c  ✗ Core download failed: " + e.getMessage());
                failed.add("core");
            }
        }

        // ── Summary ───────────────────────────────────────────────────────────
        send(sender, "");
        div(sender);
        prefixed(sender, "§a" + directionVerb() + " complete. §f" + success
                + " §asucceeded" + (failed.isEmpty() ? "." : "§7, §c" + failed.size() + "§7 failed."));
        if (!failed.isEmpty())
            prefixed(sender, "§cFailed: §e" + String.join(", ", failed));
        prefixed(sender, "§e⚠ Restart the server to activate MC " + target + ".");
        if (disableBlocked && !analysis.blocking().isEmpty())
            prefixed(sender, "§7Re-enable disabled plugins via §fmcpm upgrade §7when their authors add support.");
        div(sender);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void applyPluginTransition(PluginTransitionPlan plan,
                                       File pluginsDir, File backupDir) throws Exception {
        // Single source of truth: delegate to RepositoryManager.update().
        // (Previously this inlined its own backup+download+save sequence,
        //  which could leave the server in a half-updated state if the network
        //  died mid-download. The unified path uses InstallTransaction.)
        RepositoryManager.UpdateOutcome outcome =
                plugin.getRepositoryManager().update(plan.pluginName(), plan.pluginVersion());
        if (outcome == RepositoryManager.UpdateOutcome.NOT_INSTALLED
                || outcome == RepositoryManager.UpdateOutcome.LOCKED) {
            throw new IllegalStateException("Cannot transition " + plan.pluginName()
                    + " (" + outcome + ")");
        }
    }

    /** Resolve a stable core download for the target version. Returns [url, name, sha256]. */
    private String[] resolveCoreSync(McVersion mcVersion) {
        // Delegated to CoreUpdater — the same helper used by SyuCommand and
        // CoreCommand.update.  All platform-specific JSON parsing now lives in
        // exactly one place, and the colon-key edge case is handled there too.
        return plugin.getCoreUpdater().resolveCoreDownloadSync(mcVersion);
    }

    private File findCurrentCoreJar(File serverRoot) {
        for (String p : new String[]{"server.jar", "paper.jar", "spigot.jar", "purpur.jar"}) {
            File f = new File(serverRoot, p);
            if (f.exists()) return f;
        }
        File[] jars = serverRoot.listFiles((d, n) -> n.endsWith(".jar") && !n.startsWith("mcpm-"));
        return (jars != null && jars.length > 0) ? jars[0] : null;
    }

    private File getPluginsDir() {
        return new File(plugin.getServer().getWorldContainer(),
                plugin.getConfig().getString("install.plugins-dir", "plugins"));
    }

    private File getBackupDir() {
        return new File(plugin.getServer().getWorldContainer(),
                plugin.getConfig().getString("install.backup-dir", "mcpm-backups"));
    }

    private File resolveServerRoot() {
        File wc     = plugin.getServer().getWorldContainer();
        File parent = wc.getAbsoluteFile().getParentFile();
        return parent != null ? parent : wc;
    }

    private String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9_\\-.]", "_");
    }

    private void send(CommandSender s, String msg) { s.sendMessage(msg); }

    /** Build a human-readable compatibility range string for a blocking plugin. */
    private String buildRangeString(BlockingPlugin bp, boolean isDowngrade) {
        McVersion max = bp.maxSupportedMcVersion();
        McVersion min = bp.minSupportedMcVersion();
        if (max.equals(McVersion.ZERO) && min.equals(McVersion.ZERO))
            return "no version info";
        if (isDowngrade && !max.equals(McVersion.ZERO))
            return "max MC: " + max.canonical();
        if (!isDowngrade && !min.equals(McVersion.ZERO))
            return "min MC: " + min.canonical();
        if (!max.equals(McVersion.ZERO) && !min.equals(McVersion.ZERO))
            return "MC " + min.canonical() + " – " + max.canonical();
        return "latest plugin: " + bp.latestPluginVersion();
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            // Offer known recent versions as suggestions
            return filter(List.of(
                    "1.21.4", "1.21.6", "1.21.8", "1.21.11",
                    "26.1", "26.1.1", "26.2"
            ), args[0]);
        }
        if (args.length >= 2) {
            return filter(List.of(
                    "--confirm", "--dry-run",
                    "--skip-blocked", "--disable-blocked"
            ), args[args.length - 1]);
        }
        return List.of();
    }
}
