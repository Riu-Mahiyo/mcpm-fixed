package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.core.CoreUpdater;
import dev.mcpm.util.BackupManager;
import org.bukkit.command.CommandSender;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** /mcpm core <info|update> */
public class CoreCommand extends McpmCommand {

    public CoreCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "core"; }
    @Override public String getDescription()  { return "Check or update the server core (Paper/Folia/Purpur/etc.)"; }
    @Override public String getUsage()        { return "/mcpm core <info|update>"; }
    @Override public String getPermission()   { return "mcpm.core"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        String sub = hasArg(args, 0) ? args[0].toLowerCase() : "info";
        switch (sub) {
            case "info", "status", "check" -> {
                prefixed(sender, "§7Fetching core info...");
                plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
                    String info = plugin.getCoreUpdater().getStatusInfo();
                    plugin.getServer().getScheduler().runTask(plugin, () -> {
                        div(sender);
                        for (String line : info.split("\n")) sender.sendMessage(line);
                        renderIncomingCoreHint(sender);
                        div(sender);
                    });
                });
            }
            case "update", "download", "upgrade" -> {
                prefixed(sender, "§eDownloading latest core...");
                plugin.getCoreUpdater().downloadLatest(new CoreUpdater.CoreUpdateCallback() {
                    @Override public void onProgress(String msg) { sender.sendMessage(PREFIX() + msg); }
                    @Override public void onSuccess(String fileName) {
                        div(sender);
                        prefixed(sender, "§a✔ Downloaded: §e" + fileName);
                        prefixed(sender, "§7Place it as your server jar and restart.");
                    }
                    @Override public void onScriptGenerated(String scriptFileName) {
                        prefixed(sender, "§7Start script: §a" + scriptFileName);
                        div(sender);
                    }
                    @Override public void onError(String msg) { prefixed(sender, msg); }
                });
            }
            default -> {
                prefixed(sender, "§7Core subcommands:");
                sender.sendMessage("  §f/mcpm core info   §7– current version + update status");
                sender.sendMessage("  §f/mcpm core update §7– download the latest build");
            }
        }
    }

    /**
     * If {@code mcpm-backup/core/incoming/} has any jars, the operator
     * just ran {@code /mcpm syu --core} and hasn't swapped yet — print
     * a reminder so they don't forget to do the manual swap before
     * the next restart.
     *
     * <p>This must be called from the main thread (it reads from disk
     * which is fast, but {@link BackupManager#listBackups} is not
     * thread-safe across FS implementations).</p>
     */
    private void renderIncomingCoreHint(CommandSender sender) {
        try {
            BackupManager bm = new BackupManager(plugin);
            // listBackups excludes the 'incoming' subdir, so we list
            // the directory directly to surface what's staged.
            java.io.File incomingDir = bm.getIncomingCoreDir().toFile();
            if (!incomingDir.isDirectory()) return;
            String[] files = incomingDir.list((d, n) -> n.endsWith(".jar"));
            if (files == null || files.length == 0) return;
            prefixed(sender, t(sender, "core.incoming-staged"));
            for (String f : files) {
                java.io.File jar = new java.io.File(incomingDir, f);
                prefixed(sender, t(sender, "core.incoming-row", f,
                        String.valueOf(jar.length() / 1024)));
            }
            prefixed(sender, t(sender, "core.incoming-hint"));
        } catch (Exception e) {
            // Don't fail the whole status command because the backup
            // directory couldn't be read.
            plugin.getLogger().fine("[MCPM:Core] renderIncomingCoreHint failed: " + e.getMessage());
        }
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return filter(List.of("info", "update"), args[0]);
        return List.of();
    }
}
