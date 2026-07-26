package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Locale;

/**
 * {@code /mcpm reload} — two reload modes:
 *
 * <ol>
 *   <li><b>No arg</b> — reload MCPM <i>only</i>. Re-reads config.yml
 *       and i18n bundles, refreshes the plugin scanner. Crucially,
 *       does <b>not</b> touch any other plugin. This is the path
 *       operators use when they want to hot-swap a new MCPM jar
 *       (they can drop it in, then {@code /mcpm reload} picks up the
 *       changes — well, sort of; the on-disk jar replacement still
 *       needs a full restart, but config and scanner refresh take
 *       effect immediately).</li>
 *
 *   <li><b>{@code /mcpm reload <plugin>}</b> — delegate to Bukkit's
 *       disable-then-enable cycle for the named plugin. This is the
 *       standard Paper / Spigot reload pattern. <b>It is NOT
 *       supported for MCPM itself</b> — use no-arg form instead,
 *       because re-enabling MCPM mid-life would re-allocate the
 *       dispatcher, repository manager, scanner, etc., and
 *       concurrent in-flight commands would NPE.</li>
 * </ol>
 *
 * <h2>Why not {@code /reload}</h2>
 * <p>Bukkit's {@code /reload} wipes <i>every</i> plugin's runtime
 * state and is famously unsafe (config files are reloaded but
 * listeners, schedulers, and registries often aren't). It also
 * confuses operators — they expect a refresh of MCPM, not a server
 * nuke. A dedicated subcommand keeps the blast radius tight.</p>
 */
public class ReloadCommand extends McpmCommand {

