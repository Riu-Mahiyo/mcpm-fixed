package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.InstallRecord;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.util.FileUtils;
import org.bukkit.command.CommandSender;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@code /mcpm ls} — list installed plugins with a rich, table-like view.
 *
 * <p>Unlike Bukkit's {@code /plugins}, this shows the actual filename, the
 * source repository, the file size, the SHA-256 short-hash, and the runtime
 * state (loaded / enabled / not-loaded). It is the format players get
 * when they ask "what version of Vault are we running?"</p>
 *
 * <h2>Output example</h2>
 * <pre>
 * MCPM — Installed (3)
 * ──────────────────────────────────────────────────
 *  ● Vault           v1.7.3    §7[§fbukkit§7]   §7[§fvault-1.7.3.jar§7]
 *     §8sha1:abcdef12  §84.0 KB  §a✔ enabled  §8[§fmodrinth§8]
 *  ● EssentialsX     v2.21.0   §7[§fpaper§7]    §7[§fEssentialsX-2.21.0.jar§7]
 *     §8sha1:99887766  §84.0 MB  §a✔ enabled  §8[§fmodrinth§8]
 *  ● MyOldPlugin      v1.0      §7[§fspigot§7]   §7[§fMyOldPlugin.jar§7]
 *     §8sha1:00000000  §81.0 MB  §c✘ not loaded  §8[§fmanual§8]
 * ──────────────────────────────────────────────────
 * </pre>
 *
 * <p>The "ls" name is the primary; "installed" is an alias. Use
 * {@code /mcpm list} for a shorter summary.</p>
 */
public class LsCommand extends McpmCommand {

    public LsCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "ls"; }
    @Override public List<String> getAliases(){ return List.of("installed"); }
    @Override public String getDescription()  { return "Rich listing: filename, version, source, size, checksum"; }
    @Override public String getUsage()        { return "/mcpm ls [--all]"; }
    @Override public String getPermission()   { return "mcpm.use"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        boolean showAll = hasFlag(args, "--all", "-a");
        Map<String, InstallRecord> managed = plugin.getRepositoryManager().getInstalled();
        List<ScannedPlugin> all = plugin.getPluginScanner().getLastScanResult();

        div(sender);
        prefixed(sender, t("ls.title", countManaged(managed, all, showAll)));

        if (showAll) {
            for (ScannedPlugin sp : all) {
                renderScanned(sender, sp);
            }
        } else {
            if (managed.isEmpty()) {
                prefixed(sender, t("ls.empty"));
                prefixed(sender, t("ls.empty-hint"));
                div(sender);
                return;
            }
            for (InstallRecord rec : managed.values()) {
                renderManaged(sender, rec);
            }
        }

        div(sender);
    }

    private void renderManaged(CommandSender sender, InstallRecord rec) {
        // Status dot: rely on scanner if available, else just show installed.
        String dot = "§a●";
        boolean loaded = false, enabled = false, fileExists = true;
        Optional<ScannedPlugin> scan = plugin.getPluginScanner().findById(rec.getName().toLowerCase());
        if (scan.isPresent()) {
            ScannedPlugin sp = scan.get();
            fileExists = sp.isFileExists();
            loaded  = sp.isLoaded();
            enabled = sp.isEnabled();
            if (!fileExists)        dot = "§4●"; // ghost
            else if (!sp.isValid())  dot = "§c✗"; // invalid
            else if (enabled)       dot = "§a●";
            else if (loaded)        dot = "§e●";
            else                    dot = "§8●";
        }

        // First line: name, version, platform tag, filename
        String platform = scan.map(s -> "§7[§f" + s.getSource() + "§7]").orElse("§7[§fmanual§7]");
        String fileName = rec.getFileName() != null ? rec.getFileName() : "(unknown)";
        sender.sendMessage(" " + dot + " §f" + rec.getName()
                + " §7v" + rec.getVersion()
                + "  " + platform
                + "  §7[§f" + fileName + "§7]");

        // Second line: checksum short, size, status, source
        String checksum = shortHash(rec.getChecksum());
        long size = scan.map(ScannedPlugin::getSize).orElse(0L);
        String sizeStr = size > 0 ? FileUtils.formatSize(size) : "?";
        String statusStr;
        if (!fileExists)       statusStr = "§4✘ file missing";
        else if (rec.isLocked())statusStr = "§c✘ locked";
        else if (enabled)      statusStr = "§a✔ enabled";
        else if (loaded)       statusStr = "§e✔ loaded";
        else                   statusStr = "§8○ not loaded";

        String source = rec.getSource() != null ? rec.getSource() : "manual";
        sender.sendMessage("     §8" + (checksum != null ? "sha:" + checksum + "  " : "")
                + sizeStr + "  " + statusStr + "  §7[§f" + source + "§7]");
    }

    private void renderScanned(CommandSender sender, ScannedPlugin sp) {
        // For --all mode, we render the scan-row directly (no InstallRecord backing).
        String dot;
        if (!sp.isFileExists())    dot = "§4●";
        else if (!sp.isValid())    dot = "§c✗";
        else if (sp.isEnabled())   dot = "§a●";
        else if (sp.isLoaded())    dot = "§e●";
        else                       dot = "§8●";

        // ScannedPlugin has getFilePath() (full path) — show just the basename.
        String fname = sp.getFilePath() != null
                ? new java.io.File(sp.getFilePath()).getName()
                : "(unknown)";
        sender.sendMessage(" " + dot + " §f" + sp.getDisplayName()
                + " §7v" + sp.getVersion()
                + "  §7[§f" + (sp.getSource() != null ? sp.getSource() : "?") + "§7]"
                + "  §7[§f" + fname + "§7]");

        String statusStr;
        if (!sp.isFileExists())       statusStr = "§4✘ file missing";
        else if (!sp.isValid())       statusStr = "§c✘ invalid jar";
        else if (sp.isEnabled())      statusStr = "§a✔ enabled";
        else if (sp.isLoaded())       statusStr = "§e✔ loaded";
        else                          statusStr = "§8○ not loaded";

        String source = sp.isMcpmManaged() ? sp.getSource()
                       : sp.isCustom()   ? "custom"
                       : "manual";
        String checksum = shortHash(sp.getChecksum());
        sender.sendMessage("     §8" + (checksum != null ? "sha:" + checksum + "  " : "")
                + FileUtils.formatSize(sp.getSize()) + "  " + statusStr
                + "  §7[§f" + source + "§7]"
                + (sp.isDuplicate() ? " §c[dup]" : "")
                + (sp.isFamilyDuplicate() ? " §6[~dup]" : ""));
    }

    private static String platformTag(ScannedPlugin sp) {
        // ScannedPlugin tracks source (modrinth/spigotmc/etc.) but not platforms
        // directly. Use the source as the closest proxy.
        if (sp.getSource() == null || sp.getSource().isBlank()) return "§7[§f?§7]";
        return "§7[§f" + sp.getSource().toLowerCase() + "§7]";
    }

    private static String shortHash(String full) {
        if (full == null || full.isBlank()) return null;
        // Strip "sha1:" / "sha256:" prefix if present
        String h = full;
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(colon + 1);
        if (h.length() <= 8) return h;
        return h.substring(0, 8);
    }

    private int countManaged(Map<String, InstallRecord> managed,
                             List<ScannedPlugin> all, boolean showAll) {
        if (showAll) return all.size();
        return managed.size();
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) return filter(List.of("--all", "-a"), args[0]);
        return List.of();
    }
}
