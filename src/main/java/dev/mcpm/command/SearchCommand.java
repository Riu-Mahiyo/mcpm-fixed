package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.ServerPlatform;
import org.bukkit.command.CommandSender;

import java.util.List;

/** /mcpm search <query> [--source <repo>] */
public class SearchCommand extends McpmCommand {

    public SearchCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "search"; }
    @Override public List<String> getAliases(){ return List.of("s", "find", "lookup"); }
    @Override public String getDescription()  { return "Search for plugins across all sources"; }
    @Override public String getUsage()        { return "/mcpm search <query> [--source <repo>]"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) { prefixed(sender, "§cUsage: §f" + getUsage()); return; }

        // Collect query words (everything before a -- flag)
        StringBuilder qb = new StringBuilder();
        String source = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--source") || args[i].equals("-s")) {
                if (i + 1 < args.length) source = args[++i];
            } else {
                if (qb.length() > 0) qb.append(' ');
                qb.append(args[i]);
            }
        }
        String query = qb.toString().trim();
        if (query.isEmpty()) { prefixed(sender, "§cPlease specify a search query."); return; }

        int limit    = plugin.getConfig().getInt("network.max-results-per-source", 5);
        ServerPlatform platform = plugin.getServerPlatform();
        String finalSource = source;

        prefixed(sender, "§7Searching §e\"" + query + "\"§7...");

        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            List<PluginEntry> results =
                    plugin.getRepositoryManager().search(query, finalSource, platform, limit);

            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (results.isEmpty()) {
                    prefixed(sender, "§cNo results for §e\"" + query + "\"§c.");
                    return;
                }
                div(sender);
                prefixed(sender, "§7Found §e" + results.size()
                        + " §7result(s) for §e\"" + query + "\"§7:");
                sender.sendMessage("");

                for (PluginEntry entry : results) {
                    sender.sendMessage(entry.toSearchLine(platform));
                    String desc = entry.getDescription();
                    if (desc != null && !desc.isBlank()) {
                        if (desc.length() > 65) desc = desc.substring(0, 62) + "...";
                        sender.sendMessage("  §7" + desc);
                    }
                    // Infer install name from ID (prefer shorter)
                    String installName = entry.getId().length() <= entry.getName().length()
                            ? entry.getId() : entry.getName().replace(" ", "_");
                    sender.sendMessage("  §8→ §f/mcpm install " + installName);
                    sender.sendMessage("");
                }
                div(sender);
            });
        });
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length >= 2) {
            String last = args[args.length - 1];
            String prev = args[args.length - 2];
            if (prev.equals("--source") || prev.equals("-s")) {
                return filter(plugin.getRepositoryManager().getAll()
                        .stream().map(r -> r.getId()).toList(), last);
            }
        }
        return List.of();
    }
}
