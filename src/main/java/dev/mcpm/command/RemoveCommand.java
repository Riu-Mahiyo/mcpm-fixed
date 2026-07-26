package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.source.RepositoryManager.RemoveResult;
import org.bukkit.command.CommandSender;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * /mcpm remove &lt;name&gt; [--force] [--purge]
 *
 * --force   Skip reverse-dependency safety check.
 * --purge   Also delete the plugin's data directory (plugins/&lt;Name&gt;/).
 *           Without --purge, the data dir is left untouched and the user
 *           is informed it still exists.
 */
public class RemoveCommand extends McpmCommand {

    public RemoveCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "remove"; }
    @Override public List<String> getAliases(){ return List.of("rm", "uninstall", "delete"); }
    @Override public String getDescription()  { return "Remove an MCPM-managed plugin"; }
    @Override public String getUsage()        { return "/mcpm remove <n> [--force] [--purge]"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) { prefixed(sender, "§cUsage: §f" + getUsage()); return; }
        String  name  = args[0];
        boolean force = hasFlag(args, "--force", "-f");
        boolean purge = hasFlag(args, "--purge", "-p");

        RemoveResult result = plugin.getRepositoryManager().remove(name, force);

        if (result instanceof RemoveResult.Success s) {
            prefixed(sender, "§a✔ Removed: §e" + s.name());
            prefixed(sender, "§7Jar backup saved to §fmcpm-backups/§7.");

            // ── Data directory handling ───────────────────────────────────
            File pluginsDir = new File(
                    plugin.getServer().getWorldContainer(),
                    plugin.getConfig().getString("install.plugins-dir", "plugins"));

            // Plugin data dirs are usually named exactly as plugin.yml name
            File dataDir = new File(pluginsDir, s.name());
            if (!dataDir.exists()) {
                // Try capitalised variant (e.g. "Vault", "WorldEdit")
                File[] dirs = pluginsDir.listFiles(File::isDirectory);
                if (dirs != null) {
                    for (File candidate : dirs) {
                        if (candidate.getName().equalsIgnoreCase(s.name())) {
                            dataDir = candidate;
                            break;
                        }
                    }
                }
            }

            if (dataDir.exists() && dataDir.isDirectory()) {
                if (purge) {
                    boolean deleted = deleteRecursively(dataDir);
                    if (deleted) {
                        prefixed(sender, "§a✔ Data directory deleted: §f" + dataDir.getName() + "/");
                    } else {
                        prefixed(sender, "§c⚠ Could not fully delete data dir: §f" + dataDir.getPath());
                    }
                } else {
                    prefixed(sender, "§e⚠ Data directory still exists: §fplugins/"
                            + dataDir.getName() + "/");
                    prefixed(sender, "§7  Add §f--purge §7to also delete it, "
                            + "or delete it manually.");
                }
            }

            prefixed(sender, "§eReload or restart to fully unload the plugin.");
            // pluginScanner tracks by path; after remove the jar is gone anyway
            // No refresh needed — next startup scan will catch it.
        } else if (result instanceof RemoveResult.NotFound nf) {
            prefixed(sender, "§c'" + nf.name() + "' is not installed via MCPM.");
            prefixed(sender, "§7Only plugins installed via MCPM can be removed this way.");
            prefixed(sender, "§7Use §f/mcpm list --all §7to see all installed plugins.");
        } else if (result instanceof RemoveResult.Blocked b) {
            prefixed(sender, "§c⚠ Cannot remove §e" + b.name() + "§c — required by:");
            for (String dep : b.dependents())
                sender.sendMessage("  §c• §e" + dep);
            sender.sendMessage("");
            prefixed(sender, "§7Options:");
            sender.sendMessage("  §71. Remove dependent plugins first.");
            sender.sendMessage("  §72. Use §f/mcpm remove " + name + " --force §7to override (§crisk§7).");
        }
    }

    /** Recursively delete a directory. Returns true if fully successful. */
    private boolean deleteRecursively(File dir) {
        boolean ok = true;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                ok &= f.isDirectory() ? deleteRecursively(f) : f.delete();
            }
        }
        return ok & dir.delete();
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            java.util.Set<String> names = new java.util.LinkedHashSet<>();
            for (dev.mcpm.model.InstallRecord r : plugin.getRepositoryManager().getInstalled().values()) {
                names.add(r.getPluginId().toLowerCase());
                if (r.getName() != null && !r.getName().equalsIgnoreCase(r.getPluginId()))
                    names.add(r.getName().toLowerCase());
            }
            plugin.getPluginScanner().getLastScanResult()
                    .forEach(sp -> names.add(sp.getId().toLowerCase()));
            return filter(new ArrayList<>(names), args[0]);
        }
        if (args.length >= 2)
            return filter(List.of("--force", "--purge"), args[args.length - 1]);
        return List.of();
    }
}
