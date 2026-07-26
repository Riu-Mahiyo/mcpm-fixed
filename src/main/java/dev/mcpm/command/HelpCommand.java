package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import org.bukkit.command.CommandSender;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code /mcpm help} — list every subcommand with its usage and aliases.
 *
 * <h2>Behaviour</h2>
 * <ul>
 *   <li>{@code /mcpm help} — show a categorised summary.</li>
 *   <li>{@code /mcpm help <subcommand>} — show detailed help
 *       (description, usage, aliases, permission) for one entry.</li>
 * </ul>
 *
 * <h2>Categories</h2>
 * <p>Subcommands are grouped for readability. The grouping is purely
 * a presentation concern; registration order in the dispatcher
 * (which controls {@code /help} legacy mode) is independent.</p>
 */
public class HelpCommand extends McpmCommand {

    private final McpmCommandDispatcher dispatcher;

    public HelpCommand(McpmPlugin plugin, McpmCommandDispatcher dispatcher) {
        super(plugin);
        this.dispatcher = dispatcher;
    }

    @Override public String getName()        { return "help"; }
    @Override public List<String> getAliases(){ return List.of("?", "h"); }
    @Override public String getDescription() { return "Show this help message"; }
    @Override public String getUsage()       { return "/mcpm help [subcommand]"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (hasArg(args, 0)) {
            McpmCommand cmd = dispatcher.find(args[0]);
            if (cmd != null) {
                showDetailed(sender, cmd);
                return;
            }
            // Fall through to summary if the name was not recognised.
        }

        // Build a categorised map for display. LinkedHashMap so the
        // category order matches the order below. find() returns null
        // for commands that aren't registered in this build, so we
        // filter out nulls before putting into the map.
        Map<String, List<McpmCommand>> byCategory = new LinkedHashMap<>();
        byCategory.put("§bBrowse",   cat("ls", "list", "info", "search"));
        byCategory.put("§bInstall",  cat("install", "remove", "update",
                "lock", "rollback", "custom"));
        byCategory.put("§bServer",   cat("syu", "upgrade", "demote",
                "doctor", "core", "repo"));
        byCategory.put("§bSnapshot", cat("export", "reload", "fetch"));
        byCategory.put("§bAdmin",    cat("sudo", "role"));
        byCategory.put("§bHelp",     cat("help"));

        div(sender);
        sender.sendMessage("§b  MCPM §f— Minecraft Plugin Package Manager");
        sender.sendMessage("§8" + "═".repeat(56));
        for (Map.Entry<String, List<McpmCommand>> e : byCategory.entrySet()) {
            boolean any = false;
            for (McpmCommand cmd : e.getValue()) {
                if (cmd == null) continue;
                if (!sender.hasPermission(cmd.getPermission())) continue;
                if (!any) {
                    sender.sendMessage(" " + e.getKey());
                    any = true;
                }
                sender.sendMessage("  §e/mcpm " + cmd.getName()
                        + " §8— §7" + cmd.getDescription());
            }
        }
        sender.sendMessage("§8" + "═".repeat(56));
        sender.sendMessage("§7Tip: §f/mcpm help <subcommand> §7for usage and aliases.");
        sender.sendMessage("§7Tip: §fTab §7completes subcommand names and flags.");
        div(sender);
    }

    private McpmCommand find(String name) {
        return dispatcher.find(name);
    }

    private List<McpmCommand> cat(String... names) {
        List<McpmCommand> out = new java.util.ArrayList<>();
        for (String n : names) {
            McpmCommand c = find(n);
            if (c != null) out.add(c);
        }
        return out;
    }

    private void showDetailed(CommandSender sender, McpmCommand cmd) {
        div(sender);
        sender.sendMessage("§b/mcpm " + cmd.getName());
        sender.sendMessage("§7" + cmd.getDescription());
        sender.sendMessage("");
        sender.sendMessage("§7Usage: §f" + cmd.getUsage());
        if (!cmd.getAliases().isEmpty()) {
            sender.sendMessage("§7Aliases: §f" + String.join(", ", cmd.getAliases()));
        }
        sender.sendMessage("§7Permission: §f" + cmd.getPermission());
        div(sender);
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1)
            return filter(dispatcher.getAllCommands().stream()
                    .map(McpmCommand::getName).toList(), args[0]);
        return List.of();
    }
}
