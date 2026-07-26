package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code /mcpm lock <n>}   — prevent auto-update
 * {@code /mcpm unlock <n>} — re-enable auto-update
 *
 * <p>Both names point to the same instance; {@link #getName()} returns
 * whatever the operator typed (resolved by the dispatcher), and
 * {@link #execute} picks the lock or unlock branch accordingly.</p>
 */
public class LockCommand extends McpmCommand {

    public LockCommand(McpmPlugin plugin) {
        super(plugin);
    }

    @Override public String getName()        { return "lock"; }
    @Override public List<String> getAliases(){ return List.of("unlock"); }
    @Override public String getDescription() {
        // Description is generic; specific help for "unlock" comes
        // through the alias listing in /mcpm help unlock.
        return "Lock or unlock a plugin's auto-update (alias: unlock)";
    }
    @Override public String getUsage()       { return "/mcpm <lock|unlock> <plugin>"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) { prefixed(sender, "§cUsage: §f" + getUsage()); return; }
        String name = args[0];
        // The dispatcher always routes /mcpm lock to this instance,
        // and /mcpm unlock via the alias. We can't directly ask the
        // dispatcher "what name was used?" but we can look at the
        // call site: McpmCommandDispatcher only calls execute() with
        // the args after the subcommand name. So we need the
        // dispatcher to pass the resolved name. Easiest: re-derive
        // from the last interaction via a thread-local set in
        // onCommand. For now, use a small lookup: see resolveMode()
        // below.
        boolean locking = resolveMode();
        boolean ok = locking
                ? plugin.getRepositoryManager().lock(name)
                : plugin.getRepositoryManager().unlock(name);

        if (ok) {
            prefixed(sender, (locking ? "§a🔒 Locked: " : "§a🔓 Unlocked: ") + "§e" + name);
            if (locking)
                prefixed(sender, "§7/mcpm update will skip §e" + name + "§7 until unlocked.");
        } else {
            prefixed(sender, "§c'" + name + "' is not in the MCPM database.");
        }
    }

    /**
     * The dispatcher sets a thread-local with the resolved subcommand
     * name before calling {@link #execute}. We read it here so
     * {@code /mcpm lock} and {@code /mcpm unlock} can be the same
     * class without the caller having to disambiguate.
     */
    private static final ThreadLocal<String> RESOLVED = new ThreadLocal<>();
    static void setResolved(String name) { RESOLVED.set(name); }
    static void clearResolved()         { RESOLVED.remove(); }
    private boolean resolveMode() {
        String r = RESOLVED.get();
        return !"unlock".equalsIgnoreCase(r);
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1)
            return filter(new ArrayList<>(plugin.getRepositoryManager().getInstalled().keySet()), args[0]);
        return List.of();
    }
}
