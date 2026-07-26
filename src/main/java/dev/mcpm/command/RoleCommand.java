package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.rbac.RoleManager;
import dev.mcpm.rbac.RoleManager.Role;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /mcpm role} &mdash; manage per-player role assignments.
 *
 * <h2>Usage</h2>
 * <pre>
 *   /mcpm role list                 Show all assignments + role presets
 *   /mcpm role set &lt;player&gt; &lt;role&gt;    Assign a role (viewer|admin|senior)
 *   /mcpm role clear &lt;player&gt;        Remove assignment (fall back to default)
 *   /mcpm role whoami               Show your own effective role
 * </pre>
 *
 * <h2>Defaults</h2>
 * <p>OP players default to {@code admin}; non-OP to {@code viewer}.
 * An explicit assignment overrides the default &mdash; including
 * demoting an OP to {@code viewer} if you want a read-only
 * auditor.</p>
 */
public class RoleCommand extends McpmCommand {

    private final RoleManager roles;

    public RoleCommand(McpmPlugin plugin, RoleManager roles) {
        super(plugin);
        this.roles = roles;
    }

    @Override public String getName()         { return "role"; }
    @Override public List<String> getAliases(){ return List.of("rbac", "roles"); }
    @Override public String getDescription()  { return "Manage per-player role assignments (viewer/admin/senior)"; }
    @Override public String getUsage()        { return "/mcpm role <list|set|clear|whoami> [args]"; }
    @Override public String getPermission()   { return "mcpm.admin"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) {
            prefixed(sender, "§cUsage: §f" + getUsage());
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "list"   -> doList(sender);
            case "set"    -> doSet(sender, args);
            case "clear", "unset", "remove" -> doClear(sender, args);
            case "whoami", "me" -> doWhoami(sender);
            default -> prefixed(sender, "§cUnknown subcommand: §e" + args[0]);
        }
    }

    private void doList(CommandSender sender) {
        div(sender);
        prefixed(sender, "§bRole presets:");
        for (Role r : Role.values()) {
            String perms = String.join(", ", r.permissions);
            prefixed(sender, "  §e" + r.id + " §8— §7" + perms);
        }
        prefixed(sender, "");
        prefixed(sender, "§bCurrent assignments:");
        Map<String, Role> map = roles.getAssignments();
        if (map.isEmpty()) {
            prefixed(sender, "  §7(none — all players use defaults)");
        } else {
            for (Map.Entry<String, Role> e : map.entrySet()) {
                prefixed(sender, "  §e" + e.getKey() + " §8→ §f" + e.getValue().id);
            }
        }
        div(sender);
    }

    private void doSet(CommandSender sender, String[] args) {
        if (args.length < 3) {
            prefixed(sender, "§cUsage: §f/mcpm role set <player> <viewer|admin|senior>");
            return;
        }
        String name = args[1];
        Role r = Role.fromString(args[2]);
        if (r == null) {
            prefixed(sender, "§cUnknown role: §e" + args[2] + "§c. Use viewer, admin, or senior.");
            return;
        }
        roles.set(name, r);
        prefixed(sender, "§a✔ §e" + name + " §a→ §f" + r.id);
    }

    private void doClear(CommandSender sender, String[] args) {
        if (args.length < 2) {
            prefixed(sender, "§cUsage: §f/mcpm role clear <player>");
            return;
        }
        String name = args[1];
        roles.clear(name);
        prefixed(sender, "§a✔ Cleared role for §e" + name + "§a. Falls back to default.");
    }

    private void doWhoami(CommandSender sender) {
        Role r = roles.resolveRole(sender);
        prefixed(sender, "§7Your effective role: §e" + r.id
                + " §8(§7" + String.join(", ", r.permissions) + "§8)");
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return filter(List.of("list", "set", "clear", "whoami"), args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("set")) {
            // Suggest online player names.
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) {
                    names.add(p.getName());
                }
            }
            return names;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("set")) {
            return filter(List.of("viewer", "admin", "senior"), args[2]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("clear")) {
            // Suggest names that currently have assignments.
            List<String> names = new ArrayList<>();
            for (String n : roles.getAssignments().keySet()) {
                if (n.startsWith(args[1].toLowerCase(Locale.ROOT))) names.add(n);
            }
            return names;
        }
        return List.of();
    }
}
