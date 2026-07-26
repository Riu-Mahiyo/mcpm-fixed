package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.source.CustomRepository;
import dev.mcpm.source.PluginRepository;
import org.bukkit.command.CommandSender;

import java.util.List;

/**
 * /mcpm repo <list|update|trust|untrust>
 *
 * list    - show all repos with availability status
 * update  - refresh all custom repo indexes
 * trust   - add a repo to the trusted set at runtime
 * untrust - remove from trusted set
 */
public class RepoCommand extends McpmCommand {

    public RepoCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "repo"; }
    @Override public List<String> getAliases(){ return List.of("repository", "source"); }
    @Override public String getDescription()  { return "Manage software sources"; }
    @Override public String getUsage()        { return "/mcpm repo <list|update|trust|untrust>"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        String sub = hasArg(args, 0) ? args[0].toLowerCase() : "list";
        switch (sub) {
            case "list", "ls" -> listRepos(sender);
            case "update", "refresh" -> updateRepos(sender);
            case "trust"   -> trustRepo(sender, args, true);
            case "untrust" -> trustRepo(sender, args, false);
            default -> {
                prefixed(sender, "§cUnknown repo subcommand: §e" + sub);
                prefixed(sender, "§7Usage: §f" + getUsage());
            }
        }
    }

    private void listRepos(CommandSender sender) {
        div(sender);
        prefixed(sender, "§7Configured repositories:");
        sender.sendMessage("");

        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            for (PluginRepository repo : plugin.getRepositoryManager().getAll()) {
                boolean up      = repo.isAvailable();
                String status   = up ? "§a●" : "§c●";
                String trusted  = repo.isTrusted() ? " §8[trusted]" : "";
                plugin.getServer().getScheduler().runTask(plugin, () ->
                    sender.sendMessage("  " + status + " §e" + repo.getId()
                            + " §7- " + repo.getDisplayName() + trusted));
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                sender.sendMessage("");
                sender.sendMessage("§7§o  ● green = online  ● red = unreachable");
                div(sender);
            });
        });
    }

    private void updateRepos(CommandSender sender) {
        prefixed(sender, "§7Refreshing repository indexes...");
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            int refreshed = 0;
            for (PluginRepository repo : plugin.getRepositoryManager().getAll()) {
                if (repo instanceof CustomRepository cr) {
                    cr.invalidateIndex();
                    cr.fetchIndex(); // re-fetch
                    refreshed++;
                }
            }
            final int count = refreshed;
            plugin.getServer().getScheduler().runTask(plugin, () ->
                prefixed(sender, "§a✔ Refreshed §e" + count + "§a custom repo index(es)."));
        });
    }

    private void trustRepo(CommandSender sender, String[] args, boolean trust) {
        if (!hasArg(args, 1)) {
            prefixed(sender, "§cUsage: §f/mcpm repo " + (trust ? "trust" : "untrust") + " <repo-id>");
            return;
        }
        String repoId = args[1];
        if (trust) plugin.getTrustManager().trustRepo(repoId);
        else       plugin.getTrustManager().untrustRepo(repoId);
        prefixed(sender, "§a✔ " + (trust ? "Trusted" : "Untrusted") + ": §e" + repoId);
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return filter(List.of("list", "update", "trust", "untrust"), args[0]);
        if (args.length == 2 && (args[0].equals("trust") || args[0].equals("untrust"))) {
            return filter(plugin.getRepositoryManager().getAll()
                    .stream().map(PluginRepository::getId).toList(), args[1]);
        }
        return List.of();
    }
}
