package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.util.ExportManager;
import dev.mcpm.util.ExportManager.Scope;
import org.bukkit.command.CommandSender;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * {@code /mcpm export [plugins|mods|both] [--output <path>]}
 *
 * <p>Writes a sha256sum-style list of every top-level {@code .jar}
 * under the chosen server directory. Output is compatible with
 * {@code sha256sum -c} so the operator can later verify a fresh
 * install against the snapshot.</p>
 *
 * <h2>Subcommands</h2>
 * <ul>
 *   <li>{@code /mcpm export}         — default: plugins only</li>
 *   <li>{@code /mcpm export plugins} — list /plugins/*.jar</li>
 *   <li>{@code /mcpm export mods}    — list /mods/*.jar (Youer/Magma/Mohist only)</li>
 *   <li>{@code /mcpm export both}    — generate one file per directory</li>
 *   <li>{@code --output <path>}      — explicit output path (single file only)</li>
 * </ul>
 *
 * <p>Output file is created even if the directory is empty or
 * missing — this makes "directory was empty" unambiguous vs.
 * "we forgot to scan it".</p>
 */
public class ExportCommand extends McpmCommand {

    public ExportCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "export"; }
    @Override public List<String> getAliases(){ return List.of("list-jars", "snapshot"); }
    @Override public String getDescription()  { return "Export a sha256sum-style list of plugins/mods"; }
    @Override public String getUsage()        { return "/mcpm export [plugins|mods|both] [--output <path>]"; }
    @Override public String getPermission()   { return "mcpm.use"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        Scope scope = Scope.PLUGINS;
        Path outputPath = null;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equalsIgnoreCase("plugins") || a.equalsIgnoreCase("plugin")) {
                scope = Scope.PLUGINS;
            } else if (a.equalsIgnoreCase("mods") || a.equalsIgnoreCase("mod")) {
                scope = Scope.MODS;
                ServerPlatform p = plugin.getServerPlatform();
                if (p != null && !p.supportsMods()) {
                    prefixed(sender, t(sender, "export.mods-not-supported",
                            p.name().toLowerCase()));
                    return;
                }
            } else if (a.equalsIgnoreCase("both") || a.equalsIgnoreCase("all")) {
                scope = Scope.BOTH;
            } else if (a.equalsIgnoreCase("--output") || a.equalsIgnoreCase("-o")) {
                if (i + 1 >= args.length) {
                    prefixed(sender, "§cUsage: §f" + getUsage());
                    return;
                }
                outputPath = Paths.get(args[++i]);
            } else {
                prefixed(sender, "§cUnknown argument: §e" + a);
                return;
            }
        }
        if (outputPath != null && scope == Scope.BOTH) {
            prefixed(sender, t(sender, "export.output-with-both"));
            return;
        }
        try {
            List<Path> written = new ExportManager(plugin).export(scope, outputPath);
            div(sender);
            prefixed(sender, t(sender, "export.success", written.size()));
            for (Path p : written) {
                prefixed(sender, t(sender, "export.row", p.toString()));
            }
            if (written.size() == 1) {
                prefixed(sender, t(sender, "export.verify-hint"));
            }
            div(sender);
        } catch (Exception e) {
            prefixed(sender, t(sender, "export.failed", e.getMessage()));
            plugin.getLogger().warning("[MCPM:Export] " + e.getMessage());
        }
    }
}
