package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.ScannedPlugin;
import org.bukkit.command.CommandSender;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Set;
import java.util.HashSet;

/**
 * /mcpm doctor
 *
 * Health check surfacing all problems MCPM can detect:
 *   - Exact duplicate plugin jars (same id, multiple files)
 *   - Family duplicate / near-duplicate plugins (alias/Levenshtein)
 *   - Corrupted / empty jars
 *   - Jars missing plugin.yml
 *   - Ghost plugins (loaded by Bukkit but jar not on disk)
 *   - Hard dependencies missing from the plugins directory
 *   - Locked plugins with available updates (informational)
 */
public class DoctorCommand extends McpmCommand {

    public DoctorCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()        { return "doctor"; }
    @Override public String getDescription() { return "Health check: duplicates, invalid jars, missing deps"; }
    @Override public String getUsage()       { return "/mcpm doctor"; }
    @Override public String getPermission()   { return "mcpm.admin"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        prefixed(sender, "§7Running health checks...");

        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            List<ScannedPlugin>        allPlugins = plugin.getPluginScanner().getLastScanResult();
            Map<String, InstallRecord> managed    = plugin.getRepositoryManager().getInstalled();

            // Schedule header on main thread
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                div(sender);
                prefixed(sender, "§b/mcpm doctor §7— Plugin Health Report");
                div(sender);
            });

            // ── Check 1: Exact duplicates ──────────────────────────────────────
            List<ScannedPlugin> dups = plugin.getPluginScanner().getDuplicates();
            if (!dups.isEmpty()) {
                Map<String, List<ScannedPlugin>> byId = new LinkedHashMap<>();
                for (ScannedPlugin sp : dups)
                    byId.computeIfAbsent(sp.getId(), k -> new ArrayList<>()).add(sp);

                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("§c⚠ §eExact duplicates §7(" + byId.size() + " group(s)):");
                    for (var e : byId.entrySet()) {
                        sender.sendMessage("  §e" + e.getKey() + "§7:");
                        for (ScannedPlugin sp : e.getValue()) {
                            String fname = new File(sp.getFilePath()).getName();
                            String active = sp.isActiveInGroup() ? " §a[active]" : " §8[shadow]";
                            sender.sendMessage("    §c• §f" + fname + active);
                        }
                        sender.sendMessage("  §7§o  → Remove all but the desired version.");
                    }
                    sender.sendMessage("");
                });
            }

            // ── Check 2: Family duplicates ─────────────────────────────────────
            List<ScannedPlugin> familyDups = plugin.getPluginScanner().getFamilyDuplicates();
            if (!familyDups.isEmpty()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("§e⚠ §6Family duplicates §7(near-identical plugins, " + familyDups.size() + "):");
                    for (ScannedPlugin sp : familyDups) {
                        sender.sendMessage("  §8• §f" + sp.getDisplayName()
                                + " §7↔ §f" + sp.getFamilyDuplicateOf());
                    }
                    sender.sendMessage("  §7§o  → Keep only one; having both may cause conflicts.");
                    sender.sendMessage("");
                });
            }

            // ── Check 3: Ghost plugins ─────────────────────────────────────────
            List<ScannedPlugin> ghosts = allPlugins.stream()
                    .filter(sp -> !sp.isFileExists() && sp.isLoaded()).toList();
            if (!ghosts.isEmpty()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("§c⚠ §eGhost plugins §7(loaded but jar missing, " + ghosts.size() + "):");
                    for (ScannedPlugin sp : ghosts)
                        sender.sendMessage("  §c• §f" + sp.getDisplayName()
                                + " §7— jar deleted while server was running");
                    sender.sendMessage("  §7§o  → Restart the server to unload these.");
                    sender.sendMessage("");
                });
            }

            // ── Check 4: Invalid / corrupted jars ─────────────────────────────
            List<ScannedPlugin> invalid = plugin.getPluginScanner().getInvalid()
                    .stream().filter(ScannedPlugin::isFileExists).toList(); // exclude ghosts
            if (!invalid.isEmpty()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("§c⚠ §eInvalid plugin jars §7(" + invalid.size() + "):");
                    for (ScannedPlugin sp : invalid)
                        sender.sendMessage("  §c• §f"
                                + new File(sp.getFilePath()).getName()
                                + " §7— " + sp.getValidationError());
                    sender.sendMessage("  §7§o  → Delete or re-download these jars.");
                    sender.sendMessage("");
                });
            }

            // ── Check 5: Jars without plugin.yml ──────────────────────────────
            List<ScannedPlugin> noYml = allPlugins.stream()
                    .filter(sp -> sp.isValid() && !sp.isHasPluginYml() && sp.isFileExists())
                    .toList();
            if (!noYml.isEmpty()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("§e⚠ §7Jars without plugin.yml §7(" + noYml.size() + "):");
                    for (ScannedPlugin sp : noYml)
                        sender.sendMessage("  §8• §7" + new File(sp.getFilePath()).getName()
                                + " §8(" + sp.getPackageType().label() + ")");
                    sender.sendMessage("");
                });
            }

            // ── Check 6: Not loaded by Bukkit (valid jars Bukkit skipped) ─────
            List<ScannedPlugin> notLoaded = allPlugins.stream()
                    .filter(sp -> sp.isValid() && sp.isHasPluginYml()
                            && !sp.isLoaded() && !sp.isDuplicate()).toList();
            if (!notLoaded.isEmpty()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("§e⚠ §7Valid plugins NOT loaded by Bukkit §7(" + notLoaded.size() + "):");
                    for (ScannedPlugin sp : notLoaded)
                        sender.sendMessage("  §8• §7" + sp.getDisplayName()
                                + " §8v" + sp.getVersion());
                    sender.sendMessage("  §7§o  → May have failed onEnable or be load-order issues.");
                    sender.sendMessage("");
                });
            }

            // ── Check 7: Missing hard dependencies ────────────────────────────
            Set<String> presentIds = new HashSet<>();
            allPlugins.forEach(sp -> {
                if (sp.getId() != null) presentIds.add(sp.getId());
                if (sp.getRuntimeName() != null) presentIds.add(sp.getRuntimeName().toLowerCase());
            });

            List<String> missingDeps = new ArrayList<>();
            for (ScannedPlugin sp : allPlugins) {
                for (String dep : sp.getHardDepends()) {
                    if (!presentIds.contains(dep.toLowerCase()))
                        missingDeps.add("§e" + sp.getDisplayName() + " §7requires §c" + dep + " §7(not found)");
                }
            }
            if (!missingDeps.isEmpty()) {
                final var missing = missingDeps;
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("§c⚠ §eMissing dependencies §7(" + missing.size() + "):");
                    for (String m : missing) sender.sendMessage("  §c• " + m);
                    sender.sendMessage("  §7§o  → Install missing deps via /mcpm install <dep>.");
                    sender.sendMessage("");
                });
            }

            // ── Check 8: Locked plugins ────────────────────────────────────────
            List<InstallRecord> locked = managed.values().stream()
                    .filter(InstallRecord::isLocked).toList();
            if (!locked.isEmpty()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("§7ℹ §7Locked plugins §8(skipped by /mcpm syu, " + locked.size() + ")§7:");
                    for (InstallRecord r : locked)
                        sender.sendMessage("  §8• §f" + r.getName() + " §7v" + r.getVersion()
                                + " §8(run /mcpm unlock " + r.getName() + " to allow updates)");
                    sender.sendMessage("");
                });
            }

            // ── Check 9: Custom plugin sanity (new in 0.1) ───────────────────
            // Run the detector and surface the operator-marked-custom
            // plugins (those the operator has confirmed are private)
            // as an informational section. The detector's heuristic
            // verdicts (without an override) are NOT surfaced here —
            // those are operator-facing via /mcpm custom list, not
            // /mcpm doctor. This keeps doctor focused on actionable
            // issues rather than "you might be private" noise.
            if (plugin.getCustomDetector() != null) {
                List<ScannedPlugin> confirmedCustom = new ArrayList<>();
                for (ScannedPlugin sp : allPlugins) {
                    if (sp.isCustom()) confirmedCustom.add(sp);
                }
                if (!confirmedCustom.isEmpty()) {
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        sender.sendMessage("§7ℹ §7Custom plugins §8(private / not on public repos, "
                                + confirmedCustom.size() + ")§7:");
                        for (ScannedPlugin sp : confirmedCustom)
                            sender.sendMessage("  §8• §f" + sp.getDisplayName()
                                    + " §7(" + safeName(sp) + ")");
                        sender.sendMessage("  §7§o  → Run /mcpm custom list for the full report.");
                        sender.sendMessage("");
                    });
                }
            }

            // ── Summary ───────────────────────────────────────────────────────
            int totalIssues = dups.size() + familyDups.size() + ghosts.size()
                    + invalid.size() + missingDeps.size();
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                div(sender);
                if (totalIssues == 0) {
                    prefixed(sender, "§a✔ No critical issues detected! ("
                            + allPlugins.size() + " packages scanned)");
                } else {
                    prefixed(sender, "§c" + totalIssues + " issue(s) found. §7See details above.");
                }
                prefixed(sender, "§7§oScan data: §fplugins/mcpm/pluginlist.yml");
                div(sender);
            });
        });
    }

    private static String safeName(ScannedPlugin sp) {
        if (sp == null) return "(unknown)";
        return sp.getId() != null ? sp.getId() : "(no id)";
    }
}
