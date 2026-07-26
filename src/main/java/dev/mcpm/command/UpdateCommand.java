package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.source.RepositoryManager;
import dev.mcpm.source.RepositoryManager.UpdateInfo;
import dev.mcpm.source.RepositoryManager.UpdateOutcome;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.List;

/**
 * /mcpm update [--all | &lt;n&gt;] [--apply] [--confirm]
 *
 * <p>By default (no flag), the command <b>checks</b> for available updates and
 * reports them — it does not modify the server.</p>
 *
 * <p>With {@code --apply}, every reported update is actually applied using
 * {@link RepositoryManager#update(String, dev.mcpm.model.PluginVersion)} — the
 * same transactional path used by /mcpm syu. {@code --confirm} is required as
 * an additional safety belt for {@code --apply --all}.</p>
 */
public class UpdateCommand extends McpmCommand {

    public UpdateCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "update"; }
    @Override public List<String> getAliases(){ return List.of("upgrade", "up"); }
    @Override public String getDescription()  { return "Check for or apply plugin updates"; }
    @Override public String getUsage()        { return "/mcpm update [<n> | --all] [--apply] [--confirm]"; }

    private void send(CommandSender s, String msg) { s.sendMessage(msg); }

    @Override
    public void execute(CommandSender sender, String[] args) {
        boolean all      = args.length == 0 || (hasArg(args, 0) && args[0].equalsIgnoreCase("--all"));
        String  specific = (!all && hasArg(args, 0)) ? args[0] : null;
        boolean apply    = hasFlag(args, "--apply");
        boolean confirm  = hasFlag(args, "--confirm", "-y");

        if (apply && all && !confirm) {
            prefixed(sender, "§cRefusing to §f/mcpm update --all --apply §cwithout §f--confirm§c.");
            prefixed(sender, "§7Re-run with §f--confirm §7to proceed.");
            return;
        }

        prefixed(sender, "§7Checking for updates...");

        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            List<RepositoryManager.UpdateInfo> updates =
                    plugin.getRepositoryManager().checkUpdates();

            if (specific != null) {
                updates.removeIf(u -> !u.name().equalsIgnoreCase(specific));
            }

            if (!apply) {
                // ── Check-only mode: report and return ────────────────────────
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (updates.isEmpty()) {
                        prefixed(sender, "§a✔ All packages are up to date.");
                        return;
                    }

                    div(sender);
                    prefixed(sender, "§eUpdates available for §f" + updates.size() + "§e package(s):");
                    for (RepositoryManager.UpdateInfo u : updates) {
                        sender.sendMessage("  §e" + u.name()
                                + " §7" + u.currentVersion() + " §8→ §a" + u.latestVersion());
                    }
                    sender.sendMessage("");
                    prefixed(sender, "§7Run §f/mcpm install <name> §7to install a specific version, or");
                    prefixed(sender, "§7§f/mcpm update --all --apply --confirm §7to apply them all.");
                    div(sender);
                });
                return;
            }

            // ── Apply mode: actually update each plugin ─────────────────────
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                div(sender);
                prefixed(sender, "§aApplying §f" + updates.size() + "§a update(s)...");
            });

            int success = 0, unchanged = 0, skipped = 0;
            List<String> failed = new ArrayList<>();
            for (UpdateInfo u : updates) {
                try {
                    UpdateOutcome out = plugin.getRepositoryManager().update(u.name(), u.latestPluginVersion());
                    final UpdateOutcome result = out;
                    final UpdateInfo fu = u;
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        switch (result) {
                            case UPDATED    -> prefixed(sender, "  §a✔ §f" + fu.name()
                                    + " §7" + fu.currentVersion() + " §8→ §a" + fu.latestVersion());
                            case UNCHANGED  -> prefixed(sender, "  §8(unchanged) §7" + fu.name() + " v" + fu.latestVersion());
                            case LOCKED     -> prefixed(sender, "  §e⏏ skipped (locked): §f" + fu.name());
                            case NOT_INSTALLED, NO_REPO -> prefixed(sender,
                                    "  §c✗ skipped: §f" + fu.name() + " §7(" + result + ")");
                        }
                    });
                    if (out == UpdateOutcome.UPDATED) success++;
                    else if (out == UpdateOutcome.UNCHANGED) unchanged++;
                    else skipped++;
                } catch (Exception ex) {
                    failed.add(u.name());
                    final String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    plugin.getServer().getScheduler().runTask(plugin, () ->
                            prefixed(sender, "  §c✗ " + u.name() + " failed: " + msg));
                }
            }

            final int fSuccess = success, fUnchanged = unchanged, fSkipped = skipped;
            final List<String> fFailed = failed;
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                send(sender, "");
                div(sender);
                prefixed(sender, "§aupdate complete. §f" + fSuccess + "§a updated"
                        + (fUnchanged > 0 ? "§7, §f" + fUnchanged + "§7 unchanged" : "")
                        + (fSkipped > 0  ? "§7, §f" + fSkipped  + "§7 skipped"  : "")
                        + (fFailed.isEmpty() ? "." : "§7, §c" + fFailed.size() + "§7 failed."));
                if (!fFailed.isEmpty())
                    prefixed(sender, "§cFailed: §e" + String.join(", ", fFailed));
                prefixed(sender, "§e⚠ Restart the server to activate the new plugin versions.");
                div(sender);
            });
        });
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            List<String> options = new ArrayList<>(
                    plugin.getRepositoryManager().getInstalled().keySet());
            options.add("--all");
            return filter(options, args[0]);
        }
        if (args.length >= 2) {
            return filter(List.of("--apply", "--confirm"), args[args.length - 1]);
        }
        return List.of();
    }
}
