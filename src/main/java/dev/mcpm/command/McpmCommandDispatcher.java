package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.*;

/**
 * Dispatches /mcpm subcommands to individual {@link McpmCommand} instances.
 * All subcommands are registered here; the dispatcher routes by name, alias,
 * permission, and sudo elevation.
 *
 * <h2>Elevation flow</h2>
 * <ol>
 *   <li>Sender enters a subcommand (e.g. {@code /mcpm install vault})</li>
 *   <li>If sender is OP or in an active sudo session → execute</li>
 *   <li>Otherwise: reply with the elevation hint (use {@code /mcpm sudo})</li>
 * </ol>
 * <p>This keeps the default OP-only policy while giving non-OP admins a
 * password-protected escape hatch.</p>
 */
public class McpmCommandDispatcher implements CommandExecutor, TabCompleter {

    private final McpmPlugin plugin;
    private final SudoManager sudo;
    private final dev.mcpm.rbac.RoleManager roles;

    // Ordered list for /help display
    private final List<McpmCommand> commands = new ArrayList<>();
    // All names + aliases → command
    private final Map<String, McpmCommand> index = new HashMap<>();

    public McpmCommandDispatcher(McpmPlugin plugin, SudoManager sudo,
                                 dev.mcpm.rbac.RoleManager roles) {
        this.plugin = plugin;
        this.sudo = sudo;
        this.roles = roles;
        registerAll();
    }

    private void registerAll() {
        // Register in logical order (also controls /help display order)
        HelpCommand help = new HelpCommand(plugin, this);
        register(help);
        register(new LsCommand(plugin));
        register(new ListCommand(plugin));
        register(new InfoCommand(plugin));
        register(new SearchCommand(plugin));
        register(new InstallCommand(plugin));
        register(new RemoveCommand(plugin));
        register(new UpdateCommand(plugin));
        register(new LockCommand(plugin));
        register(new RollbackCommand(plugin));
        if (plugin.getCustomCommand() != null) {
            register(plugin.getCustomCommand());
        }
        register(new ExportCommand(plugin));
        register(new ReloadCommand(plugin));
        register(new DowngradeCommand(plugin));
        register(new FetchCommand(plugin));
        register(new SyuCommand(plugin));
        register(new UpgradeCommand(plugin));
        register(new DemoteCommand(plugin));
        register(new DoctorCommand(plugin));
        register(new RepoCommand(plugin));
        register(new CoreCommand(plugin));
        // Sudo must be registered last (it can dispatch to any other command)
        register(new SudoCommand(plugin, this, sudo));
        if (roles != null) {
            register(new RoleCommand(plugin, roles));
        }
    }

    private void register(McpmCommand cmd) {
        commands.add(cmd);
        // Both the name and every alias route to this exact instance.
        // If a name clashes with an earlier command, the new one wins
        // for lookup, but both are still in the `commands` list (so
        // /help still shows both entries).
        index.put(cmd.getName().toLowerCase(), cmd);
        for (String alias : cmd.getAliases())
            index.put(alias.toLowerCase(), cmd);
    }

    /** Find a command by name or alias. Returns null if not found. */
    public McpmCommand find(String name) {
        return index.get(name.toLowerCase());
    }

    /** Returns all registered commands in display order. */
    public List<McpmCommand> getAllCommands() {
        return Collections.unmodifiableList(commands);
    }

    public SudoManager getSudo() { return sudo; }

    // ── CommandExecutor ───────────────────────────────────────────────────────

    @Override
    public boolean onCommand(CommandSender sender, Command command,
                             String label, String[] args) {

        // Sweep expired sudo sessions on every command — keeps the
        // session map bounded without needing a separate scheduler.
        sudo.sweepExpired();

        if (args.length == 0) {
            McpmCommand help = find("help");
            if (help != null) help.execute(sender, new String[0]);
            return true;
        }

        String subName = args[0].toLowerCase();
        McpmCommand sub = find(subName);

        if (sub == null) {
            // Sender-aware translation; English fallback handled inside Messages.
            sender.sendMessage(McpmCommand.PREFIX()
                    + Messages.t(sender, "error.unknown-subcommand", subName));
            return true;
        }

        // Sudo can be invoked with just mcpm.use — it dispatches internally.
        if (sub instanceof SudoCommand) {
            String[] subArgs = Arrays.copyOfRange(args, 1, args.length);
            sub.execute(sender, subArgs);
            return true;
        }

        // Permission check — role-aware. The RoleManager knows
        // about the player's role assignment; if a player is
        // explicitly downgraded to viewer, this is where the
        // downgrade takes effect.
        boolean allowed;
        if (roles != null) {
            allowed = roles.has(sender, sub.getPermission());
        } else {
            allowed = sender.hasPermission(sub.getPermission());
        }
        if (!allowed) {
            sender.sendMessage(McpmCommand.PREFIX() + "§cYou don't have permission: §f" + sub.getPermission());
            return true;
        }

        // Elevation check (OP or active sudo session)
        if (!sudo.isElevated(sender)) {
            sender.sendMessage(McpmCommand.PREFIX() + "§cThis command requires operator status.");
            sender.sendMessage(McpmCommand.PREFIX() + "§7Use §f/mcpm sudo <password> " + subName + " … §7to run it.");
            sender.sendMessage(McpmCommand.PREFIX() + "§7Or §f/mcpm sudo <password> --login §7to start a session.");
            return true;
        }

        // Strip the subcommand name from args before forwarding
        String[] subArgs = Arrays.copyOfRange(args, 1, args.length);
        // For commands that handle multiple names (e.g. LockCommand
        // serves both "lock" and "unlock"), tell the command which
        // alias the operator typed so it can branch internally.
        if (sub instanceof LockCommand lockCmd) {
            LockCommand.setResolved(subName);
            try {
                lockCmd.execute(sender, subArgs);
            } finally {
                LockCommand.clearResolved();
            }
        } else {
            sub.execute(sender, subArgs);
        }
        return true;
    }

    // ── TabCompleter ─────────────────────────────────────────────────────────

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command,
                                      String alias, String[] args) {

        if (args.length == 1) {
            String partial = args[0].toLowerCase();
            List<String> opts = new ArrayList<>();
            for (McpmCommand cmd : commands) {
                // Tab-complete includes everything the sender has USE permission for.
                // Elevation check is enforced at execute time, not tab-complete time.
                if (!sender.hasPermission(cmd.getPermission())) continue;
                if (cmd.getName().startsWith(partial)) opts.add(cmd.getName());
                for (String al : cmd.getAliases())
                    if (al.startsWith(partial)) opts.add(al);
            }
            return opts;
        }

        if (args.length >= 2) {
            McpmCommand sub = find(args[0]);
            if (sub == null) return List.of();
            String[] subArgs = Arrays.copyOfRange(args, 1, args.length);
            return sub.tabComplete(sender, subArgs);
        }

        return List.of();
    }
}
