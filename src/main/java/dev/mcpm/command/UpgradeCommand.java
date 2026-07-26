package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import org.bukkit.command.CommandSender;

import java.util.List;

/**
 * /mcpm upgrade &lt;version&gt; [--confirm] [--skip-blocked | --disable-blocked] [--dry-run]
 *
 * Upgrade the server core + all compatible plugins to a specific MC version.
 *
 * Examples:
 *   /mcpm upgrade 1.21.9             — analyse, show plan
 *   /mcpm upgrade 1.21.9 --confirm   — apply
 *   /mcpm upgrade 26.1 --disable-blocked --confirm  — upgrade, disable incompatible plugins
 */
public class UpgradeCommand extends VersionTransitionCommand {

    public UpgradeCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()          { return "upgrade"; }
    @Override public List<String> getAliases() { return List.of("up-to"); }
    @Override public String getDescription()   { return "Upgrade core + plugins to a specific MC version"; }
    @Override public String getPermission()    { return "mcpm.core"; }

    @Override
    public String getUsage() {
        return "/mcpm upgrade <version> [--confirm] [--skip-blocked|--disable-blocked] [--dry-run]";
    }

    @Override protected String direction()      { return "upgrade"; }
    @Override protected String directionVerb()  { return "Upgrading"; }
    @Override protected String directionColor() { return "§a"; }
}
