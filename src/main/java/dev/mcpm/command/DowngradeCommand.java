package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.McVersion;
import org.bukkit.command.CommandSender;

import java.util.List;

/**
 * {@code /mcpm downgrade --all <version> [--force] [--confirm] [--dry-run]}
 *
 * <p><b>The headline downgrade UX.</b> Distinct from
 * {@link DemoteCommand} (which is the more verbose
 * {@code /mcpm demote} and offers fine-grained blocking-plugin
 * handling via {@code --skip-blocked} / {@code --disable-blocked}).</p>
 *
 * <h2>Differences from {@code /mcpm demote}</h2>
 * <ul>
 *   <li><b>{@code --all}</b> is the canonical form here (operators
 *       explicitly say "I want to downgrade everything").</li>
 *   <li><b>Default blocking-plugin policy is "skip"</b> &mdash;
 *       incompatible plugins stay at their current version. This is
 *       safer than demote's default (which aborts).</li>
 *   <li><b>{@code --force}</b> &mdash; attempt to downgrade every
 *       plugin regardless of compatibility. Incompatible plugins
 *       will fail to find a release and stay put; the operator
 *       accepts that risk.</li>
 *   <li>No {@code --disable-blocked} option &mdash; if you want to
 *       physically move a blocking plugin to {@code plugins/disabled/},
 *       use {@code /mcpm demote --disable-blocked}.</li>
 * </ul>
 *
 * <h2>Examples</h2>
 * <pre>
 *   /mcpm downgrade --all 1.20.1              # analyse, show plan
 *   /mcpm downgrade --all 1.20.1 --force     # show plan, force-attempt every plugin
 *   /mcpm downgrade --all 1.20.1 --confirm   # apply (skip-blocked default)
 *   /mcpm downgrade --all 1.20.1 --force --confirm   # apply, force every plugin
 * </pre>
 */
public class DowngradeCommand extends VersionTransitionCommand {

    public DowngradeCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()          { return "downgrade"; }
    @Override public List<String> getAliases() { return List.of("downgrade-all"); }
    @Override public String getDescription()   { return "Global downgrade: core + all plugins to a target MC version"; }
    @Override public String getPermission()    { return "mcpm.core"; }

    @Override
    public String getUsage() {
        return "/mcpm downgrade --all <version> [--force] [--confirm] [--dry-run]";
    }

    @Override protected String direction()      { return "downgrade"; }
    @Override protected String directionVerb()  { return "Downgrading"; }
    @Override protected String directionColor() { return "§c"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) {
            prefixed(sender, "§cUsage: §f" + getUsage());
            prefixed(sender, "§7Example: §f/mcpm downgrade --all 1.20.1 --force --confirm");
            return;
        }
        // Require --all for the headline form. This is a guard
        // against the operator accidentally typing
        // /mcpm downgrade 1.20.1 expecting a one-plugin-only
        // operation. The flag is documented in getUsage().
        if (!hasFlag(args, "--all")) {
            prefixed(sender, "§cThe headline downgrade form requires §f--all§c.");
            prefixed(sender, "§7Use §f/mcpm downgrade --all " + (hasArg(args, 0) ? args[0] : "<version>")
                    + " §7for global downgrade, or §f/mcpm demote §7for fine-grained control.");
            prefixed(sender, "§7Run §f/mcpm help downgrade §7for details.");
            return;
        }
        // The target version can appear before or after --all; the
        // base class only looks at args[0]. Re-order so it always
        // sees the version first.
        String[] reordered = reorderVersionFirst(args);
        super.execute(sender, reordered);
    }

    /**
     * If {@code --all} appears before the version, swap them so the
     * base class finds a parseable McVersion in args[0].
     * Examples:
     *   {@code --all 1.20.1 --confirm}  → {@code 1.20.1 --all --confirm}
     *   {@code --all --force 1.20.1}   → {@code 1.20.1 --all --force}
     */
    private String[] reorderVersionFirst(String[] args) {
        int versionIdx = -1;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("-")) continue;
            McVersion v = McVersion.parse(a);
            if (!v.equals(McVersion.ZERO)) { versionIdx = i; break; }
        }
        if (versionIdx <= 0) return args;  // already first, or no version
        String[] out = new String[args.length];
        out[0] = args[versionIdx];
        int dst = 1;
        for (int i = 0; i < args.length; i++) {
            if (i == versionIdx) continue;
            out[dst++] = args[i];
        }
        return out;
    }
}
