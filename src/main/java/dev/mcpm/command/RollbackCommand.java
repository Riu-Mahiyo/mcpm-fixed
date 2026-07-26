package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.List;

/** /mcpm rollback <n> — restore the previous version from backup */
public class RollbackCommand extends McpmCommand {

    public RollbackCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "rollback"; }
    @Override public List<String> getAliases(){ return List.of("revert"); }
    @Override public String getDescription()  { return "Restore the previous version of a plugin from backup"; }
    @Override public String getUsage()        { return "/mcpm rollback <n>"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) { prefixed(sender, "§cUsage: §f" + getUsage()); return; }
        String name = args[0];

        boolean ok = plugin.getRepositoryManager().rollback(name);
        if (ok) {
            prefixed(sender, "§a✔ Rolled back §e" + name + "§a to previous version.");
            prefixed(sender, "§eRestart or reload the server to apply.");

            // ── Config compatibility warning ──────────────────────────────────
            // Plugin config formats can change between versions. Warn the user
            // that the old config in plugins/<Name>/ may be incompatible.
            dev.mcpm.model.InstallRecord record = plugin.getRepositoryManager()
                    .getInstalled().get(name.toLowerCase());
            if (record != null && record.getPreviousVersion() != null) {
                // We've already swapped, so "previous" is now the old-new version
                prefixed(sender, "§e⚠ Configuration compatibility unknown.");
                prefixed(sender, "§7  The plugin was rolled back from §f" + record.getVersion()
                        + "§7 to §f" + record.getVersion() + "§7.");
                prefixed(sender, "§7  If the config format changed between versions,");
                prefixed(sender, "§7  you may need to restore §bplugins/" + name + "/§7 from backup.");
                prefixed(sender, "§7  Backups are in: §fmcpm-backups/");
            }
        } else {
            prefixed(sender, "§cCannot rollback §e" + name + "§c.");
            prefixed(sender, "§7Either it's not installed via MCPM, or no backup exists.");
            prefixed(sender, "§7Tip: use §f/mcpm info " + name + " §7to check backup status.");
        }
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            // Only suggest plugins that have a previous version recorded
            return filter(
                plugin.getRepositoryManager().getInstalled().values().stream()
                    .filter(r -> r.getPreviousVersion() != null)
                    .map(r -> r.getName())
                    .toList(),
                args[0]);
        }
        return List.of();
    }
}
