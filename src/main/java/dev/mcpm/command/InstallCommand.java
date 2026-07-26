package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.PluginEntry;
import dev.mcpm.model.PluginVersion;
import org.bukkit.command.CommandSender;

import java.util.List;

/**
 * /mcpm install &lt;name&gt; [--source &lt;repo&gt;] [--force]
 *
 * --force  reinstalls even if already installed (bypasses duplicate check).
 */
public class InstallCommand extends McpmCommand {

    public InstallCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "install"; }
    @Override public List<String> getAliases(){ return List.of("i", "add", "get"); }
    @Override public String getDescription()  { return "Install a plugin from a repository"; }
    @Override public String getUsage() {
        return "/mcpm install <n> [--source spigotmc|modrinth|github|curseforge] [--force]";
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (!hasArg(args, 0)) { prefixed(sender, "§cUsage: §f" + getUsage()); return; }

        // Collect name (everything before any -- flag)
        StringBuilder nameBuilder = new StringBuilder();
        for (String a : args) {
            if (a.startsWith("-")) break;
            if (nameBuilder.length() > 0) nameBuilder.append(" ");
            nameBuilder.append(a);
        }
        String  name   = nameBuilder.toString().trim();
        String  source = flag(args, "--source", "-s");
        boolean force  = hasFlag(args, "--force", "-f");

        // ── Easter eggs ───────────────────────────────────────────────────────
        if (name.equalsIgnoreCase("moo")) {
            sender.sendMessage("");
            sender.sendMessage("         §e(__)");
            sender.sendMessage("         §e(oo)");
            sender.sendMessage("   §8/------§e\\/");
            sender.sendMessage("  §8/ |    ||");
            sender.sendMessage(" §8*  §f/\\---/\\");
            sender.sendMessage("    §f~~   ~~");
            sender.sendMessage("§7...\"Have you mooed today?\"...");
            sender.sendMessage("");
            return;
        }
        if (name.equalsIgnoreCase("mcpm")) {
            sender.sendMessage("");
            sender.sendMessage("§b  /\\_/\\  §fMCPM v" + plugin.getDescription().getVersion());
            sender.sendMessage("§b ( o.o) §7Package manager for Minecraft");
            sender.sendMessage("§b  > ^ <  §8Built with love, coffee, and /mcpm syu");
            sender.sendMessage("§7  \"Bootstrapping the bootstrapper? Bold move.\"");
            sender.sendMessage("");
            return;
        }

        plugin.getRepositoryManager().install(name, source, force,
                new dev.mcpm.source.RepositoryManager.InstallCallback() {

            @Override public void onProgress(String message) {
                sender.sendMessage(PREFIX() + message);
            }

            @Override public void onSuccess(List<PluginVersion> installed) {
                if (installed.isEmpty()) return;
                div(sender);
                prefixed(sender, t(sender, "install.success-batch", installed.size()));
                for (PluginVersion v : installed)
                    sender.sendMessage(PREFIX() + t(sender, "install.success-row",
                            v.getPluginId(), v.getVersion()));
                prefixed(sender, t(sender, "install.reload-hint"));
                div(sender);
            }

            @Override public void onError(String message) {
                prefixed(sender, message);
            }

            @Override
            public void onAmbiguous(String query,
                    List<dev.mcpm.model.PluginEntry> results) {
                div(sender);
                prefixed(sender, t(sender, "install.ambiguous-header", query, results.size()));
                sender.sendMessage("");
                for (dev.mcpm.model.PluginEntry e : results) {
                    String src = e.getSource().name().toLowerCase();
                    long   dl  = e.getDownloadCount();
                    String dlStr = dl > 0 ? " §8(" + formatCount(dl) + " dl)" : "";
                    sender.sendMessage(PREFIX() + t(sender, "install.ambiguous-row",
                            e.getName() + dlStr, e.getSource().name()));
                    if (e.getDescription() != null && !e.getDescription().isBlank()) {
                        String desc = e.getDescription();
                        if (desc.length() > 60) desc = desc.substring(0, 57) + "...";
                        sender.sendMessage("    §8" + desc);
                    }
                    sender.sendMessage("    §8→ §f/mcpm install " + e.getId()
                            + " --source " + src);
                    sender.sendMessage("");
                }
                div(sender);
            }

            private String formatCount(long n) {
                if (n >= 1_000_000) return String.format("%.1fM", n / 1_000_000.0);
                if (n >= 1_000)     return String.format("%.1fk", n / 1_000.0);
                return String.valueOf(n);
            }
        });
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return List.of();
        String last = args[args.length - 1];
        String prev = args.length >= 2 ? args[args.length - 2] : "";
        if (prev.equals("--source") || prev.equals("-s")) return filter(repoIds(), last);
        if (last.startsWith("-")) return filter(List.of("--source", "--force"), last);
        return List.of();
    }

    private List<String> repoIds() {
        return plugin.getRepositoryManager().getAll().stream().map(r -> r.getId()).toList();
    }
}
