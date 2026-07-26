package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import org.bukkit.command.CommandSender;

import java.util.List;

/**
 * /mcpm demote &lt;version&gt; [--confirm] [--skip-blocked | --disable-blocked] [--dry-run]
 *
 * Downgrade the server core + all compatible plugins to a specific MC version.
 *
 * Examples:
 *   /mcpm demote 1.21.4              — analyse compatibility, show plan
 *   /mcpm demote 1.21.4 --confirm    — apply downgrade
 *   /mcpm demote 1.21.4 --disable-blocked --confirm  — disable plugins with no 1.21.4 release
 *
 * Blocking logic:
 *   If a plugin has no release that supports the target MC version,
 *   it is "blocking". Options:
 *     (default)          Abort — require explicit --skip-blocked or --disable-blocked
 *     --skip-blocked     Leave the plugin jar in place at its current version (may break)
 *     --disable-blocked  Move the jar to plugins/disabled/ until the server is re-upgraded
 */
public class DemoteCommand extends VersionTransitionCommand {

    public DemoteCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()          { return "demote"; }
    @Override public List<String> getAliases() { return List.of("rollback-mc"); }
    @Override public String getDescription()   { return "Downgrade core + plugins to a specific MC version (use /mcpm downgrade for global --all)"; }
    @Override public String getPermission()    { return "mcpm.core"; }

    @Override
    public String getUsage() {
        return "/mcpm demote <version> [--confirm] [--skip-blocked|--disable-blocked] [--dry-run]";
    }

    @Override protected String direction()      { return "downgrade"; }
    @Override protected String directionVerb()  { return "Downgrading"; }
    @Override protected String directionColor() { return "§c"; }
}
