package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.ScannedPlugin;
import org.bukkit.command.CommandSender;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** /mcpm info <name> */
public class InfoCommand extends McpmCommand {

    public InfoCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "info"; }
    @Override public List<String> getAliases(){ return List.of("show", "details"); }
    @Override public String getDescription()  { return "Show details about an installed or scanned package"; }
    @Override public String getUsage()        { return "/mcpm info <name>"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) { prefixed(sender, "§cUsage: §f" + getUsage()); return; }
        String name = args[0].toLowerCase();

        InstallRecord r       = plugin.getRepositoryManager().getInstalled().get(name);
        Optional<ScannedPlugin> spOpt = plugin.getPluginScanner().findById(name);

        if (r == null && spOpt.isEmpty()) {
            prefixed(sender, "§c'" + args[0] + "' was not found (MCPM-managed or scanned).");
            return;
        }

        div(sender);

        // ── Scanner-derived info (always show if available) ──────────────────
        if (spOpt.isPresent()) {
            ScannedPlugin sp = spOpt.get();
            String statusDot = sp.isEnabled() ? "§a●" : sp.isLoaded() ? "§e●" : "§8●";
            sender.sendMessage(statusDot + " §e" + sp.getDisplayName()
                    + " §7v" + sp.getVersion()
                    + " §8[" + sp.getPackageType().label() + "]"
                    + (r != null && r.isLocked() ? " §c[locked]" : ""));
            sender.sendMessage("§7Status:    §f"
                    + (sp.isEnabled() ? "§aenabled"
                    : sp.isLoaded()  ? "§eloaded (not enabled)"
                    : "§8not loaded")
                    + (sp.isFileExists() ? "" : " §c(jar missing!)"));
            if (sp.getRuntimeName() != null && !sp.getRuntimeName().equals(sp.getDisplayName()))
                sender.sendMessage("§7Runtime:   §f" + sp.getRuntimeName());
            sender.sendMessage("§7Type:      §f" + sp.getPackageType().label());
            sender.sendMessage("§7File:      §f" + new File(sp.getFilePath()).getName()
                    + " §8(" + sp.formatSize() + ")");
            if (sp.getChecksum() != null)
                sender.sendMessage("§7SHA-256:   §f" + sp.getChecksum().substring(7, 23) + "...");
            if (sp.getApiVersion() != null)
                sender.sendMessage("§7API ver:   §f" + sp.getApiVersion());
            if (!sp.getHardDepends().isEmpty())
                sender.sendMessage("§7Requires:  §f" + String.join(", ", sp.getHardDepends()));
            if (!sp.getSoftDepends().isEmpty())
                sender.sendMessage("§7Optional:  §8" + String.join(", ", sp.getSoftDepends()));
            if (sp.isDuplicate())
                sender.sendMessage("§c⚠ Duplicate §7— siblings: " + sp.getDuplicateFiles());
            if (sp.isFamilyDuplicate())
                sender.sendMessage("§6⚠ Family duplicate §7of: §f" + sp.getFamilyDuplicateOf());
        }

        // ── MCPM install record ───────────────────────────────────────────────
        if (r != null) {
            sender.sendMessage("");
            sender.sendMessage("§7§lMCPM install record:");
            sender.sendMessage("§7Source:    §f" + r.getSource());
            sender.sendMessage("§7Plugin ID: §f" + r.getPluginId());
            sender.sendMessage("§7Installed: §f" + r.formattedDate());
            if (r.getPreviousVersion() != null)
                sender.sendMessage("§7Previous:  §f" + r.getPreviousVersion()
                        + "  §8(/mcpm rollback " + r.getName() + ")");
        }

        div(sender);
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> names = new ArrayList<>(
                    plugin.getRepositoryManager().getInstalled().keySet());
            // Also suggest from scanner for manually installed plugins
            plugin.getPluginScanner().getLastScanResult()
                    .forEach(sp -> { if (!names.contains(sp.getId())) names.add(sp.getId()); });
            return filter(names, args[0]);
        }
        return List.of();
    }
}
