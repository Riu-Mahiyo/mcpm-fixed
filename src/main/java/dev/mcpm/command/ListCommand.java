package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.ScannedPlugin;
import org.bukkit.command.CommandSender;

import java.util.List;
import java.util.Map;

/**
 * /mcpm list [--all]
 *
 * Without --all: show only MCPM-managed plugins (from installed.yml).
 * With --all:    show every package from the startup scan result (pluginlist.yml),
 *                including manually installed plugins, libraries, and ghost entries.
 */
public class ListCommand extends McpmCommand {

    public ListCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "list"; }
    @Override public List<String> getAliases(){ return List.of("installed"); }
    @Override public String getDescription()  { return "List installed plugins (MCPM-managed or all)"; }
    @Override public String getUsage()        { return "/mcpm list [--all]"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        boolean showAll = hasFlag(args, "--all", "-a");
        Map<String, InstallRecord> managed = plugin.getRepositoryManager().getInstalled();

        div(sender);
        if (!showAll) {
            // ── MCPM-managed only ─────────────────────────────────────────────
            if (managed.isEmpty()) {
                prefixed(sender, "§7No plugins installed via MCPM.");
                prefixed(sender, "§7Use §f/mcpm install <name> §7to get started.");
                prefixed(sender, "§7Tip: §f/mcpm list --all §7to see all plugins.");
                div(sender);
                return;
            }
            prefixed(sender, "§7MCPM-managed packages §8(§e" + managed.size() + "§8)§7:");
            sender.sendMessage("");
            for (InstallRecord r : managed.values()) {
                // Try to enrich with runtime state from scanner
                String loadedTag = "";
                var scanned = plugin.getPluginScanner().findById(r.getName().toLowerCase());
                if (scanned.isPresent()) {
                    ScannedPlugin sp = scanned.get();
                    if (sp.isEnabled())       loadedTag = " §a●";
                    else if (sp.isLoaded())   loadedTag = " §e●";
                    else                      loadedTag = " §8●";
                }
                String lockTag = r.isLocked() ? " §c[locked]" : "";
                sender.sendMessage("  " + loadedTag + " §e" + r.getName()
                        + " §7v" + r.getVersion()
                        + " §8[" + r.getSource() + "]"
                        + lockTag);
            }
            sender.sendMessage("");
            prefixed(sender, "§7§8● §aenabled §8● §eyellow=loaded/not enabled §8● §8grey=not loaded");
            prefixed(sender, "§7Use §f/mcpm list --all §7to scan all jars.");

        } else {
            // ── Full scan result ──────────────────────────────────────────────
            List<ScannedPlugin> all = plugin.getPluginScanner().getLastScanResult();

            if (all.isEmpty()) {
                prefixed(sender, "§7No plugins found in the plugins/ directory.");
                prefixed(sender, "§7(Scanner may still be running — try again in a moment.)");
                div(sender);
                return;
            }

            long enabledCount  = all.stream().filter(ScannedPlugin::isEnabled).count();
            long loadedCount   = all.stream().filter(sp -> sp.isLoaded() && !sp.isEnabled()).count();
            long managedCount  = all.stream().filter(ScannedPlugin::isMcpmManaged).count();
            long problemCount  = all.stream().filter(ScannedPlugin::hasIssue).count();

            prefixed(sender, "§7All packages §8(§e" + all.size() + "§8)§7"
                    + " — §a" + enabledCount + " enabled"
                    + "§7, §e" + loadedCount + " loaded-only"
                    + "§7, §b" + managedCount + " mcpm"
                    + (problemCount > 0 ? "§7, §c" + problemCount + " issues" : ""));
            sender.sendMessage("");

            for (ScannedPlugin sp : all) {
                // Runtime status dot
                String dot;
                if (!sp.isFileExists())    dot = "§4●"; // ghost
                else if (!sp.isValid())    dot = "§c✗"; // invalid
                else if (sp.isEnabled())   dot = "§a●"; // running
                else if (sp.isLoaded())    dot = "§e●"; // loaded not enabled
                else                       dot = "§8●"; // not loaded

                // Type tag
                String typeTag = switch (sp.getPackageType()) {
                    case LIBRARY      -> " §b[lib]";
                    case DATAPACK     -> " §d[dp]";
                    case RESOURCEPACK -> " §5[rp]";
                    case UNKNOWN      -> " §8[?]";
                    default           -> "";
                };

                // Source tag
                String sourceTag = sp.isMcpmManaged()
                        ? " §a[" + sp.getSource() + "]"
                        : " §8[manual]";

                // Warning flags
                String warnTag = "";
                if (sp.isDuplicate())      warnTag += " §c[dup]";
                if (sp.isFamilyDuplicate()) warnTag += " §6[~dup]";

                sender.sendMessage("  " + dot + " §f" + sp.getDisplayName()
                        + " §7v" + sp.getVersion()
                        + typeTag + sourceTag + warnTag);
            }

            sender.sendMessage("");
            prefixed(sender, "§7§8● §aenabled  §e● §eloaded  §8● §8not loaded  §c✗ §cinvalid  §4● §4ghost");
            if (problemCount > 0)
                prefixed(sender, "§7Run §f/mcpm doctor §7for details on flagged plugins.");
        }
        div(sender);
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return filter(List.of("--all"), args[0]);
        return List.of();
    }
}