    public ReloadCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "reload"; }
    @Override public List<String> getAliases(){ return List.of("refresh"); }
    @Override public String getDescription()  { return "Reload MCPM itself, a single plugin, or all plugins"; }
    @Override public String getUsage()        { return "/mcpm reload [plugin | --all [--confirm]]"; }
    @Override public String getPermission()   { return "mcpm.admin"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (args.length == 0) {
            reloadMcpm(sender);
            return;
        }
        // Parse flag-only mode first.
        boolean all = false;
        boolean confirm = false;
        StringBuilder nameBuf = new StringBuilder();
        for (String a : args) {
            if (a.equalsIgnoreCase("--all"))      all = true;
            else if (a.equalsIgnoreCase("--confirm") || a.equalsIgnoreCase("-y")) confirm = true;
            else {
                if (nameBuf.length() > 0) nameBuf.append(' ');
                nameBuf.append(a);
            }
        }
        if (all) {
            reloadAll(sender, confirm);
        } else {
            reloadOther(sender, nameBuf.toString().trim());
        }
    }

    /**
     * Reload MCPM-only state. No other plugin is touched. Safe to
     * call while server is running.
     */
    private void reloadMcpm(CommandSender sender) {
        div(sender);
        prefixed(sender, t(sender, "reload.mcpm.start"));

        // 1. Re-read plugin.yml and config.yml from disk.
        try {
            plugin.reloadConfig();
            prefixed(sender, t(sender, "reload.mcpm.config"));
        } catch (Exception e) {
            prefixed(sender, t(sender, "reload.mcpm.config-failed", e.getMessage()));
        }

        // 2. Reload i18n bundles. Locale for the calling sender is
        //    honoured next time they get a translated message.
        try {
            Messages.reload();
            prefixed(sender, t(sender, "reload.mcpm.i18n",
                    Messages.getDefaultLanguage()));
        } catch (Exception e) {
            prefixed(sender, t(sender, "reload.mcpm.i18n-failed", e.getMessage()));
        }

        // 3. SudoConfig is a live read interface, so any change to
        //    config.yml's "sudo" section is already picked up by
        //    SudoManager on the next operation. We just confirm.

        // 4. Custom plugins list. Reads custom.yml on disk again.
        try {
            if (plugin.getCustomCommand() != null) {
                plugin.getCustomCommand().reloadFromConfig();
                prefixed(sender, t(sender, "reload.mcpm.custom"));
            }
        } catch (Exception e) {
            prefixed(sender, t(sender, "reload.mcpm.custom-failed", e.getMessage()));
        }

        // 5. Re-scan the plugins/ directory on the main thread next
        //    tick. We don't run this inline because the scanner is
        //    async and the caller shouldn't have to wait for it.
        try {
            org.bukkit.Server srv = plugin.getServer();
            if (srv != null) {
                final dev.mcpm.scanner.RuntimeSnapshot snap =
                        dev.mcpm.scanner.RuntimeSnapshot.capture(
                                srv.getPluginManager().getPlugins());
                final java.io.File pluginsDir = new java.io.File(
                        srv.getWorldContainer(), "plugins");
                srv.getScheduler().runTaskAsynchronously(plugin, () -> {
                    try {
                        plugin.getPluginScanner().scan(pluginsDir,
                                plugin.getRepositoryManager().getInstalled(), snap);
                        prefixed(sender, t(sender, "reload.mcpm.scanner-ok",
                                pluginsDir.getAbsolutePath()));
                    } catch (Exception e) {
                        prefixed(sender, t(sender, "reload.mcpm.scanner-failed",
                                e.getMessage()));
                    }
                });
            }
        } catch (Exception e) {
            prefixed(sender, t(sender, "reload.mcpm.scanner-failed", e.getMessage()));
        }

        prefixed(sender, t(sender, "reload.mcpm.done"));
        div(sender);
    }

    /**
     * Reload a specific other plugin via Bukkit's disable/enable
     * cycle. Refuses to reload MCPM itself (use no-arg form).
     */
    private void reloadOther(CommandSender sender, String name) {
        Plugin target = findPlugin(name);
        if (target == null) {
            prefixed(sender, t(sender, "reload.plugin.not-found", name));
            return;
        }
        if (target.getName().equalsIgnoreCase(plugin.getName())) {
            prefixed(sender, t(sender, "reload.plugin.self-forbidden"));
            return;
        }

        div(sender);
        prefixed(sender, t(sender, "reload.plugin.start", target.getName()));

        try {
            org.bukkit.plugin.PluginManager pm = plugin.getServer().getPluginManager();
            pm.disablePlugin(target);
            // Re-enable on the next tick so listeners in this very
            // command don't trip on a half-initialised plugin.
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    pm.enablePlugin(target);
                    prefixed(sender, t(sender, "reload.plugin.done", target.getName()));
                } catch (Exception e) {
                    prefixed(sender, t(sender, "reload.plugin.enable-failed",
                            target.getName(), e.getMessage()));
                }
            });
        } catch (Exception e) {
            prefixed(sender, t(sender, "reload.plugin.disable-failed",
                    target.getName(), e.getMessage()));
        }
        div(sender);
    }

    /**
     * Reload every plugin (except MCPM itself). This is a destructive
     * operation: all listeners, schedulers, and runtime state are
     * wiped. Requires {@code --confirm} to actually run -- without
     * it we just print the list of plugins that WOULD be reloaded.
     */
    private void reloadAll(CommandSender sender, boolean confirm) {
        org.bukkit.plugin.PluginManager pm = plugin.getServer().getPluginManager();
        Plugin[] allPlugins = pm.getPlugins();

        // Build the list of reloadable plugins (skip MCPM).
        List<Plugin> targets = new java.util.ArrayList<>();
        for (Plugin p : allPlugins) {
            if (p.getName().equalsIgnoreCase(plugin.getName())) continue;
            targets.add(p);
        }

        div(sender);
        prefixed(sender, t(sender, "reload.all.banner", targets.size()));
        for (Plugin p : targets) {
            prefixed(sender, t(sender, "reload.all.entry", p.getName()));
        }
        if (targets.isEmpty()) {
            div(sender);
            return;
        }
        prefixed(sender, t(sender, "reload.all.warn"));

        if (!confirm) {
            // Dry-run: stop here, ask operator to re-run with --confirm.
            prefixed(sender, t(sender, "reload.all.confirm-prompt"));
            div(sender);
            return;
        }

        // Confirmed -- do it. Disable+enable each plugin with a one-tick
        // gap so listeners in this command don't trip on a half-baked
        // plugin. The whole sequence is scheduled on the main thread.
        prefixed(sender, t(sender, "reload.all.start"));
        org.bukkit.Server srv = plugin.getServer();
        Runnable cycle = new Runnable() {
            int idx = 0;
            @Override public void run() {
                if (idx >= targets.size()) {
                    prefixed(sender, t(sender, "reload.all.done", targets.size()));
                    div(sender);
                    return;
                }
                Plugin p = targets.get(idx++);
                try {
                    pm.disablePlugin(p);
                } catch (Exception e) {
                    prefixed(sender, t(sender, "reload.plugin.disable-failed",
                            p.getName(), e.getMessage()));
                }
                srv.getScheduler().runTaskLater(plugin, () -> {
                    try {
                        pm.enablePlugin(p);
                        prefixed(sender, t(sender, "reload.plugin.done", p.getName()));
                    } catch (Exception e) {
                        prefixed(sender, t(sender, "reload.plugin.enable-failed",
                                p.getName(), e.getMessage()));
                    }
                    // Chain to the next plugin.
                    srv.getScheduler().runTask(plugin, this);
                }, 1L);
            }
        };
        // Kick off the chain on the next tick so this command returns
        // first (the cycle might take seconds for large plugin counts).
        srv.getScheduler().runTask(plugin, cycle);
    }

    /**
     * Resolve a plugin by name. Tries: exact name, lower-case name,
     * any alias (description in plugin.yml isn't a real alias, but
     * we accept partial matches on name as a convenience).
     */
    private Plugin findPlugin(String name) {
        Plugin[] all = plugin.getServer().getPluginManager().getPlugins();
        String lc = name.toLowerCase(Locale.ROOT);
        // Exact
        for (Plugin p : all) if (p.getName().equalsIgnoreCase(name)) return p;
        // Substring match
        for (Plugin p : all) if (p.getName().toLowerCase(Locale.ROOT).contains(lc)) return p;
        return null;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            String partial = args[0].toLowerCase(Locale.ROOT);
            List<String> names = new java.util.ArrayList<>();
            // Flags first.
            if ("--all".startsWith(partial))      names.add("--all");
            if ("--confirm".startsWith(partial)) names.add("--confirm");
            for (Plugin p : plugin.getServer().getPluginManager().getPlugins()) {
                // Don't suggest MCPM (use the no-arg form).
                if (p.getName().equalsIgnoreCase(plugin.getName())) continue;
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(partial)) {
                    names.add(p.getName());
                }
            }
            return names;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("--all")) {
            if ("--confirm".startsWith(args[1].toLowerCase(Locale.ROOT))) {
                return List.of("--confirm");
            }
            return List.of("--confirm");
        }
        return List.of();
    }
}
