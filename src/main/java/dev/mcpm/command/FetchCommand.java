package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.ScannedPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * {@code /mcpm fetch} &mdash; single-screen dashboard of server
 * health. fastfetch-style table layout; everything on one screen,
 * no scrolling.
 *
 * <h2>What it shows</h2>
 * <table>
 *   <tr><th>Field</th><th>Source</th></tr>
 *   <tr><td>Core / MC version</td><td>{@code getServerPlatform()} + {@code Bukkit.getBukkitVersion()}</td></tr>
 *   <tr><td>Java</td><td>{@code System.getProperty("java.version")}</td></tr>
 *   <tr><td>OS</td><td>{@code System.getProperty("os.name")} / {@code os.arch"}</td></tr>
 *   <tr><td>TPS</td><td>{@code Bukkit.getTPS()} (1m / 5m / 15m)</td></tr>
 *   <tr><td>Players</td><td>{@code getOnlinePlayers().size()} / max</td></tr>
 *   <tr><td>Plugins</td><td>{@code pluginScanner.getLastScanResult()} + custom count</td></tr>
 *   <tr><td>Mods</td><td>walk {@code <serverRoot>/mods/*.jar}</td></tr>
 *   <tr><td>Heap</td><td>{@code Runtime.getRuntime()}</td></tr>
 *   <tr><td>CPU</td><td>{@code Runtime.getRuntime().availableProcessors()}</td></tr>
 *   <tr><td>MCPM</td><td>{@code plugin.getDescription().getVersion()}</td></tr>
 * </table>
 *
 * <h2>What it does NOT show</h2>
 * <p>Disk I/O and per-NIC throughput aren't accessible from a pure
 * JVM without JNI. We don't try &mdash; showing "n/a" honestly is
 * better than faking numbers.</p>
 */
public class FetchCommand extends McpmCommand {

    public FetchCommand(McpmPlugin plugin) { super(plugin); }

    @Override public String getName()         { return "fetch"; }
    @Override public List<String> getAliases(){ return List.of("status", "info-server"); }
    @Override public String getDescription()  { return "Show a one-screen server health dashboard"; }
    @Override public String getUsage()        { return "/mcpm fetch"; }
    @Override public String getPermission()   { return "mcpm.use"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        div(sender);
        sender.sendMessage("§b  MCPM Fetch §8— §7" + plugin.getDescription().getVersion());
        div(sender);

        // Row 1: Core + MC
        Server srv = plugin.getServer();
        String bukkitVer = srv.getBukkitVersion();
        // 1.21.4-R0.1-SNAPSHOT -> 1.21.4
        String mcVer = bukkitVer.split("-")[0];
        String coreName = plugin.getServerPlatform() != null
                ? plugin.getServerPlatform().name() : "UNKNOWN";
        row(sender, "Core",       "§f" + coreName);
        row(sender, "MC",         "§f" + mcVer);

        // Row 2: Java + OS
        row(sender, "Java",       "§f" + System.getProperty("java.version")
                + " §8(§7" + System.getProperty("java.vendor") + "§8)");
        row(sender, "OS",         "§f" + System.getProperty("os.name")
                + " §8" + System.getProperty("os.arch"));

        // Row 3: TPS
        double[] tps = srv.getTPS();
        row(sender, "TPS 1m/5m/15m",
                tpsCell(tps[0]) + " §8/ §f" + tpsCell(tps[1]) + " §8/ §f" + tpsCell(tps[2]));

        // Row 4: Players
        int online = srv.getOnlinePlayers().size();
        int max = srv.getMaxPlayers();
        row(sender, "Online",     "§f" + online + "§7/§f" + max);

        // Row 5: Plugins + custom count
        List<ScannedPlugin> scanned = plugin.getPluginScanner() != null
                ? plugin.getPluginScanner().getLastScanResult() : List.of();
        int total = scanned.size();
        long custom = scanned.stream().filter(ScannedPlugin::isCustom).count();
        row(sender, "Plugins",    "§f" + total
                + (custom > 0 ? " §8(§e" + custom + " custom§8)" : ""));

        // Row 6: Mods (counted from /mods)
        int mods = countMods();
        row(sender, "Mods",       "§f" + mods + (mods > 0 ? "" : "  §8(§7hybrid? " + hybridHint() + "§8)"));

        // Row 7: Heap
        Runtime rt = Runtime.getRuntime();
        long usedBytes  = rt.totalMemory() - rt.freeMemory();
        long maxBytes   = rt.maxMemory();
        int usedPct = (int) Math.round(usedBytes * 100.0 / maxBytes);
        row(sender, "Heap",       "§f" + human(usedBytes) + " §8/ §f" + human(maxBytes)
                + " §8(§7" + usedPct + "%§8)");

        // Row 8: CPU
        row(sender, "CPU",        "§f" + rt.availableProcessors() + " cores");

        // Row 9: MCPM version
        row(sender, "MCPM",       "§f" + plugin.getDescription().getVersion());

        // Row 10: Disk I/O — we don't have a portable way to read this
        // from a pure JVM. Show "n/a" honestly instead of fake numbers.
        row(sender, "Disk I/O",   "§8n/a §7(JVM sandbox)");

        // Row 11: Network — same
        row(sender, "Network",    "§8n/a §7(JVM sandbox)");

        div(sender);
        sender.sendMessage("§7Tip: §f/mcpm doctor §7for health checks, §f/mcpm ls §7for plugin list.");
        div(sender);
    }

    private void row(CommandSender sender, String label, String value) {
        sender.sendMessage("  §8" + pad(label, 16) + " §7" + value);
    }

    private static String pad(String s, int width) {
        if (s.length() >= width) return s;
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < width) sb.append(' ');
        return sb.toString();
    }

    private static String tpsCell(double t) {
        // TPS is 0..20. Below 18 = laggy. Color code it.
        if (t >= 19.5) return "§a" + String.format(Locale.ROOT, "%.1f", t);
        if (t >= 17.0) return "§e" + String.format(Locale.ROOT, "%.1f", t);
        return "§c" + String.format(Locale.ROOT, "%.1f", t);
    }

    private static String human(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024L * 1024) return (bytes / 1024) + "K";
        if (bytes < 1024L * 1024 * 1024) return (bytes / 1024 / 1024) + "M";
        return String.format(Locale.ROOT, "%.1fG", bytes / 1024.0 / 1024 / 1024);
    }

    /** Count {@code .jar} files directly under {@code <serverRoot>/mods/}. */
    private int countMods() {
        try {
            Server srv = plugin.getServer();
            if (srv == null || srv.getWorldContainer() == null) return 0;
            File mods = new File(srv.getWorldContainer(), "mods");
            if (!mods.isDirectory()) return 0;
            File[] jars = mods.listFiles((f) -> f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".jar"));
            return jars == null ? 0 : jars.length;
        } catch (Exception e) {
            return 0;
        }
    }

    private String hybridHint() {
        var p = plugin.getServerPlatform();
        if (p == null) return "no";
        if (p.supportsMods()) return "yes";
        return "no";
    }
}
